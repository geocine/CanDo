package dev.screenlens

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils

/** Draws English over Chinese. Shared by the frozen screen and the live overlay. */
class Labels(private val density: Float) {
    private val scale = Lens.store.textScale

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)

    /** Where each label ended up, so a finger can find it. */
    val placed = mutableListOf<Pair<Line, RectF>>()

    fun draw(c: Canvas, lines: List<Line>, from: Float, to: Float, zoom: Float = 1f, unit: Float = 1f, map: (Line) -> RectF) {
        val boxes = lines.map(map)
        placed.clear()
        for ((i, l) in lines.withIndex()) {
            val en = l.english ?: continue
            if (en == l.text) continue
            if (l.side != Side.NONE) { message(c, l, en, boxes, i, from, to, unit); continue }
            if (l.state.startsWith("icon")) continue // a button's hidden name: painting it would cover the icon
            val b = boxes[i]
            // English is longer than Chinese: grow into free space, never over a neighbour.
            var left = from; var right = to
            for ((j, o) in boxes.withIndex()) {
                if (j == i || o.bottom <= b.top || o.top >= b.bottom) continue
                if (o.left >= b.right) right = minOf(right, (o.left + b.right) / 2)
                if (o.right <= b.left) left = maxOf(left, (o.right + b.left) / 2)
            }
            val pad = 2 * density
            text.textSize = (b.height() * .8f * scale).coerceIn(9 * density * scale, 20 * density * scale * maxOf(1f, zoom))
            val room = right - left - 2 * pad
            val want = text.measureText(en)
            if (want > b.width()) text.textSize = maxOf(9 * density * scale, text.textSize * minOf(1f, maxOf(b.width() * 1.25f * scale, 1f) / want))
            val shown = TextUtils.ellipsize(en, text, maxOf(room, 1f), TextUtils.TruncateAt.END).toString()
            val w = maxOf(text.measureText(shown) + 2 * pad, b.width())
            val x0 = (if (w <= b.width()) b.left else b.centerX() - w / 2).coerceIn(left, maxOf(left, right - w))
            val h = maxOf(b.height() * 1.16f, text.textSize * 1.25f) // covers accents OCR boxes cut off
            val x = x0 + l.moveX * unit
            val y = b.centerY() + l.moveY * unit
            val r = RectF(x, y - h / 2, x + w, y + h / 2)
            placed += l to r
            fill.color = l.background
            c.drawRoundRect(r, 3 * density, 3 * density, fill)
            text.color = if (Color.luminance(l.background) > .2f) Color.rgb(16, 24, 32) else Color.WHITE
            c.drawText(shown, x + (w - text.measureText(shown)) / 2, r.centerY() - (text.ascent() + text.descent()) / 2, text)
        }
    }

    /** A chat message in as many rows as it needs, from its own edge inwards, down to where the next message begins. */
    private fun message(c: Canvas, l: Line, en: String, boxes: List<RectF>, i: Int, from: Float, to: Float, unit: Float) {
        val b = boxes[i]; val pad = 4 * density; val far = 14 * density
        val widest = maxOf(b.width(), when (l.side) { Side.THEM -> to - far - b.left; Side.ME -> b.right - from - far; else -> to - from - 2 * far } - 2 * pad).toInt().coerceAtLeast(1)
        val below = boxes.filterIndexed { j, o -> j != i && o.top > b.centerY() }.minOfOrNull { it.top } ?: Float.MAX_VALUE
        val tall = maxOf(b.height(), below - b.top - 3 * pad)
        fun lay(most: Int) = StaticLayout.Builder.obtain(en, 0, en.length, text, widest).setMaxLines(most).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build()
        text.textSize = (l.row * unit * .95f * scale).coerceIn(12 * density * scale, 17 * density * scale)
        var s = lay(100)
        while (s.height > tall && text.textSize > 11 * density) { text.textSize *= .94f; s = lay(100) }
        if (s.height > tall) s = lay(maxOf(1, (tall / (s.height / s.lineCount)).toInt())) // touching it shows all of it
        val w = maxOf(b.width(), (0 until s.lineCount).maxOf { s.getLineWidth(it) }); val h = maxOf(b.height(), s.height.toFloat())
        val x = when (l.side) { Side.THEM -> b.left; Side.ME -> b.right - w; else -> b.centerX() - w / 2 } + l.moveX * unit
        val y = b.top + l.moveY * unit
        // Wider than the bubble was: big enough to look like one itself.
        val out = w > b.width() + 1; val side = if (out) 10 * density else pad; val ends = if (out) minOf(8 * density, maxOf(pad, (below - b.bottom) / 3)) else pad
        val r = RectF(x - side, y - ends, x + w + side, y + h + ends)
        placed += l to r
        fill.color = l.background
        c.drawRoundRect(r, 6 * density, 6 * density, fill)
        text.color = if (Color.luminance(l.background) > .2f) Color.rgb(16, 24, 32) else Color.WHITE
        c.save(); c.translate(x, y + (h - s.height) / 2); s.draw(c); c.restore()
    }
}
