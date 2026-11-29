package io.github.mthli.appine

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.TypefaceSpan
import android.view.View
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.max

/** The terminal UI's shared resources, without Appine's kernel-facing helpers. */
internal const val LINE_DP = 1

internal fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

internal fun View.dp(v: Int): Int = context.dp(v)

internal fun Context.line(): Int = max(1, dp(LINE_DP))

internal fun View.line(): Int = context.line()

internal fun Context.themeColor(attr: Int): Int = MaterialColors.getColor(this, attr, Color.WHITE)

internal fun View.themeColor(attr: Int): Int = context.themeColor(attr)

internal fun Context.terminalBackground(): Int = getColor(R.color.terminal_background)

internal fun Context.isLightTheme(): Boolean =
    (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_NO

internal fun View.terminalControlColor(selected: Boolean): Int {
    if (context.isLightTheme()) {
        return themeColor(
            if (selected) androidx.appcompat.R.attr.colorPrimary
            else com.google.android.material.R.attr.colorOnSurfaceVariant
        )
    }
    return if (selected) {
        ColorUtils.blendARGB(themeColor(androidx.appcompat.R.attr.colorPrimary), Color.WHITE, 0.25f)
    } else {
        ColorUtils.blendARGB(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant), Color.BLACK, 0.4f)
    }
}

internal fun Context.themeDrawable(attr: Int): Drawable? {
    val a = obtainStyledAttributes(intArrayOf(attr))
    try {
        return a.getDrawable(0)
    } finally {
        a.recycle()
    }
}

internal fun View.touchFeedback(): Drawable? = context.themeDrawable(android.R.attr.selectableItemBackground)

/** Inserts a monospace value at the localized message's ^1 placeholder, preserving its span. */
internal fun Context.monospaceMessage(@StringRes template: Int, value: String): CharSequence {
    val content = SpannableString(value).apply {
        setSpan(TypefaceSpan("monospace"), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return TextUtils.expandTemplate(getText(template), content)
}

/** The demo has no privacy gate; keep the call shape the copied view uses. */
internal fun MaterialAlertDialogBuilder.showPrivate(): AlertDialog = create().also { it.show() }

internal fun AlertDialog.showPrivate(): AlertDialog = apply { show() }

internal fun Context.terminalLocked(): Boolean = false