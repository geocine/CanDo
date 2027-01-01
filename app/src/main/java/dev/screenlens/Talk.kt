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

/** What Gemini made of a sentence, and what it found wrong with that. */
private class Made(val other: String, val back: String?, val wrong: String)

/**
 * Two people, one phone: each speaks their own language and hears the other's. Works without internet.
 * One thing at a time fills the page: the words being said, the reader's own words to look over, or the conversation.
 */
class TalkActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private val speaker by lazy { Speaker(this) }
    private val ears by lazy { Ears(this, Far()) { Lens.store.pause } }
    private lateinit var rows: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var clear: Button
    private lateinit var get: Button
    private lateinit var me: Button
    private lateinit var them: Button
    private lateinit var auto: Button
    private lateinit var gear: Button
    private val useAi get() = (Lens.store.talkAi || Lens.store.geminiOnly) && Lens.llm.usable
    /** Gemini alone, however long it takes. Without internet the phone does it, and the line says so. */
    private val gemini get() = Lens.store.geminiOnly && Lens.llm.online
    private val talk = mutableListOf<Said>() // in memory only
    private val cards = mutableMapOf<Said, View>()
    private val draws = mutableMapOf<Said, () -> Unit>() // each card again, after the eye was pressed
    private var small: () -> Unit = {} // makes the newest line one of the old ones
    private var turns = false // hands-free: the other person's turn starts by itself
    private var shown = false
    private var turn = 0 // what an older turn started must not talk over a newer one
    private val awake by lazy { Awake(this) }

    private lateinit var page: LinearLayout // the words, live or to be corrected
    private lateinit var title: TextView
    private lateinit var pulse: View
    private lateinit var words: EditText
    private lateinit var others: LinearLayout // what else it may have been
    private lateinit var again: View
    private var editing = false
    private var kept = "" // written or said, but not sent yet
    private var spoken = false // the words on the page were said by the reader, whatever they look like now
    private var keptSpoken = false
    private var start = "" // what was there before "Say more"
    private var adding = false
    private var fixing: Said? = null // the line whose words are being corrected
    private val desk = java.util.concurrent.Executors.newFixedThreadPool(3)
    private class Early(val who: Boolean, val text: String, val before: List<String>, val made: java.util.concurrent.Future<Made>)
    private var early: Early? = null // translated while the reader still looks it over, or while the speaker may still go on

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        turns = Lens.store.turns
        ears.settled = { ahead(mine, start + it) }
        ears.note = { status.text = it }
        ears.level = { pulse.scaleX = it.coerceAtLeast(.02f) }
        with(ui) {
            val head = column().apply { setPadding(dp(16), dp(16), dp(16), dp(8)) }
            val book = icon(R.drawable.ic_people, "Phrases") { startActivity(Intent(this@TalkActivity, PhrasesActivity::class.java).putExtra("part", "phrases")) }
            auto = icon(R.drawable.ic_turns, "Take turns") { turns = !turns; Lens.store.turns = turns; paint(); status.text = if (turns) if (Lens.store.aloud) "Taking turns: after each translation, the other person's turn starts by itself." else "Taking turns: press the speaker on a translation, and the other person's turn starts after it." else "Taking turns is off." }
            gear = icon(R.drawable.ic_settings, "Talk settings") { quit(); options() }
            clear = icon(R.drawable.ic_delete, "Clear the conversation") { if (sure) wipe() else ask(true) }.apply { visibility = View.GONE }
            head.put(head("Talk", clear, book, auto, gear)).apply {
                (getChildAt(1) as TextView).apply { maxLines = 1; gravity = Gravity.CENTER_VERTICAL; layoutParams.height = dp(48); setAutoSizeTextTypeUniformWithConfiguration(10, (24 * Lens.store.textScale).toInt().coerceAtLeast(11), 1, android.util.TypedValue.COMPLEX_UNIT_SP) } // five buttons leave it little room
            }
            status = text("", 15f, Ui.MUTED).apply { minLines = 1; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
            head.put(status, 6)
            get = head.put(button("Download Chinese speech", Ui.ACCENT) {
                get.isEnabled = false
                ears.download(Ears.CHINESE) { p -> if (isDestroyed) Unit else if (p.isEmpty()) check() else { status.text = p; get.isEnabled = !p.startsWith("Downloading") } }
            }).apply { visibility = View.GONE }
            if (Lens.store.talkAi) head.put(brain(), 4)
            rows = column().apply { setPadding(dp(16), dp(8), dp(16), dp(16)) }
            greet(); if (!Lens.store.talked) explain()
            scroll = ScrollView(context()).apply { addView(rows) }

            page = column().apply { setPadding(dp(20), dp(12), dp(20), dp(12)); visibility = View.GONE }
            title = page.put(text("", 16f, Ui.ACCENT, true))
            pulse = View(context()).apply { background = box(Ui.ACCENT, 2); pivotX = 0f }
            page.addView(pulse, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(10) })
            words = EditText(context()).apply {
                textSize = 30f * Lens.store.textScale; setTextColor(Ui.INK); setHintTextColor(Ui.MUTED); background = null; gravity = Gravity.TOP; setLineSpacing(0f, 1.12f)
                setPadding(0, dp(12), 0, dp(12))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
                imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                setHorizontallyScrolling(false); maxLines = 100 // wraps, and its Enter key still sends
                addTextChangedListener(object : android.text.TextWatcher {
                    private var had = false
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                    override fun afterTextChanged(s: android.text.Editable?) { val has = !s.isNullOrBlank(); if (has != had) { had = has; if (editing) { if (!has) spoken = false; paint() } } }
                })
                setOnEditorActionListener { _, _, _ -> send(); true }
                setOnClickListener { if (ears.listening && mine) { wants = true; ears.stop() } } // touched while speaking: finish, then correct
            }
            page.addView(words, LinearLayout.LayoutParams(-1, 0, 1f))
            others = page.put(column(), 0)
            again = page.put(two(pictured("Say again", R.drawable.ic_mic) { listen(true) }, pictured("Say more", R.drawable.ic_next) { listen(true, more = true) }), 8)

            me = button("", Ui.ACCENT) { if (editing && words.text.isNotBlank()) send() else if (!editing && kept.isNotEmpty() && !(ears.listening && mine)) resume() else listen(true) }
            them = button("", Ui.CORAL) { listen(false) }
            val keys = icon(R.drawable.ic_edit, "Type") { quit(); if (!editing) { if (kept.isNotEmpty()) resume() else { spoken = false; edit("", "Type in English or Chinese") } }; keyboard() }
            val bar = row().apply { setPadding(dp(16), dp(12), dp(16), dp(12)); setBackgroundColor(Ui.PANEL) }
            for (b in listOf(me, them)) { b.minHeight = dp(92); b.textSize = 17f * Lens.store.textScale; b.setPadding(dp(4), dp(8), dp(4), dp(8)) }
            bar.addView(me, LinearLayout.LayoutParams(0, -1, 1f))
            bar.addView(keys.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(52), -1).apply { marginStart = dp(8); marginEnd = dp(8) })
            bar.addView(them, LinearLayout.LayoutParams(0, -1, 1f))
            setContentView(LinearLayout(context()).apply {
                orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(Ui.BACK)
                addView(head); addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); addView(page, LinearLayout.LayoutParams(-1, 0, 1f)); addView(bar)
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
        if (r.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED && shown && !ears.listening) listen(mine, adding)
    }

    private fun context(): Context = this

    override fun onStart() { super.onStart(); Front.enter(); shown = true; awake.touch(); check(); look() }
    override fun onStop() { super.onStop(); Front.leave(); shown = false; turn++; awake.close(); quit(); speaker.hush() }
    override fun onDestroy() { ears.close(); speaker.close(); desk.shutdownNow(); super.onDestroy() }
    @Deprecated("Deprecated in Java") override fun onBackPressed() { if (page.visibility == View.VISIBLE) { if (fixing == null && (editing || mine)) park(); ears.cancel(); close() } else @Suppress("DEPRECATION") super.onBackPressed() }

    private fun hideKeys() { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(words.windowToken, 0); words.clearFocus() }
    private fun keyboard() { words.requestFocus(); words.setSelection(words.text.length); words.post { getSystemService(InputMethodManager::class.java).showSoftInput(words, 0) } }

    /** Can the home PC pass speech on to Gemini right now? Asked before anybody speaks, so nobody waits for it. */
    private fun look() {
        if (!Lens.home.allowed || Lens.store.hearing != Store.GEMINI) return
        Thread { val had = Lens.home.listens; Lens.home.look(); runOnUiThread { if (!isDestroyed) { if (had != Lens.home.listens && !editing) check() } } }.start()
    }

    /** Asks both parts, then says one thing. */
    private fun check() {
        fun tell(have: List<String>?) = Lens.work.execute {
            val ready = Lens.isModelReady()
            runOnUiThread {
                if (isDestroyed || ears.listening) return@runOnUiThread
                val zh = have != null && Ears.CHINESE in have
                get.isEnabled = true; get.visibility = if (zh || !ears.possible || page.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                val fine = talk.isNotEmpty() // then only what needs doing is said
                status.text = when {
                    !ready -> "Offline translation is not installed. Download it on the first page, before you fly."
                    ears.online -> if (fine) "" else "Ready."
                    !ears.possible -> "This phone cannot recognise speech offline. Typing still works."
                    have == null -> "Android does not say whether Chinese speech is installed. Try it once in airplane mode."
                    !zh -> "Chinese speech is not on this phone yet. Download it before you fly."
                    Lens.store.geminiOnly -> if (Lens.llm.online) if (fine) "" else "Ready." else "${away()} The phone translates, less accurately."
                    fine -> ""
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
        clear.visibility = if (intro || rows.childCount == 0 || page.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        if (on && mine) { me.text = "Listening…\nTap to finish"; me.contentDescription = null }
        else if (editing && words.text.isNotBlank()) ui.tall(me, "Send", if (Lens.store.aloud) "Translate and say it" else "Translate", if (Lens.store.aloud) R.drawable.ic_sound else R.drawable.ic_talk)
        else if (kept.isNotEmpty() && !editing) ui.tall(me, "Continue", "Not sent yet", R.drawable.ic_edit)
        else ui.tall(me, "I speak", "English", R.drawable.ic_mic)
        if (on && !mine) { them.text = "Listening…\nTap to finish"; them.contentDescription = null } else ui.tall(them, "请您说中文", "Chinese", R.drawable.ic_mic)
        ui.paint(auto, if (turns) Ui.ACCENT else Ui.RAISED)
    }

    /** With Gemini alone there is nothing to choose: it words everything. */
    private val wording get() = Lens.llm.usable && !Lens.store.geminiOnly

    /** What is said aloud, who listens and who words it. Kept off the page itself, where the other person would read it. */
    private fun options() = with(ui) {
        val d = android.app.Dialog(this@TalkActivity)
        val box = card().apply {
            put(text("Talk settings", 20f, bold = true))
            put(switch("Say translations aloud", { Lens.store.aloud },
                { if (Lens.store.aloud) "Each translation is said as soon as it is there." else "Nothing is said until you press the speaker." }) { Lens.store.aloud = it }, 16)
            put(switch("Show my English", { Lens.store.english },
                { if (Lens.store.english) "Your messages show what you said and what the Chinese means." else "Your messages show only Chinese. The eye on a message changes this too." }) { Lens.store.english = it; redraw() }, 16)
            put(text("Done speaking after", 16f, bold = true), 16)
            val why = text("", 14f, Ui.MUTED); val picks = row(); val waits = listOf(2 to "2 s", 4 to "4 s", 7 to "7 s", 0 to "I tap")
            fun mark() {
                for ((i, w) in waits.withIndex()) (picks.getChildAt(i) as Button).let { val on = w.first == Lens.store.patience; paint(it, if (on) Ui.ACCENT else Ui.RAISED); it.isSelected = on }
                why.text = if (Lens.store.patience == 0) "It listens until you tap the button again, or nobody has spoken for a minute." else "${Lens.store.patience} seconds of quiet, and a little longer when a sentence sounds unfinished. Tap the button to end sooner."
            }
            for ((s, name) in waits) picks.addView(button(name) { Lens.store.patience = s; mark() }.apply { contentDescription = if (s == 0) "Only when I tap" else "$s seconds"; setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (picks.childCount > 0) marginStart = dp(8) })
            put(why, 2); put(picks, 10); mark()
            if (Lens.home.allowed) put(switch("Gemini listens", { Lens.store.hearing == Store.GEMINI },
                { "Hears both of you better, even in a noisy street. Your voices go through your home PC to Google, for about 1 cent a minute. Without internet, this phone listens." }) { Lens.store.hearing = if (it) Store.GEMINI else Store.HERE; look() }, 16)
            if (wording) put(switch("Use AI", { Lens.store.talkAi },
                { if (!Lens.store.talkAi) "Off: the phone translates." else if (Lens.store.phoneOnly) "Better wording from the AI on this phone. Nothing is sent." else "Better wording. Each sentence and the two before it go to your AI, about 150 tokens." }) { Lens.store.talkAi = it }, 16)
            put(button("Done") { d.dismiss() }, 16)
        }
        d.setContentView(ScrollView(context()).apply { addView(box) })
        d.window?.setBackgroundDrawable(null); d.window?.setLayout(resources.displayMetrics.widthPixels - dp(32), -2)
        d.setOnDismissListener { if (!isDestroyed) { paint(); check() } }
        d.show()
    }

    // ---- the words that fill the page --------------------------------------------------------------

    private var wants = false // the keyboard, as soon as the words have settled
    private fun open(edit: Boolean) {
        editing = edit; page.visibility = View.VISIBLE; scroll.visibility = View.GONE; get.visibility = View.GONE
        pulse.visibility = if (edit) View.GONE else View.VISIBLE; pulse.scaleX = .02f
        again.visibility = if (edit && fixing?.mine != false && (ears.possible || ears.online)) View.VISIBLE else View.GONE
        others.removeAllViews()
        words.isFocusable = edit; words.isFocusableInTouchMode = edit; words.isCursorVisible = edit; words.isLongClickable = edit
    }

    /** Back to the conversation. */
    private fun close() { editing = false; fixing = null; wants = false; hideKeys(); words.setText(""); status.text = ""; page.visibility = View.GONE; scroll.visibility = View.VISIBLE; paint() }

    /** The reader's words, to look over before anybody hears them. */
    private fun edit(t: String, name: String, guesses: List<String> = emptyList()) {
        words.setText(t); open(true); words.setSelection(words.text.length)
        title.text = name; title.setTextColor(Ui.ACCENT); words.hint = "Type here"
        for (g in guesses) others.apply { with(ui) { put(button("Or: $g") { words.setText(g); words.setSelection(words.text.length); others.removeAllViews() }, 8) } }
        paint()
        if (wants) { wants = false; keyboard() }
    }
    private fun resume() { quit(); if (!editing && kept.isNotEmpty()) { val t = kept; kept = ""; spoken = keptSpoken; edit(t, LOOK) } }
    /** Puts the reader's words aside while somebody else speaks or another line is corrected. */
    private fun park() { val t = words.text.toString().trim(); if (t.isNotEmpty()) { kept = t; keptSpoken = spoken } }

    /** Whoever is speaking is cut off. What the reader has said so far stays, to be looked over. */
    private fun quit() {
        if (!ears.listening) { paint(); return }
        ears.cancel()
        val t = words.text.toString().trim()
        if (mine && t.isNotEmpty()) edit(t, LOOK) else close()
    }

    private fun send() {
        val t = words.text.toString().trim(); if (t.isEmpty()) return
        val old = fixing; val who = old?.mine ?: (spoken || !TextLogic.isChinese(t)) // "Shanghai 上海" said by the reader is still the reader's
        close(); said(who, t, old)
    }

    /** [more]: go on after what is there already. */
    private fun listen(who: Boolean, more: Boolean = false) {
        if (ears.listening) { if (who == mine) { ears.stop(); return }; ears.cancel(); if (mine && fixing == null) park() }
        else if (editing && fixing == null && !who) park()
        val same = who && fixing?.mine == true // the line being corrected, said again
        val was = if (!who) "" else if (same || editing && fixing == null) words.text.toString().trim() else if (editing) "" else kept.also { kept = "" }
        adding = more
        start = if (more) "$was " else ""
        if (!same) fixing = null
        wants = false
        hideKeys(); speaker.hush(); turn++; awake.touch()
        mine = who; early?.made?.cancel(true); early = null
        status.text = ""
        words.setText(start.trim()); words.hint = "…"; open(false)
        if (who) spoken = true
        title.text = "…"; title.setTextColor(if (who) Ui.ACCENT else Ui.CORAL)
        pulse.background = ui.box(if (who) Ui.ACCENT else Ui.CORAL, 2)
        ears.listen(if (who) Ears.english else Ears.CHINESE, { if (ears.listening && mine == who) { if (early?.text != (start + it).trim()) others.removeAllViews(); words.setText(start + it); words.setSelection(words.text.length) } },
            // Said only once the microphone is on, or the first word is lost.
            { title.text = if (who) "Speak English now" else "请您说中文"; title.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM) }) { t, why ->
            when {
                t.isEmpty() -> { if (who && was.isNotEmpty()) edit(was, LOOK) else close(); status.text = why; if (!who && "Download it" in why) get.visibility = View.VISIBLE; if (why == Ears.QUIET) turns = false; paint() }
                who -> { edit(start + t[0], if (why.isEmpty()) LOOK else "Check it: the end may be missing", t.drop(1).map { start + it }); ahead(true, start + t[0]) }
                t.size == 1 && why.isEmpty() -> { close(); said(false, t[0]) }
                else -> { close(); which(t) }
            }
            if (!ears.online) look() // it may be back for the next sentence
        }
        paint()
    }

    /** The guesses disagree on a "not" or a number, or the end is missing, so the speaker decides before anything is translated. */
    private fun which(guesses: List<String>) = with(ui) {
        status.text = ""
        begin()
        lateinit var box: LinearLayout
        box = rows.put(card(), 12).apply {
            put(text(if (guesses.size == 1) "这句对吗？ (Is this right?)" else "您说的是哪一句？ (Which one?)", 16f, Ui.WARN, true))
            guesses.forEach { g -> put(button(g) { rows.removeView(box); said(false, g) }, 10) }
            put(button("不对，再说一遍 (No, again)") { rows.removeView(box); listen(false) }, 10)
        }
        toEnd()
    }
    private var intro = true // nothing has been said yet, so the greeting is there
    private fun begin() { if (intro) { intro = false; rows.removeAllViews() }; Lens.store.talked = true; clear.visibility = if (page.visibility == View.VISIBLE) View.GONE else View.VISIBLE }

    /** Before the first words: tells a stranger what this is. The traveller presses the buttons for both. Touched, the phone says it. */
    private fun greet() = with(ui) {
        intro = true
        rows.put(tile { quit(); val id = ++turn; speaker.say(HELLO, true) { if (turns && shown && intro && id == turn && !editing) listen(false) } }).apply {
            put(text(HELLO, 26f))
            put(text("Hello! I don’t speak Chinese, so let’s talk through this translation app. Thank you!", 15f, Ui.MUTED), 10)
            put(row().apply { addView(badge(R.drawable.ic_sound, 40), LinearLayout.LayoutParams(dp(40), dp(40))); addView(text("Tap to say it", 16f, Ui.ACCENT, true), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) }) }, 14)
        }
    }

    /** What the page says until the first conversation. After that, only the two people's words are on it: the other person reads along. */
    private fun explain() = with(ui) {
        for ((res, what) in listOf(Pair(R.drawable.ic_mic, "Press I speak and talk in English. Your words appear as you say them."),
            Pair(R.drawable.ic_edit, "Correct them if needed, then press Send. The Chinese appears large, without your English. Press the eye to check what you said."),
            Pair(R.drawable.ic_talk, "Hold it out, or press the speaker to say it. Then press 请您说中文, and their answer comes back in English.")))
            rows.put(row(), 20).apply {
                gravity = Gravity.TOP
                addView(badge(res, 44), LinearLayout.LayoutParams(dp(44), dp(44)))
                addView(text(what, 16f, Ui.MUTED), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
            }
    }

    private var sure = false // pressed once
    private val unsure = Runnable { ask(false) }
    private fun ask(on: Boolean) {
        sure = on; clear.removeCallbacks(unsure); if (on) clear.postDelayed(unsure, 4_000)
        ui.paint(clear, if (on) Color.rgb(176, 42, 34) else Ui.RAISED)
        status.text = if (on) "Press again to clear the conversation." else ""
    }

    /** Starts afresh for somebody else: nothing said before is shown or sent along any more. My phrases, My trip and words not sent yet stay. */
    private fun wipe() {
        ask(false); turn++; speaker.hush(); early?.made?.cancel(true); early = null
        talk.clear(); cards.clear(); draws.clear(); small = {}; rows.removeAllViews(); greet(); paint()
    }
    private fun toEnd() { scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }

    // ---- translating -------------------------------------------------------------------------------

    private fun earlier(all: List<Said>) = all.takeLast(2).map { (if (it.mine) "TRAVELLER: " else "LOCAL: ") + it.text }

    /** Gemini alone. The reader's own words are also checked, as nobody here can read the Chinese. Blocking. */
    private fun make(who: Boolean, t: String, before: List<String>): Made {
        val other = Lens.llm.interpret(t, who, before, only = true).first
        if (!who) return Made(other, null, "")
        val c = runCatching { Lens.llm.check(t, other).first }.getOrNull()
        return Made(other, c?.back, if (c == null) "This one could not be checked" else c.wrong)
    }

    /** Starts while the reader is still looking, so that Send answers at once. Only what has been said, not every change to it. */
    private fun ahead(who: Boolean, t: String) {
        val s = t.trim()
        if (early?.let { it.who == who && it.text == s } == true) return
        early?.made?.cancel(true); early = null
        if (!gemini || who == TextLogic.isChinese(s) || TextLogic.phrase(s, Lens.known) != null) return
        val before = earlier(talk)
        val made = java.util.concurrent.FutureTask { make(who, s, before) }
        val mine = Early(who, s, before, made); early = mine
        desk.execute {
            made.run()
            // The answer is there before the speaker is known to be done, so show it at once.
            val m = if (who || made.isCancelled) null else runCatching { made.get() }.getOrNull()
            if (m != null) runOnUiThread { if (early === mine && ears.listening && !this.mine && words.text.toString().trim() == s) { others.removeAllViews(); with(ui) { others.put(text(m.other, 26f, Ui.ACCENT)) } } }
        }
    }

    /** [old] is the line this corrects. [phone]: the reader chose the phone's translation for it. */
    private fun said(who: Boolean, t: String, old: Said? = null, phone: Boolean = false) {
        val known = TextLogic.phrase(t, Lens.known) != null // written by hand, so no AI is needed or better
        if (gemini && !known && !phone) { online(who, t, old); return }
        status.text = "Translating…"
        val id = ++turn
        val before = earlier(if (old == null) talk else talk.takeWhile { it !== old })
        val by = if (known || !Lens.store.geminiOnly) "" else if (phone) "Phone translation, less accurate" else "${away()} Phone translation, less accurate"
        // Its place, so that a later sentence that is translated sooner stays below it.
        begin()
        val line = Said(who, t, "").also { it.by = by }; talk += line
        val spot = View(this); rows.addView(spot, 0, 0)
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
                if (line !in talk) return@runOnUiThread // cleared in the meantime
                val at = rows.indexOfChild(spot); rows.removeView(spot)
                r.fold({ (other, _) ->
                    if (id == turn) status.text = if (ask != null && smart == null) "No AI answer in time. The simple translator did this one." else line.by // the card keeps it with the English
                    line.other = other
                    Lens.trip.note("Talk", t, (if (who) "Me: " else "They: ") + "$t = $other", join = true)
                    card(line, smart != null, at)
                    if (old != null) { talk -= old; draws.remove(old); cards.remove(old)?.let(rows::removeView) }
                    // A wrong price or a lost "not" is worse said aloud than read: the reader decides.
                    if (sound(line)) aloud(line, id)
                    else if (id == turn) status.text = "Check this one first, then press the speaker."
                }, { talk -= line; status.text = "Could not translate. Is the offline translation installed? See the first page." })
            }
        }
    }

    /** With Gemini alone: nothing else steps in, and Chinese is checked before it is said. */
    private fun online(who: Boolean, t: String, old: Said?) = with(ui) {
        val id = ++turn
        val before = earlier(if (old == null) talk else talk.takeWhile { it !== old })
        begin(); small(); small = {}
        val line = Said(who, t, ""); talk += line // now, so that what is said next is understood with it
        val ready = early?.takeIf { it.who == who && it.text == t && it.before == before }?.made; if (ready == null) early?.made?.cancel(true); early = null
        val box = rows.put(card(), 12).apply {
            put(text(label(who, false), 14f, Ui.DARK, true)); put(text("…", 32f, Ui.DARK), 4); if (!who) put(text(t, 16f, Ui.DARK), 6)
        }
        side(box, who, false)
        toEnd()
        desk.execute {
            // Prepared early and failed: asked once more, now that somebody waits for it.
            val r = runCatching { ready?.let { runCatching { it.get() }.getOrNull() } ?: make(who, t, before) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (line !in talk) return@runOnUiThread // cleared in the meantime
                val at = rows.indexOfChild(box); rows.removeView(box)
                r.fold({ m ->
                    line.other = m.other; line.back = m.back; line.wrong = m.wrong; line.by = "Gemini"
                    Lens.trip.note("Talk", t, (if (who) "Me: " else "They: ") + "$t = ${m.other}", join = true)
                    card(line, true, at)
                    if (old != null) { talk -= old; draws.remove(old); cards.remove(old)?.let(rows::removeView) }
                    if (!sound(line)) { if (id == turn) status.text = "Check this one first, then press the speaker." }
                    else aloud(line, id)
                }, { e -> talk -= line; failed(who, t, old, e.message) })
            }
        }
    }

    /** No answer from Gemini: nothing was said, and a person decides what now. */
    private fun failed(who: Boolean, t: String, old: Said?, why: String?) = with(ui) {
        lateinit var box: LinearLayout
        box = rows.put(card(), 12).apply {
            put(text((if (who) "Me: " else "您说: ") + t, 15f, Ui.MUTED))
            put(text("Not translated: no answer.", 16f, Ui.WARN, true), 6)
            put(text(why.orEmpty(), 14f, Ui.MUTED), 4)
            put(two(button("Try again", Ui.ACCENT) { rows.removeView(box); said(who, t, old) }, button("Phone translation") { rows.removeView(box); said(who, t, old, phone = true) }), 12)
        }
        toEnd()
    }

    private fun sound(l: Said) = l.wrong.isEmpty() && TextLogic.sameFigures(l.text, l.other) && TextLogic.sameNot(l.text, l.other)

    /** Says a new translation, if the reader wants that. Otherwise it is shown, and the speaker on it is there to press. */
    private fun aloud(l: Said, id: Int) { if (Lens.store.aloud && shown && id == turn) speaker.say(l.other, l.mine) { next(l, id) } }

    /** Hands-free: once it has been said, the other person's turn. */
    private fun next(line: Said, id: Int) { if (turns && shown && id == turn && !editing && line === talk.lastOrNull()) { if (!line.mine && kept.isNotEmpty()) resume() else listen(!line.mine) } }

    /** Whose message it is, seen at a glance: under the button of whoever spoke, and in its colour. The newest one is filled with it. */
    private fun side(card: View, who: Boolean, old: Boolean, safe: Boolean = true) {
        val own = if (who) Ui.ACCENT else Ui.CORAL
        card.background = if (!safe) ui.box(Ui.PANEL, 20, Ui.WARN) else if (old) ui.box(Ui.PANEL, 20, Ui.LINE) else ui.box(own, 20)
        card.layoutParams = (card.layoutParams as LinearLayout.LayoutParams).apply { marginStart = if (who) 0 else ui.dp(40); marginEnd = if (who) ui.dp(40) else 0 }
    }
    /** The other person reads these, so "you" is them. */
    private fun label(who: Boolean, old: Boolean) = if (!who) "您说" else if (old) "Me" else "请您看"

    private fun redraw() = draws.values.forEach { it() }

    private fun card(line: Said, byAi: Boolean = false, at: Int = -1) = with(ui) {
        var by: TextView? = null
        var old = line !== talk.lastOrNull() // only the newest line is large and has buttons, even when an earlier answer comes later
        if (!old) small()
        rows.put(card(), 12).apply {
            cards[line] = this
            val self = this
            lateinit var eye: Button
            lateinit var copy: Button
            val name = text("", 14f, bold = true)
            fun take(t: String, chinese: Boolean) = Places.copy(this@TalkActivity, t, (if (chinese) "Chinese copied" else "English copied") + if (sound(line)) "" else ". It may be wrong, check it first")
            put(row()).apply { addView(name, LinearLayout.LayoutParams(0, -2, 1f))
                fun corner(b: Button, end: Int) = addView(b.apply { setPadding(0, 0, 0, 0); background = null }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(0, dp(-8), end, dp(-4)) })
                copy = icon(R.drawable.ic_copy, if (line.mine) "Copy the Chinese" else "Copy the English") { take(line.other, line.mine) }; corner(copy, if (line.mine) 0 else dp(-8))
                if (line.mine) { eye = icon(R.drawable.ic_eye, "") { }; corner(eye, dp(-8)) } }
            val big = put(text(line.other), 4) // the Chinese is held out to somebody
            val from = put(text(line.text, 16f), 6).apply {
                // Fix a word that was misheard without saying it all again.
                contentDescription = "${if (line.mine) "You said" else "They said"}: $text. Tap to correct it, hold to copy it."
                setOnLongClickListener { take(line.text, !line.mine); true }
                setOnClickListener { quit(); if (editing && fixing == null) park(); fixing = line; edit(line.text, "Correct it, then Send"); keyboard() }
            }
            val figures = put(text("", 15f, Ui.WARN, true), 6)
            val back = put(text("", 15f, Ui.MUTED), 6)
            if (line.by.isNotEmpty()) put(text(line.by, 14f, Ui.MUTED), 6).apply { by = this }
            val tools = put(LinearLayout(context), 12)
            // What may be wrong is not kept. Correct it first.
            val star = star { if (line.mine) line.text to line.other else line.other to line.text }
            fun means() { star.visibility = if (sound(line)) View.VISIBLE else View.GONE; back.text = line.back?.let { "They will understand: $it" }; by?.text = line.by; val more = Lens.store.english; val open = !line.mine || more || !sound(line) // the other person reads this card, so the English only when asked for. What may be wrong is never hidden
                from.visibility = if (open) View.VISIBLE else View.GONE; back.visibility = if (line.back == null || !open) View.GONE else View.VISIBLE
                by?.visibility = if (old || !open || line.by == "Gemini") View.GONE else View.VISIBLE; tools.visibility = if (old) View.GONE else View.VISIBLE
                val safe = sound(line); val dark = !old && safe // a filled card says "show it", so a doubtful one is not filled
                side(self, line.mine, old, safe); name.text = if (safe) label(line.mine, old) else if (line.mine) "Check before you show it" else "This may be wrong"; name.setTextColor(if (!safe) Ui.WARN else if (!old) Ui.DARK else if (line.mine) Ui.ACCENT else Ui.CORAL)
                big.setTextColor(if (dark) Ui.DARK else Ui.INK); for (t in listOfNotNull(from, back, by)) t.setTextColor(if (dark) Ui.DARK else Ui.MUTED)
                copy.foregroundTintList = android.content.res.ColorStateList.valueOf(if (dark) Ui.DARK else Ui.MUTED)
                if (line.mine) { picture(eye, if (more) R.drawable.ic_eye_off else R.drawable.ic_eye, if (more) "Hide my English" else "Show my English")
                    eye.foregroundTintList = android.content.res.ColorStateList.valueOf(if (dark) Ui.DARK else Ui.MUTED); eye.visibility = if (safe) View.VISIBLE else View.GONE }
                big.textSize = (if (old) 18f else 32f) * Lens.store.textScale
                figures.text = if (line.wrong.isNotEmpty()) "⚠  ${line.wrong.trimEnd('.')}. Check: ${line.text}" else (if (TextLogic.sameFigures(line.text, line.other)) "⚠  A “not” may be lost or added" else "⚠  The numbers may be wrong") + ". Check: ${line.text}"
                figures.visibility = if (sound(line)) View.GONE else View.VISIBLE }
            draws[line] = ::means
            means()
            fun shrink() { old = true; means() }
            if (!old) small = ::shrink
            if (at >= 0) { rows.removeView(self); rows.addView(self, at) }
            big.setOnClickListener { if (old) { small(); old = false; small = ::shrink; means() } }
            big.setOnLongClickListener { take(line.other, line.mine); true }
            back.setOnLongClickListener { line.back?.let { take(it, false) }; true }
            if (line.mine) eye.setOnClickListener {
                fun top() = IntArray(2).also(eye::getLocationOnScreen)[1]
                val was = top(); Lens.store.english = !Lens.store.english; redraw()
                if (old) scroll.post { scroll.scrollBy(0, top() - was) } else toEnd() // the cards above grew too: the one pressed stays under the finger
            }
            tools.apply {
                isBaselineAligned = false
                fun add(b: Button) = addView(b.apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }, LinearLayout.LayoutParams(0, -1, 1f).apply { if (childCount > 0) marginStart = dp(8) })
                add(icon(R.drawable.ic_sound, "Say it") { quit(); val id = turn; speaker.say(line.other, line.mine) { next(line, id) } })
                if (line.mine) add(icon(R.drawable.ic_big, "Show big") { if (sound(line)) Big.open(this@TalkActivity, line.other, line.text, say = Lens.store.aloud, english = false) else Big.open(this@TalkActivity, line.other, "⚠  This may be wrong. Check: ${line.text}", say = false, star = false) })
                add(star)
                if (Lens.llm.usable && !byAi && TextLogic.phrase(line.text, Lens.known) == null && (line.by.isEmpty() || Lens.store.geminiOnly)) {
                    val name = "Ask AI"
                    lateinit var better: Button
                    better = button(name) {
                        if (gemini) { better.isEnabled = false; said(line.mine, line.text, line); return@button }
                        val id = turn
                        better.isEnabled = false; better.text = "Asking…"; status.text = if (Lens.llm.ready) "Sends this sentence and the two before it." else "Asking the AI on this phone. Nothing is sent."
                        val before = earlier(talk.takeWhile { it !== line })
                        Lens.net.execute {
                            val r = runCatching { Lens.llm.interpret(line.text, line.mine, before) }
                            runOnUiThread {
                                if (isDestroyed) return@runOnUiThread
                                r.fold({ (t, reply) ->
                                    line.other = t; line.back = null; big.text = t; if (id == turn) status.text = ""; means(); better.text = if (reply.fromPhone) "From phone AI" else if (reply.tokens == 0) "From AI" else "${reply.tokens} tokens"
                                    if (sound(line)) aloud(line, id)
                                }, { better.text = name; better.isEnabled = true; status.text = it.message })
                            }
                        }
                    }
                    add(better)
                }
            }
        }
        if (!old) toEnd()
    }

    private companion object { const val LOOK = "Is this right?"
        const val HELLO = "您好！我不会说中文，我们用这个翻译软件交流吧。谢谢！" }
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
            for ((group, list) in Lens.phrases.groupBy { it.group }) {
                page.put(column(), 24).apply {
                    places += group to this
                    put(text(group, 18f, bold = true))
                    for (p in list) put(sentence(p), 8)
                }
                if (page.childCount == more + 1) { own = page.put(column(), 24); places += BankLogic.GROUP to own!! } // after the emergencies
            }
            fill(); Lens.bank.watchers += changed
            if (intent.getStringExtra("part") == "phrases") places.sortBy { it.second !== own }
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
            val to = when (intent.getStringExtra("part")) { "hotel" -> hotel; "phrases" -> own; else -> null }
            if (to != null) scroll.post { scroll.scrollTo(0, to.top - dp(4)) }
        }
    }
    private var hotel: View? = null; private var more = 0
    private var own: LinearLayout? = null
    private val changed = { fill() }

    private fun Ui.sentence(p: Phrase) = button("") { Big.open(this@PhrasesActivity, p.zh, p.english) }.apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10)); textSize = 16f * Lens.store.textScale
        text = android.text.SpannableString("${p.english}\n${p.zh}").apply { setSpan(android.text.style.ForegroundColorSpan(Ui.MUTED), p.english.length, length, 0) }
    }

    /** What the reader keeps, and the way to add to it. */
    private fun fill() = with(ui) {
        own?.apply {
            removeAllViews()
            put(text(BankLogic.GROUP, 18f, bold = true))
            val all = Lens.bank.all
            if (all.isEmpty()) put(text("Keep the sentences you need. Add your own, or press the star on a sentence in Talk, in Text or shown large.", 15f, Ui.MUTED), 8)
            for (p in all) put(LinearLayout(context), 8).apply {
                isBaselineAligned = false
                addView(sentence(p), LinearLayout.LayoutParams(0, -2, 1f))
                addView(icon(R.drawable.ic_edit, "Change: ${p.english}") { startActivity(Intent(this@PhrasesActivity, PhraseActivity::class.java).putExtra("en", p.english).putExtra("zh", p.zh)) }.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(52), -1).apply { marginStart = dp(8) })
            }
            put(pictured("Add a phrase", R.drawable.ic_edit, if (all.isEmpty()) Ui.ACCENT else Ui.RAISED) { startActivity(Intent(this@PhrasesActivity, PhraseActivity::class.java)) }, 8)
        }
        Unit
    }
    override fun onDestroy() { Lens.bank.watchers -= changed; super.onDestroy() }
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
            if (intent.getBooleanExtra("english", true)) page.put(text(intent.getStringExtra("en").orEmpty(), 15f, Color.DKGRAY).apply { gravity = Gravity.CENTER })
            val say = button("Say it", Ui.ACCENT) { speaker.say(zh, true) }
            page.put(row().apply {
                addView(say, LinearLayout.LayoutParams(0, -2, 1f))
                addView(icon(R.drawable.ic_copy, "Copy the Chinese") { Places.copy(this@Big, zh, "Chinese copied") }.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(56), dp(48)).apply { marginStart = dp(8) })
                if (intent.getBooleanExtra("star", true)) addView(star { intent.getStringExtra("en").orEmpty() to zh }.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(56), dp(48)).apply { marginStart = dp(8) })
            }, 16)
            page.put(button("请您说中文\nChinese") { startActivity(Intent(this@Big, TalkActivity::class.java).putExtra("answer", true).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)); finish() }, 10)
            page.put(button("Close") { finish() }, 10)
            setContentView(page)
        }
        if (s == null && intent.getBooleanExtra("say", true)) speaker.say(zh, true)
    }
    override fun onStart() { super.onStart(); Front.enter(); Front.bare = true }
    override fun onStop() { super.onStop(); Front.bare = false; Front.leave(); speaker.hush(); awake.close() }
    override fun onDestroy() { speaker.close(); super.onDestroy() }

    companion object {
        /** [say]: at once, too. [star]: may be kept, so not for a sentence that may be wrong. [english]: under it, for the reader. */
        fun open(from: Activity, zh: String, en: String, say: Boolean = true, star: Boolean = true, english: Boolean = true) = from.startActivity(Intent(from, Big::class.java).putExtra("zh", zh).putExtra("en", en).putExtra("say", say).putExtra("star", star).putExtra("english", english))
    }
}
