package io.github.mthli.appine

/**
 * What [VtView] needs from the terminal behind it, independent of where its bytes come from:
 * the kernel console ([VtSession]) or a host-side source such as SSH.
 */
internal interface TerminalSession {
    /** The terminal handle ([VtNative]); 0 until it exists. */
    val tab: Long

    /** The view showing this session, if any. */
    var view: VtView?

    /** Whether the session still runs (the shell or the host connection is up). */
    val isRunning: Boolean

    /** The grid changed: reflow the terminal and tell the far end (SIGWINCH or window-change). */
    fun resize(cols: Int, rows: Int, cellWidth: Int, cellHeight: Int)

    /** Input for the program (keys, text, pastes, mouse and focus bytes). */
    fun write(data: ByteArray)
}