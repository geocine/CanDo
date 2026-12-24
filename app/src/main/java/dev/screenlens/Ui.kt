package dev.screenlens

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** One look for every screen: same colours, 48dp controls, and spacing in steps of 4. */
class Ui(private val ctx: Context) {
    private val d = ctx.resources.displayMetrics.density
    private val zoom = Lens.store.textScale
    fun dp(v: Int) = (v * d).toInt()

    fun box(fill: Int, radius: Int, line: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = radius * d
        if (line != null) setStroke(dp(1), line)
    }

    fun text(s: String, size: Float = 15f, color: Int = INK, bold: Boolean = false) = TextView(ctx).apply {
        text = s; textSize = size * zoom; setTextColor(color); setLineSpacing(0f, 1.12f)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun button(s: String, color: Int = RAISED, click: () -> Unit) = Button(ctx).apply {
        text = s; isAllCaps = false; textSize = 15f * zoom; gravity = Gravity.CENTER
        paint(this, color)
        stateListAnimator = null
        minWidth = 0; minimumWidth = 0; minHeight = dp(48); minimumHeight = dp(48)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnClickListener { click() }
    }

    /** Fill and matching text colour together, so a switched-on button stays readable. */
    fun paint(b: Button, fill: Int, radius: Int = 12, line: Int? = null) {
        val ink = onto(fill)
        b.setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(Color.argb(150, Color.red(ink), Color.green(ink), Color.blue(ink)), ink)))
        b.background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, Color.red(ink), Color.green(ink), Color.blue(ink))), box(fill, radius, line), null)
    }

    fun style(e: EditText) = e.apply {
        textSize = 15f * zoom; setTextColor(INK); setHintTextColor(MUTED)
        background = box(FIELD, 12, LINE)
        minHeight = dp(48); minimumHeight = dp(48); gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(8), dp(14), dp(8))
        setSingleLine()
    }

    fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun card() = column().apply { background = box(PANEL, 20, LINE); setPadding(dp(16), dp(16), dp(16), dp(16)) }

    /** Full width, with a gap above unless it comes first. */
    fun <T : View> LinearLayout.put(v: T, gap: Int = 12): T {
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = if (childCount == 0) 0 else dp(gap) })
        return v
    }

    companion object {
        // The panda icon's colours: black behind, sunny yellow to press, cream to read, coral for care.
        val BACK = Color.rgb(10, 11, 14)
        val PANEL = Color.rgb(24, 26, 32)
        val FIELD = Color.rgb(16, 17, 22)
        val RAISED = Color.rgb(44, 47, 56)
        val LINE = Color.rgb(58, 62, 73)
        val INK = Color.rgb(255, 248, 236)
        val MUTED = Color.rgb(184, 187, 196)
        val ACCENT = Color.rgb(255, 201, 77)
        val GOOD = Color.rgb(150, 238, 208)
        val WARN = Color.rgb(255, 184, 170)
        val CORAL = Color.rgb(255, 107, 87)
        val DARK = Color.rgb(27, 31, 42)

        fun onto(fill: Int) = if (Color.luminance(fill) > .3f) DARK else INK
    }
}
