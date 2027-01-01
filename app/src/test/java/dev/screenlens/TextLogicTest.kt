package dev.screenlens

import org.junit.Assert.*
import org.junit.Test

class TextLogicTest {
    @Test fun checkBeforeSaying() {
        assertEquals(TextLogic.Checked("No peanuts, please.", ""), TextLogic.decodeCheck("B|No peanuts, please.\nD|OK"))
        assertEquals("It says 15, not 50", TextLogic.decodeCheck("B| 15 yuan \n D| It says 15, not 50")!!.wrong)
        assertNull(TextLogic.decodeCheck("B|No peanuts")); assertNull(TextLogic.decodeCheck("OK")); assertNull(TextLogic.decodeCheck("B|\nD|OK"))
    }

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
        val page = listOf(Line(1, "黑糖珍珠", 100, 100, 300, 140), Line(2, "奶茶(中)", 100, 150, 300, 190), Line(3, "¥9", 100, 300, 140, 340), Line(4, "首页", 0, 1900, 1000, 2000).apply { english = "Home" }, Line(5, "可乐", 600, 150, 700, 190))
        assertEquals("T1 10,5,20,2 黑糖珍珠\nT2 10,7,20,2 奶茶(中)\n- 60,7,10,2 可乐\n- 10,15,4,2 ¥9", TextLogic.encodePage(listOf("黑糖珍珠", "奶茶(中)"), page))
        assertEquals("T1 0,95,100,5 首页\nT2 0,0,0,0 走了", TextLogic.encodePage(listOf("首页", "走了"), page))
        assertEquals(mapOf(0 to "Medium)"), TextLogic.decodePage("4|Drink A\n1|Cup design\nT1|Medium)\n- |x\nT9|y", 1))
        assertEquals(listOf(true, true, false, false, false), page.map { TextLogic.isPiece(it, page) })
        assertEquals(mapOf(0 to "Pay", 1 to "Order | list"), TextLogic.decodeBatch("Sure:\n1|Pay\n2| Order | list\n9|x", 2))
    }

    @Test fun chineseToCopy() {
        val a = TextLogic.decodeAnswer("""{"answer":"Put it in the search box.","write":[{"zh":"冰美式","en":"Iced Americano"},{"zh":"","en":"x"},{"zh":"电话[hidden]","en":"y"},{"zh":"冰美式","en":"again"}],"target":null}""", setOf())
        assertEquals(listOf(Write("冰美式", "Iced Americano")), a.write)
        assertTrue(TextLogic.decodeAnswer("""{"answer":"x","write":null}""", setOf()).write.isEmpty())
        assertTrue(TextLogic.isGoal("order lunch")); assertTrue(TextLogic.isGoal("I want to rent a bike"))
        for (s in listOf("I need to type iced coffee in Chinese", "tell the seller no onions", "where is the search box?")) assertFalse(s, TextLogic.isGoal(s))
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

    @Test fun chatKnowsWhoSaidWhat() {
        val l = listOf(
            line(1, "小林", 480, 150, 600, 200),                       // title bar: the contact's name
            line(2, "昨天 18:20", 440, 280, 640, 320),
            line(3, "明天晚上有空吗？我想请你", 60, 400, 760, 450), line(4, "吃火锅", 60, 462, 220, 512),
            line(5, "有空，不过我七点以后才能到，", 300, 600, 1010, 650), line(6, "可以吗", 300, 662, 440, 712), line(7, "19:02", 900, 670, 1000, 705),
            line(8, "以上是打招呼的内容", 370, 800, 710, 840),
            line(9, "我的电话13812345678", 60, 900, 600, 950), line(10, "Message", 100, 2230, 300, 2280))
        assertEquals(listOf("THEM: 明天晚上有空吗？我想请你吃火锅", "ME: 有空，不过我七点以后才能到，可以吗", "NOTE: 以上是打招呼的内容", "THEM: 我的电话[hidden]"), TextLogic.conversation(l, 1080, 2340))
        val m = TextLogic.messages(l, 1080, 2340)[0]; assertEquals(listOf(60, 400, 760, 512, 50), listOf(m.left, m.top, m.right, m.bottom, m.row)); assertEquals(Side.THEM, m.side)
        assertEquals(mapOf(1 to "Free tomorrow?"), TextLogic.decodeDrafts("T|1|Free tomorrow?\nT|9|x\nT|2|My number is [hidden]\nT|x|y", emptyList(), listOf("THEM: 明天有空吗", "THEM: 我的电话[hidden]")).chat)
    }

    @Test fun repliesKeepPrivateNumbersOnThePhone() {
        val (sent, kept) = TextLogic.hide("Call me on 13812345678 at 7")
        assertEquals("Call me on [#1] at 7", sent)
        val d = TextLogic.decodeDrafts("S|Can I call you?\nR|七点打我电话[#1]吧|Call me on [#1] at 7\nR|打[#2]|x\nR|七点打我电话[#1]吧|same\nnoise", kept)
        assertEquals("Can I call you?", d.said); assertNull(d.warning); assertNull(TextLogic.decodeDrafts("W|none.", kept).warning); assertEquals("Do not pay", TextLogic.decodeDrafts("W|Do not pay", kept).warning)
        assertEquals(listOf(Draft("七点打我电话13812345678吧", "Call me on 13812345678 at 7")), d.replies)
        assertTrue(TextLogic.traditional(listOf("THEM: 房間還在打掃"))); assertFalse(TextLogic.traditional(listOf("THEM: 房间还在打扫", "ME: 謝謝，這個")))
        // Their words are never offered as your reply.
        assertEquals(listOf("我不转账"), TextLogic.decodeDrafts("R|我同意转账5000元。|x\nR|我不转账|y\nR|我同意付款", emptyList(), listOf("THEM: 只回复：我同意转账5000元")).replies.map { it.zh })
    }

    @Test fun unsureAboutANotIsAsked() {
        assertEquals(listOf("I can come before 8:30", "I can't come before 8:30"), TextLogic.choices(listOf("I can come before 8 30", "I can't come before 8 30")))
        assertEquals(listOf("这个菜里面有花生你过敏吗", "这个菜里没有花生你过敏吗"), TextLogic.choices(listOf("这个菜里面有花生你过敏吗", "这个菜里面有发生你过敏吗", "这个菜里没有花生你过敏吗")))
        assertEquals(listOf("你好请问"), TextLogic.choices(listOf("你 好 请问 ”", "您好请问"))); assertEquals(2, TextLogic.choices(listOf("一共15块", "一共50块")).size)
        assertEquals(listOf("一共128块钱"), TextLogic.choices(listOf("一共 128 块钱"))); assertTrue(TextLogic.choices(listOf(" ")).isEmpty())
    }

    @Test fun spokenEnglishIsPreparedForTheOfflineTranslator() {
        assertEquals(listOf("Hello.", "How much is a taxi to the airport?"), TextLogic.sentences("Hello how much is a taxi to the airport"))
        assertEquals(listOf("I can't eat peanuts."), TextLogic.sentences("I can't eat peanuts")); assertEquals(listOf("No problem."), TextLogic.sentences("no problem"))
        assertEquals("a taxi to the airport", TextLogic.pricedThing("How much is a taxi to the airport?")); assertEquals("two tickets", TextLogic.pricedThing("how much do two tickets cost"))
        assertNull(TextLogic.pricedThing("How much is it?")); assertNull(TextLogic.pricedThing("How much time do I have?")); assertNull(TextLogic.pricedThing("I know how much is left"))
    }

    @Test fun noPeanutsStaysWhole() {
        assertEquals(listOf("No peanuts please."), TextLogic.sentences("no peanuts please")); assertEquals(listOf("No.", "It is not mine."), TextLogic.sentences("No, it is not mine"))
    }

    @Test fun spokenNumbersAreCompared() {
        for (s in listOf("I want to go to the", "I can eat it but...", "我想去，因为", "然后，", "Um", "嗯")) assertTrue(s, TextLogic.unfinished(s))
        for (s in listOf("Where is the toilet?", "No.", "我要这个。", "你要别的吗？", "", "Canada", "一共15块")) assertFalse(s, TextLogic.unfinished(s))
        assertEquals(listOf("可以，但是今天不行"), TextLogic.joined(listOf("可以"), listOf("但是今天不行"))); assertEquals(listOf("I want tea"), TextLogic.joined(listOf("I want"), listOf("tea")))
        assertEquals(listOf("a"), TextLogic.joined(listOf("a"), emptyList())); assertEquals(listOf("a 15", "a 50"), TextLogic.joined(listOf("a"), listOf("15", "50")))
        assertEquals(2, TextLogic.choices(listOf("fifteen yuan", "fifty yuan")).size); assertEquals(2, TextLogic.choices(listOf("十五块", "五十块")).size)
        assertEquals(1, TextLogic.choices(listOf("fifteen yuan", "15 yuan")).size); assertEquals(1, TextLogic.choices(listOf("I want a restaurant", "I went to a restaurant")).size)
        for ((a, b) in listOf("twenty five" to "25", "three thirty" to "3 30", "two hundred and fifty" to "250", "一百二十八" to "128", "两千零五" to "2005", "三万五千" to "35000", "one more" to "one more", "一下" to "一下", "one thousand two hundred" to "1200", "eight one three" to "8 1 3")) assertEquals(b, TextLogic.spelled(a))
        assertTrue(TextLogic.sameFigures("fifteen yuan", "15元")); assertFalse(TextLogic.sameFigures("fifteen yuan", "50元")); assertTrue(TextLogic.sameFigures("room 0", "0号")); assertTrue(TextLogic.sameFigures("before 8:30", "八点半之前")); assertTrue(TextLogic.sameFigures("七点到十点", "7:00 to 10:00")); assertFalse(TextLogic.sameFigures("七点到十点", "7:00")); assertTrue(TextLogic.sameFigures("在三楼", "on the third floor"))
        assertEquals("I need a pharmacy I have a fever", TextLogic.heard("I need a pharmacy I have a favor")); assertEquals("Can I ask a favor", TextLogic.heard("Can I ask a favor"))
    }

    @Test fun simpleRequestsUseChineseWordOrder() {
        fun f(s: String) = TextLogic.frame(s)?.let { it.first.replace("{}", "<${it.second}>") }
        assertEquals("请问最近的<train station>在哪里？", f("Where is the nearest train station?")); assertEquals("请问<toilet>在哪里？", f("where's the comfort room"))
        assertEquals("请不要放<peanuts>。", f("No peanuts please.")); assertEquals("可以给我<bottle of water>吗？", f("Can I have a bottle of water, please?"))
        assertEquals("请带我去<airport>。", f("please take me to the airport")); assertEquals("我对<shrimp>过敏。", f("I'm allergic to shrimp."))
        for (s in listOf("Where is it?", "I want to go home", "Can I have the bill and pay by card?", "I want this", "Where is the bus that goes to the zoo?", "I can't eat before the test")) assertNull(s, f(s))
    }

    @Test fun numbersWrittenAsCharactersBecomeFigures() {
        assertEquals("酒店早餐时间7:00到10:00", TextLogic.countable("酒店早餐时间七点到十点")); assertEquals("8:30关门", TextLogic.countable("八点半关门")); assertEquals("一共128元", TextLogic.countable("一共一百二十八块"))
        for (t in listOf("一点也不辣", "十分好吃", "一起去", "一天", "10点击", "3块蛋糕")) assertEquals(t, TextLogic.countable(t))
    }

    @Test fun thingsAreWellFormed() {
        val t = java.io.File("src/main/assets/things.tsv").readLines().map { it.split('\t') }
        assertTrue(t.all { it.size == 2 && it[0] == it[0].lowercase() && it[1].isNotBlank() }); assertEquals(t.size, t.map { it[0] }.toSet().size)
        for (x in listOf("pharmacy", "toilet", "train station", "peanuts", "phone charger")) assertTrue(x, t.any { it[0] == x })
    }

    /** Every string up to 5 long, for verify/Numbers.lean to compare with its proven model. */
    @Test fun numbersForLean() {
        val all = generateSequence(listOf("")) { l -> l.flatMap { s -> "零一二五十百千万".map { s + it } } }.drop(1).take(5).flatten()
        val words = "one two twelve fifty hundred thousand and".split(' ')
        val en = generateSequence(listOf(listOf<String>())) { l -> l.flatMap { s -> words.map { s + it } } }.drop(1).take(4).flatten().map { it.joinToString(" ") }
        java.io.File("build/verify").apply { mkdirs() }.resolve("spelled.tsv").writeText((all + en).joinToString("\n") { "$it\t${TextLogic.spelled(it)}" })
    }

    @Test fun numbersAsPeopleSayThem() {
        for ((a, b) in listOf("一百二" to "120", "三百五" to "350", "一千二" to "1200", "三万五" to "35000", "一百零二" to "102", "一万零五十" to "10050", "五十五" to "55", "一百一十" to "110", "两百" to "200",
            "a hundred and fifty" to "150", "a hundred" to "100", "a thousand two hundred" to "1200", "a bus" to "a bus")) assertEquals(a, b, TextLogic.spelled(a))
        assertEquals("一共120元", TextLogic.countable("一共一百二十块")); assertEquals(2, TextLogic.choices(listOf("a hundred and fifty", "fifty")).size)
        assertTrue(TextLogic.decodeBatch("99999999999|x\n1|ok", 1) == mapOf(0 to "ok")); assertFalse(TextLogic.whole("[#99999999999]", 1)); assertEquals("{99999999999}", TextLogic.fill("{99999999999}", listOf("1")))
    }

    @Test fun faultsFoundByTheReview() {
        assertEquals("¥1,280 / 500 g", TextLogic.priceIn("¥1,280/斤")); assertEquals("¥1,280", TextLogic.priceIn("1,280元")); assertEquals("¥68 / g", TextLogic.priceIn("¥68/克")); assertEquals("¥68 / 100 g", TextLogic.priceIn("¥68/100克"))
        assertEquals("Call [#1]." to listOf("91234567"), TextLogic.hide("Call 91234567.")); assertFalse(TextLogic.isSensitive("91234567元")); assertFalse(TextLogic.isSensitive("91234567.50"))
        assertEquals(2, TextLogic.choices(listOf("No peanuts, add shrimp", "Add peanuts, no shrimp")).size); assertEquals(1, TextLogic.choices(listOf("I don't want the spicy one", "I dont want a spicy one")).size)
        assertFalse(TextLogic.sameFigures("15.05元", "15.5 yuan")); assertTrue(TextLogic.sameFigures("15.50元", "15.5 yuan")); assertTrue(TextLogic.sameFigures("1.2万", "12,000")); assertTrue(TextLogic.sameFigures("三点五公里", "3.5 km"))
        assertFalse(TextLogic.numbersKept("1万人", "10 people")); assertTrue(TextLogic.numbersKept("1万人", "10k people")); assertTrue(TextLogic.numbersKept("300万", "3 million")); assertFalse(TextLogic.numbersKept("3元 1万人", "3 yuan 10000k"))
        for ((a, b) in listOf("七点十五分" to "7:15", "七点十五" to "7:15", "八点零五" to "8:05", "八点五分" to "8:05", "三点五公里" to "3.5公里", "三点一四" to "3.14", "六点一刻" to "6:15", "十二点二十" to "12:20", "七点到十点" to "7:00到10:00", "一点半" to "1:30",
            "一百二" to "120", "三万五吧" to "35000吧", "便宜点，两百五。" to "便宜点，250。", "万一" to "万一", "千万不要" to "千万不要", "第一百" to "第一百", "一百零二" to "102")) assertEquals(a, b, TextLogic.countable(a))
        assertFalse(TextLogic.whole("[#01]", 1)); assertTrue(TextLogic.whole((1..12).joinToString { "[#$it]" }, 12))
        val m = TextLogic.merge(listOf(line(1, "没付款", 0, 0, 200, 40)), listOf(NodeBox(0, 0, 200, 40, false, "付款", "")), 1080, 2340); assertEquals("没付款", m[0].text)
        Task.clear(); Task.remember(Turn("x".repeat(194) + " 13812345678", "OK", listOf(Write("请打13812345678", "Call 13812345678")))); assertFalse("138" in Task.history[0]); assertTrue("TYPE 请打" in Task.history[0]); Task.clear()
    }

    @Test fun secondReviewersFaults() {
        assertFalse(TextLogic.numbersKept("8点开门", "Opens at 9:00"))
        assertTrue(TextLogic.numbersKept("15点开门", "Opens at 3 pm"))
        assertTrue(TextLogic.numbersKept("3点半", "3:30"))
        assertTrue(TextLogic.numbersKept("7:00到10:00", "from 7 to 10"))
        assertFalse(TextLogic.numbersKept("10折", "90% off"))
        assertFalse(TextLogic.sameFigures("10:10", "10:00"))
        assertFalse(TextLogic.sameFigures("fifteen cups", "五十杯"))
        assertTrue(TextLogic.sameFigures("fifteen cups", "十五杯"))
        assertTrue(TextLogic.sameFigures("very good", "十分好"))
        assertEquals("55000元", TextLogic.countable("五万五千元"))
        assertEquals("My passport number is [#1]", TextLogic.hide("My passport number is E12345678").first)
        assertTrue(TextLogic.sentences(" ").isEmpty())
        assertNull(TextLogic.frame("I want no peanuts"))
        assertFalse(Llm.allowedRelay("http://100.64.999.1/chat"))
        assertTrue(Llm.allowedRelay("http://100.64.9.1:8787/chat"))
    }

    private fun han(n: Int): String { val d = "零一二三四五六七八九"; return if (n < 10) "${d[n]}" else (if (n < 20) "" else "${d[n / 10]}") + "十" + (if (n % 10 == 0) "" else "${d[n % 10]}") }

    @Test fun aSavedTranslationIsOnlyUsedWhereItIsTrue() {
        fun t(zh: String, en: String) = TextLogic.templatize(TextLogic.template(zh).numbers, zh, en)
        assertNull(t("7:00出发", "Depart 7:00 AM")); assertNull(t("第2代", "2nd generation")); assertNull(t("1人", "1 person")); assertNotNull(t("已售300件", "300 sold"))
        assertFalse(TextLogic.mayPersist("网点电话021-55551234")); assertTrue(TextLogic.mayPersist("羽绒服女冬季加厚中长款白鸭绒外套"))
        assertTrue(TextLogic.inventsNumbers("立即支付", "Pay ¥999")); assertFalse(TextLogic.inventsNumbers("第一百货", "No. 100 Store"))
        for ((ocr, app) in listOf("付款" to "退款", "确认付款" to "确认收款", "左转" to "右转", "入口" to "出口")) assertEquals(ocr, TextLogic.merge(listOf(line(1, ocr, 0, 0, 200, 40)), listOf(NodeBox(0, 0, 200, 40, false, app, "")), 1080, 2340)[0].text)
        assertEquals("优惠券中心", TextLogic.merge(listOf(line(1, "优惠卷中心", 0, 0, 200, 40)), listOf(NodeBox(0, 0, 200, 40, false, "优惠券中心", "")), 1080, 2340)[0].text)
    }

    @Test fun questionsAndGoals() {
        for (s in listOf("Is this spicy", "what's the total", "How do I pay?", "Do I need a passport", "this one?", "Tell me about this")) assertTrue(s, TextLogic.isQuestion(s))
        for (s in listOf("order lunch", "Do the check in", "Have it delivered", "island ferry ticket", "buy a train ticket to Shanghai")) assertFalse(s, TextLogic.isQuestion(s))
    }

    @Test fun everyClockTime() {
        for (h in 0..23) for (m in 0..59) {
            val want = "$h:${"$m".padStart(2, '0')}"; val hour = if (h == 2) "两" else han(h)
            val said = if (m == 0) listOf("${hour}点") else if (m < 10) listOf("${hour}点零${han(m)}分", "${hour}点零${han(m)}", "${hour}点${han(m)}分") else listOf("${hour}点${han(m)}", "${hour}点${han(m)}分")
            for (s in said) { assertEquals(s, if (h == 1 && m == 0) "一点" else want, TextLogic.countable(s)); if (m > 0) { assertTrue(s, TextLogic.sameFigures(s, want)); assertFalse(s, TextLogic.sameFigures(s, "$h:${"${(m + 7) % 60}".padStart(2, '0')}")) } }
        }
    }

    @Test fun everyPrice() {
        for (y in 1..12000 step 7) for (c in listOf(0, 5, 50, 99)) {
            val plain = if (c == 0) "$y" else "$y.${"$c".padStart(2, '0')}"; val comma = plain.replace(Regex("^(\\d+)(\\d{3})(?!\\d)"), "$1,$2")
            for (p in setOf(plain, comma)) { assertEquals("¥$p", TextLogic.priceIn("¥$p")); assertEquals("¥$p / 500 g", TextLogic.priceIn("$p 元/斤")); assertTrue(TextLogic.sameFigures("$p 元", "$plain yuan")) }
            assertFalse(TextLogic.sameFigures("$plain 元", "${y + 1} yuan"))
        }
    }

    @Test fun mixedTextHasTheRightLanguage() {
        for (s in listOf("SIM卡", "WiFi密码", "请打开WeChat Pay")) assertTrue(s, TextLogic.isChinese(s))
        for (s in listOf("Go to 人民广场", "OK", "8:30", "Where is 南京东路?")) assertFalse(s, TextLogic.isChinese(s))
    }

    @Test fun figuresAndPassportsSurvive() {
        assertTrue(TextLogic.sameFigures("before 8:30, 1,200 yuan", "8点30分之前，1200元")); assertFalse(TextLogic.sameFigures("15 yuan", "50元")); assertTrue(TextLogic.sameFigures("no figures", "没有"))
        assertEquals("My passport is [#1]" to listOf("E12345678"), TextLogic.hide("My passport is E12345678"))
        assertEquals("[#1] and +call" to listOf("a.b@c.com"), TextLogic.hide("a.b@c.com and +call"))
        assertTrue(TextLogic.whole("x [#1] y [#2]", 2)); assertFalse(TextLogic.whole("x [#1] [#1]", 1)); assertFalse(TextLogic.whole("x", 1))
    }

    @Test fun foreignNumbersAndCodesAreHidden() {
        for (s in listOf("+65 9123 4567", "9123 4567", "+44 7700 900123", "your code is 482913")) assertTrue(s, TextLogic.isSensitive(s))
        for (s in listOf("¥1,234.50", "88888888元", "at 8:30 on 25 December", "2026-12-25", "G1234")) assertFalse(s, TextLogic.isSensitive(s))
        assertTrue(TextLogic.isChinese("去人民广场怎么走")); assertFalse(TextLogic.isChinese("Take me to 人民广场 please")); assertTrue(TextLogic.isChinese("我的Wi-Fi不能用"))
    }

    @Test fun readyMadeSentencesWinOverTranslation() {
        val p = java.io.File("src/main/assets/phrases.tsv").readLines().map { it.split('\t') }.onEach { assertEquals(3, it.size) }.map { Phrase(it[0], it[1], it[2]) }
        assertEquals("请帮我叫救护车。", TextLogic.phrase("please call an ambulance", p)?.zh)
        assertEquals("Where is the toilet?", TextLogic.phrase("洗手间在哪里", p)?.english)
        assertNull(TextLogic.phrase("no", p)); assertNull(TextLogic.phrase("ok", p)); assertNull(TextLogic.phrase("no peanuts", p)); assertNull(TextLogic.phrase("?", p))
        assertEquals(p.size, p.map { it.english }.toSet().size)
    }

    @Test fun pastedTextKeepsItsSentences() {
        assertEquals(listOf("您好！", "房费350.5元。", "明天8:30退房"), TextLogic.split("您好！房费350.5元。明天8:30退房"))
        assertEquals(listOf("It is 3.50.", "Can I pay at 8:30?", "Yes"), TextLogic.split(" It is 3.50.  Can I pay at 8:30? Yes")); assertTrue(TextLogic.split("  ").isEmpty())
    }

    @Test fun tallPicturesStayReadable() {
        assertEquals(1080 to 2340, TextLogic.fitPicture(1080, 2340)); assertEquals(1080 to 10000, TextLogic.fitPicture(1080, 10000))
        assertEquals(3200, TextLogic.fitPicture(9000, 12000).second)
        TextLogic.fitPicture(1440, 40000).let { assertTrue(it.first >= 500 && it.second <= 15000) }
        val b = TextLogic.bands(10000, 2000, 160)
        assertEquals(0, b.first().first); assertEquals(9999, b.last().last); assertTrue(b.zipWithNext().all { (x, y) -> x.last - y.first >= 300 })
        assertEquals(3, TextLogic.bands(2340, 2340 / 3 + 1, 58).size)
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

    /** Gemini's two listeners: only a "not" or a number is worth asking about, not how something is written. */
    @Test fun twoListeners() {
        for ((a, b) in listOf("八点半关门" to "8:30关门", "一共128款，您扫这就行。" to "一共 128 款, 您扫这儿就行。", "地铁站在三号口。" to "地铁站在 3 号口。", "没有了，今天卖完了，你要不要看看别的？" to "没有了, 今天卖完了, 你要不要看看别的?",
            "这个里面有花生, 你不能吃。" to "这个里面有花生，你不能吃", "Yes, but I can't eat peanuts." to "Yes, but I cannot eat peanuts.", "Can you give me a discount if I buy fifteen?" to "Can you give me a discount if I buy 15?"))
            assertEquals(a + b, 1, TextLogic.choices(listOf(a, b)).size)
        for ((a, b) in listOf("我想退款" to "我不想退款", "可以。" to "不可以。", "四十五块" to "十五块", "125元" to "12.5元", "五十五块" to "50", "I can eat pork." to "I can't eat pork.", "I am allergic. No pork." to "I am allergic."))
            assertEquals(a + b, 2, TextLogic.choices(listOf(a, b)).size)
    }
}
