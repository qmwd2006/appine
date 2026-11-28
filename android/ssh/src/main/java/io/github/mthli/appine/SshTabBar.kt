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
import androidx.core.graphics.ColorUtils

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
    private data class Output(val until: Long)

    private val indicatorPaint = ExtraKeysView.indicatorPaint(terminalControlColor(true))
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = terminalControlColor(true) }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sweepEase = PathInterpolator(0.42f, 0f, 0.58f, 1f)
    private val pulseBounds = RectF()
    private var currentTab: TabNumber? = null
    private var currentId: Long? = null
    private val outputs = HashMap<Long, Output>()

    /** Tabs by stable id; a closed tab stays here until its exit animation ends. */
    private val views = LinkedHashMap<Long, TabNumber>()

    private val row = object : LinearLayout(context) {
        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            currentTab?.let { ExtraKeysView.drawIndicator(canvas, this, it, indicatorPaint) }
            val now = SystemClock.uptimeMillis()
            var moving = false
            if (outputs.isNotEmpty()) {
                for ((id, tab) in views) {
                    if (id == currentId) continue
                    val output = outputs[id] ?: continue
                    if (now < output.until) {
                        drawOutputSweep(canvas, tab, now)
                        moving = true
                    }
                }
            }
            if (moving) postInvalidateOnAnimation()
        }
    }.apply { orientation = HORIZONTAL }
    private val clearOutputs = Runnable {
        val now = SystemClock.uptimeMillis()
        outputs.entries.removeAll { it.value.until <= now }
        row.invalidate()
        scheduleClear()
    }

    private val scroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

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

    /** Updates a tab's long-press/accessibility title without touching layout or animation. */
    fun updateTitle(id: Long, title: String) {
        views[id]?.contentDescription = title
    }

    private fun apply(entries: List<Entry>, current: Long?) {
        val previousId = currentId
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
        if (current != null && previousId != null && previousId != current) {
            outputs.remove(current)
            scheduleClear()
        }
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

    private fun drawOutputSweep(canvas: Canvas, tab: TabNumber, now: Long) {
        if (!ExtraKeysView.indicatorBounds(row, tab, tab.translationX, pulseBounds)) return
        val shown = (tab.alpha * 255).toInt().coerceIn(0, 255)
        pulsePaint.alpha = shown
        trackPaint.color = ColorUtils.setAlphaComponent(pulsePaint.color, TRACK_ALPHA)
        trackPaint.alpha = shown
        val height = (pulseBounds.height() * SWEEP_HEIGHT_FACTOR).coerceAtLeast(1f)
        val top = pulseBounds.centerY() - height / 2f
        pulseBounds.top = top
        pulseBounds.bottom = top + height
        val radius = height / 2f
        canvas.drawRoundRect(pulseBounds, radius, radius, trackPaint)
        val t = (now % (2 * SWEEP_MS)).toFloat() / SWEEP_MS.toFloat()
        val at = sweepEase.getInterpolation(if (t <= 1f) t else 2f - t)
        val width = pulseBounds.width() * SWEEP_WIDTH
        val left = pulseBounds.left + at * (pulseBounds.width() - width)
        canvas.drawRoundRect(left, pulseBounds.top, left + width, pulseBounds.bottom, radius, radius, pulsePaint)
    }

    /** Marks output from [id]; the sweep shows only while that tab is not the current one. */
    fun output(id: Long) {
        val now = SystemClock.uptimeMillis()
        outputs[id] = Output(now + OUTPUT_HOLD_MS)
        row.postInvalidateOnAnimation()
        scheduleClear()
    }

    private fun scheduleClear() {
        row.removeCallbacks(clearOutputs)
        val now = SystemClock.uptimeMillis()
        val next = outputs.values.minOfOrNull { it.until } ?: return
        row.postDelayed(clearOutputs, (next - now).coerceAtLeast(16L))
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
        const val OUTPUT_HOLD_MS = 10_000L
        const val SWEEP_MS = 1200L
        const val SWEEP_WIDTH = 0.25f
        const val SWEEP_HEIGHT_FACTOR = 0.6f
        const val TRACK_ALPHA = 77

        val STANDARD = PathInterpolator(0.2f, 0f, 0f, 1f)
        val ACCELERATE = PathInterpolator(0.3f, 0f, 1f, 1f)
    }
}