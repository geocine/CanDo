package dev.screenlens

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.speech.tts.TextToSpeech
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
    private var tts: TextToSpeech? = null
    fun say(zh: String) {
        val t = tts
        if (t != null) { speak(t, zh); return }
        tts = TextToSpeech(ctx.applicationContext) { ok -> tts?.let { if (ok == TextToSpeech.SUCCESS) speak(it, zh) else missing() } }
    }
    private fun speak(t: TextToSpeech, zh: String) {
        if (t.setLanguage(Locale.SIMPLIFIED_CHINESE) < TextToSpeech.LANG_AVAILABLE) { missing(); return }
        t.setSpeechRate(.85f)
        t.speak(zh, TextToSpeech.QUEUE_FLUSH, null, "zh")
    }
    private fun missing() = Toast.makeText(ctx, "No Chinese voice on this phone. Add one in Settings, Text-to-speech.", Toast.LENGTH_LONG).show()
    fun close() { tts?.shutdown(); tts = null }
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
                paint = { made.forEachIndexed { i, b -> b.background = box(if (i == filter) Ui.ACCENT else Ui.RAISED, 12) } }
                top.put(HorizontalScrollView(context()).apply { isHorizontalScrollBarEnabled = false; addView(chips) }, 12)
            }
            top.put(rows, 16)
            val bar = LinearLayout(context()).apply { setPadding(dp(16), dp(10), dp(16), dp(10)); setBackgroundColor(Ui.PANEL) }
            order = button("", Ui.ACCENT) { startActivity(android.content.Intent(this@ListActivity, OrderActivity::class.java)) }
            bar.addView(button("Back") { finish() }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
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
                if (menu) head.addView(text(d.price ?: "?", 18f, if (d.price?.endsWith("?") != false) Ui.WARN else Ui.INK, true).apply { setPadding(dp(12), 0, 0, 0) })
                put(head)
                if (d.english != null) put(text(d.zh, 16f, Ui.MUTED), 2)
                d.mark?.let { put(text("★ $it", 14f, Ui.WARN, true), 6) }
                val more = listOfNotNull(d.about, d.spicy?.let { listOf("Not spicy", "Mild", "Spicy", "Very spicy").getOrNull(it) }).joinToString(" · ")
                if (more.isNotEmpty()) put(text(more, 15f), 6)
                setOnClickListener { speaker.say(d.zh) }
                contentDescription = listOfNotNull(d.english, d.zh, d.price, d.mark, more).joinToString(", ")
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
                        found.forEach { d -> byLine[d.id]?.takeIf { it.zh != d.zh }?.let { old -> Order.picked.remove(old.zh)?.let { Order.picked[d.zh] = it } } }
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
            page.put(button("Say it in Chinese", Ui.ACCENT) { speaker.say(big.text.toString()) }, 16)
            page.put(card(), 16).apply {
                put(text("Add to the card", 18f, bold = true))
                for ((en, zh) in WISHES) put(CheckBox(context), 4).apply {
                    text = "$en  $zh"; textSize = 16f; setTextColor(Ui.INK); minHeight = dp(48)
                    buttonTintList = android.content.res.ColorStateList.valueOf(Ui.GOOD)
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

    private companion object {
        val WISHES = listOf(
            "Not spicy" to "不要辣", "Less spicy" to "少放辣", "No cilantro" to "不要香菜", "No pork" to "我不吃猪肉",
            "Vegetarian" to "我吃素，不吃肉和海鲜", "Peanut allergy" to "我对花生过敏", "Seafood allergy" to "我对海鲜过敏",
            "How much in total?" to "请问一共多少钱",
        )
    }
}
