package io.github.mthli.appine

import io.github.mthli.appine.ssh.R

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * The demo's tab bar: a scrolling row of numbered tabs, a fixed list button before it, and close,
 * new-tab and overflow buttons after it. It deliberately keeps the app's visual language without
 * the browser/import actions and the tab animations, which this demo does not have.
 */
@SuppressLint("ViewConstructor") // Created only in code
internal class SshTabBar(context: Context, private val target: Target) : LinearLayout(context) {

    interface Target {
        fun listTabs()
        fun select(index: Int)
        fun closeCurrent()
        fun newTab()
        fun menu(anchor: View)
    }

    private val row = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val scroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(context.getColor(R.color.terminal_background))
        minimumHeight = dp(BAR_DP)
        addView(button("⧉", R.string.ssh_demo_tabs) { target.listTabs() })
        addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        addView(button("×", R.string.ssh_demo_close_tab) { target.closeCurrent() })
        addView(button("+", R.string.ssh_demo_new_tab) { target.newTab() })
        addView(button("⋮", R.string.ssh_demo_more) { target.menu(it) })
    }

    /** Replaces the numbered tabs; [current] is an index into [titles], or -1. */
    fun render(titles: List<String>, current: Int) {
        row.removeAllViews()
        titles.forEachIndexed { index, title ->
            row.addView(tab(index, title, index == current))
        }
    }

    private fun tab(index: Int, title: String, selected: Boolean) = TextView(context).apply {
        text = context.getString(R.string.ssh_demo_tab_number, index + 1)
        contentDescription = title
        gravity = Gravity.CENTER
        textSize = 14f
        setTextColor(terminalControlColor(selected))
        paint.isUnderlineText = selected
        background = touchFeedback()
        layoutParams = LinearLayout.LayoutParams(dp(TAB_DP), dp(BAR_DP))
        setOnClickListener { target.select(index) }
        setOnLongClickListener {
            Toast.makeText(context, title, Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun button(label: String, description: Int, action: (View) -> Unit) = TextView(context).apply {
        text = label
        contentDescription = context.getString(description)
        gravity = Gravity.CENTER
        textSize = 18f
        setTextColor(terminalControlColor(false))
        background = touchFeedback()
        layoutParams = LinearLayout.LayoutParams(dp(TAB_DP), dp(BAR_DP))
        setOnClickListener { action(it) }
    }

    private companion object {
        const val BAR_DP = 44
        const val TAB_DP = 40
    }
}