package io.github.mthli.appine

import io.github.mthli.appine.ssh.R

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import net.schmizz.sshj.connection.channel.direct.Session
import kotlin.concurrent.thread

/** The demo's terminal: one or more saved hosts, each in its own SSH shell and native tab. */
class SshTerminalActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_HOST = "host"
        private const val COLS = 80
        private const val ROWS = 24
        private const val CELL_WIDTH = 8
        private const val CELL_HEIGHT = 16
    }

    private val tabs = mutableListOf<Tab>()
    private var nextTabId = 0L
    private var current: Tab? = null
    private lateinit var status: TextView
    private lateinit var terminal: VtView
    private lateinit var tabBar: SshTabBar
    private lateinit var extraKeys: ExtraKeysView

    /** One saved host in this activity: its chain, native terminal/session, title and status. */
    private inner class Tab(val host: SshHost) {
        val id = nextTabId++
        var chain: SshChain? = null
        var session: SshSession? = null
        var title: String = host.name
        var state: String = getString(R.string.ssh_demo_connecting)
    }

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
        buildUi()
        openTab(host)
    }

    private fun buildUi() {
        tabBar = SshTabBar(this, Tabs())
        status = TextView(this).apply {
            setText(R.string.ssh_demo_connecting)
            setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        extraKeys = ExtraKeysView(this, Keys())
        terminal = VtView(this, Host()).apply {
            setBackgroundColor(getColor(R.color.terminal_background))
            setFontSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 12f, resources.displayMetrics))
            isFocusable = true
            isFocusableInTouchMode = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.terminal_background))
            addView(tabBar, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(status, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(terminal, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(extraKeys, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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

    private fun openTab(host: SshHost) {
        val tab = Tab(host)
        tabs += tab
        selectTab(tab)
        connect(tab)
    }

    private fun selectTab(tab: Tab) {
        if (current === tab) {
            renderTabs()
            return
        }
        current = tab
        terminal.attach(tab.session)
        updateStatus(tab)
        renderTabs()
        terminal.requestFocus()
    }

    private fun updateStatus(tab: Tab) {
        if (current !== tab) return
        status.text = tab.state
        status.isVisible = tab.state != getString(R.string.ssh_demo_connected)
    }

    private fun renderTabs() {
        tabBar.render(tabs.map { SshTabBar.Entry(it.id, it.title) }, current?.id)
    }

    private fun connect(tab: Tab) {
        if (!tabs.contains(tab) || tab.chain != null) return
        tab.state = getString(R.string.ssh_demo_connecting)
        if (current === tab) updateStatus(tab)
        val opened = SshChain(this, tab.host)
        tab.chain = opened
        thread(isDaemon = true, name = "ssh-demo-connect") {
            try {
                val shell = opened.connect()
                runOnUiThread { onConnected(tab, opened, shell) }
            } catch (e: Exception) {
                runOnUiThread { onFailed(tab, opened, e) }
            }
        }
    }

    private fun onConnected(tab: Tab, opened: SshChain, shell: Session.Shell) {
        if (!tabs.contains(tab) || isFinishing || isDestroyed) {
            opened.close()
            return
        }
        val handle = VtNative.createStandalone(COLS, ROWS, CELL_WIDTH, CELL_HEIGHT)
        if (handle == 0L) {
            onFailed(tab, opened, IllegalStateException(getString(R.string.ssh_demo_terminal_failed)))
            return
        }
        VtNative.setTheme(handle, isLightTheme())
        val next = SshSession(handle, shell, opened)
        tab.session = next
        tab.state = getString(R.string.ssh_demo_connected)
        if (current === tab) {
            terminal.attach(next)
            updateStatus(tab)
        }
        renderTabs()
        next.startPump(
            onTitle = { title ->
                runOnUiThread {
                    if (!tabs.contains(tab)) return@runOnUiThread
                    tab.title = title
                    tabBar.updateTitle(tab.id, title)
                }
            },
            onEnd = {
                runOnUiThread {
                    if (!tabs.contains(tab)) return@runOnUiThread
                    tab.state = getString(R.string.ssh_demo_disconnected)
                    updateStatus(tab)
                    renderTabs()
                }
            },
            onOutput = {
                runOnUiThread {
                    if (tabs.contains(tab) && current !== tab) tabBar.output(tab.id)
                }
            },
        )
        opened.newHostKeys.forEach {
            Toast.makeText(this, getString(R.string.ssh_demo_host_key_first, it), Toast.LENGTH_LONG).show()
        }
        thread(isDaemon = true, name = "ssh-demo-forwards") {
            try {
                opened.startForwards()
                val count = tab.host.rules().size
                if (count > 0) {
                    runOnUiThread {
                        if (current === tab) {
                            Toast.makeText(
                                this@SshTerminalActivity,
                                getString(R.string.ssh_demo_forwards_started),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (current === tab) {
                        Toast.makeText(
                            this@SshTerminalActivity,
                            getString(R.string.ssh_demo_failed, e.message ?: e.javaClass.simpleName),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }
    }

    private fun onFailed(tab: Tab, opened: SshChain, error: Exception) {
        val message = opened.keyError ?: error.message ?: error.javaClass.simpleName
        if (tabs.contains(tab)) {
            tab.state = getString(R.string.ssh_demo_failed, message)
            updateStatus(tab)
            renderTabs()
        }
        opened.close()
        if (tab.chain === opened) tab.chain = null
    }

    private fun disconnect(tab: Tab) {
        if (current === tab) terminal.attach(null)
        tab.session?.close()
        tab.session = null
        tab.chain?.close()
        tab.chain = null
    }

    private fun closeTab(tab: Tab) {
        val index = tabs.indexOf(tab)
        if (index < 0) return
        val wasCurrent = current === tab
        disconnect(tab)
        tabs.removeAt(index)
        if (wasCurrent) {
            current = null
            if (tabs.isEmpty()) {
                finish()
                return
            }
            selectTab(tabs[index.coerceAtMost(tabs.lastIndex)])
        } else {
            renderTabs()
        }
    }

    private fun reconnectCurrent() {
        val tab = current ?: return
        disconnect(tab)
        tab.state = getString(R.string.ssh_demo_connecting)
        updateStatus(tab)
        renderTabs()
        connect(tab)
    }

    private fun chooseHost() {
        val hosts = SshHostStore.load(this)
        if (hosts.isEmpty()) {
            Toast.makeText(this, R.string.ssh_demo_empty, Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ssh_demo_hosts)
            .setItems(hosts.map { "${it.name}  ${it.user}@${it.host}:${it.port}" }.toTypedArray()) { _, which ->
                openTab(hosts[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun listTabs() {
        if (tabs.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ssh_demo_tabs)
            .setItems(tabs.map { it.title }.toTypedArray()) { _, which ->
                selectTab(tabs[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showMenu(anchor: View) {
        val tab = current ?: return
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, getString(R.string.ssh_demo_reconnect))
            menu.add(0, 2, 1, getString(R.string.ssh_demo_hosts))
            menu.add(0, 3, 2, getString(R.string.ssh_demo_close_tab))
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> reconnectCurrent()
                    2 -> startActivity(Intent(this@SshTerminalActivity, SshDemoActivity::class.java))
                    3 -> closeTab(tab)
                }
                true
            }
            show()
        }
    }

    override fun onDestroy() {
        if (::terminal.isInitialized) terminal.attach(null)
        tabs.toList().forEach {
            it.session?.close()
            it.chain?.close()
        }
        tabs.clear()
        current = null
        super.onDestroy()
    }

    private inner class Tabs : SshTabBar.Target {
        override fun listTabs() = this@SshTerminalActivity.listTabs()

        override fun select(id: Long) {
            tabs.firstOrNull { it.id == id }?.let(::selectTab)
        }

        override fun closeCurrent() {
            current?.let(::closeTab)
        }

        override fun newTab() = chooseHost()

        override fun hosts() {
            startActivity(Intent(this@SshTerminalActivity, SshDemoActivity::class.java))
        }

        override fun menu(anchor: View) = showMenu(anchor)
    }

    private inner class Keys : ExtraKeysView.Target {
        override fun key(keyCode: Int) {
            terminal.press(keyCode)
            terminal.requestFocus()
        }

        override fun text(text: String) {
            terminal.type(text)
            terminal.requestFocus()
        }

        override fun notice(text: String) {
            Toast.makeText(this@SshTerminalActivity, text, Toast.LENGTH_SHORT).show()
        }
    }

    private inner class Host : VtView.Host {
        override fun onGrid(cols: Int, rows: Int, cellWidth: Int, cellHeight: Int) {
            current?.session?.resize(cols, rows, cellWidth, cellHeight)
        }

        override fun onInput(data: ByteArray) {
            current?.session?.write(data)
        }

        override fun onFocus(session: TerminalSession, data: ByteArray) {
            session.write(data)
        }

        override fun onZoom(fontPx: Int) = Unit

        override val ctrl: Boolean get() = extraKeys.ctrl
        override val alt: Boolean get() = extraKeys.alt
        override val shift: Boolean get() = extraKeys.shift

        override fun modifiersUsed() = extraKeys.modifiersUsed()

        override fun onLink(uri: String) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, uri.toUri()))
            } catch (_: ActivityNotFoundException) {
                // No browser
            }
        }

        override fun onSearchCount(total: Int, selected: Int) = Unit
    }
}