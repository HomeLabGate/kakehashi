package app.nagisumi.kakehashi.ui

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Nagisumi-aligned tokens on platform views: true black, surface greys,
 * near-white accent. Teal is semantic only (connected / tool activity).
 */
internal object Ui {
    val background = Color.BLACK
    val surface = Color.rgb(11, 11, 12)
    val surfaceHigh = Color.rgb(21, 21, 23)
    val ink = Color.rgb(242, 242, 242)
    val muted = Color.rgb(154, 154, 158)
    val faint = Color.rgb(92, 92, 97)
    val accent = Color.rgb(231, 233, 234)
    val onAccent = Color.BLACK
    val teal = Color.rgb(45, 212, 191)
    val danger = Color.rgb(255, 69, 58)
    val paper = background
    val line = Color.rgb(38, 38, 42)

    fun dp(view: View, value: Int) = dp(view.context, value)
    fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density).toInt()

    fun column(context: Context) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }

    fun row(context: Context) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun text(
        context: Context,
        value: String,
        size: Float = 16f,
        color: Int = ink,
        bold: Boolean = false,
    ) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        setLineSpacing(0f, 1.2f)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    fun input(
        context: Context,
        hint: String,
        value: String = "",
        password: Boolean = false,
    ) = EditText(context).apply {
        setHint(hint)
        setText(value)
        textSize = 16f
        setTextColor(ink)
        setHintTextColor(faint)
        setSingleLine(true)
        if (password) {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        background = roundedDp(context, surfaceHigh, 14, line)
        setPadding(dp(this, 14), dp(this, 12), dp(this, 14), dp(this, 12))
    }

    fun button(context: Context, label: String, primary: Boolean = false) =
        Button(context).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setTextColor(if (primary) onAccent else ink)
            background = roundedDp(
                context,
                if (primary) accent else surfaceHigh,
                999,
                if (primary) accent else line,
            )
            minHeight = dp(this, 44)
            setPadding(dp(this, 16), 0, dp(this, 16), 0)
            stateListAnimator = null
        }

    fun chip(context: Context, label: String, active: Boolean = false) =
        text(context, label, 12f, if (active) teal else muted, bold = active).apply {
            background = roundedDp(context, surfaceHigh, 999, if (active) teal else line)
            setPadding(dp(this, 12), dp(this, 7), dp(this, 12), dp(this, 7))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

    fun rounded(color: Int, radius: Int, strokeColor: Int? = null) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
            strokeColor?.let { setStroke(1, it) }
        }

    fun roundedDp(
        context: Context,
        color: Int,
        radiusDp: Int,
        strokeColor: Int? = null,
    ) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(context, radiusDp).toFloat()
        strokeColor?.let { setStroke(dp(context, 1).coerceAtLeast(1), it) }
    }

    fun card(context: Context) = column(context).apply {
        background = roundedDp(context, surface, 20, line)
        setPadding(dp(this, 16), dp(this, 14), dp(this, 16), dp(this, 14))
    }

    /** Edge-to-edge with system-bar insets added to the root padding. */
    fun applyInsets(activity: Activity, root: View) {
        root.setBackgroundColor(background)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.window.setDecorFitsSystemWindows(false)
        }
        val baseLeft = root.paddingLeft
        val baseTop = root.paddingTop
        val baseRight = root.paddingRight
        val baseBottom = root.paddingBottom
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                insets.getInsets(WindowInsets.Type.systemBars())
            } else {
                @Suppress("DEPRECATION")
                android.graphics.Insets.of(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom,
                )
            }
            view.setPadding(
                baseLeft + bars.left,
                baseTop + bars.top,
                baseRight + bars.right,
                baseBottom + bars.bottom,
            )
            insets
        }
        root.requestApplyInsets()
    }

    fun margins(
        view: View,
        left: Int = 0,
        top: Int = 0,
        right: Int = 0,
        bottom: Int = 0,
    ) {
        (view.layoutParams as? ViewGroup.MarginLayoutParams)?.setMargins(
            dp(view, left),
            dp(view, top),
            dp(view, right),
            dp(view, bottom),
        )
    }
}
