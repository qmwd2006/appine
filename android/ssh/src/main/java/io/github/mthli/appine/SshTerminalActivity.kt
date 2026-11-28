package io.github.mthli.appine

import io.github.mthli.appine.ssh.R

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.concurrent.thread

/** The demo's terminal: connects the saved host (through its jumps) and shows the SSH shell. */
class SshTerminalActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_HOST = "host"
        private const val COLS = 80
        private const val ROWS = 24
        private const val CELL_WIDTH = 8
        private const val CELL_HEIGHT = 16
    }

    private var chain: SshChain? = null
    private var session: SshSession? = null
    private var currentHost: SshHost? = null
    private lateinit var status: TextView
    private lateinit var terminal: VtView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = isLightTheme()
            isAppearanceLightNavigationBars = isLightTheme()
        }
        val id = intent.getStringExtra(EXTRA_HOST)
        val host = id?.let { SshHostStore.find(this, it) }
        if (host == null) {
            finish()
            return
        }
        currentHost = host
        buildUi()
        connect(host)
    }

    private fun buildUi() {
        status = TextView(this).apply {
            setText(R.string.ssh_demo_connecting)
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        terminal = VtView(this, Host()).apply {
            setBackgroundColor(getColor(R.color.terminal_background))
            setFontSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 12f, resources.displayMetrics))
            isFocusable = true
            isFocusableInTouchMode = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(status, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(terminal, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime(),
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        terminal.post { terminal.requestFocus() }
    }

    private fun connect(host: SshHost) {
        status.text = getString(R.string.ssh_demo_connecting)
        val opened = SshChain(this, host)
        chain = opened
        thread(isDaemon = true, name = "ssh-demo-connect") {
            try {
                val shell = opened.connect()
                runOnUiThread { onConnected(opened, shell) }
            } catch (e: Exception) {
                runOnUiThread { onFailed(opened, e) }
            }
        }
    }

    private fun onConnected(opened: SshChain, shell: net.schmizz.sshj.connection.channel.direct.Session.Shell) {
        if (isFinishing || isDestroyed) {
            opened.close()
            return
        }
        val tab = VtNative.createStandalone(COLS, ROWS, CELL_WIDTH, CELL_HEIGHT)
        if (tab == 0L) {
            status.text = getString(R.string.ssh_demo_failed, "cannot create a terminal")
            opened.close()
            return
        }
        VtNative.setTheme(tab, isLightTheme())
        val next = SshSession(tab, shell, opened)
        session = next
        terminal.attach(next)
        next.startPump(
            { title -> runOnUiThread { if (!isFinishing) status.text = title } },
            { runOnUiThread { if (!isFinishing) status.text = getString(R.string.ssh_demo_disconnected) } },
        )
        status.text = getString(R.string.ssh_demo_connected)
        opened.newHostKeys.forEach {
            Toast.makeText(this, getString(R.string.ssh_demo_host_key_first, it), Toast.LENGTH_LONG).show()
        }
        thread(isDaemon = true, name = "ssh-demo-forwards") {
            try {
                opened.startForwards()
                val count = currentHost?.rules()?.size ?: 0
                if (count > 0) {
                    runOnUiThread {
                        Toast.makeText(
                            this@SshTerminalActivity,
                            getString(R.string.ssh_demo_forwards_started, count),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(
                        this@SshTerminalActivity,
                        getString(R.string.ssh_demo_failed, e.message ?: e.javaClass.simpleName),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun onFailed(opened: SshChain, error: Exception) {
        val message = opened.keyError ?: error.message ?: error.javaClass.simpleName
        status.text = getString(R.string.ssh_demo_failed, message)
        opened.close()
        if (chain === opened) chain = null
    }

    override fun onDestroy() {
        session?.close()
        session = null
        if (::terminal.isInitialized) terminal.attach(null)
        chain?.close()
        chain = null
        super.onDestroy()
    }

    private inner class Host : VtView.Host {
        override fun onGrid(cols: Int, rows: Int, cellWidth: Int, cellHeight: Int) {
            session?.resize(cols, rows, cellWidth, cellHeight)
        }

        override fun onInput(data: ByteArray) {
            session?.write(data)
        }

        override fun onFocus(session: TerminalSession, data: ByteArray) {
            session.write(data)
        }

        override fun onZoom(fontPx: Int) = Unit

        override val ctrl: Boolean get() = false
        override val alt: Boolean get() = false
        override val shift: Boolean get() = false

        override fun modifiersUsed() = Unit

        override fun onLink(uri: String) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
            } catch (_: ActivityNotFoundException) {
                // No browser
            }
        }

        override fun onSearchCount(total: Int, selected: Int) = Unit
    }
}