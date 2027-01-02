package dev.screenlens

import org.junit.Assert.*
import org.junit.Test

class CardTest {
    /** Whatever is put on it: whole, in its own shape, inside, and not over another. */
    @Test fun picturesKeepTheirShapeAndStayApart() {
        val kinds = listOf(.46f, .75f, 1.33f, .2f, 3f)
        val sets = kinds.map { listOf(it) } + kinds.flatMap { a -> kinds.map { b -> listOf(a, b) } } + listOf(List(6) { .46f }, listOf(.46f, 1.33f, .75f), kinds)
        for (s in sets) for (look in Look.entries) {
            val l = CardLogic.place(s, 1344f, 2000f, 24f, look); val why = "$s $look"
            assertEquals(why, s.size, l.size)
            l.forEachIndexed { i, b ->
                assertEquals(why, s[i], b.width / b.height, s[i] * .01f)
                assertTrue(why, b.left > -1 && b.top > -1 && b.right < 1345 && b.bottom < 2001)
                for (j in 0 until i) { val o = l[j]; assertTrue(why, b.left >= o.right || o.left >= b.right || b.top >= o.bottom || o.top >= b.bottom) }
            }
        }
        assertTrue(CardLogic.place(emptyList(), 1f, 1f, 0f, Look.AUTO).isEmpty())
    }

    @Test fun automaticIsNeverSmallerThanTheOthers() {
        fun size(l: List<CardLogic.Box>) = l.sumOf { (it.width * it.height).toDouble() }
        for (s in listOf(listOf(.46f, .46f), listOf(.46f, 1.33f), listOf(1.5f, 1.5f), listOf(.46f, .75f, 1.33f, .46f)))
            for (look in Look.entries) assertTrue(size(CardLogic.place(s, 1344f, 2000f, 24f, Look.AUTO)) >= size(CardLogic.place(s, 1344f, 2000f, 24f, look)) - 1)
        val two = CardLogic.place(listOf(.46f, .46f), 1344f, 2000f, 24f, Look.AUTO); assertEquals(two[0].top, two[1].top, 1f) // phone screens stand side by side
    }

    @Test fun aCropStaysInThePicture() {
        val c = floatArrayOf(.2f, .2f, .6f, .6f)
        assertEquals(1 or 2, CardLogic.hold(c, .21f, .19f, .05f, .05f)); assertEquals(4, CardLogic.hold(c, .6f, .4f, .05f, .05f)); assertEquals(0, CardLogic.hold(c, .4f, .4f, .05f, .05f))
        fun good(x: FloatArray) { assertTrue(x.toList().toString(), x[0] >= 0 && x[1] >= 0 && x[2] <= 1 && x[3] <= 1 && x[2] - x[0] >= CardLogic.LEAST - .001f && x[3] - x[1] >= CardLogic.LEAST - .001f) }
        for (sides in listOf(0, 1, 2, 4, 8, 3, 6, 9, 12)) for (dx in listOf(-2f, -.1f, .1f, 2f)) for (dy in listOf(-2f, .1f, 2f)) good(CardLogic.drag(c, sides, dx, dy))
        for (f in listOf(.01f, .5f, 1f, 2f, 100f)) for (k in listOf(c, floatArrayOf(0f, 0f, 1f, 1f), floatArrayOf(0f, .9f, 1f, 1f))) good(CardLogic.zoom(k, f))
        val moved = CardLogic.drag(c, 0, 2f, 0f); assertEquals(.4f, moved[2] - moved[0], .001f); assertEquals(1f, moved[2], .001f)
    }

    @Test fun whatItSays() {
        assertEquals(listOf("您好！我的微信用不了，没法扫码点餐。麻烦您帮我们点图中的这些，谢谢！", "可以直接付款给您吗？"), CardLogic.words(CardLogic.FIRST, 2, false, emptyList(), emptyList()))
        assertEquals(listOf("您好！麻烦您帮我们点图中圈出来的这些，谢谢！", "不要辣。", "两份。"), CardLogic.words(emptySet(), 1, true, listOf("不要辣"), listOf("两份。")))
        assertTrue(CardLogic.words(emptySet(), 0, false, emptyList(), emptyList()).single().contains("点餐"))
        assertEquals(setOf("away", "pay"), CardLogic.toggle(setOf("here", "pay"), "away")); assertEquals(setOf("pay"), CardLogic.toggle(setOf("here", "pay"), "here"))
        assertEquals(setOf("two", "pay"), CardLogic.toggle(setOf("one", "pay"), "two"))
        assertEquals(listOf("每样来两份。", "不要辣。", "麻烦帮我们打包带走。"), CardLogic.words(setOf("two", "away"), 1, false, listOf("不要辣"), emptyList()).drop(1))
        for (s in CardLogic.SAYS) assertFalse(s.zh.any { it in 'a'..'z' })
    }
}
