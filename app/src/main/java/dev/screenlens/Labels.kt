package dev.screenlens

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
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
            text.color = if (Color.luminance(l.background) > .4f) Color.rgb(16, 24, 32) else Color.WHITE
            c.drawText(shown, x + (w - text.measureText(shown)) / 2, r.centerY() - (text.ascent() + text.descent()) / 2, text)
        }
    }
}
