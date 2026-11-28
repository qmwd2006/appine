package io.github.mthli.appine

/** What VtView needs from the terminal behind it, independent of the transport. */
internal interface TerminalSession {
    val tab: Long
    var view: VtView?
    val isRunning: Boolean
    fun resize(cols: Int, rows: Int, cellWidth: Int, cellHeight: Int)
    fun write(data: ByteArray)
}