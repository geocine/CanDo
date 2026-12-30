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

/** A picture in a line of text, in the middle of its capital letters. */
private class Mark(private val d: android.graphics.drawable.Drawable) : android.text.style.ReplacementSpan() {
    override fun getSize(p: android.graphics.Paint, t: CharSequence?, a: Int, b: Int, m: android.graphics.Paint.FontMetricsInt?) = d.bounds.width()
    override fun draw(c: android.graphics.Canvas, t: CharSequence?, a: Int, b: Int, x: Float, top: Int, y: Int, bottom: Int, p: android.graphics.Paint) {
        c.save(); c.translate(x, y + (p.ascent() * .76f - d.bounds.height()) / 2); d.draw(c); c.restore()
    }
}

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
        maxLines = 100; ellipsize = null // Samsung cuts a button off after two lines
        paint(this, color)
        stateListAnimator = null
        minWidth = 0; minimumWidth = 0; minHeight = dp(48); minimumHeight = dp(48)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnClickListener { click() }
    }

    /** The main button of a page: large enough for gloves, with a picture before the words. */
    fun big(s: String, res: Int, color: Int, click: (Button) -> Unit): Button {
        lateinit var b: Button
        b = button("", color) { click(b) }.apply {
            minHeight = dp(72); minimumHeight = dp(72); textSize = 18f * zoom; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            words(this, s, res, 26)
        }
        return b
    }

    /** Words with a picture before them, drawn as part of the text, so both stay together in the middle. */
    fun words(b: Button, s: String, res: Int, size: Int = 22) = b.apply {
        val mark = ctx.getDrawable(res)!!.mutate().apply { setTint(textColors.defaultColor); val side = (dp(size) * zoom).toInt(); setBounds(0, 0, side, side) }
        text = android.text.SpannableString("   $s").apply { setSpan(Mark(mark), 0, 1, 0) }; contentDescription = s.replace("\n", ", ")
    }
    /** A large button with its picture on top, a bold first line, and what it means in small under it. */
    fun tall(b: Button, s: String, more: String, res: Int) = b.apply {
        val side = (dp(24) * zoom).toInt(); val mark = ctx.getDrawable(res)!!.mutate().apply { setTint(textColors.defaultColor); setBounds(0, 0, side, side) }
        text = android.text.SpannableString(" \n$s\n$more").apply { setSpan(Mark(mark), 0, 1, 0); setSpan(android.text.style.StyleSpan(Typeface.BOLD), 2, 2 + s.length, 0); setSpan(android.text.style.RelativeSizeSpan(.8f), 3 + s.length, length, 0) }
        contentDescription = "$s, $more"
    }
    fun pictured(s: String, res: Int, color: Int = RAISED, click: () -> Unit) = words(button("", color, click), s, res).apply { minHeight = dp(56); minimumHeight = dp(56) }

    /** The top of every page: the way back, its name, and a few pictures to press. */
    fun head(name: String, vararg tools: Button) = row().apply {
        addView(icon(R.drawable.ic_back, "Back") { @Suppress("DEPRECATION") (ctx as android.app.Activity).onBackPressed() }.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(text(name, 24f, bold = true).apply { if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
        tools.forEach { addView(it.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) }) }
    }

    /** Two of the same width beside each other. */
    fun two(a: View, b: View) = LinearLayout(ctx).apply { isBaselineAligned = false; addView(a, LinearLayout.LayoutParams(0, -1, 1f)); addView(b, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(12) }) }

    /** On or off, with what it means under its name. [what] is asked again after each change. */
    fun switch(name: String, on: () -> Boolean, what: () -> String, set: (Boolean) -> Unit) = row().apply {
        val more = text(what(), 14f, MUTED); val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val b = android.widget.Switch(ctx).apply {
            thumbTintList = ColorStateList(states, intArrayOf(ACCENT, MUTED)); trackTintList = thumbTintList
            contentDescription = name; minHeight = dp(48); minWidth = dp(56); isChecked = on()
            setOnCheckedChangeListener { _, v -> set(v); more.text = what() }
        }
        addView(column().apply { put(text(name, 16f, bold = true)); put(more, 0) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) }); addView(b)
        setOnClickListener { b.toggle() }
    }

    /** A small status, round at both ends. */
    fun chip(s: String, color: Int = MUTED) = text(s, 13f, color).apply { gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), 0); minHeight = dp(36); background = box(PANEL, 20, LINE) }

    /** A button that is only a picture, where everybody knows the picture. Its name is read aloud, and shown when it is held. */
    fun icon(res: Int, name: String, color: Int = RAISED, click: () -> Unit) = button("", color, click).apply { picture(this, res, name) }

    fun picture(b: Button, res: Int, name: String) = b.apply {
        text = ""; contentDescription = name; tooltipText = name
        foreground = ctx.getDrawable(res)!!.mutate(); foregroundGravity = Gravity.CENTER; foregroundTintList = textColors
    }

    /** Fill and matching text colour together, so a switched-on button stays readable. */
    fun paint(b: Button, fill: Int, radius: Int = 12, line: Int? = null) {
        val ink = onto(fill)
        b.setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(Color.argb(150, Color.red(ink), Color.green(ink), Color.blue(ink)), ink)))
        b.foregroundTintList = b.textColors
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
    fun row() = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL; isBaselineAligned = false }
    fun card() = column().apply { background = box(PANEL, 20, LINE); setPadding(dp(16), dp(16), dp(16), dp(16)) }

    /** A card that is one large button. */
    fun tile(fill: Int = PANEL, click: () -> Unit) = column().apply {
        background = RippleDrawable(ColorStateList.valueOf(Color.argb(50, 255, 255, 255)), box(fill, 24, if (fill == PANEL) LINE else null), null)
        setPadding(dp(16), dp(16), dp(16), dp(16)); isClickable = true; isFocusable = true; setOnClickListener { click() }
    }

    /** A picture on a soft round. Always the same colour, except where colour means something: emergency. */
    fun badge(res: Int, size: Int, color: Int = ACCENT) = android.widget.ImageView(ctx).apply {
        setImageDrawable(ctx.getDrawable(res)!!.mutate()); imageTintList = ColorStateList.valueOf(color)
        val edge = dp(size / 4); setPadding(edge, edge, edge, edge); background = box(Color.argb(40, Color.red(color), Color.green(color), Color.blue(color)), size / 2)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Full width, with a gap above unless it comes first. */
    fun <T : View> LinearLayout.put(v: T, gap: Int = 12): T {
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = if (childCount == 0) 0 else dp(gap) })
        return v
    }

    /** Is the phone's own AI loaded? Touch it to load or unload. Only there when that AI is the one that would answer, or is loaded. */
    fun brain() = text("", 14f, MUTED).apply {
        val v = this; val b = Lens.brain
        minHeight = dp(48); gravity = Gravity.CENTER_VERTICAL
        fun show() {
            visibility = if (b.usable && (b.state != Brain.State.OFF || !Lens.llm.ready)) View.VISIBLE else View.GONE
            setTextColor(if (b.awake) GOOD else MUTED)
            text = when (b.state) {
                Brain.State.OFF -> "○  AI on this phone is not loaded. Touch to load it."
                Brain.State.LOADING -> "◌  AI on this phone is loading…"
                Brain.State.READY -> "●  AI on this phone is ready. Touch to unload it."
                Brain.State.ANSWERING -> "●  AI on this phone is answering…"
            }
        }
        val changed = { show() }
        setOnClickListener {
            if (b.state == Brain.State.READY) b.idle()
            else if (b.state == Brain.State.OFF) Lens.net.execute { val r = runCatching { b.load() }; v.post { r.exceptionOrNull()?.let { v.text = it.message ?: "It did not load." } } }
        }
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(x: View) { b.watchers += changed; show() }
            override fun onViewDetachedFromWindow(x: View) { b.watchers -= changed }
        })
        show()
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

        fun size(bytes: Long) = if (bytes < 1_000_000) "%.0f KB".format(bytes / 1e3) else if (bytes < 1_000_000_000) "%.1f MB".format(bytes / 1e6) else "%.1f GB".format(bytes / 1e9)

        fun onto(fill: Int) = if (Color.luminance(fill) > .3f) DARK else INK
    }
}
