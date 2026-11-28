package io.github.mthli.appine

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PublicKey
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** One `-L` (local) or `-R` (remote) rule: `L listenPort host port` / `R listenPort host port`. */
internal data class SshForward(val local: Boolean, val listenPort: Int, val host: String, val port: Int) {
    override fun toString() = "${if (local) "L" else "R"} $listenPort $host $port"

    companion object {
        /** Parses the editor's line format; throws [IllegalArgumentException] on a bad line. */
        fun parse(text: String): List<SshForward> {
            val rules = mutableListOf<SshForward>()
            for ((index, line) in text.lineSequence().withIndex()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val fields = trimmed.split(Regex("\\s+"))
                require(fields.size == 4) { "line ${index + 1}: expected 4 fields" }
                val local = when {
                    fields[0].equals("L", ignoreCase = true) -> true
                    fields[0].equals("R", ignoreCase = true) -> false
                    else -> throw IllegalArgumentException("line ${index + 1}: L or R")
                }
                val listen = fields[1].toIntOrNull()
                    ?: throw IllegalArgumentException("line ${index + 1}: listen port")
                require(listen in 1..65535) { "line ${index + 1}: listen port" }
                val port = fields[3].toIntOrNull()
                    ?: throw IllegalArgumentException("line ${index + 1}: target port")
                require(port in 1..65535) { "line ${index + 1}: target port" }
                require(fields[2].isNotBlank()) { "line ${index + 1}: target host" }
                rules += SshForward(local, listen, fields[2], port)
            }
            return rules
        }
    }
}

/** A saved SSH host; jumps are names of other saved hosts, forwards are editor lines. */
internal data class SshHost(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val user: String,
    val jumps: String,
    val forwards: String,
) {
    fun jumpNames(): List<String> = jumps.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    fun rules(): List<SshForward> = SshForward.parse(forwards)

    companion object {
        fun new(name: String, host: String, port: Int, user: String): SshHost =
            SshHost(UUID.randomUUID().toString(), name, host, port, user, "", "")
    }
}

/** Host profiles, per-host host keys and (encrypted) credentials. Demo-only persistence. */
internal object SshHostStore {
    private const val PREFS = "ssh_demo_hosts"
    private const val HOSTS = "hosts"
    private const val KEY_PREFIX = "key_"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): List<SshHost> {
        val raw = prefs(context).getString(HOSTS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                SshHost(
                    o.getString("id"),
                    o.optString("name", o.getString("host")),
                    o.getString("host"),
                    o.optInt("port", 22),
                    o.getString("user"),
                    o.optString("jumps", ""),
                    o.optString("forwards", ""),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun write(context: Context, hosts: List<SshHost>) {
        val array = JSONArray()
        for (host in hosts) {
            array.put(
                JSONObject()
                    .put("id", host.id)
                    .put("name", host.name)
                    .put("host", host.host)
                    .put("port", host.port)
                    .put("user", host.user)
                    .put("jumps", host.jumps)
                    .put("forwards", host.forwards),
            )
        }
        prefs(context).edit { putString(HOSTS, array.toString()) }
    }

    fun upsert(context: Context, host: SshHost) {
        val hosts = load(context).filterNot { it.id == host.id } + host
        write(context, hosts)
    }

    fun delete(context: Context, host: SshHost) {
        write(context, load(context).filterNot { it.id == host.id })
        SshSecretStore.clear(context, host.id)
        forgetHostKey(context, host.id)
    }

    fun find(context: Context, id: String): SshHost? = load(context).firstOrNull { it.id == id }

    fun findByName(context: Context, name: String): SshHost? = load(context).firstOrNull { it.name == name }

    fun hostKey(context: Context, id: String): String? = prefs(context).getString(KEY_PREFIX + id, null)

    fun setHostKey(context: Context, id: String, fingerprint: String) {
        prefs(context).edit { putString(KEY_PREFIX + id, fingerprint) }
    }

    fun forgetHostKey(context: Context, id: String) {
        prefs(context).edit { remove(KEY_PREFIX + id) }
    }
}

/** Encrypts credentials with an Android Keystore AES/GCM key; values never reach disk in clear. */
internal object SshSecretStore {
    private const val PREFS = "ssh_demo_secrets"
    private const val ALIAS = "appine.ssh.demo.secrets"
    private const val TAG = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val BITS = 128

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun put(context: Context, hostId: String, kind: String, value: String?) {
        if (value.isNullOrEmpty()) {
            prefs(context).edit { remove("$hostId/$kind") }
            return
        }
        val cipher = Cipher.getInstance(TAG)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs(context).edit { putString("$hostId/$kind", Base64.encodeToString(encrypted, Base64.NO_WRAP)) }
    }

    fun get(context: Context, hostId: String, kind: String): String? {
        val raw = prefs(context).getString("$hostId/$kind", null) ?: return null
        return runCatching {
            val bytes = Base64.decode(raw, Base64.NO_WRAP)
            require(bytes.size > IV_BYTES)
            val cipher = Cipher.getInstance(TAG)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(BITS, bytes, 0, IV_BYTES))
            String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
        }.getOrNull()
    }

    fun clear(context: Context, hostId: String) {
        prefs(context).edit {
            remove("$hostId/password")
            remove("$hostId/key")
            remove("$hostId/passphrase")
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}

internal fun fingerprint(key: PublicKey): String =
    "SHA256:" + Base64.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(key.encoded),
        Base64.NO_WRAP,
    ).trimEnd('=')

/**
 * Trust on first use per saved host: the first key is recorded, later keys must match. A product
 * should show the fingerprint and let the user confirm it; the demo records and reports it.
 */
internal class TofuVerifier(private val context: Context, private val hostId: String) : HostKeyVerifier {
    @Volatile
    var actual: String? = null
    @Volatile
    var expected: String? = null
    @Volatile
    var firstTrust = false

    override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
        val seen = fingerprint(key)
        actual = seen
        val known = SshHostStore.hostKey(context, hostId)
        expected = known
        if (known == null) {
            SshHostStore.setHostKey(context, hostId, seen)
            firstTrust = true
            return true
        }
        return known == seen
    }

    override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
}