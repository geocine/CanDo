package dev.screenlens

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/** What you picked so far. Kept while the app runs, so a second menu page adds to it. */
object Order {
    val picked = linkedMapOf<String, Int>()
    var dishes: List<Dish> = emptyList()
    var lines: List<Line> = emptyList()
    var tilt = 0f
    var tokens = ""
}

/** Reads Chinese aloud with the phone's own voice. */
class Speaker(private val ctx: Context) {
    private class Engine(val name: String?) { var tts: TextToSpeech? = null; var ready = false }

    /** The phone's own choice, then Google's: Samsung's may lack a language that Google's has offline. */
    private fun engines() = listOf(Engine(null), Engine("com.google.android.tts"))
    // One set per language and never shared: an engine that has just spoken English went on to read Chinese with the English voice.
    private val chineseVoices = engines(); private val englishVoices = engines()
    private val all = chineseVoices + englishVoices
    private var turn = 0 // only the newest sentence may be spoken or start what comes after it

    /** [chinese] is the language of [what] itself, not of whoever listens. [then] runs once it has been said, unless something else was said or [hush] was called. Main thread only. */
    fun say(what: String, chinese: Boolean, then: (() -> Unit)? = null) {
        if (what.isBlank()) return
        val id = ++turn
        all.forEach { if (it.ready) it.tts?.stop() }
        attempt(0, id, what, chinese, then)
    }

    private fun attempt(i: Int, id: Int, what: String, chinese: Boolean, then: (() -> Unit)?) {
        if (id != turn) return
        val e = (if (chinese) chineseVoices else englishVoices).getOrNull(i)
        if (e == null) {
            Toast.makeText(ctx, "No offline ${if (chinese) "Chinese" else "English"} voice. Add one in Android settings, Text-to-speech.", Toast.LENGTH_LONG).show()
            return
        }
        fun go() { if (id == turn && !speak(e, what, chinese, id, then) { if (id == turn) attempt(i + 1, id, what, chinese, then) }) attempt(i + 1, id, what, chinese, then) }
        if (e.ready) { go(); return }
        e.tts?.shutdown()
        e.tts = TextToSpeech(ctx.applicationContext, { ok ->
            Lens.main.post { if (id == turn) { e.ready = ok == TextToSpeech.SUCCESS; if (e.ready) go() else attempt(i + 1, id, what, chinese, then) } }
        }, e.name)
    }

    /** False when this engine has no offline voice for the language, whatever the accent. */
    private fun speak(e: Engine, what: String, chinese: Boolean, id: Int, then: (() -> Unit)?, failed: () -> Unit): Boolean {
        val t = e.tts ?: return false
        val accents = if (chinese) listOf(Locale.SIMPLIFIED_CHINESE) else listOf(Locale.US, Locale.UK, Locale("en", "AU"), Locale("en", "IN"))
        if (accents.none { offline(t, it) }) return false
        // The wrong voice reading Chinese is worse than silence.
        val voice = t.voice?.locale?.let { runCatching { it.isO3Language }.getOrDefault(it.language) }
        android.util.Log.i("CanDo", "voice ${t.voice?.name} $voice for ${if (chinese) "Chinese" else "English"}") // never what is said
        if (voice != null && voice !in (if (chinese) setOf("zho", "chi", "cmn", "zh") else setOf("eng", "en"))) return false
        if (ctx.getSystemService(android.media.AudioManager::class.java).getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0)
            Toast.makeText(ctx, "The phone is muted. Press volume up, or show the text.", Toast.LENGTH_LONG).show()
        t.setSpeechRate(if (chinese) .85f else 1f)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(said: String?) = Unit
            override fun onDone(said: String?) { Lens.main.post { if (id == turn && said == "$id") then?.invoke() } }
            @Deprecated("Deprecated in Java") override fun onError(said: String?) { Lens.main.post { if (said == "$id") failed() } }
        })
        if (t.speak(what, TextToSpeech.QUEUE_FLUSH, null, "$id") == TextToSpeech.SUCCESS) return true
        e.ready = false
        return false
    }

    /** A voice that needs the internet would send the words away, and be silent on a plane. */
    private fun offline(t: TextToSpeech, lang: Locale): Boolean {
        if (t.setLanguage(lang) < TextToSpeech.LANG_AVAILABLE) return false
        val now = t.voice ?: return true
        if (!now.isNetworkConnectionRequired) return true
        val own = runCatching { t.voices }.getOrNull()?.firstOrNull {
            !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features && it.locale.language == now.locale.language && it.locale.country == now.locale.country
        }
        return own != null && t.setVoice(own) == TextToSpeech.SUCCESS
    }

    fun hush() { turn++; all.forEach { it.tts?.stop() } }
    fun close() { turn++; all.forEach { it.tts?.shutdown(); it.tts = null; it.ready = false } }
}

/** Keeps the screen on while a page is in use, but not when it is forgotten. */
class Awake(private val on: Activity) {
    private val sleep = Runnable { on.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); on.window.attributes = on.window.attributes.apply { screenBrightness = -1f } }
    fun touch() { on.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); Lens.main.removeCallbacks(sleep); Lens.main.postDelayed(sleep, 3 * 60_000L) }
    fun close() = Lens.main.removeCallbacks(sleep)
}

/** The photo or screen as a readable list. With prices it becomes a menu you can order from. */
class ListActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private val speaker by lazy { Speaker(this) }
    private lateinit var rows: LinearLayout
    private lateinit var note: TextView
    private lateinit var explain: Button
    private lateinit var order: Button
    private var filter = 0

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (Order.lines.isEmpty()) { finish(); return }
        with(ui) {
            rows = column()
            note = text("", 14f, Ui.MUTED)
            val top = column().apply { setPadding(dp(16), dp(16), dp(16), dp(32)) }
            top.put(text(if (menu) "Menu" else "Text on this screen", 26f, bold = true))
            top.put(note, 6)
            explain = button("Explain the dishes with AI", Ui.ACCENT) { askAi() }
            if (menu) {
                top.put(explain, 16)
                val names = listOf("All", "★ Marked on menu", "Not spicy")
                val chips = LinearLayout(context()).apply { gravity = Gravity.CENTER_VERTICAL }
                val made = names.mapIndexed { i, n -> button(n) { filter = i; show() }.also { chips.addView(it, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }) } }
                paint = { made.forEachIndexed { i, b -> paint(b, if (i == filter) Ui.ACCENT else Ui.RAISED) } }
                top.put(HorizontalScrollView(context()).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, 12)
            }
            top.put(rows, 16)
            val bar = LinearLayout(context()).apply { setPadding(dp(16), dp(10), dp(16), dp(10)); setBackgroundColor(Ui.PANEL) }
            order = button("", Ui.ACCENT) { startActivity(android.content.Intent(this@ListActivity, OrderActivity::class.java)) }
            bar.addView(icon(R.drawable.ic_back, "Back") { finish() }, LinearLayout.LayoutParams(dp(56), dp(48)).apply { marginEnd = dp(8) })
            bar.addView(order, LinearLayout.LayoutParams(0, -2, 1f))
            setContentView(column().apply {
                fitsSystemWindows = true; setBackgroundColor(Ui.BACK)
                addView(ScrollView(context()).apply { addView(top) }, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(bar, LinearLayout.LayoutParams(-1, -2))
            })
        }
    }

    private fun context(): Context = this
    private val menu get() = Order.dishes.any { it.price != null }
    private var paint = {}

    override fun onResume() { super.onResume(); if (!isFinishing) show() }
    override fun onStart() { super.onStart(); Front.enter() }
    override fun onStop() { super.onStop(); Front.leave() }
    override fun onDestroy() { speaker.close(); super.onDestroy() }

    private fun show() {
        paint()
        val ai = Order.dishes.any { it.about != null }
        note.text = when {
            !menu -> "Tap a line to hear it in Chinese."
            ai -> "Descriptions are the AI's best guess. Always ask staff about allergies. ★ marks are printed by the restaurant, not real sales figures. Prices marked “?” need a look at the menu. ${Order.tokens}"
            else -> "★ marks are printed by the restaurant, not real sales figures. Check prices marked “?” on the menu."
        }
        val shown = Order.dishes.filter { filter == 0 || (filter == 1 && it.mark != null) || (filter == 2 && it.spicy == 0) }
        rows.removeAllViews()
        with(ui) {
            if (shown.isEmpty()) rows.put(text(if (filter == 1) "No dishes are marked on this menu." else "Not known yet. Press “Explain the dishes with AI” first.", 16f, Ui.MUTED))
            for (d in shown) rows.put(card(), 10).apply {
                val head = LinearLayout(context)
                head.addView(text(d.english ?: d.zh, 18f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                val mine = Lens.money.beside(if (menu) d.price.orEmpty() else d.zh) // beside the price, never in it: the rate changes and the menu does not
                if (menu) head.addView(column().apply {
                    setPadding(dp(12), 0, 0, 0)
                    addView(text(d.price ?: "?", 18f, if (d.price?.endsWith("?") != false) Ui.WARN else Ui.INK, true).apply { gravity = Gravity.END })
                    if (mine.isNotEmpty()) addView(text(mine.replace(" · ", "\n"), 14f, Ui.MUTED).apply { gravity = Gravity.END })
                })
                put(head)
                if (d.english != null) put(text(d.zh, 16f, Ui.MUTED), 2)
                if (!menu && mine.isNotEmpty()) put(text(mine.replace(" · ", "\n"), 15f, Ui.GOOD), 4)
                d.mark?.let { put(text("★ $it", 14f, Ui.WARN, true), 6) }
                val more = listOfNotNull(d.about, d.spicy?.let { listOf("Not spicy", "Mild", "Spicy", "Very spicy").getOrNull(it) }).joinToString(" · ")
                if (more.isNotEmpty()) put(text(more, 15f), 6)
                setOnClickListener { speaker.say(d.zh, true) }
                contentDescription = listOfNotNull(d.english, d.zh, d.price, mine.ifEmpty { null }, d.mark, more).joinToString(", ")
                if (menu && (d.price != null || d.about != null)) {
                    val n = Order.picked[d.zh] ?: 0
                    val step = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.END }
                    fun change(by: Int) { val v = n + by; if (v <= 0) Order.picked.remove(d.zh) else Order.picked[d.zh] = v; show() }
                    if (n > 0) {
                        step.addView(button("−") { change(-1) }.apply { contentDescription = "One less" }, LinearLayout.LayoutParams(dp(56), -2))
                        step.addView(text("$n", 18f, bold = true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(44), -2))
                    }
                    step.addView(button(if (n > 0) "+" else "Add") { change(1) }.apply { if (n > 0) contentDescription = "One more" }, LinearLayout.LayoutParams(if (n > 0) dp(56) else -2, -2))
                    put(step, 8)
                }
            }
        }
        val count = Order.picked.values.sum()
        order.visibility = if (menu || count > 0) View.VISIBLE else View.GONE
        order.isEnabled = count > 0
        order.text = if (count > 0) "Show order to staff ($count)" else "Add dishes to order"
    }

    private fun askAi() {
        explain.isEnabled = false; explain.text = "Reading the menu…"
        Lens.net.execute {
            val r = runCatching { Lens.llm.menu(Order.lines, Order.tilt) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                explain.isEnabled = true
                r.fold({ (found, reply) ->
                    if (found.isEmpty()) explain.text = "No dishes found. Try again"
                    else {
                        // Keep what was already picked when the AI corrects a misread name.
                        val byLine = Order.dishes.associateBy { it.id }
                        val moved = found.mapNotNull { d -> byLine[d.id]?.takeIf { it.zh != d.zh }?.let { old -> Order.picked.remove(old.zh)?.let { d.zh to it } } }
                        moved.forEach { (zh, n) -> Order.picked[zh] = (Order.picked[zh] ?: 0) + n }
                        Order.dishes = found
                        explain.text = "Explain again"
                    }
                    Order.tokens = "${reply.tokens} tokens · ${reply.via}"
                    show()
                }, { explain.text = "Try again"; note.text = it.message })
            }
        }
    }
}

/** Big Chinese text to hold up to staff. The sentences are fixed and checked, never machine translated. */
class OrderActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private val speaker by lazy { Speaker(this) }
    private lateinit var big: TextView

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        with(ui) {
            big = TextView(this@OrderActivity).apply { textSize = 30f; setTextColor(Color.BLACK); setLineSpacing(0f, 1.25f); background = box(Color.WHITE, 20); setPadding(dp(20), dp(20), dp(20), dp(20)) }
            val page = column().apply { setPadding(dp(16), dp(16), dp(16), dp(32)) }
            page.put(big)
            page.put(button("Say it in Chinese", Ui.ACCENT) { speaker.say(big.text.toString(), true) }, 16)
            page.put(card(), 16).apply {
                put(text("Add to the card", 18f, bold = true))
                for ((en, zh) in WISHES) put(CheckBox(context), 4).apply {
                    text = "$en  $zh"; textSize = 16f; setTextColor(Ui.INK); minHeight = dp(48)
                    buttonTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
                    isChecked = zh in Lens.store.wishes
                    setOnCheckedChangeListener { _, on -> Lens.store.wishes = if (on) Lens.store.wishes + zh else Lens.store.wishes - zh; show() }
                }
                put(text("An allergy card is not a guarantee. Kitchens share woks and oil.", 14f, Ui.MUTED), 8)
            }
            page.put(button("Clear the order") { Order.picked.clear(); finish() }, 16)
            page.put(button("Back") { finish() })
            setContentView(ScrollView(this@OrderActivity).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) })
        }
        show()
    }

    override fun onStart() { super.onStart(); Front.enter() }
    override fun onStop() { super.onStop(); Front.leave() }
    override fun onDestroy() { speaker.close(); super.onDestroy() }

    private fun show() {
        val wishes = WISHES.map { it.second }.filter { it in Lens.store.wishes }
        big.text = buildString {
            append("你好，我要点：\n")
            Order.picked.forEach { (zh, n) -> append(zh).append(" × ").append(n).append('\n') }
            wishes.forEach { append(it).append("。\n") }
            append("谢谢！")
        }
    }

    companion object {
        const val TOTAL = "请问一共多少钱"
        val WISHES = listOf(
            "Not spicy" to "不要辣", "Less spicy" to "少放辣", "No cilantro" to "不要香菜", "No pork" to "我不吃猪肉",
            "Vegetarian" to "我吃素，不吃肉和海鲜", "Peanut allergy" to "我对花生过敏", "Seafood allergy" to "我对海鲜过敏",
            "How much in total?" to TOTAL,
        )
    }
}
