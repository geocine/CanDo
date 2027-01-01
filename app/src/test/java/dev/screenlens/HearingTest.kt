package dev.screenlens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HearingTest {
    /** A recogniser that stops 1.2 s after the last word, hears nothing for the first 200 ms, and gives up after 5 s without a word. */
    private class Fake(wait: Long, val speech: List<Pair<Long, String>>, val tap: Long = -1, val busy: Int = 0, val mute: Boolean = false) {
        var now = 0L; var starts = 0; var shown = ""; var result: List<String>? = null; var why = ""; var ended = 0L
        private val jobs = mutableListOf<Triple<Long, Int, () -> Unit>>(); private var n = 0; private var session = 0
        private fun at(ms: Long, f: () -> Unit) { jobs += Triple(ms, n++, f) }
        private val turn: Hearing = Hearing(wait, { now }, { ms, f -> at(now + ms) { if (result == null) f() } }, ::start, ::stop, { session++ }, { shown = it }) { t, w -> assertEquals(null, result); result = t; why = w; ended = now }
        private var got = mutableListOf<String>()
        private fun start() {
            val id = ++session; starts++; got = mutableListOf()
            if (starts in 2..busy + 1) { at(now + 10) { if (id == session) turn.broke("busy", true) }; return }
            val from = now + 200; at(from) { if (id == session) turn.ready() }
            var last = from + 3_800
            for ((t, w) in speech.filter { it.first >= from }) { if (t > last + 1_200) break; last = t; at(t) { if (id == session) { got += w; turn.words(listOf(got.joinToString(" "))) } } }
            at(last + 1_200) { if (id == session) turn.over(got.isNotEmpty()) }
        }
        private fun stop() { if (mute) { session++; return }; val id = session; at(now + 100) { if (id == session) turn.over(got.isNotEmpty()) } }
        init {
            if (tap >= 0) at(tap) { if (result == null) turn.finish() }
            turn.begin()
            while (result == null) { val j = jobs.minWith(compareBy({ it.first }, { it.second })); jobs -= j; now = j.first; j.third(); check(now < 300_000) }
        }
    }

    @Test fun aPauseToThinkIsNotTheEnd() {
        val f = Fake(4_000, listOf(500L to "I would like", 900L to "a room", 4_400L to "with", 4_700L to "a window"))
        assertEquals(listOf("I would like a room with a window"), f.result); assertEquals("", f.why); assertEquals(f.result!![0], f.shown); assertTrue(f.starts > 1)
        assertTrue("${f.ended}", f.ended in 8_300..9_200) // four seconds after the last word
        assertEquals(listOf("I would like a room"), Fake(0, listOf(500L to "I would like", 900L to "a room", 4_400L to "with")).result) // where Android decides, nothing changed
    }
    @Test fun anUnfinishedSentenceGetsLonger() {
        assertEquals(listOf("I want to go to the station"), Fake(4_000, listOf(500L to "I want to go to the", 6_900L to "station")).result)
        assertEquals(listOf("I want to go"), Fake(4_000, listOf(500L to "I want to go", 6_900L to "station")).result)
        assertEquals(listOf("今天卖完了，明天有"), Fake(4_000, listOf(500L to "今天卖完了", 4_000L to "明天有")).result)
    }
    @Test fun aTapEndsItAtOnce() {
        val f = Fake(60_000, listOf(500L to "No", 9_000L to "thanks"), tap = 12_000)
        assertEquals(listOf("No thanks"), f.result); assertTrue(f.ended < 12_500)
        val g = Fake(4_000, listOf(500L to "No"), tap = 1_000, mute = true) // it never answers
        assertEquals(listOf("No"), g.result); assertEquals(4_000, g.ended); assertEquals(Ears.CUT, g.why)
    }
    @Test fun silenceEnds() {
        val f = Fake(4_000, emptyList()); assertEquals(emptyList<String>(), f.result); assertEquals(Ears.QUIET, f.why); assertTrue("${f.ended}", f.ended in 9_500..11_000)
        assertTrue(Fake(60_000, emptyList()).ended < 62_000)
        assertTrue(Fake(4_000, (1..400).map { it * 500L to "la$it" }).ended < 121_000) // nobody is listened to for ever
    }
    @Test fun failuresLoseNothing() {
        assertEquals(listOf("No peanuts please"), Fake(4_000, listOf(500L to "No peanuts", 4_000L to "please"), busy = 2).result)
        val f = Fake(4_000, listOf(500L to "No peanuts", 4_000L to "please"), busy = 9); assertEquals(listOf("No peanuts"), f.result); assertEquals(Ears.CUT, f.why) // asked about
    }
    @Test fun aWordRightAfterTheRestartIsChecked() {
        // The recogniser was off from 1.7 to 1.9 s: a "not" may have been lost there.
        assertEquals(Ears.CUT, Fake(4_000, listOf(500L to "I do", 2_000L to "eat pork")).why)
    }
}
