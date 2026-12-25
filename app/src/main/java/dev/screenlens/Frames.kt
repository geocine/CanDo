package dev.screenlens

import kotlin.math.abs

/** The pixels of a screen as numbers: one per row. Equal numbers mean equal pixels. */
class Scan(val px: IntArray, val w: Int, val h: Int) {
    val rows = LongArray(h)
    /** One plain colour from side to side, so nothing to read there. */
    val blank = BooleanArray(h)

    init {
        val end = w - w / 40 // the scroll bar fades in and out at the right edge
        for (y in 0 until h) {
            var n = 7L; val o = y * w; val first = px[o]; var plain = true
            for (x in o until o + end) { val p = px[x]; n = (n xor p.toLong()) * K; if (p != first) plain = false }
            rows[y] = n xor (n ushr 31); blank[y] = plain
        }
    }

    /**
     * The exact pixels in and around a line of text.
     * The margin is wide enough to notice a digit added to the end of a price.
     */
    fun mark(l: Line, dy: Int = 0): Long {
        val high = l.bottom - l.top; val side = maxOf(8, high / 2); val up = maxOf(6, high / 6)
        val a = l.left - side; val b = l.right + side; val t = l.top + dy - up; val e = l.bottom + dy + up
        var n = 11L
        for (y in maxOf(0, t) until minOf(h, e)) { val o = y * w; for (x in o + maxOf(0, a) until o + minOf(w, b)) n = (n xor px[x].toLong()) * K; n = n xor (n ushr 31) }
        return n
    }

    /** Too near an edge to be sure that all of it is showing. */
    fun cut(l: Line, dy: Int = 0) = l.left <= 1 || l.right >= w - 1 || l.top + dy < 6 || l.bottom + dy > h - 6

    private companion object { const val K = 0x100000001b3L }
}

/** A screen that was read before. Keeps no picture: only the numbers above and the words. */
class Frame(scan: Scan, val lines: List<Line>) {
    val w = scan.w; val h = scan.h; val rows = scan.rows; val blank = scan.blank
    val marks = LongArray(lines.size) { scan.mark(lines[it]) }
    val cut = BooleanArray(lines.size) { scan.cut(lines[it]) }
}

/** What is already known about a new screen: [lines] can be shown now, [bands] still have to be read. */
class Known(val lines: List<Line>, val bands: List<IntRange>)

/**
 * Finds text on a new screen that was read before, even if it has scrolled. Memory only.
 * A line is used again only when every pixel in and around it is the same, so equal-looking rows cannot be mixed up:
 * if the pixels are the same, so are the words.
 */
class Frames(private val most: Int = 24) {
    private val all = ArrayDeque<Frame>()

    @Synchronized fun clear() = all.clear()

    /** A better translation, so the old one does not come back with a page seen before. */
    @Synchronized fun renamed(zh: String, en: String) = all.forEach { f -> f.lines.forEach { if (it.text == zh) { it.english = en; it.source = Source.AI } } }

    /** [again]: the same page a moment later, which takes the place of the last one. */
    @Synchronized fun add(f: Frame, again: Boolean) {
        if (again) all.removeFirstOrNull()
        all.addFirst(f)
        while (all.size > most) all.removeLast()
    }

    @Synchronized fun known(s: Scan, top: Int): Known {
        val at = HashMap<Long, Int>(s.h * 2)
        for (y in 0 until s.h) if (!s.blank[y]) at[s.rows[y]] = if (s.rows[y] in at) -1 else y
        val seen = BooleanArray(s.h) { s.blank[it] || it < top }
        val out = mutableListOf<Line>(); val lost = mutableListOf<Line>()
        for (f in all) {
            if (f.w != s.w || f.h != s.h) continue
            if (seen.all { it }) break
            for (dy in offsets(f, at)) {
                f.lines.forEachIndexed { i, l ->
                    val here = l.moved(dy); val free = out.none { TextLogic.overlaps(it, here) }
                    if (!free || l.bottom + dy <= 0 || l.top + dy >= s.h) return@forEachIndexed
                    val cut = dy != 0 && (f.cut[i] || s.cut(l, dy)) // in the same place it is just as whole as it was
                    if (!cut && s.mark(l, dy) == f.marks[i]) out += here
                    else lost += here
                }
                for (y in maxOf(top, dy) until minOf(s.h, s.h + dy)) if (s.rows[y] == f.rows[y - dy]) seen[y] = true
            }
        }
        // Every line that was here and could not be used again is read again, whole: a changed digit may differ in only half its rows.
        for (l in lost) if (out.none { TextLogic.overlaps(it, l) }) for (y in maxOf(0, l.top) until minOf(s.h, l.bottom)) if (y >= top) seen[y] = false
        return Known(out, bands(seen, s.blank, out, s.h))
    }

    /** How far the page may have moved: the distances most rows agree on. Bars that stay put give 0. */
    private fun offsets(f: Frame, at: Map<Long, Int>): List<Int> {
        val votes = IntArray(2 * f.h)
        for (y in 0 until f.h) if (!f.blank[y]) { val to = at[f.rows[y]] ?: -1; if (to >= 0) votes[to - y + f.h]++ }
        return votes.indices.filter { votes[it] >= 10 }.sortedByDescending { votes[it] }.take(3).map { it - f.h }
    }

    companion object {
        /** The rows still to read, joined when close together, and never cutting a known line. */
        fun bands(seen: BooleanArray, blank: BooleanArray, known: List<Line>, h: Int): List<IntRange> {
            val out = mutableListOf<IntRange>()
            var y = 0
            while (y < h) {
                if (seen[y]) { y++; continue }
                var end = y; while (end < h && !seen[end]) end++
                // On to a plain row: text half hidden before must be read whole now.
                var top = maxOf(0, y - 12); while (top > 0 && y - top < 120 && !blank[top]) top--
                var bottom = minOf(h, end + 12); while (bottom < h && bottom - end < 120 && !blank[bottom]) bottom++
                top = maxOf(0, top - 8); bottom = minOf(h, bottom + 8)
                while (true) {
                    val cut = known.firstOrNull { it.top < bottom && it.bottom > top && (it.top - 4 < top || it.bottom + 4 > bottom) && (maxOf(0, it.top - 4) < top || minOf(h, it.bottom + 4) > bottom) } ?: break
                    top = maxOf(0, minOf(top, cut.top - 4)); bottom = minOf(h, maxOf(bottom, cut.bottom + 4))
                }
                val last = out.lastOrNull()
                if (last != null && top - last.last < 60) out[out.size - 1] = last.first until maxOf(last.last + 1, bottom) else out += top until bottom
                y = end
            }
            // Reading has a fixed cost, so many small parts are no faster than one.
            return if (out.size > 3 || out.sumOf { it.last - it.first } > h * 6 / 10) listOf(out.first().first..out.last().last) else out
        }

        /** The same place read again: OCR boxes differ by a few pixels each time, and the label would tremble. */
        fun settle(old: List<Line>, new: List<Line>) = new.map { n ->
            val o = old.firstOrNull { abs(it.left - n.left) <= 6 && abs(it.top - n.top) <= 6 && abs(it.right - n.right) <= 8 && abs(it.bottom - n.bottom) <= 6 } ?: return@map n
            n.copy(background = if (o.text == n.text) o.background else n.background, left = o.left, top = o.top, right = o.right, bottom = o.bottom)
        }
    }
}

fun Line.moved(dy: Int) = copy(top = top + dy, bottom = bottom + dy, button = null)
