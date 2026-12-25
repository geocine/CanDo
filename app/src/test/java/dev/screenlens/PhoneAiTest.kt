package dev.screenlens

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** What stands between a small AI's mistakes and the traveller. */
class PhoneAiTest {
    private fun rows(f: String) = File("src/main/assets/$f").readLines().map { it.split('\t') }
    private fun line(id: Int, zh: String, en: String? = null, tap: Boolean = false) =
        Line(id, zh, 0, id * 100, 200, id * 100 + 40, clickable = tap).apply { english = en; if (en != null) source = Source.GLOSSARY }

    @Test fun aLostNotIsNoticed() {
        for ((zh, en) in listOf("仅退款" to "No refunds", "这个不能退" to "You can return this", "不要辣" to "Spicy please", "别扫这个码" to "Scan this code", "我要买保险" to "I don't want the insurance",
            "请在北门停" to "Do not stop at the north gate", "您的票今天进不去" to "Your ticket is good for today", "我不同意退款" to "I agree to the refund", "该房型不可免费取消" to "Free cancellation for this room", "押金不能免" to "Deposit free")) assertFalse("$zh / $en", TextLogic.sameNot(zh, en))
        for ((zh, en) in listOf("仅退款" to "Refund only", "这个不能退" to "This can't be returned", "不好意思，卖完了" to "Sorry, it is sold out", "要不要换成别的？" to "Would you like another one?", "没问题" to "No problem", "我肚子不舒服" to "I have an upset stomach",
            "免押金" to "No deposit", "该房型不可免费取消" to "This room cannot be cancelled for free", "停车是不是免费的？" to "Is parking free?", "免费不收钱" to "Free of charge", "不含早餐，免费取消" to "Breakfast not included, free cancellation", "怎么那么不耐烦" to "Why so impatient?", "早不来，晚不来，偏偏这个时候来" to "Of all times, it had to be now", "已售罄" to "None left", "这个二维码是假的，别扫！" to "This QR code is fake, don't scan it!", "差不多十分钟" to "About ten minutes", "不客气" to "You're welcome", "不用等，马上就好" to "It's ready soon, you needn't wait")) assertTrue("$zh / $en", TextLogic.sameNot(zh, en))
    }

    @Test fun theNotCheckLeavesGoodTranslationsAlone() {
        val phrases = rows("phrases.tsv").filter { it.size == 3 }.map { it[2] to it[1] }; val words = rows("glossary.tsv").filter { it.size == 2 }.map { it[0] to it[1] }
        val bad = (phrases + words).filter { !TextLogic.sameNot(it.first, it.second) }
        assertTrue("${bad.size}: $bad", bad.size * 100 <= phrases.size + words.size)
    }

    private val hotel = listOf(line(1, "确认订单", "Confirm order"), line(3, "1月3日-1月5日 2晚 不可取消"), line(5, "取消险 ¥28 已选", tap = true), line(7, "返回", "Back", true), line(8, "立即支付", "Pay now", true))

    @Test fun answersAreReadAndBadButtonsAreNotPointedAt() {
        val a = TextLogic.phoneAnswer("Tap item 7 to go back.\n\n**TAP 7**", hotel)
        assertEquals(7, a.targetId); assertEquals("Tap “返回 (Back)” to go back.", a.text); assertNull(a.warning)
        val pay = TextLogic.phoneAnswer("Pay to finish.\nTAP 8", hotel)
        assertNull(pay.targetId); assertNotNull(pay.warning)
        assertNull(TextLogic.phoneAnswer("I cannot tell from this screen.\nTAP 0", hotel).targetId)
        assertNull(TextLogic.phoneAnswer("Use it.\nTAP 99", hotel).targetId)
        assertTrue(TextLogic.phoneAnswer("TAP 7", hotel).text.contains("Back"))
        assertTrue(TextLogic.phoneAnswer("", hotel).text.isNotEmpty())
    }

    @Test fun anOkUnderSomethingRiskyIsRisky() {
        assertTrue(TextLogic.risky(line(9, "确定"), listOf(line(1, "注销账号后无法恢复"), line(9, "确定"))))
        assertTrue(TextLogic.risky(line(9, "同意并继续"), listOf(line(1, "开通免密支付"), line(9, "同意并继续"))))
        assertFalse(TextLogic.risky(line(9, "确定"), listOf(line(1, "选择城市"), line(9, "确定"))))
        assertFalse(TextLogic.risky(line(9, "暂不需要，继续播放"), listOf(line(1, "立即开通"), line(9, "暂不需要，继续播放"))))
    }

    @Test fun theScreenFitsAndKeepsWhatWasCircled() {
        val many = (1..400).map { line(it, "这是第${it}行的文字内容") }
        val s = TextLogic.phoneScreen(many, listOf(390))
        assertTrue(s.length <= 1900); assertTrue(s.lines().any { it.startsWith("390 ") })
        assertEquals("1 确认订单 = Confirm order", TextLogic.phoneScreen(hotel, emptyList()).lines().first())
        assertTrue(TextLogic.phoneScreen(listOf(line(1, "退款", "Refund").apply { source = Source.DEVICE }), emptyList()).endsWith("退款")) // a rough translation would mislead it
    }

    @Test fun scamsAreNoticedWithoutTheInternet() {
        assertTrue(TextLogic.fishy(listOf("THEM: 我是客服，您的账户异常，请把验证码发给我"), ""))
        assertFalse(TextLogic.fishy(listOf("ME: 验证码是什么", "THEM: 您好，您的外卖到楼下了"), ""))
    }
}
