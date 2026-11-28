package io.github.mthli.appine

import io.github.mthli.appine.ssh.R

import android.content.Context
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.connection.channel.Channel
import net.schmizz.sshj.connection.channel.direct.DirectConnection
import net.schmizz.sshj.connection.channel.direct.LocalPortForwarder
import net.schmizz.sshj.connection.channel.direct.Parameters
import net.schmizz.sshj.connection.channel.direct.PTYMode
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.connection.channel.forwarded.ConnectListener
import net.schmizz.sshj.connection.channel.forwarded.RemotePortForwarder
import net.schmizz.sshj.common.SecurityUtils
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.Security
import java.util.Collections
import kotlin.concurrent.thread

/**
 * Connects to [target] through its saved jump hosts (ProxyJump), authenticates every hop with
 * that host's own credential, and starts the host's `-L`/`-R` rules on the final connection.
 * Multi-hop uses sshj's `direct-tcpip` channels, not local sockets.
 */
internal class SshChain(private val context: Context, private val target: SshHost) : Closeable {
    private val clients = mutableListOf<SSHClient>()
    private val tunnels = mutableListOf<DirectConnection>()
    private val locals = mutableListOf<Pair<ServerSocket, LocalPortForwarder>>()
    private val remotes = mutableListOf<RemotePortForwarder.Forward>()
    private val sockets = Collections.synchronizedSet(mutableSetOf<Socket>())
    private val verifiers = mutableListOf<TofuVerifier>()

    private var ssh: SSHClient? = null
    private var session: Session? = null
    private var shell: Session.Shell? = null

    /** A human-readable host-key mismatch, once a hop rejected its key. */
    var keyError: String? = null
        private set

    /** Fingerprints recorded on first use during the last connect. */
    val newHostKeys: List<String> get() = verifiers.filter { it.firstTrust }.mapNotNull { it.actual }

    fun connect(): Session.Shell {
        installBouncyCastle()
        val jumpNames = target.jumpNames()
        val jumps = jumpNames.map { name ->
            SshHostStore.findByName(context, name)
                ?: throw IOException(context.getString(R.string.ssh_demo_unknown_jump, name))
        }
        val hops = jumps + target
        var via: DirectConnection? = null
        for ((index, hop) in hops.withIndex()) {
            val client = SSHClient()
            val verifier = TofuVerifier(context, hop.id)
            verifiers += verifier
            client.addHostKeyVerifier(verifier)
            try {
                val previous = via
                if (previous == null) {
                    client.connect(hop.host, hop.port)
                } else {
                    client.connectVia(previous, hop.host, hop.port)
                }
            } catch (e: IOException) {
                if (verifier.expected != null && verifier.expected != verifier.actual) {
                    keyError = context.getString(
                        R.string.ssh_demo_host_key_mismatch,
                        verifier.expected,
                        verifier.actual,
                    )
                }
                runCatching { client.close() }
                throw e
            }
            try {
                authenticate(client, hop)
            } catch (e: IOException) {
                runCatching { client.close() }
                throw e
            }
            clients += client
            if (index < hops.size - 1) {
                val next = hops[index + 1]
                val tunnel = client.newDirectConnection(next.host, next.port)
                tunnels += tunnel
                via = tunnel
            } else {
                ssh = client
            }
        }
        val client = ssh ?: throw IOException("no connection")
        val opened = client.startSession()
        session = opened
        opened.allocatePTY("xterm-256color", 80, 24, 0, 0, emptyMap<PTYMode, Int>())
        val started = opened.startShell()
        shell = started
        return started
    }

    /**
     * Android ships a stripped `BC` provider without X25519; sshj's curve25519-sha256 otherwise
     * fails with `no such algorithm: X25519 for provider BC`. Replace it with bcprov in this
     * process and point sshj at it. This is process-wide but only the demo uses sshj.
     */
    @Synchronized
    private fun installBouncyCastle() {
        val modern = "org.bouncycastle.jce.provider.BouncyCastleProvider"
        if (Security.getProvider("BC")?.javaClass?.name != modern) {
            Security.removeProvider("BC")
            check(Security.addProvider(BouncyCastleProvider()) != -1) {
                "cannot install the BouncyCastle provider"
            }
        }
        SecurityUtils.setSecurityProvider("BC")
    }

    private fun authenticate(client: SSHClient, hop: SshHost) {
        val key = SshSecretStore.get(context, hop.id, "key")
        if (key != null && key.isNotBlank()) {
            val file = File(context.cacheDir, "demo-key-${hop.id}")
            try {
                file.writeText(key)
                file.setReadable(false, false)
                file.setReadable(true, true)
                val passphrase = SshSecretStore.get(context, hop.id, "passphrase")
                val provider = if (passphrase == null || passphrase.isEmpty()) {
                    client.loadKeys(file.path)
                } else {
                    client.loadKeys(file.path, passphrase)
                }
                client.authPublickey(hop.user, provider)
            } finally {
                file.delete()
            }
            return
        }
        val password = SshSecretStore.get(context, hop.id, "password")
        if (password == null || password.isEmpty()) throw IOException("no credentials for ${hop.name}")
        client.authPassword(hop.user, password)
    }

    /** Starts the target's forwarding rules; a failure aborts the whole set. */
    fun startForwards() {
        val client = ssh ?: return
        for (rule in target.rules()) {
            if (rule.local) {
                val server = ServerSocket(rule.listenPort, 50, InetAddress.getByName("127.0.0.1"))
                val forwarder = client.newLocalPortForwarder(
                    Parameters("127.0.0.1", rule.listenPort, rule.host, rule.port),
                    server,
                )
                locals += server to forwarder
                thread(isDaemon = true, name = "ssh-local-forward") {
                    runCatching { forwarder.listen() }
                }
            } else {
                val forward = RemotePortForwarder.Forward("127.0.0.1", rule.listenPort)
                val listener = object : ConnectListener {
                    override fun gotConnect(chan: Channel.Forwarded) {
                        try {
                            chan.confirm()
                            val socket = Socket(rule.host, rule.port)
                            sockets += socket
                            relay(chan, socket)
                        } catch (_: IOException) {
                            runCatching { chan.close() }
                        }
                    }
                }
                remotes += client.remotePortForwarder.bind(forward, listener)
            }
        }
    }

    private fun relay(channel: Channel.Forwarded, socket: Socket) {
        fun copy(input: InputStream, output: OutputStream) = thread(isDaemon = true, name = "ssh-remote-forward") {
            try {
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    output.flush()
                }
            } catch (_: IOException) {
            } finally {
                runCatching { channel.close() }
                runCatching { socket.close() }
                sockets.remove(socket)
            }
        }
        copy(socket.getInputStream(), channel.outputStream)
        copy(channel.inputStream, socket.getOutputStream())
    }

    override fun close() {
        locals.forEach { (server, forwarder) ->
            runCatching { forwarder.close() }
            runCatching { server.close() }
        }
        locals.clear()
        remotes.forEach { runCatching { ssh?.remotePortForwarder?.cancel(it) } }
        remotes.clear()
        synchronized(sockets) {
            sockets.forEach { runCatching { it.close() } }
            sockets.clear()
        }
        runCatching { session?.close() }
        session = null
        runCatching { shell?.close() }
        shell = null
        clients.asReversed().forEach { runCatching { it.close() } }
        clients.clear()
        tunnels.asReversed().forEach { runCatching { it.close() } }
        tunnels.clear()
        ssh = null
    }
}