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
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(MUTED, INK)))
        background = RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), box(color, 12), null)
        stateListAnimator = null
        minWidth = 0; minimumWidth = 0; minHeight = dp(48); minimumHeight = dp(48)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnClickListener { click() }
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
        val BACK = Color.rgb(14, 18, 21)
        val PANEL = Color.rgb(24, 30, 34)
        val FIELD = Color.rgb(16, 21, 24)
        val RAISED = Color.rgb(48, 58, 65)
        val LINE = Color.rgb(54, 64, 71)
        val INK = Color.rgb(238, 242, 244)
        val MUTED = Color.rgb(160, 172, 180)
        val ACCENT = Color.rgb(11, 110, 99)
        val GOOD = Color.rgb(94, 214, 180)
        val WARN = Color.rgb(255, 190, 92)
    }
}
