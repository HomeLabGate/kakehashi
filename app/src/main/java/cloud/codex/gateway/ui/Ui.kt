package cloud.codex.gateway.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

internal object Ui {
    val ink = Color.rgb(23, 37, 38)
    val muted = Color.rgb(82, 99, 101)
    val accent = Color.rgb(15, 118, 110)
    val paper = Color.rgb(247, 246, 242)
    val line = Color.rgb(220, 224, 218)

    fun dp(view: View, value: Int) = dp(view.context, value)
    fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).toInt()
    fun column(context: Context) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun row(context: Context) = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun text(context: Context, value: String, size: Float = 16f, color: Int = ink, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        setLineSpacing(0f, 1.15f)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    fun input(context: Context, hint: String, value: String = "", password: Boolean = false) = EditText(context).apply {
        setHint(hint)
        setText(value)
        textSize = 16f
        setTextColor(ink)
        setHintTextColor(muted)
        setSingleLine(true)
        if (password) inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        background = rounded(Color.WHITE, 10, line)
        setPadding(dp(this, 14), dp(this, 10), dp(this, 14), dp(this, 10))
    }

    fun button(context: Context, label: String, primary: Boolean = false) = Button(context).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        setTextColor(if (primary) Color.WHITE else accent)
        background = rounded(if (primary) accent else Color.TRANSPARENT, 10, if (primary) accent else line)
        minHeight = dp(this, 44)
    }

    fun rounded(color: Int, radius: Int, strokeColor: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
        strokeColor?.let { setStroke(1, it) }
    }

    fun margins(view: View, left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0) {
        (view.layoutParams as? ViewGroup.MarginLayoutParams)?.setMargins(dp(view, left), dp(view, top), dp(view, right), dp(view, bottom))
    }

    fun card(context: Context) = column(context).apply {
        background = rounded(Color.WHITE, 12, line)
        setPadding(dp(this, 16), dp(this, 14), dp(this, 16), dp(this, 14))
    }
}
