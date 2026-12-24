package dev.screenlens

import org.junit.Assert.*
import org.junit.Test

class TextLogicTest {
    private fun line(id: Int, t: String, l: Int, top: Int, r: Int, b: Int) = Line(id, t, l, top, r, b)

    @Test fun hanDetection() {
        assertTrue(TextLogic.hasHan("Wi-Fi 设置")); assertFalse(TextLogic.hasHan("¥12.50 OK"))
    }

    @Test fun templatesSurviveChangingNumbers() {
        val a = TextLogic.template("已售300件"); val b = TextLogic.template("已售4,521件")
        assertEquals(a.key, b.key)
        val t = TextLogic.templatize(a.numbers, "已售300件", "300 sold")!!
        assertEquals("4,521 sold", TextLogic.fill(t, b.numbers))
    }

    @Test fun reorderedNumbersStayAssociated() {
        val a = TextLogic.template("满100减20")
        val t = TextLogic.templatize(a.numbers, "满100减20", "20 off over 100")!!
        assertEquals("50 off over 300", TextLogic.fill(t, TextLogic.template("满300减50").numbers))
    }

    @Test fun convertedOrDroppedNumbersAreNotTemplated() {
        assertNull(TextLogic.templatize(listOf("8"), "8折", "20% off"))
        assertNull(TextLogic.templatize(listOf("3"), "3人团", "Group buy"))
        assertNull(TextLogic.templatize(listOf("5", "5"), "5赠5", "Buy 5 get 5"))
    }

    @Test fun discountsAndLargeNumbers() {
        assertEquals("20% off", TextLogic.rule("8折"))
        assertEquals("12% off", TextLogic.rule("88折"))
        assertEquals("15% off", TextLogic.rule("8.5折"))
        assertEquals("12k+", TextLogic.rule("1.2万+"))
        assertEquals("3M", TextLogic.rule("300万")); assertEquals("0.2B", TextLogic.rule("2亿"))
        assertNull(TextLogic.rule("打折"))
    }

    @Test fun masking() {
        assertEquals("电话 [hidden]", TextLogic.mask("电话 13812345678"))
        assertEquals("[hidden]", TextLogic.mask("11010519491231002X"))
        assertFalse(TextLogic.mask("卡号 6222 0212 3456 7890 123").contains("3456"))
        assertFalse(TextLogic.mask("您的验证码是 482913").contains("482913"))
        assertFalse(TextLogic.mask("护照号码：E12345678").contains("345"))
        assertEquals("¥128.00 已售300", TextLogic.mask("¥128.00 已售300"))
        assertFalse(TextLogic.mayPersist("13812345678"))
    }

    @Test fun loopSelectsOnlyWhatItCircles() {
        val lines = listOf(line(1, "a", 0, 0, 100, 40), line(2, "b", 0, 100, 100, 140), line(3, "c", 300, 0, 400, 40))
        val loop = listOf(-5f to -5f, 110f to -5f, 110f to 50f, -5f to 50f)
        assertEquals(listOf(1), TextLogic.insideLoop(lines, loop).map { it.id })
        assertTrue(TextLogic.insideLoop(lines, loop.take(2)).isEmpty())
        val underline = (0..10).map { it * 10f to 145f }
        assertEquals(listOf(2), TextLogic.insideLoop(lines, underline).map { it.id })
    }

    @Test fun screenEncodingMasksAndMarks() {
        val s = TextLogic.encodeScreen(listOf(line(7, "13812345678", 0, 0, 540, 234).copy(clickable = true)), 1080, 2340)
        assertEquals("7 0,0,50,10*[hidden]", s)
    }

    @Test fun batchDecodingIgnoresJunk() {
        assertEquals(mapOf(0 to "Pay", 1 to "Order | list"), TextLogic.decodeBatch("Sure:\n1|Pay\n2| Order | list\n9|x", 2))
    }

    @Test fun answersAreValidated() {
        val a = TextLogic.decodeAnswer("""```json
{"answer":"Tap Pay","target":4,"warning":null,"need_image":false}
```""", setOf(4))
        assertEquals("Tap Pay", a.text); assertEquals(4, a.targetId); assertNull(a.warning)
        assertNull(TextLogic.decodeAnswer("""{"answer":"x","target":99}""", setOf(4)).targetId)
        assertEquals("plain words", TextLogic.decodeAnswer("plain words", setOf()).text)
    }

    @Test fun mergeAddsStateIconsAndFixesMisreads() {
        val ocr = listOf(line(1, "确讣支付", 100, 2000, 400, 2060), line(2, "标题", 0, 0, 100, 50))
        val nodes = listOf(
            NodeBox(50, 1980, 1000, 2080, true, "确认支付", "disabled"),
            NodeBox(0, 0, 1080, 2340, true, "", ""),
            NodeBox(900, 0, 1000, 100, true, "扫一扫", ""),
            NodeBox(20, 1900, 60, 1940, true, "", "not ticked"),
        )
        val m = TextLogic.merge(ocr, nodes, 1080, 2340)
        assertEquals(listOf("标题", "扫一扫", "?", "确认支付"), m.map { it.text })
        assertEquals(listOf(false, true, true, true), m.map { it.clickable })
        assertEquals("disabled", m[3].state); assertEquals(1000, m[3].button!!.right); assertEquals("icon not ticked", m[2].state)
        assertEquals(listOf(1, 2, 3, 4), m.map { it.id })
    }

    @Test fun pricesAreNeverGarbled() {
        val nodes = listOf(NodeBox(0, 0, 200, 40, false, "¥22 8折", ""))
        val fixed = TextLogic.merge(listOf(line(1, "¥228折", 0, 0, 200, 40)), nodes, 1080, 2340)[0].text
        assertEquals(listOf("¥22", "8折"), TextLogic.segments(fixed))
        assertFalse(TextLogic.numbersKept("配送费¥3", "Delivery ¥8"))
        assertFalse(TextLogic.numbersKept("票价553元", "Ticket price"))
        assertTrue(TextLogic.numbersKept("月售1,204", TextLogic.tidy("sold 1, 204")))
        assertEquals("¥38", TextLogic.tidy("¥ 38"))
    }

    @Test fun compoundsNeedFullCoverage() {
        val k = mapOf("少冰" to "Less ice", "半糖" to "Half sugar")
        assertEquals("Less ice, Half sugar", TextLogic.compound("少冰半糖", k))
        assertNull(TextLogic.compound("少冰半糖吧", k)); assertNull(TextLogic.compound("少冰", k))
    }

    /** Boxes recorded from the real OCR engine. */
    private fun glyphs(s: String) = Regex("""(\S)\[(\d+)-(\d+)]""").findAll(s).map { Glyph(it.groupValues[1], it.groupValues[2].toInt(), 0, it.groupValues[3].toInt(), 34) }.toList()

    @Test fun lostSpacesComeBack() {
        fun text(s: String, h: Int) = TextLogic.split(glyphs(s), h).map { it.first }
        assertEquals(listOf("¥22 8折"), text("¥[37-55] 2[57-74] 2[77-94] 8[106-123] 折[126-159]", 34))
        assertEquals(listOf("¥38 月售1,204"), text("¥[37-55] 3[57-73] 8[77-94] 月[105-134] 售[142-173] 1[179-189] ,[197-202] 2[205-223] 0[225-242] 4[244-263]", 36))
        assertEquals(listOf("¥15 月售3,310"), text("¥[37-55] 1[58-68] 5[78-94] 月[105-134] 售[142-173] 3[178-194] ,[197-202] 3[205-221] 1[226-236] 0[245-262]", 36))
        assertEquals(listOf("约35分钟"), text("约[329-366] 3[366-390] 5[390-417] 分[417-451] 钟[451-474]", 34))
        assertEquals(listOf("外卖", "堂食"), text("外[77-144] 卖[144-185] 堂[367-405] 食[405-442]", 42))
    }

    @Test fun oneExtraMisreadGlyphIsRepaired() {
        val n = listOf(NodeBox(0, 0, 200, 40, true, "选规格", ""))
        assertEquals("选规格", TextLogic.merge(listOf(line(1, "选规規格", 0, 0, 200, 40)), n, 1080, 2340)[0].text)
        assertEquals("去支付", TextLogic.merge(listOf(line(1, "去支付", 0, 0, 200, 40)), n, 1080, 2340)[0].text)
    }

    @Test fun offlineNeverConvertsNumbers() {
        assertTrue(TextLogic.convertsNumbers("¥228折")); assertTrue(TextLogic.convertsNumbers("1.2万人")); assertFalse(TextLogic.convertsNumbers("打折¥22"))
    }

    @Test fun onlyChangedAreasGetNewLabels() {
        val old = listOf(line(1, "酒店", 0, 0, 100, 40), line(2, "99元", 0, 500, 100, 540))
        val new = listOf(line(1, "酒占", 2, 1, 101, 41), line(2, "159元", 0, 500, 110, 540), line(3, "新", 300, 0, 400, 40))
        val cells = BooleanArray(100).also { it[50] = true } // the area around y=500
        assertEquals(listOf("酒店", "159元", "新"), TextLogic.steady(old, new, cells, 10, 10, 1000, 1000).map { it.text })
    }

    @Test fun moneyIsNeverInvented() {
        assertEquals("Full price", TextLogic.rule("10折")); assertEquals("Up to 20% off", TextLogic.rule("8折起"))
        assertTrue(TextLogic.numbersKept("¥228 8折", "¥228, 20% off")); assertFalse(TextLogic.numbersKept("¥228 8折", "¥22, 20% off"))
        assertFalse(TextLogic.numbersKept("8折", "80% off")); assertTrue(TextLogic.numbersKept("8.8折", "12% off"))
        assertTrue(TextLogic.numbersKept("1.2万人付款", "12k people paid")); assertTrue(TextLogic.numbersKept("1.2万人付款", "12,000 paid")); assertFalse(TextLogic.numbersKept("1.2万人付款", "1.2k paid"))
        assertTrue(TextLogic.numbersKept("第2件半价", "2nd item half price"))
        assertTrue(TextLogic.spendsMoney("确认支付")); assertTrue(TextLogic.spendsMoney("开通免密")); assertFalse(TextLogic.spendsMoney("选规格"))
    }

    @Test fun oppositeOrDifferentTextIsNotARepair() {
        fun merged(ocr: String, app: String) = TextLogic.merge(listOf(line(1, ocr, 0, 0, 200, 40)), listOf(NodeBox(0, 0, 200, 40, false, app, "")), 1080, 2340)[0].text
        assertEquals("未支付", merged("未支付", "已支付")); assertEquals("¥128", merged("¥128", "¥123"))
    }

    @Test fun rereadsOnlyTheChangedRows() {
        val old = listOf(line(1, "a", 0, 100, 100, 140), line(2, "b", 0, 480, 100, 520))
        val cells = BooleanArray(100).also { it[53] = true }
        assertEquals(400 until 700, TextLogic.band(old, cells, 10, 10, 1000))
        assertEquals(376 until 700, TextLogic.band(old + line(3, "c", 0, 380, 100, 410), cells, 10, 10, 1000))
        assertNull(TextLogic.band(old, BooleanArray(100), 10, 10, 1000))
    }

    @Test fun menuPricesComeFromTheRightPlace() {
        assertEquals("¥38 / portion", TextLogic.priceIn("38元/份")); assertEquals("¥68 / 500 g", TextLogic.priceIn("¥68/斤")); assertEquals("Market price, ask", TextLogic.priceIn("时价"))
        assertNull(TextLogic.priceIn("电话 021")); assertNull(TextLogic.priceIn("3人餐"))
        val l = listOf(
            line(1, "宫保鸡丁", 0, 0, 160, 40), line(2, "38元/份", 300, 2, 400, 42), line(3, "麻婆豆腐", 500, 0, 660, 40), line(4, "26", 800, 0, 840, 40),
            line(5, "酸菜鱼 ¥68", 0, 100, 260, 140), line(6, "招牌", 270, 100, 330, 140),
            line(7, "红烧肉", 0, 200, 120, 240), line(8, "¥58", 10, 250, 80, 290), line(9, "清蒸鲈鱼", 500, 200, 660, 240))
        val d = TextLogic.dishes(l).associateBy { it.zh }
        assertEquals(listOf("¥38 / portion", "¥26", "¥68", "¥58", null), listOf("宫保鸡丁", "麻婆豆腐", "酸菜鱼", "红烧肉", "清蒸鲈鱼").map { d[it]!!.price })
        assertEquals("Signature dish", d["酸菜鱼"]!!.mark); assertNull(d["宫保鸡丁"]!!.mark); assertEquals(5, d.size)
        // The AI may only point at a price. Invented ids and rows are ignored.
        val ai = TextLogic.decodeMenu("Here:\n1|宫保鸡丁|Kung Pao chicken|2|1|chicken, peanuts\n9|清蒸鲈鱼|Steamed bass|?|0|whole fish\n99|x|y|1|1|z", l)
        assertEquals(listOf("¥38 / portion", null), ai.map { it.price }); assertEquals(listOf(1, 0), ai.map { it.spicy })
    }

    @Test fun skippedLinesAreFilledFromTheApp() {
        val n = listOf(NodeBox(0, 100, 1080, 180, false, "麻婆豆腐（微辣）", ""), NodeBox(0, 300, 1080, 380, false, "被遮住", ""))
        val m = TextLogic.merge(listOf(line(1, "¥26", 0, 200, 90, 240)), n, 1080, 2340) { it.top == 100 }
        assertEquals(listOf("麻婆豆腐（微辣）", "¥26"), m.map { it.text }); assertTrue(m[0].right < 700)
    }

    @Test fun tiltedMenusKeepTheirPrices() {
        val t = .12f // about 7 degrees: at the price column a row has dropped by more than half a row
        fun at(id: Int, s: String, x: Int, y: Int) = (y + (x + 60) * t).toInt().let { line(id, s, x, it, x + 120, it + 50) }
        val l = listOf("回锅肉" to "42元/份", "麻婆豆腐" to "26元/份", "毛血旺" to "58元/份").flatMapIndexed { i, (n, p) -> listOf(at(i * 2 + 1, n, 0, i * 110), at(i * 2 + 2, p, 600, i * 110)) } + at(9, "招牌热菜", 0, -120)
        assertEquals(listOf("¥42 / portion", "¥26 / portion", "¥58 / portion"), TextLogic.dishes(l, t).map { it.price })
        assertEquals("¥42 / portion ?", TextLogic.decodeMenu("1|回锅肉|Twice-cooked pork|4|2|pork|", l, t)[0].price)
        assertEquals("¥88 / 500 g", TextLogic.rule("88元/斤")); assertNull(TextLogic.rule("宫保鸡丁"))
    }

    @Test fun iconsAndLinksAreNotFilledIn() {
        val n = listOf(NodeBox(0, 0, 60, 60, false, "编辑", ""), NodeBox(200, 100, 300, 140, false, "华北平原", ""), NodeBox(0, 500, 500, 540, false, "真的文字", ""))
        val m = TextLogic.merge(listOf(line(1, "位于华北平原北部", 0, 100, 700, 140)), n, 1080, 2340) { true }
        assertEquals(listOf("位于华北平原北部", "真的文字"), m.map { it.text })
    }

    @Test fun numbersSurviveInPieces() {
        assertEquals(listOf("满族", "2", "%（", "第", "2", "名", "）"), TextLogic.pieces("满族2%（第2名）"))
        assertEquals(listOf("约", "2,180.0万", "人"), TextLogic.pieces("约2,180.0万人")); assertEquals("21.8M", TextLogic.rule("2,180.0万"))
    }
}
