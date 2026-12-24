package dev.screenlens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** One thing somebody said. [mine] is the traveller, in English. */
class Said(val mine: Boolean, val text: String, var other: String, var back: String? = null)

/** Two people, one phone: each speaks their own language and hears the other's. Works without internet. */
class TalkActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private val speaker by lazy { Speaker(this) }
    private val ears by lazy { Ears(this) }
    private lateinit var rows: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var get: Button
    private lateinit var me: Button
    private lateinit var them: Button
    private lateinit var auto: Button
    private lateinit var smart: Button
    private val useAi get() = Lens.store.talkAi && Lens.llm.configured
    private fun Button.tight() = apply { setPadding(ui.dp(4), 0, ui.dp(4), 0) }
    private lateinit var type: EditText
    private val talk = mutableListOf<Said>() // in memory only
    private var fixing: Said? = null // the line whose words are being corrected
    private val cards = mutableMapOf<Said, View>()
    private var turns = false // hands-free: the other person's turn starts by itself
    private var shown = false
    private var turn = 0 // what an older turn started must not talk over a newer one
    private val awake by lazy { Awake(this) }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        with(ui) {
            val head = column().apply { setPadding(dp(16), dp(16), dp(16), dp(8)) }
            head.put(text("Talk", 26f, bold = true))
            status = head.put(text("", 15f, Ui.MUTED).apply { minLines = 1; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, 4)
            get = head.put(button("Download Chinese speech", Ui.ACCENT) {
                get.isEnabled = false
                ears.download(Ears.CHINESE) { p -> if (isDestroyed) Unit else if (p.isEmpty()) check() else { status.text = p; get.isEnabled = !p.startsWith("Downloading") } }
            }).apply { visibility = View.GONE }
            head.put(LinearLayout(context()), 12).apply {
                addView(button("Phrases") { startActivity(Intent(context, PhrasesActivity::class.java)) }.tight(), LinearLayout.LayoutParams(0, -2, 1f))
                auto = button("Take turns") { turns = !turns; paint(); status.text = if (turns) "After each translation, the other person's turn starts by itself." else "" }.tight()
                addView(auto, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
                smart = button("Use AI") {
                    Lens.store.talkAi = !Lens.store.talkAi; paint()
                    status.text = if (Lens.store.talkAi) "Better wording when online. Each sentence and the two before it go to your AI, about 150 tokens." else "Works offline. Nothing is sent."
                }.tight()
                if (Lens.llm.configured) addView(smart, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
            }
            rows = column().apply { setPadding(dp(16), dp(8), dp(16), dp(16)) }
            rows.put(text("Press I speak and talk in English. The phone says it in Chinese.\n\nThen hold it out and press 点这里说中文 for their answer. You see and hear it in English.\n\nA noisy street or a strong accent makes mistakes, so read what it heard. Tap a line to correct it.", 16f, Ui.MUTED))
            scroll = ScrollView(context()).apply { addView(rows) }
            type = style(EditText(context())).apply {
                hint = "Or type, in English or Chinese"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                imeOptions = EditorInfo.IME_ACTION_SEND
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                    override fun afterTextChanged(s: android.text.Editable?) { if (s.isNullOrEmpty()) fixing = null } // cleared: something new, not a correction
                })
                setOnEditorActionListener { _, _, _ ->
                    val t = text.toString().trim()
                    if (t.isNotEmpty()) { val old = fixing; setText(""); hideKeys(); ears.cancel(); paint(); said(old?.mine ?: !TextLogic.isChinese(t), t, old) }
                    true
                }
            }
            me = button("I speak\nEnglish", Ui.ACCENT) { listen(true) }.apply { minHeight = dp(76) }
            them = button("点这里说中文\nThey speak", Ui.CORAL) { listen(false) }.apply { minHeight = dp(76) }
            val bar = column().apply { setPadding(dp(16), dp(12), dp(16), dp(12)); setBackgroundColor(Ui.PANEL) }
            bar.put(type)
            bar.put(LinearLayout(context()), 10).apply {
                addView(me, LinearLayout.LayoutParams(0, -2, 1f)); addView(them, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
            }
            setContentView(LinearLayout(context()).apply {
                orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(Ui.BACK)
                addView(head); addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); addView(bar)
            })
        }
        paint()
        if (s == null) startAsked(intent)
    }

    /** From a sentence held up to somebody: straight to their answer. */
    private fun startAsked(i: Intent) { if (i.getBooleanExtra("answer", false)) scroll.postDelayed({ if (shown) listen(false) }, 400) }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); startAsked(i) }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (r.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED && shown && !ears.listening) listen(mine)
    }

    private fun context(): Context = this

    override fun onStart() { super.onStart(); Front.enter(); shown = true; awake.touch(); check() }
    override fun onStop() { super.onStop(); Front.leave(); shown = false; turn++; awake.close(); ears.cancel(); speaker.hush(); paint() }
    override fun onDestroy() { ears.close(); speaker.close(); super.onDestroy() }

    private fun hideKeys() { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(type.windowToken, 0); type.clearFocus() }

    /** Asks both parts, then says one thing. */
    private fun check() {
        fun tell(have: List<String>?) = Lens.work.execute {
            val words = Lens.isModelReady()
            runOnUiThread {
                if (isDestroyed || ears.listening) return@runOnUiThread
                val zh = have != null && Ears.CHINESE in have
                get.isEnabled = true; get.visibility = if (zh || !ears.possible) View.GONE else View.VISIBLE
                status.text = when {
                    !words -> "Offline translation is not installed. Download it on the first page, before you fly."
                    !ears.possible -> "This phone cannot recognise speech offline. Typing still works."
                    have == null -> "Android does not say whether Chinese speech is installed. Try it once in airplane mode."
                    !zh -> "Chinese speech is not on this phone yet. Download it before you fly."
                    useAi -> "Ready. Uses AI when online, the phone when not."
                    else -> "Works offline. Nothing is sent."
                }
            }
        }
        if (ears.possible) ears.installed(::tell) else tell(null)
    }

    private var mine = true
    private fun paint() {
        val on = ears.listening
        me.text = if (on && mine) "Listening…\nTap to finish" else "I speak\nEnglish"
        them.text = if (on && !mine) "请说话，说完点这里\nTap to finish" else "点这里说中文\nThey speak"
                ui.paint(auto, if (turns) Ui.ACCENT else Ui.RAISED)
        ui.paint(smart, if (useAi) Ui.ACCENT else Ui.RAISED)
    }

    private fun listen(who: Boolean) {
        if (ears.listening) { if (who == mine) { ears.stop(); return } else ears.cancel() }
        hideKeys(); speaker.hush(); turn++; awake.touch()
        mine = who
        status.text = if (who) "Speak English now" else "请说中文 (they speak now)"
        ears.listen(if (who) Ears.english else Ears.CHINESE, { status.text = it }) { t, why ->
            paint()
            when (t.size) {
                0 -> { status.text = why; if (why == Ears.QUIET) { turns = false; paint() } }
                1 -> if (why.isEmpty()) said(who, t[0]) else which(who, t)
                else -> which(who, t)
            }
        }
        paint()
    }

    /** The guesses disagree on a "not" or a number, so a person decides before anything is translated. */
    private fun which(who: Boolean, guesses: List<String>) = with(ui) {
        status.text = ""
        if (talk.isEmpty()) rows.removeAllViews()
        lateinit var box: LinearLayout
        box = rows.put(card(), 12).apply {
            put(text(if (guesses.size == 1) (if (who) "Is this right?" else "这句对吗？ (Is this right?)") else if (who) "Which did you say?" else "您说的是哪一句？ (Which did they say?)", 16f, Ui.WARN, true))
            guesses.forEach { g -> put(button(g) { rows.removeView(box); said(who, g) }, 10) }
            put(button(if (who) "No, say it again" else "不对，再说一遍 (No, again)") { rows.removeView(box); listen(who) }, 10)
        }
        toEnd()
    }
    private fun toEnd() { scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }

    private fun earlier(all: List<Said>) = all.takeLast(2).map { (if (it.mine) "TRAVELLER: " else "LOCAL: ") + it.text }

    /** [old] is the line this corrects. */
    private fun said(who: Boolean, t: String, old: Said? = null) {
        status.text = "Translating…"
        val id = ++turn
        val before = earlier(if (old == null) talk else talk.takeWhile { it !== old })
        val ask = if (useAi) Lens.net.submit(java.util.concurrent.Callable { Lens.llm.interpret(t, who, before).first }) else null
        Lens.work.execute {
            // Six seconds is as long as two people will stand and wait.
            val smart = ask?.let { runCatching { it.get(6, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull() }
            val r = if (smart != null) Result.success(smart to false) else runCatching { Lens.interpret(t, who) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                r.fold({ (other, readyMade) ->
                    if (id == turn) status.text = if (ask != null && smart == null) "AI not reachable. The phone translated this." else ""
                    val line = Said(who, t, other)
                    if (talk.isEmpty()) rows.removeAllViews()
                    if (old != null) { talk -= old; cards.remove(old)?.let(rows::removeView) }
                    talk += line
                    val means = card(line, smart != null)
                    if (shown && id == turn) speaker.say(other, who) { next(line, id) }
                    if (who && !readyMade) Lens.work.execute { line.back = Lens.readBack(other); runOnUiThread { if (!isDestroyed && line.other == other) means() } }
                }, { status.text = "Could not translate. Is the offline translation installed? See the first page." })
            }
        }
    }

    /** Hands-free: once it has been said, the other person's turn. */
    private fun next(line: Said, id: Int) { if (turns && shown && id == turn && line === talk.lastOrNull()) listen(!line.mine) }

    /** Returns what to call when the read-back text is known. */
    private fun card(line: Said, byAi: Boolean = false): () -> Unit = with(ui) {
        lateinit var show: () -> Unit
        rows.put(card(), 12).apply {
            cards[line] = this
            put(text((if (line.mine) "You: " else "They: ") + line.text, 15f, Ui.MUTED).apply {
                // Fix a word that was misheard without saying it all again.
                contentDescription = "$text. Tap to correct it."
                setOnClickListener { type.setText(line.text); fixing = line; type.setSelection(line.text.length); type.requestFocus(); getSystemService(InputMethodManager::class.java).showSoftInput(type, 0) }
            })
            val big = put(text(line.other, 22f), 6)
            val figures = put(text("⚠  The numbers may be wrong. Check: ${line.text}", 15f, Ui.WARN, true), 6)
            val back = put(text("", 14f, Ui.MUTED), 6)
            fun means() { back.text = line.back?.let { "Rough check: $it" }; back.visibility = if (line.back == null) View.GONE else View.VISIBLE
                figures.visibility = if (TextLogic.sameFigures(line.text, line.other)) View.GONE else View.VISIBLE }
            show = ::means
            means()
            put(LinearLayout(context), 12).apply {
                fun add(b: Button) = addView(b.apply { setPadding(dp(4), 0, dp(4), 0) }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (childCount > 0) marginStart = dp(8) })
                add(button("Say again") { ears.cancel(); paint(); val id = turn; speaker.say(line.other, line.mine) { next(line, id) } })
                if (line.mine) add(button("Show big") { Big.open(this@TalkActivity, line.other, line.text) })
                if (Lens.llm.configured && !byAi) {
                    lateinit var better: Button
                    better = button("Ask AI") {
                        val id = turn
                        better.isEnabled = false; better.text = "Asking…"; status.text = "Sends this sentence and the two before it."
                        val before = earlier(talk.takeWhile { it !== line })
                        Lens.net.execute {
                            val r = runCatching { Lens.llm.interpret(line.text, line.mine, before) }
                            runOnUiThread {
                                if (isDestroyed) return@runOnUiThread
                                r.fold({ (t, reply) ->
                                    line.other = t; line.back = null; big.text = t; if (id == turn) status.text = ""; means(); better.text = "${reply.tokens} tokens"
                                    if (shown && id == turn) speaker.say(t, line.mine) { next(line, id) }
                                }, { better.text = "Ask AI"; better.isEnabled = true; status.text = it.message })
                            }
                        }
                    }
                    add(better)
                }
            }
        }
        toEnd()
        show
    }
}

/** Ready-made sentences and emergency numbers. The Chinese is written out in advance, so nothing here depends on a translation. */
class PhrasesActivity : Activity() {
    private val ui by lazy { Ui(this) }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        with(ui) {
            val page = column().apply { setPadding(dp(16), dp(16), dp(16), dp(32)) }
            page.put(text("Phrases and emergency", 26f, bold = true))
            page.put(text("Works offline. Tap a sentence to show it large and say it.", 15f, Ui.MUTED), 4)
            page.put(card(), 16).apply {
                put(text("Emergency numbers in mainland China", 18f, bold = true))
                for ((n, what) in listOf("110" to "Police", "120" to "Ambulance", "119" to "Fire", "122" to "Traffic accident"))
                    put(button("$what  $n", Color.rgb(176, 42, 34)) { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$n"))) }, 10)
                put(text("Or ask someone nearby to call for you:", 15f, Ui.INK), 14)
                put(button("Show: call an ambulance") { Big.open(this@PhrasesActivity, "请帮我打120叫救护车！\n我是外国人，不会说中文。", "Please call 120 for an ambulance! I am a foreigner and don't speak Chinese.") }, 10)
                put(button("Show: call the police") { Big.open(this@PhrasesActivity, "请帮我打110报警！\n我是外国人，不会说中文。", "Please call 110 for the police! I am a foreigner and don't speak Chinese.") }, 10)
                put(text("The numbers open the dialler; you press call. A data-only SIM may not be able to call. Say or show the exact address: they may not see where you are. Operators may only speak Chinese, so ask someone nearby to talk if you can.", 14f, Ui.MUTED), 10)
            }
            page.put(card(), 16).apply {
                put(text("Where I'm staying", 18f, bold = true))
                val box = put(style(EditText(this@PhrasesActivity)).apply {
                    hint = "Paste the hotel name and address in Chinese"; isSingleLine = false; maxLines = 4; setText(Lens.store.stay)
                    contentDescription = "Hotel name and address in Chinese"
                }, 10)
                put(button("Show it to a driver", Ui.ACCENT) {
                    Lens.store.stay = box.text.toString().trim()
                    if (Lens.store.stay.isEmpty()) box.requestFocus() else Big.open(this@PhrasesActivity, "请带我去这个地址：\n${Lens.store.stay}", "Please take me to this address")
                }, 10)
                put(text("Kept on this phone only.", 14f, Ui.MUTED), 8)
                stay = box
            }
            for ((group, list) in Lens.phrases.groupBy { it.group }) page.put(card(), 16).apply {
                put(text(group, 18f, bold = true))
                for (p in list) put(button("${p.english}\n${p.zh}") { Big.open(this@PhrasesActivity, p.zh, p.english) }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, 8)
            }
            setContentView(ScrollView(this@PhrasesActivity).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) })
        }
    }
    private var stay: EditText? = null

    override fun onStart() { super.onStart(); Front.enter() }
    override fun onStop() { super.onStop(); Front.leave(); stay?.let { Lens.store.stay = it.text.toString().trim() } }
}

/** One sentence, as large as fits, to hold up to somebody. */
class Big : Activity() {
    private val awake by lazy { Awake(this) }
    private val speaker by lazy { Speaker(this) }
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val ui = Ui(this); val zh = intent.getStringExtra("zh").orEmpty()
        awake.touch()
        window.attributes = window.attributes.apply { screenBrightness = 1f }
        with(ui) {
            val page = column().apply { fitsSystemWindows = true; setBackgroundColor(Color.WHITE); setPadding(dp(20), dp(20), dp(20), dp(20)) }
            val words = TextView(this@Big).apply { text = zh; setTextColor(Color.BLACK); gravity = Gravity.CENTER; setLineSpacing(0f, 1.15f) }
            if (zh.length <= 60) words.setAutoSizeTextTypeUniformWithConfiguration(24, 72, 2, android.util.TypedValue.COMPLEX_UNIT_SP) else words.textSize = 32f
            page.addView(if (zh.length <= 60) words else ScrollView(this@Big).apply { isFillViewport = true; addView(words) }, LinearLayout.LayoutParams(-1, 0, 1f))
            page.put(text(intent.getStringExtra("en").orEmpty(), 15f, Color.DKGRAY).apply { gravity = Gravity.CENTER })
            page.put(button("Say it", Ui.ACCENT) { speaker.say(zh, true) }, 16)
            page.put(button("They answer  点这里说中文") { startActivity(Intent(this@Big, TalkActivity::class.java).putExtra("answer", true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)); finish() }, 10)
            page.put(button("Close") { finish() }, 10)
            setContentView(page)
        }
        if (s == null) speaker.say(zh, true)
    }
    override fun onStart() { super.onStart(); Front.enter() }
    override fun onStop() { super.onStop(); Front.leave(); speaker.hush(); awake.close() }
    override fun onDestroy() { speaker.close(); super.onDestroy() }

    companion object {
        fun open(from: Activity, zh: String, en: String) = from.startActivity(Intent(from, Big::class.java).putExtra("zh", zh).putExtra("en", en))
    }
}
