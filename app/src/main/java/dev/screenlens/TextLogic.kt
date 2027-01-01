package dev.screenlens

import org.json.JSONObject

/** One piece of on-screen text (or a labelled icon). Coordinates are bitmap pixels. */
data class Line(
    val id: Int,
    val text: String,
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val clickable: Boolean = false,
    val state: String = "",
    var english: String? = null,
    var source: Source = Source.NONE,
    var background: Int = -1,
    /** The button around the text, when the app tells us where it is. */
    val button: NodeBox? = null,
    /** A whole chat message, and whose. Its English may take several rows. */
    val side: Side = Side.NONE,
    /** How high one row of it is. */
    val row: Int = 0,
) {
    /** How far the reader dragged the label away, in bitmap pixels. */
    var moveX = 0f
    var moveY = 0f
    val cx get() = (left + right) / 2f
    val cy get() = (top + bottom) / 2f
}

enum class Side { NONE, THEM, ME, NOTE }

enum class Source { NONE, GLOSSARY, CACHE, DEVICE, AI }

data class Template(val key: String, val numbers: List<String>)

data class Answer(val text: String, val targetId: Int?, val warning: String?, val needsImage: Boolean, val labels: Map<Int, String> = emptyMap(), val write: List<Write> = emptyList())

/** Chinese the reader can copy into the app they are in, and what it means. */
data class Write(val zh: String, val en: String)
/** One question and its answer, as it was shown. */
class Turn(val question: String, val answer: String, val write: List<Write>)

/** A node from the accessibility tree, reduced to what we use. */
data class NodeBox(
    val left: Int, val top: Int, val right: Int, val bottom: Int,
    val clickable: Boolean, val label: String, val state: String,
) {
    val area get() = (right - left).toLong() * (bottom - top)
    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
}

/** One line of a menu. [price] is copied from the photo, never written by the AI. */
data class Dish(
    val id: Int, val zh: String, val english: String?, val price: String?, val mark: String?,
    val spicy: Int? = null, val about: String? = null,
)

data class Phrase(val group: String, val english: String, val zh: String)

/** Something to send, with what it means so the reader can check it first. */
data class Draft(val zh: String, val english: String)

data class Drafts(val said: String?, val warning: String?, val replies: List<Draft>, val chat: Map<Int, String> = emptyMap())

data class Glyph(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

/** Pure functions only, so all of this is unit-testable off the phone. */
object TextLogic {
    private val number = Regex("""\d+(?:[.,:]\d+)*""")
    private val sensitive = listOf(
        Regex("""[\w.+-]+@[\w-]+\.[\w.]+"""),
        Regex("""(?<!\d)\d{17}[\dXx](?!\d)"""),            // PRC ID card
        Regex("""(?<!\d)(?:\d[ -]?){13,19}(?!\d)"""),       // bank card
        Regex("""(?<!\d)(?:\+?86[ -]?)?1\d{2}[ -]?\d{4}[ -]?\d{4}(?!\d)"""), // mobile
        Regex("""\+\d{1,3}[ -]?(?:\d[ -]?){6,12}\d(?!\d)"""), // any country
        Regex("""(?<![\d¥￥$.,])[3689]\d{3}[ -]?\d{4}(?!\d|[.,]\d|\s?[元块])"""), // Singapore and Hong Kong
        Regex("""(?i)\b(?:code|otp|pin|password)\b\D{0,12}\d{4,8}"""),
        Regex("""(?i)(?:护照|证件|passport)\D{0,20}?[A-Z]{0,2}\d{6,9}"""),
        Regex("""(?:验证码|校验码|动态码|密码)\D{0,6}\d{4,8}"""),  // one-time codes
    )

    fun hasHan(s: String) = s.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }

    fun clean(s: String) = s.trim().replace(Regex("""\s+"""), " ")

    fun isSensitive(s: String) = sensitive.any { it.containsMatchIn(s) }

    fun mask(s: String) = sensitive.fold(s) { acc, r -> r.replace(acc, "[hidden]") }

    /** "已售300件" -> "已售{0}件" + [300], so a changed count still hits the cache. */
    fun template(s: String): Template {
        val nums = mutableListOf<String>()
        val key = number.replace(s) { nums += it.value; "{${nums.size - 1}}" }
        return Template(key, nums)
    }

    fun fill(template: String, numbers: List<String>) =
        Regex("""\{(\d+)\}""").replace(template) { it.groupValues[1].toIntOrNull()?.let(numbers::getOrNull) ?: it.value }

    /**
     * Turns a translation into a reusable template, or null when that would be unsafe: a number was
     * converted (8折 -> 20% off, 3万 -> 30,000), dropped, or appears twice.
     */
    fun templatize(numbers: List<String>, source: String, english: String): String? {
        if (numbers.isEmpty()) return english
        if (source.any { it in "折万亿点半成" } || numbers.toSet().size != numbers.size) return null
        val found = number.findAll(english).map { it.value }.toList()
        if (found.sorted() != numbers.sorted()) return null
        // "Depart 7:00 AM", "2nd" and "1 person" are only right for these numbers.
        if (Regex("(?i)\\b(?:[ap]\\.?m\\b|noon|midnight|morning|afternoon|evening|night)|\\d(?:st|nd|rd|th|[ap]m)\\b").containsMatchIn(english) || numbers.any { it == "1" }) return null
        return number.replace(english) { "{${numbers.indexOf(it.value)}}" }
    }

    /** Chinese has no spaces inside a phrase, so a space separates facts: "¥22 8折", "营业中  约35分钟". */
    fun segments(s: String) = s.split(Regex("""[\s|｜·]+""")).filter { it.isNotEmpty() }

    /** An amount in the English that the Chinese does not have in any form. */
    fun inventsNumbers(source: String, english: String) = english.any { it.isDigit() } && source.none { it.isDigit() || it in "零〇一二两三四五六七八九十百千万亿半" }

    /** False when a translation lost or changed a number, such as a price. 8折 must come back as 20, 1.2万 as 12k or 12,000. */
    fun numbersKept(source: String, english: String): Boolean {
        val plain = english.replace(Regex("(?<=\\d),(?=\\d{3})"), "")
        val have = number.findAll(plain).map { it.value.replace(",", "") }.toSet()
        // 12k and 1.2 million state 12000 and 1200000; a bare 12 does not.
        fun scaled(n: String, unit: String) = Regex("(?<![\\d.])" + Regex.escape(n) + "\\s*(?:$unit)\\b", RegexOption.IGNORE_CASE).containsMatchIn(plain)
        return number.findAll(source).all { m ->
            val n = m.value.replace(",", "")
            val v = n.toDoubleOrNull()
            when (source.drop(m.range.last + 1).trimStart().firstOrNull()) {
                '折' -> v != null && (if (fullPrice(v)) !plain.contains("% off") else trim(100 - paid(v)) in have)
                '万', '亿' -> v != null && (v * if (source[source.indexOfAny(charArrayOf('万', '亿'), m.range.last)] == '万') 1e4 else 1e8)
                    .let { x -> listOf(1.0 to "", 1e3 to "k|thousand", 1e6 to "m|million", 1e9 to "b|billion").any { (by, unit) ->
                        java.math.BigDecimal(x / by).setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().let { if (unit.isEmpty()) it in have && !scaled(it, "k|m|b|thousand|million|billion") else scaled(it, unit) } } }
                '点' -> have.any { it == n || it.startsWith("$n:") || (v ?: 0.0) > 12 && (it == trim(v!! - 12) || it.startsWith(trim(v - 12) + ":")) } // 3点半 is 3:30, 15点 is 3 pm
                '成' -> true
                else -> n in have || n.endsWith(":00") && n.dropLast(3) in have
            }
        }
    }

    /** 8折 and 85折 both state the share you pay: 80% and 85%. */
    private fun paid(n: Double) = if (n < 10) n * 10 else n
    private fun fullPrice(n: Double) = n == 10.0 || n == 100.0

    private val spends = Regex("支付|付款|免密|扣款|自动续费|连续包|开通|订阅|充值|转账|提交订单|确认下单|立即购买|立即抢购")

    /** Labels that move money or start a subscription, whatever the AI says about them. */
    fun spendsMoney(s: String) = spends.containsMatchIn(s)

    // ---- the AI on the phone: small, so what it says is checked more --------------------------------

    private val risky = Regex("删除|注销|授权|确认收货|确认送达|取消订单|取消预订|清空|认证|解除|解绑|借款|贷款|分期|验证码|密码|免押|不可退|不可取消")
    private val vague = Regex("^(?:我?已?(?:阅读并)?(?:确认|确定|同意|继续|下一步|好的?|知道了|是|允许)(?:并继续)?)+$")

    /** Not a button to point somebody at on the word of a small AI: it pays, gives something away, or only says OK to one that does. */
    fun risky(l: Line, all: List<Line>): Boolean {
        fun bad(s: String) = spendsMoney(s) || risky.containsMatchIn(s)
        return bad(l.text) || vague.matches(l.text.replace(" ", "")) && all.any { bad(it.text) }
    }

    /** The screen in few words: what was circled and what stands near it first, with our own English where that can be trusted. Nothing is hidden, as it stays on the phone. */
    fun phoneScreen(lines: List<Line>, selected: List<Int>, most: Int = 1800): String {
        val at = lines.filter { it.id in selected }
        val order = if (at.isEmpty()) lines else lines.sortedBy { l -> at.minOf { kotlin.math.abs(it.cy - l.cy) } }
        val out = mutableListOf<Pair<Int, String>>(); var size = 0
        for (l in order) {
            if (l.text.isBlank() || l.state.startsWith("icon")) continue
            val row = "${l.id}${if (l.clickable) "*" else ""} ${l.text}" + if (hasHan(l.text) && l.english != null && l.source in setOf(Source.GLOSSARY, Source.CACHE, Source.AI)) " = ${l.english}" else ""
            if (size + row.length > most) break
            size += row.length + 1; out += l.id to row
        }
        return out.sortedBy { it.first }.joinToString("\n") { it.second }
    }

    /** Its answer ends in a line like TAP 5. */
    fun phoneAnswer(reply: String, lines: List<Line>): Answer {
        val tap = Regex("(?im)^\\W*TAP\\W*(\\d+).*$")
        val id = tap.findAll(reply).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
        val target = lines.firstOrNull { it.id == id && it.state != "disabled" }
        fun name(l: Line) = l.english?.takeIf { it != l.text }?.let { "${l.text} ($it)" } ?: l.text
        val said = Regex("(?i)\\b(?:item|option|number|id) #?(\\d+)\\b").replace(tap.replace(reply, "").trim().replace("**", "")) { m -> lines.firstOrNull { it.id == m.groupValues[1].toInt() }?.let { "“${name(it)}”" } ?: m.value }
        val risk = target != null && risky(target, lines)
        val text = said.ifEmpty { if (target != null) "The item for that is ${name(target)}." else "It could not tell from this screen." }
        return Answer(text, target?.id?.takeIf { !risk }, if (risk) "This may spend money, share your data or be hard to undo. Read it yourself before you tap." else null, false)
    }

    private val notNot = Regex("早不.{1,3}?晚不.{1,3}?|不好意思|对不起|不错|不客气|不用谢|差不多|没关系|没事|没问题|了不起|不过|不仅|不但|不同(?!意)|不舒服|不少|不久|不管|无论|(.)[不没]\\1|有没有|别人|别的|特别|分别|级别|区别|性别|类别|识别|无线|无锡|未来|不锈")
    private val zhNot = Regex("[不没沒別别勿未]|无法|无需|无效|禁止")
    private val zhMaybe = Regex("[不没沒別别勿未无無免禁非拒除空光完满难少缺]|停[止用运售]|错误|售罄|仅限|只")
    private val enNot = Regex("\\b(?:not|never|cannot|nothing|none|without|no)\\b|n['’]t\\b", RegexOption.IGNORE_CASE)
    private val enMaybe = Regex("\\b(?:not|never|cannot|nothing|nobody|none|neither|nor|without|no|un\\w+|im(?:patient|possible|proper|polite|perfect)\\w*|in(?:valid|correct|complete|sufficient|active)|non\\w*|free|refus\\w+|stop\\w*|avoid|forbid\\w*|prohibit\\w*|ban\\w*|sold|out|only|less|fail\\w*|los[et]\\w*|miss\\w*|closed|expire\\w*|wrong|few\\w*|hard\\w*|before|until|yet|too|except|instead|skip|leave|pending|later|die\\w*|away|off|sorry|rather|another|otherwise|waive\\w*|zero|disabl\\w*|declin\\w*|reject\\w*|den(?:y|ied)|keep|don|beyond)\\b|n['’]t\\b", RegexOption.IGNORE_CASE)

    private val notFree = Regex("(?:(?<!免费)[不没]|无法)[^，。,；;！!？?\\s]{0,4}免")
    private val free = Regex("\\bfree\\b", RegexOption.IGNORE_CASE)

    /** False when one side plainly says "not" and the other says nothing of the kind: 仅退款 is not "No refunds". */
    fun sameNot(a: String, b: String): Boolean {
        val (zh, en) = if (hasHan(a)) a to b else b to a
        val rest = notNot.replace(zh, " ")
        if (notFree.containsMatchIn(rest) && !enMaybe.containsMatchIn(free.replace(en, " "))) return false // 不可免费取消 is not "Free cancellation"
        return !(zhNot.containsMatchIn(rest) && !enMaybe.containsMatchIn(en)) && !(enNot.containsMatchIn(en.replace(Regex("(?i)no\\.? ?\\d+|no problem|no worries|why not|don['’]t worry"), " ")) && !zhMaybe.containsMatchIn(zh))
    }

    private val fishing = Regex("验证码|校验码|密码|转账|汇款|身份证|银行卡号|下载.{0,6}(?:APP|app|软件|应用)|共享屏幕|屏幕共享|安全账户|账户异常|解冻|保证金|刷单")
    /** They want something a stranger should not get. For when no AI is there to notice. */
    fun fishy(chat: List<String>, about: String) = fishing.containsMatchIn(about) || chat.any { it.startsWith("THEM") && fishing.containsMatchIn(it) }

    /** Offline translation writes "1, 204". */
    fun tidy(english: String) = english.replace(Regex("""(\d), (\d{3})(?!\d)"""), "$1,$2").replace("¥ ", "¥")

    /** "满族2%（第2名）" -> 满族 | 2 | %（ | 第 | 2 | 名 | ）, with 1.2万 and 8折 kept whole. */
    fun pieces(s: String): List<String> = Regex("""\d[\d.,:]*\d[折万亿]?\+?|\d[折万亿]?\+?|[\u3400-\u9fff]+|[^\d\u3400-\u9fff]+""").findAll(s).map { it.value }.toList()

    fun overlaps(a: Line, b: Line): Boolean {
        val w = minOf(a.right, b.right) - maxOf(a.left, b.left); val h = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        return w > 0 && h > minOf(a.bottom - a.top, b.bottom - b.top) / 4
    }

    /** Things machine translation reliably gets wrong. */
    fun rule(s: String): String? {
        if (price.replace(s, "").isBlank()) priceIn(s)?.let { return it } // 斤 is 500 g; offline translation says kg
        Regex("""^(\d+(?:\.\d+)?)折(起)?$""").find(s)?.let {
            val n = it.groupValues[1].toDouble()
            if (fullPrice(n)) return "Full price"
            val pay = paid(n)
            if (pay > 0 && pay < 100) return if (it.groupValues[2].isEmpty()) "${trim(100 - pay)}% off" else "Up to ${trim(100 - pay)}% off"
        }
        Regex("""^(\d[\d,]*(?:\.\d+)?)(万|亿)(\+)?$""").find(s)?.let {
            val n = it.groupValues[1].replace(",", "").toDouble()
            val v = if (it.groupValues[2] == "万") n / 100 else n / 10
            val unit = if (it.groupValues[2] == "万") "M" else "B"
            val small = it.groupValues[2] == "万" && n < 100
            return (if (small) "${trim(n * 10)}k" else "${trim(v)}$unit") + it.groupValues[3]
        }
        return null
    }

    private fun trim(d: Double) = (Math.round(d * 100) / 100.0).toString().removeSuffix(".0")

    /** Labels, names of goods and headlines are worth keeping; long messages and anything personal are not. */
    fun mayPersist(s: String) = s.length <= 40 && !Regex("(?:\\d[ -]?){7,}").containsMatchIn(s) && !isSensitive(s)

    /**
     * Rebuilds spaces that OCR drops, and splits a row of separate buttons that it joins. Without this
     * "¥22 8折" reads as ¥228. Digits are judged by the distance between centres, since a 1 is thin.
     */
    fun split(glyphs: List<Glyph>, h: Int): List<Pair<String, List<Glyph>>> {
        val out = mutableListOf<Pair<StringBuilder, MutableList<Glyph>>>()
        var prev: Glyph? = null
        for (g in glyphs) {
            val p = prev
            prev = g
            if (p == null || g.left - p.right > h * .9f) { out += StringBuilder(g.text) to mutableListOf(g); continue }
            val digits = p.text.last().isDigit() && g.text.first().isDigit()
            val gap = if (digits) (g.left + g.right - p.left - p.right) / 2f > h * .74f && g.left - p.right > h * .2f else g.left - p.right > h * .29f
            if (gap) out.last().first.append(' ')
            out.last().first.append(g.text)
            out.last().second += g
        }
        return out.map { it.first.toString() to it.second }
    }

    /** 8折, 3万: the number itself changes in English, so offline translation is not trusted with it. */
    fun convertsNumbers(s: String) = Regex("""\d\s*[折万亿]""").containsMatchIn(s)

    /** Adds what OCR cannot see: tappability, selected/disabled state, exact text, and labelled icons. */
    fun merge(ocr: List<Line>, nodes: List<NodeBox>, w: Int, h: Int, visible: (NodeBox) -> Boolean = { false }): List<Line> {
        val screen = w.toLong() * h
        val sorted = nodes.filter { it.area > 0 }.sortedBy { it.area }
        // A lone character the app does not have is usually an icon: a little house reads as 白.
        val known = nodes.filter { hasHan(it.label) }.takeIf { it.size >= 5 }?.joinToString("") { it.label }
        val out = ocr.filterNot { it.text.length == 1 && hasHan(it.text) && known != null && it.text !in known }.map { l ->
            val over = sorted.filter { it.contains(l.cx, l.cy) }
            val exact = over.firstOrNull { sameText(it.label, l.text) }
            l.copy(
                text = exact?.label?.let(::clean) ?: l.text,
                clickable = over.any { it.clickable && it.area < screen * 35 / 100 },
                button = over.firstOrNull { it.clickable && it.area < screen / 10 },
                state = over.firstOrNull { it.state.isNotEmpty() && it.area < screen / 10 }?.state ?: "",
            )
        }.toMutableList()
        // OCR sometimes skips a whole line. The app's own text fills the gap where something is really drawn.
        for (n in sorted) {
            if (!hasHan(n.label) || n.label.length > 40 || n.area > screen / 12 || n.bottom - n.top > h / 10) continue
            if (n.right - n.left < (n.bottom - n.top) * n.label.length * .55f) continue // too narrow for its words: an icon's name
            if (out.any { it.left < n.right && it.right > n.left && minOf(it.bottom, n.bottom) - maxOf(it.top, n.top) > (it.bottom - it.top) / 4 } || !visible(n)) continue
            val button = sorted.firstOrNull { it.clickable && it.area < screen / 10 && it.contains((n.left + n.right) / 2f, (n.top + n.bottom) / 2f) }
            // Assume text of a usual size, starting at the left; the box itself is often the full width.
            val size = minOf((n.bottom - n.top) * 7 / 10, w / 18)
            val pad = (n.bottom - n.top - size) / 2
            val right = if (button != null) n.right else minOf(n.right, n.left + pad + size * n.label.length)
            out += Line(out.size + 1, clean(n.label), n.left, n.top + pad, right, n.bottom - pad, button != null, n.state, button = button)
        }
        var unnamed = 0
        for (n in sorted) {
            if (!n.clickable || n.label.length > 60 || n.area > screen / if (n.label.isBlank()) 50 else 10) continue
            if (out.any { n.contains(it.cx, it.cy) }) continue
            if (n.label.isBlank() && (n.right - n.left < 12 || n.bottom - n.top < 12 || unnamed++ >= 15)) continue
            out += Line(out.size + 1, clean(n.label).ifEmpty { "?" }, n.left, n.top, n.right, n.bottom, true, listOf("icon", n.state).filter { it.isNotEmpty() }.joinToString(" "))
        }
        return readingOrder(out).mapIndexed { i, l -> l.copy(id = i + 1) }
    }

    private val price = Regex("""(?:[¥￥]\s*\d+(?:,\d{3})*(?:\.\d+)?|\d+(?:,\d{3})*(?:\.\d+)?\s*元)(?:\s*[/／每]\s*\d*\s*[份斤例位只个串碗杯两克g盘瓶条打盅笼]+)?|时价""")
    private val bare = Regex("""^\d{1,4}(?:\.\d{1,2})?(?:\s*[/／]\s*[份斤例位只个串碗杯两盘瓶条打盅笼])?$""")
    private val units = mapOf('份' to "portion", '斤' to "500 g", '例' to "serving", '位' to "person", '只' to "whole", '个' to "piece", '串' to "skewer",
        '碗' to "bowl", '杯' to "cup", '两' to "50 g", '克' to "g", 'g' to "g", '盘' to "plate", '瓶' to "bottle", '条' to "piece", '打' to "dozen", '盅' to "pot", '笼' to "basket")
    private val marks = listOf("店长推荐" to "Manager's pick", "招牌" to "Signature dish", "必点" to "Must-order", "必吃" to "Must-eat", "热销" to "Advertised as a bestseller",
        "热卖" to "Advertised as a bestseller", "爆款" to "Advertised as a hit", "人气" to "Advertised as popular", "推荐" to "Recommended", "特色" to "House special")

    /** Every price in the text, in English: "¥38/份" -> "¥38 / portion". Null when there is none. */
    fun priceIn(s: String): String? {
        val t = s.trim()
        val found = if (bare.matches(t)) listOf("¥$t") else price.findAll(t).map { it.value }.toList()
        if (found.isEmpty()) return null
        return found.joinToString("  ") { p ->
            if (p == "时价") return@joinToString "Market price, ask"
            val n = number.find(p)!!.value
            val per = Regex("[/／每]\\s*(\\d+)").find(p)?.groupValues?.get(1)?.let { "$it " }.orEmpty() // ¥68/100克
            "¥$n" + (p.lastOrNull { it in units }?.let { " / $per${units[it]}" } ?: "")
        }
    }

    fun markIn(s: String) = marks.firstOrNull { it.first in s }?.second

    /** 招牌热菜, 主食酒水: a section title is made only of these characters. */
    private fun heading(s: String) = s.all { it in "招牌特色热凉冷荤素菜主食酒水汤类饮料小吃甜品点心系列推荐本店" }

    /**
     * Menu lines with their price: written in the line, to the right in the same row with no other dish between, or right
     * below. Anything less certain has no price; the traveller is told to check.
     */
    fun dishes(lines: List<Line>, tilt: Float = 0f): List<Dish> {
        fun y(l: Line) = l.cy - l.cx * tilt // where the line would be on a straight photo
        fun name(l: Line) = clean(price.replace(l.text, " ").replace(Regex("""[.·…]{2,}|[|｜]"""), " ").trim(' ', '.', '·', '…', '-', '—'))
        fun onlyMark(l: Line) = marks.any { (zh, _) -> name(l).let { it == zh || it == zh + "菜" || (it.contains(zh) && it.length <= zh.length + 1) } }
        val names = lines.filter { hasHan(name(it)) && name(it).length in 1..24 && !onlyMark(it) && !heading(name(it)) }
        val tags = lines.filter { priceIn(it.text) != null && it !in names }
        val used = mutableSetOf<Int>()
        val priced = names.associate { n ->
            val height = n.bottom - n.top
            val row = tags.filter { t -> t.left >= n.right - height / 2 && kotlin.math.abs(y(t) - y(n)) < height * .6f }.sortedBy { it.left }
                .filter { t -> names.none { o -> o !== n && o.left >= n.right - height / 2 && o.right <= t.left + height / 2 && kotlin.math.abs(y(o) - y(n)) < height * .6f } }
                .let { r -> r.take(1) + r.drop(1).zip(r).takeWhile { (b, a) -> b.left - a.right < height * 4 }.map { it.first } } // 大/小 price columns
            val below = if (row.isNotEmpty()) emptyList() else tags.filter { t -> t.top >= n.cy && t.top - n.bottom < height * 1.2f && t.left < n.right && t.right > n.left }.take(1)
            n.id to (priceIn(n.text) ?: (row + below).filter { used.add(it.id) }.joinToString("  ") { priceIn(it.text)!! }.ifEmpty { null })
        }
        return names.map { n ->
            val height = n.bottom - n.top
            val near = lines.firstOrNull { m -> onlyMark(m) && kotlin.math.abs(y(m) - y(n)) < height * 1.3f && m.right > n.left - height * 3 && m.left < n.right + height * 3 &&
                names.minByOrNull { kotlin.math.abs(y(it) - y(m)) * 2 + maxOf(0, it.left - m.right, m.left - it.right) } === n }
            Dish(n.id, name(n), n.english?.takeIf { it != n.text }?.let { e -> Regex("""\s*¥\s*\d.*$""").replace(e, "") }?.ifBlank { null }, priced[n.id], markIn(n.text) ?: near?.let { markIn(it.text) })
        }
    }

    /**
     * Rows of id|Chinese|English|price ids|spicy|about|mark. Prices are the photo's own text. The layout decides which one
     * belongs to a dish; a price only the AI matched, or where the two disagree, is marked to be checked.
     */
    fun decodeMenu(reply: String, lines: List<Line>, tilt: Float = 0f): List<Dish> {
        val byId = lines.associateBy { it.id }
        val local = dishes(lines, tilt).associateBy { it.id }
        return reply.lines().mapNotNull { row ->
            val p = row.split('|').map { it.trim() }
            val l = p.getOrNull(0)?.toIntOrNull()?.let { byId[it] } ?: return@mapNotNull null
            if (p.size < 6 || p[2].isEmpty() || !hasHan(p[1])) return@mapNotNull null
            val prices = p[3].split(',').mapNotNull { it.trim().toIntOrNull() }.mapNotNull { byId[it] }.mapNotNull { priceIn(it.text) }.distinct()
            val mine = local[l.id]?.price; val ai = prices.joinToString("  ")
            val shown = when { mine != null && (ai.isEmpty() || ai == mine) -> mine; mine == null && ai.isEmpty() -> null; else -> (mine ?: ai) + " ?" }
            // A mark must at least partly be readable in the photo next to the dish.
            val mark = local[l.id]?.mark ?: p.getOrNull(6)?.takeIf { m -> m.length >= 2 && lines.any { o -> kotlin.math.abs(o.cy - l.cy) < (l.bottom - l.top) * 1.3f && o.left < l.right + (l.bottom - l.top) * 3 && o.right > l.left && m.count { it in o.text } * 2 >= m.length } }?.let(::markIn)
            Dish(l.id, p[1], p[2], shown, mark, p[4].toIntOrNull()?.takeIf { it in 0..3 }, p[5].ifEmpty { null })
        }.distinctBy { it.id }
    }

    /** Top to bottom, then left to right. OCR order is arbitrary, and neighbours tell the model what a repeated button belongs to. */
    fun readingOrder(lines: List<Line>): List<Line> {
        val rows = mutableListOf<MutableList<Line>>()
        for (l in lines.sortedBy { it.cy }) {
            val row = rows.lastOrNull()
            if (row != null && l.cy < row[0].bottom && l.cy > row[0].top) row += l else rows += mutableListOf(l)
        }
        return rows.flatMap { r -> r.sortedBy { it.left } }
    }

    /** "少冰半糖" -> 少冰 + 半糖, but only when known words cover all of it. */
    fun compound(s: String, known: Map<String, String>): String? {
        if (s.length !in 4..12) return null
        val best = arrayOfNulls<List<String>>(s.length + 1)
        best[0] = emptyList()
        for (end in 2..s.length) for (start in 0..end - 2) {
            val before = best[start] ?: continue
            val word = known[s.substring(start, end)] ?: continue
            if (best[end].let { it == null || it.size > before.size + 1 }) best[end] = before + word
        }
        return best[s.length]?.joinToString(", ")
    }

    /** Characters that turn a label into its opposite. */
    private const val turns = "未已不无無免非没沒别別勿禁否停莫付收退买卖買賣进出進入开关開關上下左右男女增减減加大小多少前后後早晚有冷热熱推拉内外內"

    /** Nearly the same length and mostly the same characters: a misread, so trust the app's own text. */
    private fun sameText(a: String, b: String): Boolean {
        val x = a.filterNot { it.isWhitespace() }; val y = b.filterNot { it.isWhitespace() } // OCR drops spaces: ¥22 8折 -> ¥228折
        val off = kotlin.math.abs(x.length - y.length)
        if (x.isEmpty() || off > maxOf(1, maxOf(x.length, y.length) / 5)) return false
        // 未支付 and 已支付, or two different prices, are never the same text.
        if (x.filter { it.isDigit() } != y.filter { it.isDigit() } || x.filter { it in turns } != y.filter { it in turns }) return false
        // Two characters are a button: 付款 and 退款 share half. The picture decides, not the app, which may have changed since.
        if (minOf(x.length, y.length) <= 2 && x != y) return false
        val left = y.toMutableList()
        return x.count { left.remove(it) } * 100 >= maxOf(x.length, y.length) * if (off > 1) 70 else 50
    }

    /** Lines whose centre is in the loop, or whose box the loop substantially covers. */
    fun insideLoop(lines: List<Line>, loop: List<Pair<Float, Float>>): List<Line> {
        if (loop.size < 3) return emptyList()
        val circled = lines.filter { l ->
            var hits = 0
            for (i in 0..4) for (j in 0..2) {
                val x = l.left + (l.right - l.left) * (i + .5f) / 5
                val y = l.top + (l.bottom - l.top) * (j + .5f) / 3
                if (inside(loop, x, y)) hits++
            }
            hits >= 5
        }
        // People also underline or strike through; then take whatever the stroke ran along.
        return circled.ifEmpty {
            lines.filter { l ->
                val pad = (l.bottom - l.top) / 2
                val on = loop.filter { (x, y) -> x >= l.left && x <= l.right && y >= l.top && y <= l.bottom + pad }
                on.size > 1 && on.maxOf { it.first } - on.minOf { it.first } > (l.right - l.left) * .4f
            }
        }
    }

    fun inside(p: List<Pair<Float, Float>>, x: Float, y: Float): Boolean {
        var c = false
        var j = p.size - 1
        for (i in p.indices) {
            val (xi, yi) = p[i]; val (xj, yj) = p[j]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) c = !c
            j = i
        }
        return c
    }

    /** `id x,y,w,h*text` with positions as percentages: about a dozen tokens a line. */
    fun encodeScreen(lines: List<Line>, w: Int, h: Int): String = lines.joinToString("\n") { l ->
        val x = 100 * l.left / w; val y = 100 * l.top / h
        val ww = 100 * (l.right - l.left) / w; val hh = 100 * (l.bottom - l.top) / h
        val st = if (l.state.isEmpty()) "" else "(${l.state})"
        "${l.id} $x,$y,$ww,$hh${if (l.clickable) "*" else " "}${mask(l.text)}$st"
    }

    private val stamp = Regex("""^(?:(?:上午|下午|凌晨|早上|晚上|昨天|今天|星期.|周.)\s*)*\d{1,2}[:：]\d{2}(?:\s*[AaPp]\.?[Mm]\.?)?\W*$""")

    /** Who said what, from which edge a bubble sits against. Leaves out the title bar, so the contact's name is not sent. */
    fun conversation(lines: List<Line>, w: Int, h: Int) = messages(lines, w, h).map(::spoken)
    fun spoken(m: Line) = "${m.side}: ${mask(m.text)}"

    /** The same, each message as one line around all its rows. */
    fun messages(lines: List<Line>, w: Int, h: Int): List<Line> {
        val groups = mutableListOf<MutableList<Line>>()
        for (l in lines.filter { it.cy > h * .105f && it.cy < h * .93f && !it.state.startsWith("icon") && !stamp.matches(it.text) }.sortedBy { it.top }) {
            val tall = l.bottom - l.top
            // One row that was read in two parts, or the next row of the same bubble: close below, starting at the same place.
            val g = groups.lastOrNull { val p = it.last(); (kotlin.math.abs(l.cy - p.cy) < tall * .4f && l.left - p.right in 0..tall * 2) || l.top - p.bottom < tall * .7f && l.top > p.cy && kotlin.math.abs(l.left - p.left) < tall }
            if (g != null) g += l else groups += mutableListOf(l)
        }
        return groups.filter { g -> g.any { hasHan(it.text) } || g.sumOf { it.text.length } > 1 }.takeLast(12).mapIndexed { i, g ->
            val left = g.minOf { it.left }; val right = w - g.maxOf { it.right }
            val who = when {
                left > w * .2f && right > w * .2f && kotlin.math.abs(left - right) < w * .08f -> Side.NOTE
                left <= right -> Side.THEM
                else -> Side.ME
            }
            Line(i + 1, g.joinToString("") { l -> if (hasHan(l.text)) l.text else l.text + " " }.trim(), left, g.minOf { it.top }, w - right, g.maxOf { it.bottom },
                background = g[0].background, side = who, row = g.minOf { it.bottom - it.top })
        }
    }

    private fun bare(s: String) = s.lowercase().replace("'", "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().removePrefix("please ").removeSuffix(" please").replace("请问", "").trim()

    /** A ready-made sentence that says the same, whatever the capitals and punctuation. */
    fun phrase(said: String, all: List<Phrase>): Phrase? = bare(said).takeIf { it.length > 3 || hasHan(it) && it.length > 2 }?.let { s -> all.firstOrNull { bare(it.english) == s || bare(it.zh) == s } }

    private class Frame(ask: String, val zh: String) { val r = Regex("^(?:$ask)$", RegexOption.IGNORE_CASE) }
    private const val THING = "(?:(?:the|a|an|some|any|my) )?((?!no\\b|not\\b|nothing\\b|it\\b|this\\b|that\\b|these\\b|those\\b|you\\b|me\\b|there\\b)[\\w'’ -]+?)"
    private const val PLEASE = "(?: please)?"
    // The way a local would put it, with a gap for the thing. The offline translator alone copies English word order.
    private val frames = listOf(
        Frame("(?:where is|where's|where are|where can i find|do you know where) $THING(?: is)?$PLEASE", "请问{}在哪里？"),
        Frame("(?:how do i|how can i|how to|can you tell me how to) (?:get|go) to $THING$PLEASE", "请问去{}怎么走？"),
        Frame("(?:please |can you |could you |can you please |could you please )?(?:take|bring) me to $THING$PLEASE", "请带我去{}。"),
        Frame("i (?:want|need|would like) to go to $THING$PLEASE|i'd like to go to $THING$PLEASE", "我想去{}。"),
        Frame("(?:do you have|do you sell|have you got) $THING", "请问有{}吗？"),
        Frame("(?:can|could|may) i (?:have|get) $THING$PLEASE|(?:can|could) you (?:give|get|bring) me $THING$PLEASE", "可以给我{}吗？"),
        Frame("(?:i want|i'd like|i would like|i'll have|give me|please give me) (?!to\\b)$THING$PLEASE", "请给我{}。"),
        Frame("(?:i am|i'm) (?:really |very |severely )?allergic to $THING", "我对{}过敏。"),
        Frame("(?:no|without) $THING please|please (?:no|without) $THING", "请不要放{}。"),
        Frame("(?:i do not|i don't|i can't|i cannot) eat $THING", "我不能吃{}。"),
    )
    private val clause = Regex("\\b(?:and|or|but|because|that|which|who|if|when|then|so|not|is|are|will|can|before|after|for|with|without|from)\\b", RegexOption.IGNORE_CASE)
    private val nearest = Regex("\\b(?:nearest|closest) ", RegexOption.IGNORE_CASE)
    private val sameThing = Regex("\\b(?:bathroom|restroom|rest room|washroom|comfort room|wash room|cr|loo)\\b", RegexOption.IGNORE_CASE)

    /** A Chinese sentence with a {} and the English thing that goes in it. Null when the sentence is not that simple. */
    fun frame(s: String): Pair<String, String>? {
        val t = s.trim().trimEnd('?', '.', '!').replace('’', '\'').replace(",", "").replace(sameThing, "toilet")
        val near = nearest.containsMatchIn(t); val plain = t.replace(nearest, "")
        return frames.firstNotNullOfOrNull { f -> f.r.find(plain)?.let { m -> (if (near) f.zh.replace("{}", "最近的{}") else f.zh) to m.groupValues.drop(1).first { it.isNotEmpty() }.trim() } }
            ?.takeIf { (_, x) -> x.count { it == ' ' } < 5 && !clause.containsMatchIn(x) }
    }

    /** Speech arrives as "你 好" and "8 30". */
    fun heard(s: String): String = s.replace(Regex("(?<=[\\u3400-\\u9fff\\d])\\s+(?=[\\u3400-\\u9fff])|(?<=[\\u3400-\\u9fff])\\s+(?=\\d)"), "")
        .replace(Regex("(?<![\\d:.])(1?\\d|2[0-3]) ([0-5]\\d)(?! ?[\\d%])"), "$1:$2").trim(' ', '”', '“', '"')
        .replace(Regex("\\b(have|has|got) (a )?(?:high )?favou?r$", RegexOption.IGNORE_CASE), "$1 a fever") // how "fever" is heard with a Filipino accent

    private val negation = Regex("\\b(?:not?|never|none|nothing|without|cannot|(?:ca|do|does|did|wo|is|are|was|were|would|could|should|have|has|had|must|need)n['’]?t)\\b|[不没別别无無未]", RegexOption.IGNORE_CASE)

    private val about = Regex("[\\u3400-\\u9fff]{1,3}|(?!(?:the|a|an|any|some|be|to|please)\\b)[A-Za-z]+")

    /** The best guess, plus the first other guess that turns a yes into a no or changes a number. Those must be asked, not assumed. */
    fun choices(guesses: List<String>): List<String> {
        val all = guesses.map(::heard).filter { it.isNotEmpty() }
        val best = all.firstOrNull() ?: return emptyList()
        // What each "not" is about, so "no peanuts, add shrimp" and "add peanuts, no shrimp" differ.
        fun facts(s: String) = negation.findAll(s).map { m -> about.find(s, m.range.last + 1)?.value?.lowercase()?.take(4) }.toList() to figures(spelled(countable(s)))
        return listOfNotNull(best, all.drop(1).firstOrNull { facts(it) != facts(best) })
    }

    private val open = Regex("\\b(?:and|but|or|because|so|if|then|with|without|the|a|an|to|of|for|from|at|my|is|are|um+|uh+|er+)$|(?:然后|但是|可是|不过|因为|所以|如果|还有|或者|而且|就是|的话|嗯|呃|和|跟)$", RegexOption.IGNORE_CASE)
    /** Somebody who stops here is thinking, not done. */
    fun unfinished(s: String) = open.containsMatchIn(s.trimEnd { !it.isLetterOrDigit() })

    /** What was said before a pause and after it. Each may have a second version to ask about. */
    fun joined(before: List<String>, after: List<String>): List<String> = if (before.isEmpty()) after else if (after.isEmpty()) before else
        before.flatMap { a -> after.map { b -> a + (if (hasHan(a) && hasHan(b)) "，" else " ") + b } }.take(4)

    // "No" is a greeting only with a comma: "no peanuts please" must stay whole.
    private val greeting = Regex("^(hello|hi|hey|excuse me|sorry|yes|no(?=,)|ok|okay|thank you|thanks)[, ]+(?=\\S+ \\S+)", RegexOption.IGNORE_CASE)
    private val asks = Regex("^(who|what|where|when|why|which|how|is|are|am|was|were|do|does|did|can|could|will|would|should|may|have|has)\\b", RegexOption.IGNORE_CASE)
    private val priceAsked = listOf(Regex("^how much (?:is|are|for) (.+?)(?: cost)?$", RegexOption.IGNORE_CASE), Regex("^how much (?:does|do|will|would) (.+?) cost(.*)$", RegexOption.IGNORE_CASE),
        Regex("^what(?:'s| is) the price of (.+)$", RegexOption.IGNORE_CASE))

    /** Speech has no punctuation and the offline translator needs it: "Hello how much is a taxi" becomes "Hello." and "How much is a taxi?" */
    fun sentences(s: String): List<String> {
        val t = clean(s)
        if (t.isEmpty()) return emptyList()
        val hi = greeting.find(t)
        val rest = if (hi == null) t else t.drop(hi.value.length)
        fun end(x: String) = x.replaceFirstChar { it.uppercase() }.let { if (it.last().isLetterOrDigit()) it + (if (asks.containsMatchIn(it)) "?" else ".") else it }
        return listOfNotNull(hi?.let { end(it.groupValues[1]) }, end(rest))
    }

    /** The thing whose price is asked. The offline translator turns "how much" into "how many", so that part is written by hand. */
    fun pricedThing(s: String): String? = priceAsked.firstNotNullOfOrNull { r -> r.find(s.trim().trimEnd('?', '.'))?.let { m -> m.groupValues.drop(1).joinToString("") } }
        ?.takeUnless { it.lowercase() in setOf("it", "this", "that", "these", "those") || ',' in it }

    /** Every figure said is also in the translation. Prices and times are where a slip costs most. */
    fun sameFigures(a: String, b: String): Boolean {
        // Words may stand for figures ("fifteen", 十五), but a figure on one side must have its match on the other.
        fun sure(s: String) = countable(s.replace(floors, "")) // 三楼 may rightly become "third floor"
        fun plain(s: String) = s.replace(Regex("(?<=\\d):00(?!\\d)"), "") // 7:00 is 七点
        fun all(s: String) = listOf(figures(spelled(plain(s))), figures(plain(spelled(countable(s)))))
        // English number words from ten up are never idle talk, unlike "one" or 十分 ("very").
        fun must(s: String) = figures(plain(sure(s))).groupingBy { it }.eachCount() + figures(spelled(plain(s.replace(hanNumber, " ")))).filter { it.toBigDecimal() >= java.math.BigDecimal.TEN }.groupingBy { it }.eachCount()
        // As often as it was said, too: 10:10 is not 10:00.
        fun within(x: String, y: String) = must(x).all { (v, times) -> all(y).any { view -> view.count { it == v } >= times } }
        return within(a, b) && within(b, a)
    }

    /** Amounts in one form: 1,200 and 1200, 15.50 and 15.5, 3万 and 30000 are the same; 15.05 and 15.5 are not. */
    private fun figures(s: String) = Regex("(\\d+(?:\\.\\d+)?)\\s*([万亿])?").findAll(s.replace(Regex("(?<=\\d),(?=\\d{3})"), "")).map {
        (it.groupValues[1].toBigDecimal() * when (it.groupValues[2]) { "万" -> 10_000; "亿" -> 100_000_000; else -> 1 }.toBigDecimal()).stripTrailingZeros().toPlainString() }.toList()

    private val ones = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(' ')
    private val tens = "twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
    private val spoken = Regex("\\b(?:${(ones + tens).joinToString("|")}|an? (?=hundred|thousand))(?:(?:[ -]|(?<=a )|(?<=an ))(?:and |a )?(?:${(ones + tens).joinToString("|")}|hundred|thousand))*\\b", RegexOption.IGNORE_CASE)
    private val hanNumber = Regex("[零〇一二两三四五六七八九十百千万]+")

    /** Number words as figures, so "fifteen" and "fifty" can be told apart. A lone "one" or 一 is mostly not a number. */
    fun spelled(s: String): String = hanNumber.replace(spoken.replace(s.replace("点半", "点30")) { m ->
        val out = mutableListOf<Long>(); var thousands = 0L; var now = -1L
        fun flush() { if (thousands > 0 || now >= 0) out += thousands + maxOf(now, 0); thousands = 0; now = -1 }
        for (w in m.value.lowercase().split(' ', '-')) {
            val u = ones.indexOf(w); val t = tens.indexOf(w)
            val v = (if (u >= 0) u else (t + 2) * 10).toLong()
            when {
                w == "hundred" && now > 0 -> now *= 100
                w == "thousand" && now > 0 -> { thousands = now * 1000; now = -1 }
                w == "a" && now < 0 && out.isEmpty() && thousands == 0L -> now = 1 // "a hundred and fifty"
                u < 0 && t < 0 -> continue
                now < 0 -> now = v
                now >= 100 && now % 100 == 0L || now % 100 >= 20 && now % 10 == 0L && v in 1..9 -> now += v
                else -> { flush(); now = v }
            }
        }
        flush()
        if (out == listOf(1L)) m.value else out.joinToString(" ")
    }) { m ->
        val z = m.value; val digits = "零一二三四五六七八九"
        fun d(c: Char) = if (c == '〇') 0 else if (c == '两') 2 else digits.indexOf(c)
        if (z == "一" || z.all { it in "百千万" }) z
        else if (z.none { it in "十百千万" }) z.map { d(it) }.joinToString("")
        else {
            // People drop the last unit: 一百二 is 120 and 三万五 is 35000. A 零 says otherwise: 一百零二 is 102.
            var total = 0L; var part = 0L; var n = 0L; var next = 1L
            fun unit(u: Long) { part += maxOf(n, 1) * u; n = 0; next = u / 10 }
            for (c in z) when (c) {
                '十' -> unit(10)
                '百' -> unit(100)
                '千' -> unit(1000)
                '万' -> { total += (part + n) * 10_000; part = 0; n = 0; next = 1000 }
                else -> { n = d(c).toLong(); if (n == 0L) next = 1 }
            }
            "${total + part + n * next}"
        }
    }

    private val floors = Regex("[零〇一二两三四五六七八九十百千万]+(?=[楼层号])")
    private val half = Regex("([零〇一二两三四五六七八九十]{1,3}|(?<!\\d)\\d{1,2})点半")
    private val afterPoint = Regex("([零〇一二两三四五六七八九十]{1,3})点([一三]刻|[零〇一二三四五六七八九十]+)(?!点)(分(?!钟|之))?")
    private val counted = Regex("(?<!\\d)[零〇一二两三四五六七八九十百千万]+(?=点(?!击|开|赞|餐|单|心)|元|块|号|楼|层|分钟|小时|天)|" +
        "(?<![零〇一二两三四五六七八九十百千万第])[一二两三四五六七八九][零〇一二两三四五六七八九十]*[百千万][零〇一二两三四五六七八九十百千万]*(?=$|[吧啊呢吗，。！？,.!? ])") // a price said alone: 一百二, 三万五

    /** 七点到十点 -> 7:00到10:00. The offline translator drops numbers written as characters, and only figures can be checked. */
    fun countable(s: String) = counted.replace(afterPoint.replace(half.replace(s) { "${spelled(it.groupValues[1]).replace("一", "1")}:30" }) { m ->
        val (h, tail, end) = m.destructured
        val hour = spelled(h).let { if (it == "一") "1" else it }
        when {
            tail.endsWith("刻") -> "$hour:${if (tail[0] == '一') 15 else 45}"
            // 三点五 is 3.5, but 三点十五, 三点零五 and 三点五分 are times.
            end.isEmpty() && '十' !in tail && !(tail.length == 2 && tail[0] in "零〇") -> hour + "." + tail.map { spelled("$it$it")[0] }.joinToString("")
            else -> "$hour:${spelled(tail.trimStart('零', '〇')).let { if (it == "一") "1" else it }.padStart(2, '0')}"
        }
    }) { if (it.value == "一") it.value else spelled(it.value) }
        .replace(Regex("(?<!\\d)(\\d{1,2})点(\\d{1,2})分")) { "${it.groupValues[1]}:${it.groupValues[2].padStart(2, '0')}" }
        .replace(Regex("(?<![\\d.])(\\d{1,2})点(?![\\d击开赞餐单心半])"), "$1:00") // "7点" came back as 7pm
        .replace(Regex("(\\d)块钱?(?=[，。！？,.!? ]|$)"), "$1元")

    private val question = Regex("^(?:what|which|where|when|who|why|how|is|are|was|were|does|did|can|could|should|would|will|am i|(?:do|have) (?:i|you|we|they)|has (?:it|he|she|the|my)|tell me|explain|translate)\\b.*|.*[?？]$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /** "Is this spicy" is a question; "order lunch" is something to get done. Speech often comes without a question mark. */
    fun isQuestion(s: String) = question.matches(s.trim())

    /** Sits on the right, where the reader's own messages are. */
    fun isMine(l: List<Line>, w: Int) = l.isNotEmpty() && l.minOf { it.left } > w - l.maxOf { it.right }

    /** They write Traditional characters, as in Hong Kong and Taiwan. */
    fun traditional(chat: List<String>) = chat.filter { it.startsWith("THEM") }.sumOf { l -> l.count { it in "們這個說話時會為還過來沒對開關點嗎麼間樣學國車書買賣錢請謝見聽讓愛歡廣" } } >= 2

    /** Private numbers in the reader's own words stay on the phone and are put back into the finished reply. */
    fun hide(s: String): Pair<String, List<String>> {
        val kept = mutableListOf<String>()
        return sensitive.fold(s) { acc, r -> r.replace(acc) { m ->
            // "passport is E123": the word is needed for the translation, only the number is private.
            val word = if ('@' in m.value) "" else Regex("""^(.*?)(?=[A-Z]{0,2}\d|\+)""").find(m.value)?.value.orEmpty()
            kept += m.value.drop(word.length); "$word[#${kept.size}]"
        } } to kept
    }

    /** [back]: what a listener will understand. [wrong]: how that differs from what was meant, or empty. */
    data class Checked(val back: String, val wrong: String)
    fun decodeCheck(s: String): Checked? {
        fun row(k: String) = s.lines().map { it.trim() }.firstOrNull { it.startsWith("$k|") }?.drop(2)?.trim()
        val back = row("B")?.takeIf { it.isNotEmpty() } ?: return null; val d = row("D")?.takeIf { it.isNotEmpty() } ?: return null
        return Checked(back, if (d.trimEnd('.').equals("OK", true)) "" else d)
    }

    /** "Order lunch" is what somebody is here for. "I need to type iced tea in Chinese" is a request, and so is anything said later on. */
    fun isGoal(s: String) = !isQuestion(s) && !Regex("(?i)\\b(?:chinese|characters?|type|write|spell|translate|say|tell|show|explain|give|yes|no|ok|okay|thanks?|thank you)\\b").containsMatchIn(s)

    /** Every private number that was held back is there exactly once, and none was made up. */
    fun whole(s: String, count: Int) = Regex("""\[#\d+]""").findAll(s).map { it.value }.sorted().toList() == (1..count).map { "[#$it]" }.sorted()

    /** Sentences of one line of pasted text, each with its own end mark. 3.50 and 8:30 are not ends. */
    fun split(row: String): List<String> = clean(row).split(Regex("""(?<=[。！？；])|(?<=[.!?])\s+""")).map { it.trim() }.filter { it.isNotEmpty() }

    /** Rows of a tall picture in parts that overlap by [lap] on each side. */
    fun bands(height: Int, step: Int, lap: Int): List<IntRange> = (0 until height step step).map { maxOf(0, it - lap) until minOf(height, it + step + lap) }

    /** The size to open a picture at: small enough to hold in memory, but a scrolling screenshot keeps its readable width. */
    fun fitPicture(w: Int, h: Int): Pair<Int, Int> {
        val long = maxOf(w, h).toDouble(); val short = minOf(w, h).toDouble()
        val k = minOf(1.0, if (long > short * 2.6) minOf(1440 / short, 15000 / long, kotlin.math.sqrt(18e6 / (long * short))) else 3200 / long)
        return if (k == 1.0) w to h else maxOf(1, (w * k).toInt()) to maxOf(1, (h * k).toInt())
    }

    private val latinWord = Regex("[A-Za-z][A-Za-z'’]*")
    private val glue = setOf("i", "to", "the", "is", "are", "am", "my", "me", "a", "an", "at", "in", "of", "for", "and", "do", "does", "can", "go", "please", "where", "how", "what", "take", "this", "want", "need", "you", "it", "near", "from")

    /** For text of unknown origin. SIM卡 is Chinese; an English sentence with a Chinese street name in it is still English. */
    fun isChinese(s: String): Boolean {
        val han = s.count { hasHan(it.toString()) }
        if (han == 0) return false
        val words = latinWord.findAll(s).map { it.value.lowercase() }.toList()
        return words.size < 2 || words.none { it in glue } || han > words.size * 6
    }

    /** What the last thing they said wants. Only [CHOICE] is safe to leave to a small AI: asked for a fact or for money it makes one up, or agrees. */
    enum class Wants { RISK, FACT, CHOICE, NOTHING }
    private val asksRisk = Regex("定金|订金|押金|先付|先转|转.{0,8}(?:微信|支付宝|元|块|钱)|付款|收款|护照|证件|链接|扫码|扫一下|二维码")
    private val facts = Regex("哪里|哪儿|哪个|哪一|在哪|几点|几位|几个|几天|几号|多少|多久|多大|房间号|房号|名字|姓名|叫什么|贵姓|电话|手机号|号码|什么时候|地址|为什么|怎么")
    private val choice = Regex("吗|嗎|要不要|好不好|行不行|能不能|可不可以|是不是|有没有|方便不|还是|還是")
    /** The message to answer, and what they said shortly before it. */
    private fun last(chat: List<String>, about: String) = about.ifEmpty { chat.lastOrNull { it.startsWith("THEM") }?.substringAfter(':').orEmpty() }
    fun wants(chat: List<String>, about: String): Wants {
        val t = last(chat, about)
        return when {
            fishy(chat, about) || asksRisk.containsMatchIn(t) || chat.filter { it.startsWith("THEM") }.takeLast(3).any { asksRisk.containsMatchIn(it) } -> Wants.RISK
            facts.containsMatchIn(t) -> Wants.FACT
            choice.containsMatchIn(t) -> Wants.CHOICE
            else -> Wants.NOTHING
        }
    }

    /** Answers written by hand, which promise nothing and give nothing away. */
    fun readyReplies(chat: List<String>, about: String): List<Draft> = when (wants(chat, about)) {
        Wants.RISK -> listOf(Draft("不好意思，这个不太方便。", "Sorry, that isn't convenient for me."), Draft("请问为什么需要这个？", "May I ask why you need this?"), Draft("我先确认一下，再回复您。", "I'll check on this first, then get back to you."))
        Wants.FACT -> listOf(Draft("请稍等，我看一下再告诉您。", "One moment, let me check and tell you."), Draft("不好意思，我没太明白，您能说得简单一点吗？", "Sorry, I didn't quite understand. Could you say it more simply?"), Draft("好的，我马上回复您。", "OK, I'll reply in a moment."))
        Wants.CHOICE -> listOf(Draft("可以，谢谢！", "Yes, that's fine, thank you!"), Draft("不好意思，这个不行。", "Sorry, that won't work."), Draft("请稍等，我考虑一下。", "One moment, let me think about it."))
        Wants.NOTHING -> listOf(Draft("好的，谢谢！", "OK, thank you!"), Draft("好的，明白了。", "OK, got it."), Draft("请稍等一下。", "One moment, please."))
    }

    private val numberWords = Regex("\\b(?:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|(?:thir|four|fif|six|seven|eigh|nine)teen|(?:twen|thir|for|fif|six|seven|eigh|nine)ty|hundred|thousand|noon|midnight)\\b", RegexOption.IGNORE_CASE)
    private val claims = Regex("\\b(?:my|mine|(?<!shall |should |can |could )we|we're|there (?:is|are)|i (?:arrive|arrived|am|have|had|sent|paid|live|stay)|i'm (?!sorry)|i've|i will (?:send|pay|transfer|arrive|be)|i'll (?:send|pay|transfer|arrive|be)|(?:send|pay|transfer) (?:you|the|it)\\b.*(?:money|deposit|code)|password|passport|code|deposit|link)\\b", RegexOption.IGNORE_CASE)
    /** The usable ones of the answers a small AI wrote in English: no number, fact or promise about the reader that is not in the chat. */
    fun phoneReplies(reply: String, chat: List<String>): List<String> {
        val seen = chat.joinToString(" ")
        return reply.lines().map { it.replace("**", "").trim().replace(Regex("^(?:[-•*]|\\d[.):]|(?:Line|Answer) \\d:?|ME:)\\s*", RegexOption.IGNORE_CASE), "").replace('’', '\'').trim(' ', '"', '“', '”') }
            .filter { it.length in 2..140 && it.any(Char::isLetter) && !hasHan(it) && '[' !in it && !it.endsWith(":") && !claims.containsMatchIn(it) && !numberWords.containsMatchIn(it) && Regex("\\d+").findAll(it).all { n -> n.value in seen } }.distinct().take(3)
    }

    fun decodeDrafts(reply: String, kept: List<String>, chat: List<String> = emptyList()): Drafts {
        fun bare(s: String) = s.filter { it.isLetterOrDigit() }
        // The AI must not hand the other person's words back as the reader's own, like "I agree to transfer 5000".
        val theirs = bare(chat.filter { it.startsWith("THEM: ") }.joinToString("") { it.drop(6) })
        fun echo(zh: String) = bare(zh).let { it.length >= 6 && it in theirs }
        fun fill(s: String) = kept.foldIndexed(s) { i, acc, v -> acc.replace("[#${i + 1}]", v) }.trim()
        var said: String? = null; var warning: String? = null
        val out = mutableListOf<Draft>(); val meant = mutableMapOf<Int, String>()
        for (row in reply.lines()) {
            val p = row.trim().split('|', limit = 3)
            val a = p.getOrNull(1)?.trim().orEmpty()
            if (a.isEmpty()) continue
            when (p[0].trim()) {
                "S" -> said = p.drop(1).joinToString("|").trim()
                "W" -> warning = p.drop(1).joinToString("|").trim().takeUnless { bare(it).equals("none", true) }
                "T" -> a.toIntOrNull()?.takeIf { it in 1..chat.size }?.let { n -> p.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() && !hasHan(it) && "[hidden]" !in it }?.let { meant[n] = it } }
                // A blank left in the text must never be sent by accident.
                "R" -> Draft(fill(a), fill(p.getOrElse(2) { "" })).takeIf { d -> whole(p[1], kept.size) && whole(p.getOrElse(2) { "" }, kept.size) && d.english.isNotEmpty() && hasHan(d.zh) && "[hidden]" !in d.zh && !echo(d.zh) && out.none { it.zh == d.zh } }?.let { out += it }
            }
        }
        return Drafts(said, warning, out.take(3), meant)
    }

    fun encodeBatch(texts: List<String>) = texts.mapIndexed { i, s -> "${i + 1}|${mask(s)}" }.joinToString("\n")

    /** The [texts] to translate by number, where they stand, and what is near them after a "-". */
    fun encodePage(texts: List<String>, page: List<Line>): String {
        val number = texts.withIndex().associate { it.value to it.index + 1 }
        val w = maxOf(1, page.maxOfOrNull { it.right } ?: 1); val h = maxOf(1, page.maxOfOrNull { it.bottom } ?: 1)
        val asked = page.filter { it.text in number }; val seen = HashSet<Int>()
        val rows = readingOrder(page).mapNotNull { l ->
            val n = number[l.text]?.takeIf { seen.add(it) }
            if (n == null && (l.text.isBlank() || l.state.startsWith("icon") || asked.none { kotlin.math.abs(it.cy - l.cy) < h / 5 })) return@mapNotNull null
            val at = "${100 * l.left / w},${100 * l.top / h},${100 * (l.right - l.left) / w},${100 * (l.bottom - l.top) / h}"
            if (n != null) "T$n $at ${mask(l.text)}" else "- $at ${mask(l.text)}" + (l.english?.takeIf { it != l.text }?.let { " = ${mask(it)}" } ?: "")
        }
        // A text that is not on the page any more is still answered.
        return (rows + number.values.filter { it !in seen }.map { "T$it 0,0,0,0 ${mask(texts[it - 1])}" }).joinToString("\n")
    }

    /** Only lines that name an item we asked for. A line about the context would otherwise end up on another item. */
    fun decodePage(reply: String, count: Int) = decodeBatch(reply.lines().map { it.trim() }.filter { it.startsWith("T") }.joinToString("\n") { it.drop(1) }, count)

    /** One line of a longer text: more of it stands close above or below, starting at the same place. Its English is only right there. */
    fun isPiece(l: Line, page: List<Line>): Boolean {
        val tall = l.bottom - l.top
        return page.any { o -> o !== l && hasHan(o.text) && kotlin.math.abs(o.left - l.left) < tall && kotlin.math.abs((o.bottom - o.top) - tall) < tall * .4f &&
            (if (o.top >= l.top) o.top - l.bottom else l.top - o.bottom).let { it > -tall / 2 && it < tall * .9f } && o.top != l.top }
    }

    fun decodeBatch(reply: String, count: Int): Map<Int, String> =
        reply.lines().mapNotNull { row ->
            val m = Regex("""^\s*(\d+)\s*\|\s*(.+?)\s*$""").find(row) ?: return@mapNotNull null
            val i = (m.groupValues[1].toIntOrNull() ?: return@mapNotNull null) - 1
            if (i in 0 until count) i to m.groupValues[2] else null
        }.toMap()

    /** A target the model invented must never be highlighted, hence [validIds]. */
    fun decodeAnswer(reply: String, validIds: Set<Int>): Answer {
        if ('{' !in reply) return Answer(reply.trim().ifEmpty { "No answer came back. Try again." }, null, null, false)
        val body = reply.substringAfter('{', "").substringBeforeLast('}', "")
        val o = runCatching { JSONObject("{$body}") }.getOrNull()
            ?: return Answer(reply.trim().ifEmpty { "No answer came back. Try again." }, null, null, false)
        val target = if (o.isNull("target")) null else o.optInt("target", -1).takeIf { it in validIds }
        return Answer(
            o.optString("answer").ifBlank { "No answer came back. Try again." },
            target,
            if (o.isNull("warning")) null else o.optString("warning").ifBlank { null },
            o.optBoolean("need_image", false),
            o.optJSONObject("labels")?.let { l -> l.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.takeIf { it in validIds }?.let { it to l.optString(k) } }.toMap() }.orEmpty(),
            o.optJSONArray("write")?.let { w -> (0 until w.length()).mapNotNull { w.optJSONObject(it) }.map { Write(it.optString("zh").trim(), it.optString("en").trim()) }.filter { it.zh.isNotEmpty() && "[hidden]" !in it.zh }.distinctBy { it.zh }.take(3) }.orEmpty(),
        )
    }
}
