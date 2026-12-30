package dev.screenlens

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

class WheelTest {
    private fun at(x: Float, y: Float, w: Float, h: Float, n: Int) = WheelLogic.place(x, y, w, h, n, 116f, 78f, 40f, ends(w, h))
    private fun ends(w: Float, h: Float) = if (w > h) 44f else 64f

    /** Wherever the bubble stands, upright or on its side, every choice is on the screen, apart from the others, and found by going towards it. */
    @Test fun everyPlaceOnTheScreenWorks() {
        for ((w, h) in listOf(384f to 854f, 854f to 384f, 360f to 640f)) for (n in 2..WheelLogic.MOST) for (i in 0..20) for (j in 0..20) {
            val x = 25 + (w - 50) * i / 20; val y = 25 + (h - 50) * j / 20
            val s = at(x, y, w, h, n); val why = "$w x $h, $n at $x,$y r ${s.radius}"
            assertEquals(why, n, s.angles.size)
            for (k in 0 until n) {
                assertTrue(why, x + s.x(k) in 39f..w - 39 && y + s.y(k) in ends(w, h) - 1..h - ends(w, h) + 1)
                assertEquals(why, k, WheelLogic.aim(s, s.x(k) * .5f, s.y(k) * .5f, 38f)); assertEquals(why, k, WheelLogic.under(s, s.x(k), s.y(k), 38f))
                for (m in 0 until k) assertTrue(why, hypot(s.x(k) - s.x(m), s.y(k) - s.y(m)) >= if (w > 360 && h > 360) 74 else 69) // the circles are 70 wide
            }
        }
    }

    @Test fun topFirstAtTheEdges() {
        val right = at(355f, 300f, 384f, 854f, 5); val left = at(29f, 300f, 384f, 854f, 5)
        assertTrue((0..3).all { right.y(it) < right.y(it + 1) && left.y(it) < left.y(it + 1) })
        assertTrue((0..4).all { right.x(it) < 0 && left.x(it) > 0 })
        val middle = at(192f, 427f, 384f, 854f, 5); assertTrue((0..3).all { middle.x(it) < middle.x(it + 1) } && (0..4).all { middle.y(it) < 1 })
    }

    @Test fun nothingWithoutADirection() {
        val s = at(355f, 300f, 384f, 854f, 5)
        assertEquals(-1, WheelLogic.aim(s, -10f, 5f, 38f)); assertEquals(-1, WheelLogic.aim(s, 90f, 0f, 38f)); assertEquals(-1, WheelLogic.under(s, 0f, 0f, 42f))
    }

    @Test fun whatIsChosen() {
        assertEquals(WheelLogic.FIRST, WheelLogic.read("")); assertEquals(WheelLogic.FIRST, WheelLogic.read("gone,"))
        assertEquals(listOf(Act.LIVE, Act.TALK), WheelLogic.read("live,gone,talk,live")); assertEquals(WheelLogic.FIRST, WheelLogic.read(WheelLogic.write(WheelLogic.FIRST)))
        assertEquals(listOf(Act.TALK), WheelLogic.toggle(listOf(Act.TALK), Act.TALK)); assertEquals(listOf(Act.TALK, Act.MONEY), WheelLogic.toggle(listOf(Act.TALK), Act.MONEY))
        val full = Act.entries.take(WheelLogic.MOST); assertEquals(full, WheelLogic.toggle(full, Act.TRIP)); assertEquals(WheelLogic.MOST, WheelLogic.read(WheelLogic.write(Act.entries)).size)
    }
}
