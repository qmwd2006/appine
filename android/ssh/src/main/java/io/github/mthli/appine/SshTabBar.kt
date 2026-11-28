package io.github.mthli.appine

import io.github.mthli.appine.ssh.R

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.PI
import kotlin.math.sin

/**
 * The demo's tab bar: a scrolling row of numbered tabs, a fixed list button before it, and close,
 * new-tab and overflow buttons after it. It keeps the app's key motions without the browser/import
 * actions: a closed tab shrinks and fades, the remaining tabs slide into their new places and roll
 * changed numbers, new tabs fade in, and the current tab is brought into view.
 */
@SuppressLint("ViewConstructor") // Created only in code
internal class SshTabBar(context: Context, private val target: Target) : LinearLayout(context) {

    /** A tab to draw; [id] is stable across index changes. */
    data class Entry(val id: Long, val title: String)

    interface Target {
        fun listTabs()
        fun select(id: Long)
        fun closeCurrent()
        fun newTab()
        fun hosts()
        fun menu(anchor: View)
    }

    private data class Render(val entries: List<Entry>, val current: Long?)

    private val indicatorPaint = ExtraKeysView.indicatorPaint(terminalControlColor(true))
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = terminalControlColor(true) }
    private val pulseBounds = RectF()
    private val density = resources.displayMetrics.density
    private var currentTab: TabNumber? = null
    private var currentId: Long? = null
    private var outputTab: Long? = null
    private var outputStart = 0L
    private var outputUntil = 0L
    private val row = object : LinearLayout(context) {
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            currentTab?.let { ExtraKeysView.drawIndicator(canvas, this, it, indicatorPaint) }
            val now = SystemClock.uptimeMillis()
            if (outputTab != null && outputTab == currentId && now < outputUntil) {
                drawOutputPulse(canvas, now)
                postInvalidateOnAnimation()
            }
        }
    }.apply { orientation = HORIZONTAL }
    private val clearOutput = Runnable {
        outputTab = null
        row.invalidate()
    }

    private val scroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Tabs by stable id; a closed tab stays here until its exit animation ends. */
    private val views = LinkedHashMap<Long, TabNumber>()

    private var pending: Render? = null
    private var closing = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(context.getColor(R.color.terminal_background))
        minimumHeight = dp(BAR_DP)
        addView(button("⧉", R.string.ssh_demo_tabs) { target.listTabs() })
        addView(scroll, LinearLayout.LayoutParams(0, dp(BAR_DP), 1f))
        addView(button("×", R.string.ssh_demo_close_tab) { target.closeCurrent() })
        addView(button("+", R.string.ssh_demo_new_tab) { target.newTab() })
        addView(button("@", R.string.ssh_demo_hosts) { target.hosts() })
        addView(button("⋮", R.string.ssh_demo_more) { target.menu(it) })
    }

    /** Shows [entries] in order; [current] is the selected id, or null. */
    fun render(entries: List<Entry>, current: Long?) {
        if (closing) {
            pending = Render(entries, current)
            return
        }
        val ids = entries.mapTo(mutableSetOf()) { it.id }
        val leaving = views.filterKeys { it !in ids }
        if (leaving.isNotEmpty()) {
            closing = true
            var remaining = leaving.size
            for ((id, view) in leaving) {
                view.animate().cancel()
                view.animate()
                    .alpha(0f)
                    .scaleX(LEAVE_SCALE)
                    .scaleY(LEAVE_SCALE)
                    .setDuration(LEAVE_MS)
                    .setInterpolator(ACCELERATE)
                    .withEndAction {
                        row.removeView(view)
                        views.remove(id)
                        remaining--
                        if (remaining == 0) {
                            closing = false
                            val next = pending
                            pending = null
                            if (next != null) render(next.entries, next.current) else apply(entries, current)
                        }
                    }
                    .start()
            }
            return
        }
        apply(entries, current)
    }

    private fun apply(entries: List<Entry>, current: Long?) {
        val oldLefts = HashMap<Long, Int>()
        for ((id, view) in views) {
            if (view.parent === row) oldLefts[id] = view.left
        }
        val added = mutableSetOf<Long>()
        entries.forEachIndexed { index, entry ->
            val view = views[entry.id]
            if (view == null) {
                views[entry.id] = tab(entry.id, index, entry.title, entry.id == current)
                added += entry.id
            } else {
                update(view, index, entry.title, entry.id == current)
            }
        }
        row.removeAllViews()
        entries.forEach { row.addView(views.getValue(it.id)) }
        currentId = current
        currentTab = current?.let { views[it] }
        row.invalidate()
        for (id in added) {
            views[id]?.apply {
                alpha = 0f
                scaleX = ENTER_SCALE
                scaleY = ENTER_SCALE
                animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(ENTER_MS)
                    .setInterpolator(STANDARD)
                    .start()
            }
        }
        row.post {
            entries.forEach { entry ->
                val view = views[entry.id] ?: return@forEach
                if (entry.id in added) return@forEach
                val old = oldLefts[entry.id] ?: return@forEach
                val anim = view.animate()
                anim.cancel()
                val entering = view.alpha < 1f || view.scaleX < 1f || view.scaleY < 1f
                if (entering) anim.alpha(1f).scaleX(1f).scaleY(1f)
                val shift = old - view.left
                if (shift == 0) {
                    view.translationX = 0f
                } else {
                    view.translationX = shift.toFloat()
                    anim.translationX(0f)
                }
                if (entering || shift != 0) {
                    anim.setDuration(if (entering) ENTER_MS else SLIDE_MS)
                        .setInterpolator(STANDARD)
                        .start()
                }
            }
            reveal(current)
        }
    }

    private fun tab(id: Long, index: Int, title: String, selected: Boolean) = TabNumber(context).apply {
        text = context.getString(R.string.ssh_demo_tab_number, index + 1)
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, TAB_NUMBER_DP)
        gravity = Gravity.CENTER
        foreground = touchFeedback()
        contentDescription = title
        setTextColor(terminalControlColor(selected))
        layoutParams = LinearLayout.LayoutParams(dp(TAB_DP), dp(BAR_DP))
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            target.select(id)
        }
        setOnLongClickListener {
            Toast.makeText(context, title, Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun update(view: TabNumber, index: Int, title: String, selected: Boolean) {
        view.contentDescription = title
        view.setTextColor(terminalControlColor(selected))
        val number = context.getString(R.string.ssh_demo_tab_number, index + 1)
        if (view.text.toString() != number && !view.rolling) {
            view.roll(number) {}
        }
    }

    private fun drawOutputPulse(canvas: Canvas, now: Long) {
        val tab = currentTab ?: return
        if (!ExtraKeysView.indicatorBounds(row, tab, 0f, pulseBounds)) return
        val phase = ((now - outputStart) % OUTPUT_PERIOD_MS).toFloat() / OUTPUT_PERIOD_MS.toFloat()
        val radius = OUTPUT_DOT_DP * density
        val travel = (pulseBounds.width() / 2f - radius).coerceAtLeast(0f)
        val x = pulseBounds.centerX() + (sin(phase.toDouble() * 2.0 * PI).toFloat() * travel)
        canvas.drawCircle(x, pulseBounds.centerY(), radius, pulsePaint)
    }

    /** Marks output from [id]; only the current tab's underline animates. */
    fun output(id: Long) {
        if (id != currentId) return
        val now = SystemClock.uptimeMillis()
        if (now >= outputUntil) outputStart = now
        outputTab = id
        outputUntil = now + OUTPUT_HOLD_MS
        row.removeCallbacks(clearOutput)
        row.postDelayed(clearOutput, OUTPUT_HOLD_MS + 32)
        row.postInvalidateOnAnimation()
    }

    /** Brings [id] into the middle of the visible row when it is off screen. */
    private fun reveal(id: Long?) {
        val view = id?.let(views::get) ?: return
        val visibleLeft = scroll.scrollX
        val visibleRight = visibleLeft + scroll.width
        if (view.left < visibleLeft || view.right > visibleRight) {
            scroll.smoothScrollTo((view.left - (scroll.width - view.width) / 2).coerceAtLeast(0), 0)
        }
    }

    private fun button(label: String, description: Int, action: (View) -> Unit) = TextView(context).apply {
        text = label
        contentDescription = context.getString(description)
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, BUTTON_TEXT_DP)
        setTextColor(terminalControlColor(false))
        background = touchFeedback()
        layoutParams = LinearLayout.LayoutParams(dp(TAB_DP), dp(BAR_DP))
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            action(it)
        }
    }

    private companion object {
        const val BAR_DP = 32
        const val TAB_DP = 32
        const val TAB_NUMBER_DP = 14f
        const val BUTTON_TEXT_DP = 14f

        const val SLIDE_MS = 200L
        const val LEAVE_MS = 150L
        const val ENTER_MS = 180L
        const val LEAVE_SCALE = 0.6f
        const val ENTER_SCALE = 0.8f
        const val OUTPUT_HOLD_MS = 900L
        const val OUTPUT_PERIOD_MS = 700L
        const val OUTPUT_DOT_DP = 1.5f

        val STANDARD = PathInterpolator(0.2f, 0f, 0f, 1f)
        val ACCELERATE = PathInterpolator(0.3f, 0f, 1f, 1f)
    }
}