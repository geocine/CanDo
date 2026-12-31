package dev.screenlens

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

class TapeTest {
    private fun cut(p: List<Float>): List<Cuts.Cut> { val c = Cuts(); return p.mapNotNull { c.hear(it) } + listOfNotNull(c.end()) }
    private fun s(seconds: Double, p: Float) = List((seconds * 1000 / Cuts.MS).toInt()) { p }

    @Test fun `street noise alone is not cut out at all`() = assertTrue(cut(s(60.0, .1f) + s(.1, .9f) + s(20.0, .2f)).isEmpty())

    @Test fun `a pause ends a sentence, and its start and end are kept`() {
        val all = cut(s(2.0, 0f) + s(3.0, .9f) + s(1.5, .1f) + s(2.0, .8f) + s(2.0, 0f))
        assertEquals(2, all.size)
        val from = s(2.0, 0f).size; val to = from + s(3.0, .9f).size
        assertTrue(all[0].from <= from - 5 && all[0].to >= to + 5)
        assertTrue(all[1].from >= all[0].to)
    }

    @Test fun `a short breath does not cut a sentence in two`() = assertEquals(1, cut(s(2.0, .9f) + s(.4, .1f) + s(2.0, .9f) + s(1.0, 0f)).size)

    @Test fun `somebody who never pauses is still cut, with nothing lost and nothing twice`() {
        val r = Random(3); val p = List(4000) { .6f + r.nextFloat() * .4f }
        val all = cut(p)
        assertTrue(all.size > 6); assertEquals(0, all.first().from); assertEquals(4000, all.last().to)
        all.zipWithNext { a, b -> assertEquals(a.to, b.from) }
        assertTrue(all.all { it.to - it.from <= Cuts.MOST })
    }

    @Test fun `whatever is heard, pieces are in order, apart, inside the recording, and hold all the speech`() = repeat(300) { seed ->
        val r = Random(seed); var on = false; val p = ArrayList<Float>()
        while (p.size < 3000) { on = !on; val n = if (on) r.nextInt(1, 500) else r.nextInt(1, 60); repeat(n) { p += if (on) .55f + r.nextFloat() * .45f else r.nextFloat() * .34f } }
        val all = cut(p); var end = 0
        for (c in all) { assertTrue(c.from >= end && c.to > c.from && c.to <= p.size && c.to - c.from <= Cuts.MOST); end = c.to }
        // Every run of speech long enough to be a word is inside a piece.
        var i = 0
        while (i < p.size) { if (p[i] < .5f) { i++; continue }; var j = i; while (j < p.size && p[j] > .5f) j++
            if (j - i >= Cuts.LEAST) for (k in i until j) assertTrue("seed $seed step $k", all.any { k >= it.from && k < it.to })
            i = j }
    }

    @Test fun `frames are found again, also when the last one is cut short`() {
        val f = File.createTempFile("tape", ".aac"); val r = Random(1)
        val frames = List(400) { val d = ByteArray(r.nextInt(1, 900)) { r.nextInt().toByte() }; Adts.header(d.size, 16_000) + d }
        frames.forEach { assertEquals(it.size, Adts.size(it)) }
        f.writeBytes(frames.take(399).reduce { a, b -> a + b } + frames[399].dropLast(1).toByteArray())
        val x = Adts.Index(f, 16_000).refresh()
        assertEquals(399 * 64L, x.ms)
        f.appendBytes(byteArrayOf(frames[399].last()))
        assertEquals(400 * 64L, x.refresh().ms)
        assertArrayEquals(frames.subList(12, 22).reduce { a, b -> a + b }, x.slice(640, 1280))
        assertArrayEquals(frames.subList(392, 400).reduce { a, b -> a + b }, x.slice(390 * 64L, 99_000))
        assertEquals(0, x.slice(99_000, 100_000).size)
        f.delete()
    }

    @Test fun `the filter keeps speech and drops hiss`() {
        fun loud(hz: Double): Double { val t = Third(); val low = ShortArray(512); var sum = 0.0
            for (b in 0 until 20) { t.run(ShortArray(1536) { i -> (Math.sin(2 * Math.PI * hz * (b * 1536 + i) / 48_000) * 10_000).toInt().toShort() }, low); if (b > 2) sum += low.sumOf { it.toDouble() * it } }
            return Math.sqrt(sum / (17 * 512)) / 7071 }
        assertEquals(1.0, loud(300.0), .02); assertEquals(1.0, loud(3000.0), .02); assertTrue(loud(5500.0) > .9)
        assertTrue(loud(9000.0) < .01); assertTrue(loud(15_000.0) < .001)
    }

    @Test fun `made up or doubtful text is marked`() {
        fun d(t: String, sure: Double, odd: Boolean = false, u: List<String> = emptyList()) = TapeLogic.judge(t, "Chinese", sure, odd, u)
        assertEquals("", d("哈哈哈哈哈！", .9).text); assertEquals("", d("嗯。", .9).text); assertEquals("", d("。。", .9).text)
        assertEquals("好的。", d("好的。", .95).text)
        assertEquals("", d("我们三点集合。", .97).doubt); assertEquals(TapeLogic.UNSURE, d("我们三点集合。", .9).doubt); assertEquals(TapeLogic.UNCLEAR, d("我们三点集合。", .79).doubt)
        assertEquals(TapeLogic.UNCLEAR, d("女性行动爆发后", .4).doubt); assertEquals(TapeLogic.UNCLEAR, d("谢谢谢谢谢谢", .99, true).doubt)
        assertTrue("a doubtful number counts even when the rest is clear", d("我们三点集合。", .95, u = listOf("三")).doubt.startsWith(TapeLogic.UNSURE))
        assertEquals("", d("我们在门口集合。", .95, u = listOf("门口")).doubt)
    }

    @Test fun `warnings and script`() {
        fun b(zh: String, en: String, doubt: String = "") = Bit(1, 1, 65_000, 70_000, Bit.HEARD, zh, en, "Chinese", Bit.HOME, true, doubt)
        assertNull(TapeLogic.warning(b("我们三点半集合", "We meet at 3:30")))
        assertTrue(TapeLogic.warning(b("我们三点半集合", "We meet at 4:30"))!!.contains("numbers"))
        assertTrue(TapeLogic.warning(b("不要走北门", "Take the north gate"))!!.contains("not"))
        assertEquals("[1:05] 不要走北门 = Don't take the north gate", TapeLogic.script(listOf(b("不要走北门", "Don't take the north gate"))))
        assertEquals("1:01:05", TapeLogic.time(3_665_000))
    }

    @Test fun `for a video, pieces are shorter and still lose nothing`() {
        val r = Random(5); val p = List(4000) { .6f + r.nextFloat() * .4f }; val c = Cuts(quick = true)
        val all = p.mapNotNull { c.hear(it) } + listOfNotNull(c.end())
        assertEquals(0, all.first().from); assertEquals(4000, all.last().to)
        all.zipWithNext { a, b -> assertEquals(a.to, b.from) }
        assertTrue(all.all { (it.to - it.from) * Cuts.MS <= 9_000 })
    }

    @Test fun `a quiet voice is brought up, and a loud one left alone`() {
        fun peak(size: Int): Int { val n = Nearer(); val x = ShortArray(Speech.STEP) { if (it % 2 == 0) size.toShort() else (-size).toShort() }; var last = 0; repeat(1500) { last = n.run(x).maxOf { v -> v.toInt() } }; return last }
        assertEquals(1966.0, peak(100).toDouble(), 60.0); assertEquals(1000.0, peak(10).toDouble(), 5.0); assertEquals(8000, peak(8000)); assertEquals(0, peak(0))
    }

    @Test fun `a microphone that gives nothing is noticed once, and a quiet room is not one`() {
        val d = Dead(); assertEquals(1, (1..500).count { d.hear(0f) }); d.again(); assertEquals(1, (1..500).count { d.hear(1 / 32768f) })
        val r = Dead(); assertFalse((1..500).any { r.hear(if (it % 10 == 0) 6 / 32768f else 0f) })
    }

    @Test fun `only silence while something plays means the app keeps its sound to itself`() {
        val h = TapeLogic.Hush()
        assertFalse((1 until TapeLogic.Hush.LONG).any { h.hear(0f) { true } }) // a quiet scene
        assertTrue((1..40).any { h.hear(0f) { true } })
        assertFalse(h.hear(.01f) { true }) // there it is
        assertFalse((1..2000).count { h.hear(0f) { false } } > 0) // paused: nothing is wrong
    }

    @Test fun `a line over a video shows a doubt, and Chinese when there is no English`() {
        fun b(zh: String, en: String, doubt: String = "") = Bit(1, 1, 0, 1, Bit.HEARD, zh, en, "zh", Bit.HOME, false, doubt)
        assertEquals("Hello", TapeLogic.caption(b("你好", "Hello")))
        assertEquals("⚠ 30 yuan", TapeLogic.caption(b("四十块", "30 yuan")))
        assertEquals("你好", TapeLogic.caption(b("你好", "…")))
        assertEquals(5_000L, TapeLogic.stay("Hi")); assertEquals(12_000L, TapeLogic.stay("a".repeat(500)))
    }
}
