package dev.screenlens

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class MoneyTest {
    private val sgd = MoneyLogic.coin("SGD"); private val rate = BigDecimal("0.1945")
    private fun b(s: String) = MoneyLogic.beside(s, rate, sgd)

    @Test fun onlyWhatIsSurelyYuan() {
        assertEquals("≈ S$7.39", b("¥38 月售1,204")); assertEquals("≈ S$0.58", b("营业中  配送费¥3  约35分钟")); assertEquals("≈ S$4.28", b("¥22 8折"))
        assertEquals("≈ S$24.90", b("一共128元")); assertEquals("≈ S$24.90", b("￥ 128.00")); assertEquals("≈ S$13.23", b("¥68 / 100 g")); assertEquals("≈ S$13.23", b("¥68/100克"))
        assertEquals("≈ S$250.71", b("合计 ¥1,289")); assertEquals("≈ S$1.95", b("10块钱")); assertEquals("≈ S$7.39", b("38 yuan each"))
        for (s in listOf("满100减20", "月售1,204", "8折", "约35分钟", "13812345678", "时价", "Market price, ask", "38", "$38", "100日元", "50美元", "2027元旦", "3块", "", "¥", "¥1?", "¥12?", "¥1x", "¥38 ?", "¥12.9 million")) assertEquals(s, "", b(s))
    }
    @Test fun largeAndRange() {
        assertEquals("≈ S$2,334.00", b("¥1.2万")); assertEquals("≈ S$2,334.00", b("1.2万元")); assertEquals("≈ S$583.50", b("¥3k"))
        assertEquals("≈ S$7.39–S$11.28", b("¥38-58")); assertEquals("≈ S$7.39–S$11.28", b("38~58元")); assertEquals("≈ S$7.39", b("¥38 - spicy"))
        assertEquals("≈ S$19,450.00", b("¥100,000")); assertEquals("≈ <S$0.01", b("¥0.01")); assertEquals("≈ S$0.00", b("¥0"))
        assertEquals("¥38 ≈ S$7.39 · ¥58 ≈ S$11.28", b("¥38 / portion  ¥58 / portion")); assertEquals("≈ S$7.39", b("¥38  ¥38"))
    }
    @Test fun theNextWordIsNoMultiplier() {
        assertEquals("≈ S$7.39", b("¥38 千层饼")); assertEquals("≈ S$7.76", b("¥39.9 万达影城")); assertEquals("≈ S$250.52", b("¥1288 W酒店")); assertEquals("≈ S$0.97", b("¥5 K歌"))
        for (s in listOf("¥1.2万起", "¥1.2万/辆", "¥1.2w", "1.2万块钱", "1.2 万元", "¥1.2 万元", "¥1.2万，可议")) assertEquals(s, "≈ S$2,334.00", b(s))
        for (s in listOf("¥38千层饼", "¥12万左右", "¥1.2 万")) assertEquals(s, "", b(s)) // could be either: better nothing than a wrong sum
        assertEquals("≈ S$7.39", b("¥38-20")) // not a range
    }
    @Test fun ownRate() {
        val bank = BigDecimal("0.1945")
        for (s in listOf("5", "5.14", "4.9", "3")) assertTrue(s, MoneyLogic.likely(BigDecimal(s), bank))
        for (s in listOf("0.19", "51", "514", "1", "0")) assertFalse(s, MoneyLogic.likely(BigDecimal(s), bank))
    }
    @Test fun rates() {
        val (day, r) = MoneyLogic.read(MoneyLogic.BUILT_IN)!!
        assertEquals(MoneyLogic.coins.size, r.size); assertEquals("2026-12-24", day.toString()); assertTrue(MoneyLogic.sane(r, r))
        assertFalse(MoneyLogic.sane(r + ("SGD" to BigDecimal("5.14")), r))
        for (s in listOf("", "<html>login</html>", "{}", """{"date":"2026-12-24","rates":{"SGD":0}}""")) assertNull(MoneyLogic.read(s))
    }
    @Test fun fields() {
        assertEquals("19.45", MoneyLogic.field(BigDecimal("19.45"), 2)); assertEquals("20", MoneyLogic.field(BigDecimal("20.001"), 2)); assertEquals("19.50", MoneyLogic.field(BigDecimal("19.5"), 2)); assertEquals("2205", MoneyLogic.field(BigDecimal("2205.4"), 0))
        assertNull(MoneyLogic.typed("")); assertNull(MoneyLogic.typed(".")); assertEquals(BigDecimal("0.5"), MoneyLogic.typed(".5"))
        assertEquals("JP¥234", MoneyLogic.show(BigDecimal("233.6"), MoneyLogic.coin("JPY")))
    }
}
