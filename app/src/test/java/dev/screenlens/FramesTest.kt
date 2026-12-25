package dev.screenlens

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class FramesTest {
    private val w = 400; private val h = 1200
    /** A page of text rows, each 30 high every 60, drawn from noise made by its words: same words, same pixels. */
    private fun page(texts: List<String>, scroll: Int, bar: String? = null): Pair<Scan, List<Line>> {
        val px = IntArray(w * h) { -1 }; val out = mutableListOf<Line>()
        fun draw(t: String, y0: Int) {
            for (i in t.indices) { val r = Random(t[i].code * 31L); for (y in 0 until 30) for (x in 0 until 14) { val c = if (r.nextInt(3) == 0) -0x1000000 else -1; if (y0 + y in 0 until h) px[(y0 + y) * w + 30 + i * 18 + x] = c } }
            if (y0 > -30 && y0 < h) out += Line(out.size + 1, t, 30, maxOf(0, y0), 30 + t.length * 18, minOf(h, y0 + 30), english = "en:$t", source = Source.CACHE)
        }
        texts.forEachIndexed { i, t -> draw(t, 20 + i * 60 - scroll) }
        if (bar != null) { for (i in (h - 80) * w until h * w) px[i] = -1; out.removeAll { it.bottom > h - 80 }; draw(bar, h - 50) }
        return Scan(px, w, h) to out.mapIndexed { i, l -> l.copy(id = i + 1) }
    }
    private val shop = List(60) { if (it % 3 == 2) "选规格" else "商品$it 价格${it * 7}" }

    @Test fun aScrolledPageKeepsItsLabels() {
        for (by in listOf(0, 1, 37, 60, 180, 555, -240)) {
            val (a, la) = page(shop, 600, "首页 购物车"); val (b, lb) = page(shop, 600 + by, "首页 购物车")
            val f = Frames(); f.add(Frame(a, la), false)
            val k = f.known(b, 0)
            for (l in k.lines) { val real = lb.single { it.top == l.top && it.left == l.left }; assertEquals("moved $by", real.text, l.text) }
            assertTrue("$by: ${k.lines.size}", k.lines.size >= 14 - Math.abs(by) / 60 - 3)
            assertTrue(k.lines.any { it.text == "首页 购物车" })
            // Whatever has no label is read again.
            for (l in lb) if (l.top > 0 && l.bottom < h && k.lines.none { it.top == l.top }) assertTrue("$by $l ${k.bands}", k.bands.any { l.top in it && l.bottom - 1 in it })
            if (by == 0) assertTrue(k.bands.isEmpty())
        }
    }

    /** Random edits of one character, moves and repeated rows: a label never lands on other words. */
    @Test fun neverTheWrongWords() {
        val r = Random(5); var used = 0
        repeat(300) {
            val old = List(40) { listOf("¥18", "¥19", "¥188", "选规格", "已售${r.nextInt(30)}件", "")[r.nextInt(6)] }
            val new = old.toMutableList().apply { repeat(r.nextInt(6)) { this[r.nextInt(size)] = "¥1${r.nextInt(10)}" }; if (r.nextBoolean()) add(r.nextInt(size), "广告") }
            val (a, la) = page(old, r.nextInt(800)); val (b, lb) = page(new, r.nextInt(800))
            val f = Frames(); f.add(Frame(a, la), false)
            val k = f.known(b, 0)
            for (l in k.lines) { used++; assertEquals(l.text, lb.single { it.top == l.top }.text) }
            for (l in lb) if (l.text.isNotEmpty() && l.top > 0 && l.bottom < h && k.lines.none { it.top == l.top }) assertTrue("$l ${k.bands}", k.bands.any { l.top in it && l.bottom - 1 in it })
        }
        assertTrue("$used", used > 1000)
    }

    @Test fun oneDotIsEnoughToReadAgain() {
        val (a, la) = page(shop, 0); val f = Frames(); f.add(Frame(a, la), false)
        val px = a.px.copyOf(); val l = la[4]; px[(l.bottom - 2) * w + l.left + 3] = 0x123456
        val k = f.known(Scan(px, w, h), 0)
        assertEquals(la.size - 1, k.lines.size); assertTrue(k.lines.none { it.top == l.top }); assertTrue(k.bands.any { l.top in it && l.bottom - 1 in it })
        assertTrue(k.bands.sumOf { it.last - it.first } < 200)
    }

    @Test fun aVanishedUnderlineDoesNotCostTheLabel() {
        val (a, la) = page(shop, 0); val l = la[4]; val px = a.px.copyOf()
        for (x in l.left until l.right) px[(l.bottom + 2) * w + x] = -0x1000000
        val f = Frames(); f.add(Frame(Scan(px, w, h), la), false); val k = f.known(a, 0)
        assertTrue(k.lines.any { it.top == l.top } || k.bands.any { l.top in it && l.bottom - 1 in it })
    }

    @Test fun boxesThatTouchAreBothKept() {
        val (a, la) = page(shop, 0); val two = la.toMutableList(); two[4] = two[4].copy(bottom = two[5].top + 1)
        val f = Frames(); f.add(Frame(a, two), false); assertEquals(two.size, f.known(a, 0).lines.size)
    }

    @Test fun aCorrectionReachesPagesSeenBefore() {
        val (a, la) = page(shop, 0); val f = Frames(); f.add(Frame(a, la), false); f.renamed("选规格", "Pick a size")
        assertTrue(f.known(a, 0).lines.filter { it.text == "选规格" }.let { it.isNotEmpty() && it.all { l -> l.english == "Pick a size" } })
    }

    @Test fun clearedMeansForgotten() {
        val (a, la) = page(shop, 0); val f = Frames(); f.add(Frame(a, la), false); f.clear()
        val k = f.known(a, 0); assertTrue(k.lines.isEmpty()); assertEquals(1, k.bands.size)
    }

    @Test fun aRereadLabelDoesNotTremble() {
        val old = Line(1, "02:13", 10, 100, 90, 130, english = "x")
        assertEquals(listOf(10, 100, 90, 130), Frames.settle(listOf(old), listOf(Line(1, "02:14", 12, 98, 93, 131))).single().let { listOf(it.left, it.top, it.right, it.bottom) })
        assertNull(Frames.settle(listOf(old), listOf(Line(1, "02:14", 12, 98, 93, 131))).single().english)
        assertEquals(30, Frames.settle(listOf(old), listOf(Line(1, "02:14", 30, 98, 93, 131))).single().left)
    }
}
