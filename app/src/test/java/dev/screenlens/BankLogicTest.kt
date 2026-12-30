package dev.screenlens

import org.junit.Assert.*
import org.junit.Test

class BankLogicTest {
    private fun zh(l: List<Phrase>) = l.map { it.zh }
    private val two = BankLogic.put(BankLogic.put(emptyList(), "No ice.", "不要冰。"), "Less sugar.", "少糖。")

    @Test fun newestFirstAndNeverTwice() {
        assertEquals(listOf("少糖。", "不要冰。"), zh(two))
        val again = BankLogic.put(two, "Without ice, please", " 不要冰。 ")
        assertEquals(listOf("不要冰。", "少糖。"), zh(again)); assertEquals("Without ice, please", again[0].english)
        assertSame(two, BankLogic.put(two, " ", "你好")); assertSame(two, BankLogic.put(two, "Hello", ""))
    }

    @Test fun aChangeKeepsItsPlace() {
        assertEquals(listOf("少糖。", "去冰。"), zh(BankLogic.put(two, "No ice.", "去冰。", "不要冰。")))
        assertEquals(listOf("少糖。"), zh(BankLogic.put(two, "Less sugar", "少糖。", "不要冰。"))) // changed into one that is there
        assertEquals(listOf("你好", "少糖。", "不要冰。"), zh(BankLogic.put(two, "Hello", "你好", "没有这句"))) // removed in the meantime
    }

    @Test fun removeAndMove() {
        assertEquals(listOf("少糖。"), zh(BankLogic.drop(two, "不要冰。"))); assertEquals(listOf("不要冰。", "少糖。"), zh(BankLogic.first(two, "不要冰。")))
    }

    @Test fun keptAsItWas() {
        val l = BankLogic.put(two, "Take me \"home\"\tnow", "请带我去：\n北京路12号")
        assertEquals(l, BankLogic.read(BankLogic.write(l))); assertEquals(emptyList<Phrase>(), BankLogic.read("")); assertEquals(emptyList<Phrase>(), BankLogic.read("broken"))
    }

    @Test fun usedWhenSaidAgain() {
        assertEquals("少糖。", TextLogic.phrase("less sugar", two)!!.zh); assertEquals("No ice.", TextLogic.phrase("不要冰", two)!!.english); assertNull(TextLogic.phrase("no sugar", two))
    }
}
