package dev.screenlens

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Yuan in the reader's own money. No Android in here, so it can be tested. */
object MoneyLogic {
    class Coin(val code: String, val sign: String, val name: String, val cents: Int = 2)
    val coins = listOf(
        Coin("SGD", "S$", "Singapore dollar"), Coin("USD", "US$", "US dollar"), Coin("EUR", "€", "Euro"), Coin("GBP", "£", "British pound"),
        Coin("AUD", "A$", "Australian dollar"), Coin("CAD", "C$", "Canadian dollar"), Coin("CHF", "CHF ", "Swiss franc"), Coin("HKD", "HK$", "Hong Kong dollar"),
        Coin("IDR", "Rp", "Indonesian rupiah", 0), Coin("INR", "₹", "Indian rupee"), Coin("JPY", "JP¥", "Japanese yen", 0), Coin("KRW", "₩", "South Korean won", 0),
        Coin("MYR", "RM", "Malaysian ringgit"), Coin("NZD", "NZ$", "New Zealand dollar"), Coin("PHP", "₱", "Philippine peso"), Coin("THB", "฿", "Thai baht"),
    )
    fun coin(code: String) = coins.firstOrNull { it.code == code } ?: coins[0]

    /** What one yuan was worth when this version was made, for a phone that never got a newer rate. */
    const val BUILT_IN = """{"date":"2026-12-24","rates":{"SGD":0.1945,"USD":0.14972,"EUR":0.13999,"GBP":0.1172,"AUD":0.22975,"CAD":0.21505,"CHF":0.12948,"HKD":1.1735,"IDR":2759.23,"INR":13.9081,"JPY":24.248,"KRW":199.84,"MYR":0.6227,"NZD":0.27795,"PHP":9.5978,"THB":5.0771}}"""

    /** The day and the rates in an answer from the bank rate service, or null when it is not one. */
    fun read(json: String): Pair<LocalDate, Map<String, BigDecimal>>? = runCatching {
        val o = JSONObject(json); val r = o.getJSONObject("rates")
        LocalDate.parse(o.getString("date")) to coins.associate { it.code to BigDecimal(r.get(it.code).toString()).also { v -> require(v.signum() > 0) } }
    }.getOrNull()

    /** Money does not change this much between two updates. Something else answered, or it is broken. */
    fun sane(new: Map<String, BigDecimal>, old: Map<String, BigDecimal>) = new.all { (k, v) -> old[k]?.let { v < it * BigDecimal(3) && it < v * BigDecimal(3) } ?: true }

    /** Is [own], yuan for one of the reader's, anywhere near the bank's? 0.19 is the wrong way round and 51 lost its point. */
    fun likely(own: BigDecimal, bank: BigDecimal) = (own * bank).let { it > BigDecimal("0.5") && it < BigDecimal(2) }

    private const val N = """\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d+(?:\.\d+)?"""
    private const val TO = """(?:\s*[-~～–—至]\s*[¥￥]?\s*($N))?"""
    /** 1.2万 is 12,000 only when the number ends there: "¥38 千层饼" is a cake for 38. */
    private const val END = """(?=元|块钱|人民币|起|\s|[/／，。、；;,.)）]|$)"""
    private val amount = Regex(
        """[¥￥]\s*($N)$TO([万千亿kw]$END)?(?![\d?？*＊x万千亿kw]|[.,]\d|\s+[万千亿]$END|\s*(?:million|billion|thousand))|""" +
        """(?<![\d.,])($N)$TO\s*([万千亿])?\s*(?:元(?![旦宵素月宝])|块钱|人民币|yuan\b|RMB\b|CNY\b)""", RegexOption.IGNORE_CASE)
    private val scale = mapOf("万" to 10_000, "w" to 10_000, "千" to 1_000, "k" to 1_000, "亿" to 100_000_000)

    /** Every amount that is surely in yuan: written with its sign or its word. A lone number may be anything. */
    fun yuan(s: String): List<List<BigDecimal>> = amount.findAll(s).map { m ->
        val g = m.groupValues; val by = BigDecimal(scale[(g[3] + g[6]).lowercase()] ?: 1)
        listOf(g[1] + g[4], g[2] + g[5]).filter { it.isNotEmpty() }.map { BigDecimal(it.replace(",", "")) * by }.let { r -> if (r.size == 2 && r[1] <= r[0]) r.take(1) else r }
    }.toList()

    fun show(v: BigDecimal, c: Coin): String {
        val r = v.setScale(c.cents, RoundingMode.HALF_UP); val least = BigDecimal.ONE.movePointLeft(c.cents)
        return if (r.signum() == 0 && v.signum() > 0) "<${c.sign}${least.toPlainString()}" else c.sign + String.format(Locale.ROOT, "%,.${c.cents}f", r)
    }
    fun yuan(v: BigDecimal) = "¥" + String.format(Locale.ROOT, "%,.2f", v).removeSuffix(".00")

    /** "≈ S$7.39", or with several prices each beside its own. Empty when there is none, or the price itself is in doubt. */
    fun beside(s: String, rate: BigDecimal, c: Coin): String {
        val all = yuan(s).distinct(); if (all.isEmpty() || s.trimEnd().endsWith("?")) return ""
        fun mine(p: List<BigDecimal>) = p.joinToString("–") { show(it * rate, c) }
        return if (all.size == 1) "≈ ${mine(all[0])}" else all.take(6).joinToString(" · ") { "${it.joinToString("–", transform = ::yuan)} ≈ ${mine(it)}" }
    }

    /** What was typed, or null while it is not a number yet. */
    fun typed(s: String) = s.trim().replace(",", "").toBigDecimalOrNull()?.takeIf { it.signum() >= 0 }
    fun field(v: BigDecimal, cents: Int): String = v.setScale(cents, RoundingMode.HALF_UP).toPlainString().let { if (cents > 0) it.removeSuffix(".00") else it }
}

/** The bank rate of the last working day, kept so that it also works with no connection. */
class Money(private val store: Store) {
    private val built = MoneyLogic.read(MoneyLogic.BUILT_IN)!!
    @Volatile private var bank = MoneyLogic.read(store.rates)?.takeIf { it.first >= built.first } ?: built
    @Volatile private var busy = false
    /** Told on the main thread when a newer rate came. */
    var changed: (() -> Unit)? = null

    val coin get() = MoneyLogic.coin(store.home)
    val day: LocalDate get() = bank.first
    /** How many yuan the reader gets for one of theirs, when they typed that themselves. */
    val own get() = typed?.takeIf { MoneyLogic.likely(it, bank.second.getValue(coin.code)) }
    /** The same as it was typed, also when it cannot be right and is not used. */
    var typed: BigDecimal?
        get() = store.ownRate.split('=').takeIf { it.size == 2 && it[0] == coin.code }?.let { MoneyLogic.typed(it[1]) }?.takeIf { it.signum() > 0 }
        set(v) { store.ownRate = if (v == null) "" else "${coin.code}=${v.toPlainString()}" }
    /** What one yuan is worth. */
    val rate: BigDecimal get() { refresh(); return own?.let { BigDecimal.ONE.divide(it, MathContext.DECIMAL64) } ?: bank.second.getValue(coin.code) }

    fun beside(s: String) = MoneyLogic.beside(s, rate, coin).replace("≈ ", "≈\u00A0") // never on two lines

    /** At most every 12 hours, and ten minutes after a failure. Asks for all currencies and sends nothing about the reader. */
    private fun refresh() {
        val now = System.currentTimeMillis()
        if (busy || now - store.rateAt in 0..12 * 3_600_000L || now - store.rateTried in 0..600_000L) return
        busy = true
        Thread {
            try {
                store.rateTried = now
                val c = URL("https://api.frankfurter.dev/v1/latest?base=CNY").openConnection() as HttpURLConnection
                val text = try {
                    c.connectTimeout = 8_000; c.readTimeout = 8_000
                    if (c.responseCode != 200) return@Thread
                    c.inputStream.use { i -> val b = ByteArray(16_384); var n = 0; while (n < b.size) { val k = i.read(b, n, b.size - n); if (k < 0) break; n += k }; String(b, 0, n) }
                } finally { c.disconnect() }
                val new = MoneyLogic.read(text)?.takeIf { MoneyLogic.sane(it.second, built.second) } ?: return@Thread
                store.rateAt = now
                if (new.first < bank.first) return@Thread
                store.rates = text; bank = new
                Lens.main.post { changed?.invoke() }
            } catch (e: Exception) { // no connection: the kept rate goes on
            } finally { busy = false }
        }.start()
    }
}

/** Yuan and the reader's own money beside each other. Typing in one changes the other. */
class MoneyActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private lateinit var yuan: EditText
    private lateinit var mine: EditText
    private lateinit var ownBox: EditText
    private lateinit var about: TextView
    private lateinit var table: LinearLayout
    private lateinit var odd: TextView
    private val newer: () -> Unit = ::fill
    private var filling = false
    private var fromMine = false

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        fromMine = s?.getBoolean("mine") ?: false
        val first = s?.getString("typed") ?: "100"
        with(ui) {
            val c = Lens.money.coin
            val page = column().apply { setPadding(dp(16), dp(16), dp(16), dp(32)) }
            page.put(head("Money"))
            page.put(card(), 16).apply {
                yuan = number("Amount in Chinese yuan") { fromMine = false; fill() }; mine = number("Amount in ${c.name}") { fromMine = true; fill() }
                fun side(sign: String, name: String, e: EditText) = column().apply { put(text("$sign  $name", 14f, Ui.MUTED)); put(e, 8) }
                put(two(side("¥", "Yuan", yuan), side(c.sign.trim(), c.code, mine)))
                about = put(text("", 14f, Ui.MUTED), 12)
                put(button("Change currency") { choose() }, 12)
            }
            table = page.put(card(), 12)
            page.put(card(), 12).apply {
                put(text("Your own rate", 18f, bold = true))
                put(text("From your card or money changer. Leave it empty to use the bank rate.", 14f, Ui.MUTED), 4)
                ownBox = number("Yuan for one ${c.name}") { if (!filling) { Lens.money.typed = MoneyLogic.typed(ownBox.text.toString())?.takeIf { it.signum() > 0 }; fill() } }
                put(row(), 12).apply {
                    addView(text("${c.sign.trim()}1  =  ¥", 18f, bold = true), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(12) })
                    addView(ownBox, LinearLayout.LayoutParams(0, -2, 1f))
                }
                odd = put(text("", 15f, Ui.WARN).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, 8)
            }
            setContentView(ScrollView(this@MoneyActivity).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) })
        }
        set(ownBox, Lens.money.typed?.toPlainString().orEmpty())
        set(if (fromMine) mine else yuan, first); fill(); ready(if (fromMine) mine else yuan)
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putBoolean("mine", fromMine); o.putString("typed", (if (fromMine) mine else yuan).text.toString()) }
    override fun onStart() { super.onStart(); Front.enter(); Lens.money.changed = newer; fill() }
    override fun onStop() { super.onStop(); Front.leave(); if (Lens.money.changed === newer) Lens.money.changed = null } // the first page may be listening by now

    /** Opened again from the bubble while it was still there: that is a new price. */
    override fun onRestart() { super.onRestart(); ready(yuan) }

    /** The keyboard is up and the first digit replaces what stands there. */
    private fun ready(e: EditText) { e.requestFocus(); e.selectAll() }

    private fun number(name: String, edited: () -> Unit) = ui.style(EditText(this)).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; imeOptions = EditorInfo.IME_ACTION_DONE
        filters = arrayOf(InputFilter.LengthFilter(12)); contentDescription = name; textSize = 24f * Lens.store.textScale; setSelectAllOnFocus(true)
        isSaveEnabled = false // the page keeps what was typed, and works out the rest
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) { if (!filling) edited() }
        })
    }

    private fun set(e: EditText, s: String) { filling = true; val f = e.filters; e.filters = emptyArray(); e.setText(s); e.filters = f; filling = false }

    /** Works out everything that was not typed. */
    private fun fill() {
        if (isDestroyed) return
        val m = Lens.money; val rate = m.rate; val c = m.coin
        val v = MoneyLogic.typed((if (fromMine) mine else yuan).text.toString())
        if (fromMine) set(yuan, v?.let { MoneyLogic.field(it.divide(rate, MathContext.DECIMAL64), 2) }.orEmpty())
        else set(mine, v?.let { MoneyLogic.field(it * rate, c.cents) }.orEmpty())
        val one = BigDecimal.ONE.divide(rate, MathContext.DECIMAL64)
        val back = if (one >= BigDecimal("0.1")) "${c.sign}1 ≈ ¥" + one.setScale(3, RoundingMode.HALF_UP).toPlainString() else "¥1 ≈ ${c.sign}" + rate.setScale(2, RoundingMode.HALF_UP).toPlainString()
        odd.visibility = if (m.typed != null && m.own == null) View.VISIBLE else View.GONE
        odd.text = "Not used: too far from the bank rate. How many yuan do you get for ${c.sign.trim()}1?"
        about.text = if (m.own != null) "$back, your own rate." else "$back, bank rate of ${m.day.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH))}. Your card, Alipay or a money changer may charge more."
        with(ui) {
            table.removeAllViews()
            table.put(text("At a glance", 18f, bold = true))
            for (n in listOf(1, 5, 10, 20, 50, 100, 200, 500, 1000)) table.put(row(), if (n == 1) 8 else 0).apply {
                val a = MoneyLogic.yuan(BigDecimal(n)); val b = MoneyLogic.show(BigDecimal(n) * rate, c)
                minimumHeight = dp(40); gravity = Gravity.CENTER_VERTICAL; contentDescription = "$a is about $b"
                addView(text(a, 17f, Ui.MUTED), LinearLayout.LayoutParams(0, -2, 1f)); addView(text(b, 17f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            }
        }
    }

    private fun choose() {
        val all = MoneyLogic.coins
        AlertDialog.Builder(this).setTitle("Your currency").setSingleChoiceItems(all.map { "${it.name}  (${it.code})" }.toTypedArray(), all.indexOf(Lens.money.coin)) { d, i ->
            d.dismiss()
            // The amount in yuan stays; what was typed in the old currency means nothing in the new one.
            Lens.store.home = all[i].code; if (fromMine) fromMine = false; recreate()
        }.setNegativeButton("Cancel", null).show()
    }
}
