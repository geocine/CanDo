package dev.screenlens

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** The chat behind the reply page. In memory only. */
object Chat {
    var shot: Shot? = null
    var read: List<Line>? = null // the text on it, when it was read already
    var about = ""
    var go = false // suggest at once
    /** What the AI said the messages mean, so changing to the whole screen and back costs nothing. */
    val meant = HashMap<String, String>()
}

/** From one view of the screen to the other, or back to the app, without anything sliding. */
@Suppress("DEPRECATION") fun Activity.still() = overridePendingTransition(0, 0)

/** What is on the screen goes on the order card, in the place of this page. */
fun Activity.order(s: Shot) {
    Tray.open(this)
    if (!Tray.add(s.bitmap)) android.widget.Toast.makeText(this, "A card holds ${CardLogic.MOST} pictures", android.widget.Toast.LENGTH_SHORT).show()
    startActivity(android.content.Intent(this, CardActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); finish(); still()
}

/** The chat with English on it, and answers in Chinese to paste. Nothing is typed or sent in the chat app. */
class ReplyActivity : Activity(), Frozen {
    private val ui by lazy { Ui(this) }
    private val speaker by lazy { Speaker(this) }
    private lateinit var said: TextView
    private lateinit var say: EditText
    private var sent = "" // what the last answer was for; speaking again then starts afresh
    private var before = ""
    private lateinit var view: LensView
    private lateinit var root: LinearLayout
    private lateinit var sheet: View
    private lateinit var suggest: Button
    private lateinit var get: Button // the AI for this phone
    private var shot: Shot? = null
    private var lines: List<Line>? = null // everything on the screen, before it was put together as messages
    private var messages: List<Line> = emptyList()
    private var answered = "" // the message the answers on the page are for
    private var understood = false // the AI has said what the messages mean; that is asked and paid for once
    private var round = 0 // speaking or asking again makes an answer still on its way worthless
    private val mic by lazy { Dictation(this, ui, "Speak", start = {
        round++; hideKeys(); speaker.hush(); note.text = "Say it in English."; Lens.llm.wake()
        before = say.text.toString().trim().takeIf { it != sent }.orEmpty()
    }, partial = ::heard, trouble = { note.text = it }, got = { heard(it); write(say.text.toString()) }) }
    private lateinit var warn: TextView
    private lateinit var note: TextView
    private lateinit var results: LinearLayout
    private lateinit var scroll: ScrollView
    private val buttons = mutableListOf<Button>()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        open = true; Lens.llm.wake()
        val shot = Chat.shot ?: Lens.pending.takeIf { intent.getBooleanExtra("screen", false) }
        val read = Chat.read; val about = if (Chat.shot == null) "" else Chat.about // from the wheel nothing was picked
        val go = Chat.go || read == null
        if (Chat.shot == null) Chat.meant.clear()
        Chat.shot = null; Chat.read = null; Lens.pending = null; Chat.about = ""; Chat.go = false; this.shot = shot
        with(ui) {
            val page = column().apply { setPadding(dp(16), dp(12), dp(16), dp(32)) }
            page.put(if (shot == null) head("Reply") else head("Reply", icon(R.drawable.ic_big, "Whole screen in English") { whole() }))
            said = page.put(text("", 15f).apply { setTextIsSelectable(true) }, 10)
            warn = page.put(text("", 15f, Ui.DARK, bold = true).apply { background = box(Ui.WARN, 12); setPadding(dp(14), dp(10), dp(14), dp(10)) })
            results = page.put(column(), 10)
            note = page.put(text(if (Lens.store.phoneOnly) "Nothing is sent. The AI on this phone writes it." else "This sends the messages on the screen to your AI. Phone and card numbers are hidden, but names are not.", 14f, Ui.MUTED), 10)
            suggest = page.put(pictured("Suggest replies", R.drawable.ic_spark) { write("") }, 12); buttons += suggest
            get = page.put(button("") { note.text = Lens.brain.download() ?: "It downloads on Wi-Fi, about 2.5 GB. After that, suggestions also work without internet."; offer(true) }, 10); get.visibility = View.GONE
            page.put(text("Or say it yourself", 14f, Ui.MUTED), 20)
            buttons += page.put(mic.button, 8)
            say = page.put(style(EditText(this@ReplyActivity)).apply {
                hint = "In English, like: yes, but not too spicy"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
                isSingleLine = false; minLines = 2; maxLines = 5; gravity = Gravity.TOP
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }, 10)
            buttons += page.put(button("Write it in Chinese", if (mic.possible) Ui.RAISED else Ui.ACCENT) {
                if (say.text.isBlank()) { note.text = "Say or type what you want to say first, or press Suggest replies."; say.requestFocus() } else write(say.text.toString())
            }, 10)
            page.put(brain(), 0)
            scroll = ScrollView(this@ReplyActivity).apply { setBackgroundColor(Ui.BACK); addView(page) }
            view = LensView(this@ReplyActivity) { picked() }
            sheet = scroll
            root = LinearLayout(this@ReplyActivity).apply { setBackgroundColor(Ui.BACK); addView(view); addView(sheet)
                setOnApplyWindowInsetsListener { v, x ->
                    val i = x.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                    // The picture has a status bar of its own, so it goes all the way up.
                    v.setPadding(i.left, if (view.visibility == View.VISIBLE) 0 else i.top, i.right, i.bottom)
                    if (x.isVisible(WindowInsets.Type.ime()) && say.hasFocus()) scroll.postDelayed({ scroll.smoothScrollTo(0, say.bottom + dp(12) - scroll.height) }, 100)
                    x
                }
            }
            window.setDecorFitsSystemWindows(false)
            window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
            if (shot != null) window.decorView.post { window.insetsController?.hide(WindowInsets.Type.statusBars()) }
            setContentView(root)
        }
        arrange()
        fill(said, ""); fill(warn, "")
        if (shot == null) { view.visibility = View.GONE; note.text = "Open the chat, hold the bubble and choose Reply again." }
        else { view.show(shot.bitmap); read(shot, read, about, go) }
    }

    /** The chat above the answers, or beside them when the phone lies on its side. */
    private fun arrange() {
        val wide = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        root.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        fun part(weight: Float) = if (wide) LinearLayout.LayoutParams(0, -1, weight) else LinearLayout.LayoutParams(-1, 0, weight)
        view.layoutParams = part(.9f); sheet.layoutParams = part(1.1f)
    }
    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); arrange() }

    /** Finds the messages and puts English on them. From the wheel it also suggests answers at once; speaking or typing in the meantime comes first. */
    private fun read(s: Shot, ready: List<Line>?, about: String, atOnce: Boolean) {
        val now = round
        if (atOnce) { suggest.isEnabled = false; note.text = "Reading the screen…" }
        Lens.work.execute {
            val all = ready ?: runCatching { Lens.readAll(s) }.getOrDefault(emptyList())
            val found = runCatching { TextLogic.messages(all, s.bitmap.width, s.bitmap.height) }.getOrDefault(emptyList())
            found.forEach { m -> Chat.meant[m.text]?.let { m.english = it; m.source = Source.AI } }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                lines = all; understood = found.any { TextLogic.hasHan(it.text) } && found.all { !TextLogic.hasHan(it.text) || it.text in Chat.meant }
                messages = found; view.lines = found; view.follow = found.lastOrNull()
                if (about.isNotEmpty()) found.firstOrNull { it.side == Side.THEM && about in it.text }.let { m -> Chat.about = m?.text ?: about; view.pick(m); picked(quietly = true) }
                if (atOnce && now == round) {
                    suggest.isEnabled = true
                    if (say.text.isBlank()) { if (found.isEmpty()) note.text = "No messages could be read here. Say or type what you want to say." else write("", quietly = true) }
                }
            }
            byPhone(found, cloud = atOnce && Lens.geminiOnly(s.app, s.alone) && Lens.llm.ready)
        }
    }

    /** The phone's own English, on [Lens.work]. It never replaces what the AI said. */
    private fun byPhone(l: List<Line>, cloud: Boolean) {
        val mine = l.map { it.copy(english = null, source = Source.NONE) }
        runCatching { Lens.translateLocal(mine, cloud = cloud) { !isDestroyed } }
        runOnUiThread { if (!isDestroyed) { l.forEachIndexed { i, m -> if (m.english == null) { m.english = mine[i].english; m.source = mine[i].source } }; view.invalidate(); if (view.selected.isNotEmpty()) picked(quietly = true) } }
    }

    /** A message was touched: all of it in both languages, and the answer will be for that one if it is theirs. */
    private fun picked(quietly: Boolean = false) {
        val m = view.selected.firstOrNull()
        Chat.about = m?.takeIf { it.side == Side.THEM }?.text.orEmpty()
        fill(said, m?.let { (if (it.side == Side.THEM) "Answering: " else "") + (it.english?.let { e -> "$e\n" }.orEmpty()) + it.text }.orEmpty())
        sort(); if (!quietly) scroll.smoothScrollTo(0, 0)
    }

    /** Answers to one message must not stand under another. They come back when that one is let go. */
    private fun sort() {
        results.visibility = if (Chat.about == answered) View.VISIBLE else View.GONE
        ui.words(suggest, if (Chat.about.isEmpty()) "Suggest replies" else "Suggest replies to this message", R.drawable.ic_spark)
    }

    /** What the AI says the messages mean. A number or a "not" that does not match gets a mark. */
    private fun understand(l: List<Line>, meant: Map<Int, String>) {
        if (l !== messages || meant.isEmpty()) return
        understood = true
        meant.forEach { (n, en) -> l.getOrNull(n - 1)?.takeIf { TextLogic.hasHan(it.text) }?.let {
            val sure = TextLogic.sameNot(it.text, en) && TextLogic.numbersKept(it.text, en) && !TextLogic.inventsNumbers(it.text, en)
            it.english = if (sure) en else Lens.DOUBT + en; it.source = Source.AI; Chat.meant[it.text] = it.english!!
        } }
        view.invalidate(); if (view.selected.isNotEmpty()) picked(quietly = true)
    }

    override fun onStart() { super.onStart(); Front.frozen = this; Front.enter() }
    override fun onStop() { super.onStop(); if (Front.frozen === this) Front.frozen = null; Front.leave(); mic.stop(); speaker.hush() }
    override fun away() { finish(); still() }
    override fun toCard() { order(shot ?: return) }
    override fun toReply() { if (suggest.isEnabled) write("") }

    /** The same picture with everything on it in English, in the place of this page. */
    private fun whole() {
        Lens.pending = shot ?: return; Chat.read = lines
        startActivity(android.content.Intent(this, LensActivity::class.java)); finish(); still()
    }

    /** Without internet, suggestions need the AI for this phone. If it is not here, it can be had. */
    private fun offer(on: Boolean) = Lens.work.execute {
        val b = Lens.brain; if (on) b.settle(); val p = if (b.installed) null else b.progress()
        runOnUiThread { if (!isDestroyed) { get.visibility = if (on && !b.installed) View.VISIBLE else View.GONE; get.isEnabled = p == null; get.text = if (p == null) "Get the AI for this phone (2.5 GB, Wi-Fi only)" else "AI for this phone: ${p.second}, ${p.first}%" } }
    }

    override fun onDestroy() { if (isFinishing) open = false; mic.close(); speaker.close(); super.onDestroy() }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        mic.allowed(r)
    }

    private fun hideKeys() { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(say.windowToken, 0); say.clearFocus() }

    private fun heard(t: String) { say.setText(if (before.isEmpty()) t else "$before $t"); say.setSelection(say.text.length) }

    private fun fill(v: TextView, s: String) { v.text = s; v.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE }

    /** [quietly]: nobody pressed anything, so the reader can go on speaking or typing. */
    private fun write(what: String, quietly: Boolean = false) {
        val now = ++round
        if (!quietly) { mic.stop(); hideKeys() }
        if (what.isNotBlank()) sent = what.trim()
        if (!quietly) buttons.forEach { it.isEnabled = false }
        results.removeAllViews(); note.text = if (!Lens.llm.ready && Lens.brain.usable) "No AI online. The one on this phone writes this, and nothing is sent." + (if (Lens.brain.awake) "" else " It has to load first, which takes some seconds.") else if (what.isBlank()) "Writing suggestions…" else "Writing…"; offer(false)
        if (!quietly) scroll.smoothScrollTo(0, 0)
        val from = messages; val chat = from.map(TextLogic::spoken); val explain = !understood && from.any { TextLogic.hasHan(it.text) }; val about = Chat.about; answered = about; sort()
        Lens.net.execute {
            val r = runCatching { Lens.llm.reply(chat, about, what, explain) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                r.getOrNull()?.let { understand(from, it.first.chat) }
                if (!understood) Lens.work.execute { byPhone(from, cloud = false) } // no AI for now, and the chat has to be read
                if (now != round) return@runOnUiThread
                if (quietly && say.text.isNotBlank()) { note.text = ""; return@runOnUiThread } // the reader is writing
                r.fold({ (d, reply) ->
                    buttons.forEach { it.isEnabled = true }
                    // The picture says it, unless it could not be put there.
                    if (!understood && view.selected.isEmpty()) d.said?.takeIf { chat.isNotEmpty() }?.let { fill(said, "They said: $it") }
                    fill(warn, d.warning?.let { "⚠  $it" }.orEmpty())
                    d.replies.forEach { card(if (it.english.isEmpty()) Draft(it.zh, "Checking what it says…") else it) }; if (reply.fromPhone) check(d.replies, chat, about)
                    if (!Lens.llm.ready) offer(!Lens.brain.installed)
                    Lens.trip.note("Reply", what.ifBlank { "Suggested replies" }, (chat.takeLast(6) + d.replies.map { "${it.zh} = ${it.english}" }).joinToString("\n"))
                    note.text = (if (d.replies.isEmpty()) "No usable reply came back. Try again.\n" else "") + reply.note("text only")
                    if (!quietly) scroll.post { scroll.smoothScrollTo(0, 0) }
                }, { if (what.isBlank()) { buttons.forEach { b -> b.isEnabled = true }; offer(!Lens.brain.installed); note.text = (it.message ?: "Something went wrong.") + (if (chat.isNotEmpty() && !understood) "\nThe English above is the phone's own and can be wrong." else "") } else offline(what, it.message.orEmpty()) })
            }
        }
    }

    /** What the phone's AI wrote, read back by the other translator, which does not share its mistakes. */
    private fun check(l: List<Draft>, chat: List<String>, about: String) = Lens.work.execute {
        val hand = TextLogic.readyReplies(chat, about)
        val read = l.map { if (it in hand) it else Draft(it.zh, listOfNotNull(it.english.ifEmpty { null }, Lens.readBack(it.zh)?.let { b -> "Reads back as: $b" }).joinToString("\n")) }
        runOnUiThread { if (!isDestroyed && buttons.all { it.isEnabled }) { results.removeAllViews(); read.forEach(::card) } }
    }

    /** No AI within reach: one plainer version, made on the phone. */
    private fun offline(what: String, why: String) {
        Lens.work.execute {
            val d = runCatching { val zh = Lens.interpret(what, true).first; Draft(zh, Lens.readBack(zh)?.let { "Reads back as: $it" }.orEmpty()) }.getOrNull()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                buttons.forEach { it.isEnabled = true }
                d?.let(::card)
                note.text = if (d == null) why else "No AI answered, so the simple translator made this one. It is plainer: check what it reads back as."
            }
        }
    }

    private fun card(d: Draft) = with(ui) {
        results.put(row(), 8).apply {
            background = box(Ui.PANEL, 16, Ui.LINE); setPadding(dp(14), dp(10), dp(8), dp(10))
            addView(column().apply { put(text(d.zh, 18f).apply { setTextIsSelectable(true) }); put(text(d.english, 14f, Ui.MUTED), 2) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(icon(R.drawable.ic_sound, "Listen") { speaker.say(d.zh, true) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
            addView(icon(R.drawable.ic_copy, "Copy", Ui.ACCENT) { copy(d.zh) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        }
        Unit
    }

    private fun copy(zh: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("reply", zh))
        Toast.makeText(this, "Copied. Hold the message box, then Paste.", Toast.LENGTH_LONG).show()
        finishAffinity() // straight back to the chat
    }

    companion object { /** There is one, perhaps behind other apps. */ var open = false; private set }
}
