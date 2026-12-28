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
class Said(val mine: Boolean, val text: String, var other: String, var back: String? = null) {
    var by = "" // what to say about who translated it, when that matters
    var wrong = "" // what Gemini found different from what was meant
}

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
    private val useAi get() = (Lens.store.talkAi || Lens.store.geminiOnly) && Lens.llm.usable
    /** Gemini alone, however long it takes. Without internet the phone does it, and the line says so. */
    private val gemini get() = Lens.store.geminiOnly && Lens.llm.online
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
            val book = icon(R.drawable.ic_people, "Phrases") { startActivity(Intent(this@TalkActivity, PhrasesActivity::class.java).putExtra("part", "phrases")) }
            auto = icon(R.drawable.ic_turns, "Take turns") { turns = !turns; paint(); status.text = if (turns) "Taking turns: after each translation, the other person's turn starts by itself." else "Taking turns is off." }
            smart = icon(R.drawable.ic_spark, "Use AI") {
                Lens.store.talkAi = !Lens.store.talkAi; paint()
                status.text = if (Lens.store.talkAi) if (Lens.store.phoneOnly) "Better wording from the AI on this phone. Nothing is sent." else "AI is on: better wording. Each sentence and the two before it go to your AI, about 150 tokens." else "AI is off. Works offline. Nothing is sent."
            }
            head.put(if (Lens.llm.usable) head("Talk", book, auto, smart) else head("Talk", book, auto))
            status = head.put(text("", 15f, Ui.MUTED).apply { minLines = 1; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, 10)
            get = head.put(button("Download Chinese speech", Ui.ACCENT) {
                get.isEnabled = false
                ears.download(Ears.CHINESE) { p -> if (isDestroyed) Unit else if (p.isEmpty()) check() else { status.text = p; get.isEnabled = !p.startsWith("Downloading") } }
            }).apply { visibility = View.GONE }
            if (Lens.store.talkAi) head.put(brain(), 4)
            rows = column().apply { setPadding(dp(16), dp(8), dp(16), dp(16)) }
            for ((res, words) in listOf(Pair(R.drawable.ic_mic, "Press I speak and talk in English. The phone says it in Chinese."),
                Pair(R.drawable.ic_talk, "Hold it out and press 请说中文. You see and hear their answer in English."),
                Pair(R.drawable.ic_edit, "Noise and accents make mistakes, so read what it heard. Tap a line to correct it.")))
                rows.put(row(), 20).apply {
                    gravity = Gravity.TOP
                    addView(badge(res, 44), LinearLayout.LayoutParams(dp(44), dp(44)))
                    addView(text(words, 16f, Ui.MUTED), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
                }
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
            me = button("", Ui.ACCENT) { listen(true) }.apply { minHeight = dp(84); textSize = 17f * Lens.store.textScale }
            them = button("", Ui.CORAL) { listen(false) }.apply { minHeight = dp(84); textSize = 17f * Lens.store.textScale }
            val bar = column().apply { setPadding(dp(16), dp(12), dp(16), dp(12)); setBackgroundColor(Ui.PANEL) }
            bar.put(type)
            for (b in listOf(me, them)) b.setPadding(dp(4), dp(8), dp(4), dp(8))
            bar.put(two(me, them), 10)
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
                    Lens.store.geminiOnly -> if (Lens.llm.online) "Ready. Gemini translates and checks every sentence. It takes a few seconds." else "${away()} The phone translates, less accurately."
                    useAi -> "Ready. Uses AI when online, the phone when not."
                    else -> "Works offline. Nothing is sent."
                }
            }
        }
        if (ears.possible) ears.installed(::tell) else tell(null)
    }

    private fun away() = if (Lens.store.tokensToday >= Lens.store.dailyCap) "Today's token budget is used up." else "No internet."

    private var mine = true
    private fun paint() {
        val on = ears.listening
        if (on && mine) { me.text = "Listening…\nTap to finish"; me.contentDescription = null } else ui.tall(me, "I speak", "English", R.drawable.ic_mic)
        if (on && !mine) { them.text = "请说话，说完点这里\nTap to finish"; them.contentDescription = null } else ui.tall(them, "请说中文", "They speak", R.drawable.ic_mic)
        ui.paint(auto, if (turns) Ui.ACCENT else Ui.RAISED)
        smart.visibility = if (Lens.store.geminiOnly) View.GONE else View.VISIBLE // nothing to choose then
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
        begin()
        lateinit var box: LinearLayout
        box = rows.put(card(), 12).apply {
            put(text(if (guesses.size == 1) (if (who) "Is this right?" else "这句对吗？ (Is this right?)") else if (who) "Which did you say?" else "您说的是哪一句？ (Which did they say?)", 16f, Ui.WARN, true))
            guesses.forEach { g -> put(button(g) { rows.removeView(box); said(who, g) }, 10) }
            put(button(if (who) "No, say it again" else "不对，再说一遍 (No, again)") { rows.removeView(box); listen(who) }, 10)
        }
        toEnd()
    }
    private var intro = true
    private fun begin() { if (intro) { intro = false; rows.removeAllViews() } }
    private fun toEnd() { scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }

    private fun earlier(all: List<Said>) = all.takeLast(2).map { (if (it.mine) "TRAVELLER: " else "LOCAL: ") + it.text }

    /** [old] is the line this corrects. [phone]: the reader chose the phone's translation for it. */
    private fun said(who: Boolean, t: String, old: Said? = null, phone: Boolean = false) {
        val known = TextLogic.phrase(t, Lens.phrases) != null // written by hand, so no AI is needed or better
        if (gemini && !known && !phone) { online(who, t, old); return }
        status.text = "Translating…"
        val id = ++turn
        val before = earlier(if (old == null) talk else talk.takeWhile { it !== old })
        val by = if (known || !Lens.store.geminiOnly) "" else if (phone) "Phone translation, less accurate" else "${away()} Phone translation, less accurate"
        val useAi = useAi && !phone
        if (useAi && !known) Lens.llm.wake() // for the sentences after this one
        val ask = if (useAi && !known && (Lens.llm.quick || Lens.llm.remembers(t, who, before))) Lens.net.submit(java.util.concurrent.Callable { Lens.llm.interpret(t, who, before).first }) else null
        val patience = (if (Lens.llm.ready) Lens.llm.patience else 5_000) + if (Lens.brain.awake) 3_000 else 0
        Lens.work.execute {
            // Six seconds is as long as two people will stand and wait; less when the connection is usually quick.
            val smart = ask?.let { runCatching { it.get(patience, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull() ?: null.also { _ -> it.cancel(true) } }
            val r = if (smart != null) Result.success(smart to false) else runCatching { Lens.interpret(t, who) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                r.fold({ (other, readyMade) ->
                    if (id == turn) status.text = if (ask != null && smart == null) "No AI answer in time. The simple translator did this one." else ""
                    val line = Said(who, t, other).also { it.by = by }
                    begin()
                    if (old != null) { talk -= old; cards.remove(old)?.let(rows::removeView) }
                    talk += line
                    Lens.trip.note("Talk", t, (if (who) "Me: " else "They: ") + "$t = $other", join = true)
                    val means = card(line, smart != null)
                    // A wrong price or a lost "not" is worse said aloud than read: the reader decides.
                    if (sound(line)) { if (shown && id == turn) speaker.say(other, who) { next(line, id) } }
                    else if (id == turn) status.text = "Check this one first, then press the speaker."
                    if (who && !readyMade) Lens.work.execute { line.back = Lens.readBack(other); runOnUiThread { if (!isDestroyed && line.other == other) means() } }
                }, { status.text = "Could not translate. Is the offline translation installed? See the first page." })
            }
        }
    }

    /** With Gemini alone: nothing else steps in, and Chinese is checked before it is said. */
    private fun online(who: Boolean, t: String, old: Said?) = with(ui) {
        val id = ++turn
        val before = earlier(if (old == null) talk else talk.takeWhile { it !== old })
        begin()
        val line = Said(who, t, ""); talk += line // now, so that what is said next is understood with it
        status.text = "Asking Gemini…"
        val box = rows.put(card(), 12).apply {
            if (!who) background = box(Ui.RAISED, 20)
            put(text((if (who) "You: " else "They: ") + t, 15f, Ui.MUTED)); put(text("…", 24f), 6)
        }
        toEnd()
        Lens.net.execute {
            val r = runCatching { Lens.llm.interpret(t, who, before, only = true).first }
            val zh = r.getOrNull()
            if (who && zh != null) {
                runOnUiThread { if (!isDestroyed && id == turn) status.text = "Checking what they will understand…" }
                val c = runCatching { Lens.llm.check(t, zh).first }.getOrNull()
                line.back = c?.back; line.wrong = c?.wrong ?: "Gemini could not check this one"
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                rows.removeView(box)
                r.fold({ other ->
                    line.other = other; line.by = "Gemini"
                    if (old != null) { talk -= old; cards.remove(old)?.let(rows::removeView) }
                    Lens.trip.note("Talk", t, (if (who) "Me: " else "They: ") + "$t = $other", join = true)
                    card(line, true)
                    if (!sound(line)) { if (id == turn) status.text = "Check this one first, then press the speaker." }
                    else if (id == turn) { status.text = ""; if (shown) speaker.say(other, who) { next(line, id) } }
                }, { e -> talk -= line; if (id == turn) status.text = ""; failed(who, t, old, e.message) })
            }
        }
    }

    /** No answer from Gemini: nothing was said, and a person decides what now. */
    private fun failed(who: Boolean, t: String, old: Said?, why: String?) = with(ui) {
        lateinit var box: LinearLayout
        box = rows.put(card(), 12).apply {
            put(text((if (who) "You: " else "They: ") + t, 15f, Ui.MUTED))
            put(text("Not translated: Gemini did not answer.", 16f, Ui.WARN, true), 6)
            put(text(why.orEmpty(), 14f, Ui.MUTED), 4)
            put(two(button("Try again", Ui.ACCENT) { rows.removeView(box); said(who, t, old) }, button("Phone translation") { rows.removeView(box); said(who, t, old, phone = true) }), 12)
        }
        toEnd()
    }

    private fun sound(l: Said) = l.wrong.isEmpty() && TextLogic.sameFigures(l.text, l.other) && TextLogic.sameNot(l.text, l.other)

    /** Hands-free: once it has been said, the other person's turn. */
    private fun next(line: Said, id: Int) { if (turns && shown && id == turn && line === talk.lastOrNull()) listen(!line.mine) }

    /** Returns what to call when the read-back text is known. */
    private fun card(line: Said, byAi: Boolean = false): () -> Unit = with(ui) {
        lateinit var show: () -> Unit
        var by: TextView? = null
        rows.put(card(), 12).apply {
            cards[line] = this
            if (!line.mine) background = box(Ui.RAISED, 20)
            put(text((if (line.mine) "You: " else "They: ") + line.text, 15f, Ui.MUTED).apply {
                // Fix a word that was misheard without saying it all again.
                contentDescription = "$text. Tap to correct it."
                setOnClickListener { type.setText(line.text); fixing = line; type.setSelection(line.text.length); type.requestFocus(); getSystemService(InputMethodManager::class.java).showSoftInput(type, 0) }
            })
            val big = put(text(line.other, if (line.mine) 28f else 24f), 6) // the Chinese is held out to somebody
            val figures = put(text("⚠  The numbers may be wrong. Check: ${line.text}", 15f, Ui.WARN, true), 6)
            val back = put(text("", 14f, Ui.MUTED), 6)
            if (line.by.isNotEmpty()) put(text(line.by, 14f, Ui.MUTED), 6).apply { by = this }
            fun means() { back.text = line.back?.let { if (line.by == "Gemini") "They will understand: $it" else "Rough check: $it" }; by?.text = line.by; back.visibility = if (line.back == null) View.GONE else View.VISIBLE
                figures.text = if (line.wrong.isNotEmpty()) "⚠  ${line.wrong}. Check: ${line.text}" else (if (TextLogic.sameFigures(line.text, line.other)) "⚠  A “not” may be lost or added" else "⚠  The numbers may be wrong") + ". Check: ${line.text}"
                figures.visibility = if (sound(line)) View.GONE else View.VISIBLE }
            show = ::means
            means()
            put(LinearLayout(context), 12).apply {
                fun add(b: Button) = addView(b.apply { setPadding(dp(4), 0, dp(4), 0) }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (childCount > 0) marginStart = dp(8) })
                add(icon(R.drawable.ic_sound, "Say again") { ears.cancel(); paint(); val id = turn; speaker.say(line.other, line.mine) { next(line, id) } })
                if (line.mine) add(icon(R.drawable.ic_big, "Show big") { Big.open(this@TalkActivity, line.other, line.text) })
                if (Lens.llm.usable && !byAi && (line.by.isEmpty() || Lens.store.geminiOnly)) {
                    val name = if (Lens.store.geminiOnly) "Ask Gemini" else "Ask AI"
                    lateinit var better: Button
                    better = button(name) {
                        if (gemini) { said(line.mine, line.text, line); return@button }
                        val id = turn
                        better.isEnabled = false; better.text = "Asking…"; status.text = if (Lens.llm.ready) "Sends this sentence and the two before it." else "Asking the AI on this phone. Nothing is sent."
                        val before = earlier(talk.takeWhile { it !== line })
                        Lens.net.execute {
                            val r = runCatching { Lens.llm.interpret(line.text, line.mine, before) }
                            runOnUiThread {
                                if (isDestroyed) return@runOnUiThread
                                r.fold({ (t, reply) ->
                                    line.other = t; line.back = null; big.text = t; if (id == turn) status.text = ""; means(); better.text = if (reply.fromPhone) "From phone AI" else if (reply.tokens == 0) "From AI" else "${reply.tokens} tokens"
                                    if (line.mine) Lens.work.execute { val b = Lens.readBack(t); runOnUiThread { if (!isDestroyed && line.other == t) { line.back = b; means() } } }
                                    if (shown && id == turn && sound(line)) speaker.say(t, line.mine) { next(line, id) }
                                }, { better.text = name; better.isEnabled = true; status.text = it.message })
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
            val page = column().apply { setPadding(dp(16), dp(4), dp(16), dp(32)) }
            page.put(card()).apply {
                put(row()).apply { addView(badge(R.drawable.ic_phrases, 44, Ui.CORAL), LinearLayout.LayoutParams(dp(44), dp(44))); addView(text("Emergency numbers", 18f, bold = true), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) }) }
                fun call(n: String, what: String) = button("$n\n$what", Color.rgb(176, 42, 34)) { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$n"))) }.apply {
                    textSize = 16f * Lens.store.textScale; minHeight = dp(76); setPadding(dp(4), dp(8), dp(4), dp(8)); contentDescription = "$what, $n"
                    text = android.text.SpannableString(text).apply { setSpan(android.text.style.RelativeSizeSpan(1.5f), 0, 3, 0); setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, 3, 0) }
                }
                put(two(call("110", "Police"), call("120", "Ambulance")), 14)
                put(two(call("119", "Fire"), call("122", "Traffic accident")), 12)
                put(text("Or show somebody nearby:", 15f, Ui.INK), 16)
                put(pictured("Call an ambulance for me", R.drawable.ic_big) { Big.open(this@PhrasesActivity, "请帮我打120叫救护车！\n我是外国人，不会说中文。", "Please call 120 for an ambulance! I am a foreigner and don't speak Chinese.") }, 10)
                put(pictured("Call the police for me", R.drawable.ic_big) { Big.open(this@PhrasesActivity, "请帮我打110报警！\n我是外国人，不会说中文。", "Please call 110 for the police! I am a foreigner and don't speak Chinese.") }, 10)
                put(text("The numbers open the dialler; you press call. A data-only SIM may not be able to call. Say or show the exact address: they may not see where you are. Operators may only speak Chinese, so ask someone nearby to talk if you can.", 14f, Ui.MUTED), 10)
            }
            page.put(card(), 16).apply {
                put(row()).apply { addView(badge(R.drawable.ic_hotel, 44), LinearLayout.LayoutParams(dp(44), dp(44))); addView(text("My hotel", 18f, bold = true), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) }) }
                val box = put(style(EditText(this@PhrasesActivity)).apply {
                    hint = "Paste the hotel name and address in Chinese"; isSingleLine = false; maxLines = 4; setText(Lens.store.stay)
                    contentDescription = "Hotel name and address in Chinese"
                }, 14)
                put(pictured("Show it to a driver", R.drawable.ic_big, Ui.ACCENT) {
                    Lens.store.stay = box.text.toString().trim()
                    if (Lens.store.stay.isEmpty()) box.requestFocus() else Big.open(this@PhrasesActivity, "请带我去这个地址：\n${Lens.store.stay}", "Please take me to this address")
                }, 10)
                fun hotel(use: (String) -> Unit) { val s = box.text.toString().trim(); if (s.isEmpty()) box.requestFocus() else use(s.replace(Regex("\\s+"), " ")) }
                put(two(pictured("Copy", R.drawable.ic_copy) { hotel { Places.copy(this@PhrasesActivity, it) } }, pictured("Find in Amap", R.drawable.ic_trip) { hotel { Places.search(this@PhrasesActivity, it) } }), 10)
                put(text("Kept on this phone only.", 14f, Ui.MUTED), 8)
                stay = box
            }
            hotel = page.getChildAt(page.childCount - 1); more = page.childCount
            val places = mutableListOf<Pair<String, View>>("Emergency numbers" to page.getChildAt(0), "My hotel" to hotel!!)
            for ((group, list) in Lens.phrases.groupBy { it.group }) page.put(column(), 24).apply {
                places += group to this
                put(text(group, 18f, bold = true))
                for (p in list) put(button("") { Big.open(this@PhrasesActivity, p.zh, p.english) }.apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10)); textSize = 16f * Lens.store.textScale
                    text = android.text.SpannableString("${p.english}\n${p.zh}").apply { setSpan(android.text.style.ForegroundColorSpan(Ui.MUTED), p.english.length, length, 0) }
                }, 8)
            }
            val scroll = ScrollView(this@PhrasesActivity).apply { addView(page) }
            // Straight to what is needed: nobody scrolls through the emergencies for a bowl of noodles.
            val jump = row().apply { setPadding(dp(16), 0, dp(8), dp(12))
                for ((name, v) in places) addView(button(name) { scroll.smoothScrollTo(0, v.top - dp(4)) }.apply { ui.paint(this, Ui.PANEL, 24, Ui.LINE) }, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(8) }) }
            setContentView(column().apply {
                fitsSystemWindows = true; setBackgroundColor(Ui.BACK)
                addView(column().apply { setPadding(dp(16), dp(16), dp(16), dp(12)); put(head(if (intent.getStringExtra("part") == null) "Emergency" else "Phrases")); put(text("Works offline. Tap a sentence to show it large and say it.", 14f, Ui.MUTED), 8) })
                addView(android.widget.HorizontalScrollView(this@PhrasesActivity).apply { isHorizontalScrollBarEnabled = false; addView(jump) })
                addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            })
            // Past the emergencies, which have a button of their own.
            val to = when (intent.getStringExtra("part")) { "hotel" -> hotel; "phrases" -> page.getChildAt(more + 1); else -> null }
            if (to != null) scroll.post { scroll.scrollTo(0, to.top - dp(4)) }
        }
    }
    private var hotel: View? = null; private var more = 0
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
