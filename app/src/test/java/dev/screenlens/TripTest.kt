package dev.screenlens

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class TripTest {
    private fun e(id: Long, app: String, title: String, body: String) = Seen(id, id * 1000, app, title, body)
    private val all = listOf(
        e(1, "Ctrip", "Hotels in Shanghai", "全季酒店 = Ji Hotel\n含早餐 = Breakfast included\n¥428 = ¥428"),
        e(2, "Dianping", "Hotpot", "海底捞火锅 = Haidilao hot pot\n人均¥120 = ¥120 per person"),
        e(3, "Ctrip", "Hotels in Shanghai", "汉庭酒店 = Hanting Hotel\n¥259 = ¥259"),
    )

    @Test fun aMiniProgramIsNotAChat() {
        val shop = "com.tencent.mm.plugin.appbrand.ui.AppBrandUI"
        assertTrue(TripLogic.mini(shop, false)); assertTrue(TripLogic.mini("com.tencent.mm.ui.widget.dialog.x", true)); assertTrue(TripLogic.mini("android.app.Dialog", true))
        for (chat in listOf("com.tencent.mm.ui.LauncherUI", "com.tencent.mm.ui.chatting.ChattingUI", "com.tencent.mm.plugin.sns.ui.SnsTimeLineUI")) assertFalse(TripLogic.mini(chat, true))
        assertFalse(TripLogic.mini("android.widget.FrameLayout", false))
    }

    @Test fun findsWhatWasSeen() {
        assertEquals(1L, TripLogic.search(all, "Which hotel had breakfast?").first().id)
        assertEquals(2L, TripLogic.search(all, "how much was the hot pot place").first().id)
        assertEquals(2L, TripLogic.search(all, "火锅").first().id)
        assertEquals(listOf(3L, 1L), TripLogic.search(all, "hotels").map { it.id })
        assertTrue(TripLogic.search(all, "What did I look at today?").isEmpty())
    }

    @Test fun knowsWhichDays() {
        val friday = LocalDate.of(2026, 12, 25)
        fun d(q: String) = TripLogic.days(q, friday)
        assertEquals(friday..friday, d("What did I look at today?")); assertEquals(LocalDate.of(2026, 12, 24), d("the bar from last night")!!.start)
        assertEquals(LocalDate.of(2026, 12, 23), d("two days ago")!!.start); assertEquals(LocalDate.of(2026, 12, 21), d("the shop on Monday")!!.start)
        assertEquals(LocalDate.of(2026, 12, 18), d("on friday")!!.start); assertNull(d("Which hotel had breakfast?")); assertNull(d("Friday market"))
    }

    @Test fun oneEntryForAScrolledPage() {
        assertEquals("a\nb\nc\nd\ne", TripLogic.merge("a\nb\nc", "b\nc\nd\ne")); assertNull(TripLogic.merge("a\nb\nc", "c\nx\ny")); assertNull(TripLogic.merge("a", "z"))
    }

    @Test fun sendsOnlyTheLinesThatMatter() {
        val long = (1..200).joinToString("\n") { if (it == 150) "含早餐 = Breakfast included" else "第${it}行 = row $it" }
        val c = TripLogic.clip(long, "breakfast", 300)
        assertTrue(c.length <= 300); assertTrue("Breakfast" in c); assertTrue("row 151" in c)
    }

    @Test fun writesWhatWasSeen() {
        fun l(zh: String, en: String?, top: Int, high: Int) = Line(1, zh, 0, top, 90, top + high, english = en)
        val b = TripLogic.body(listOf(l("电话13812345678", "Phone 13812345678", 0, 20), l("¥38", null, 50, 20)))
        assertEquals("电话13812345678 = Phone 13812345678\n¥38", b)
        assertEquals("Big shop", TripLogic.title(listOf(l("小字", "Small", 0, 10), l("大商店", "Big shop", 40, 40), l("结算按钮", "Pay", 900, 60))))
        assertEquals(listOf(3L, 12L), TripLogic.ids("OPEN #3 #12"))
    }

    @Test fun aFullEntryLosesNothingAndClocksAddNothing() {
        val page = (1..140).joinToString("\n") { "第${it}行 = Line $it" }
        assertNull(TripLogic.merge(page, "第1行 = Line 1\n第2行 = Line 2\n第3行 = Line 3\n" + (1..20).joinToString("\n") { "新$it = New $it" }))
        assertEquals("甲\n乙\n剩 02:13:31", TripLogic.merge("甲\n乙\n剩 02:13:31", "甲\n乙\n剩 02:13:30"))
        assertTrue(TripLogic.merge("甲\n乙\n¥38", "甲\n乙\n¥40")!!.contains("¥40"))
    }
}
