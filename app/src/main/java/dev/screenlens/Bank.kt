package dev.screenlens

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray

/** The reader's own sentences, newest first. Pure, so it can be tested off the phone. */
object BankLogic {
    const val GROUP = "My phrases"
    /** The Chinese is what makes a sentence that sentence: the same one is never there twice. */
    fun same(a: String, b: String) = a.trim() == b.trim()

    /** [old]: the Chinese of the sentence this replaces, which keeps its place. */
    fun put(all: List<Phrase>, english: String, zh: String, old: String? = null): List<Phrase> {
        val new = Phrase(GROUP, english.trim(), zh.trim())
        if (new.english.isEmpty() || new.zh.isEmpty()) return all
        val at = if (old == null) -1 else all.indexOfFirst { same(it.zh, old) }
        val rest = all.filterIndexed { i, p -> i == at || !same(p.zh, new.zh) }
        return if (at < 0) listOf(new) + rest else { val o = all[at]; rest.map { if (it === o) new else it } }
    }
    fun drop(all: List<Phrase>, zh: String) = all.filterNot { same(it.zh, zh) }
    fun first(all: List<Phrase>, zh: String) = all.sortedBy { !same(it.zh, zh) }

    fun write(all: List<Phrase>) = JSONArray(all.map { JSONArray(listOf(it.english, it.zh)) }).toString()
    fun read(s: String): List<Phrase> = runCatching { JSONArray(s).let { a -> List(a.length()) { a.getJSONArray(it).let { p -> Phrase(GROUP, p.getString(0), p.getString(1)) } } } }.getOrDefault(emptyList())
}

/** What the reader chose to keep. On this phone only. Main thread, except for reading [all]. */
class Bank(private val store: Store) {
    @Volatile var all = BankLogic.read(store.bank); private set
    val watchers = mutableListOf<() -> Unit>()

    fun has(zh: String) = all.any { BankLogic.same(it.zh, zh) }
    fun save(english: String, zh: String, old: String? = null) = set(BankLogic.put(all, english, zh, old))
    fun drop(zh: String) = set(BankLogic.drop(all, zh))
    fun first(zh: String) = set(BankLogic.first(all, zh))
    private fun set(l: List<Phrase>) { all = l; store.bank = BankLogic.write(l); watchers.toList().forEach { it() } }
}

/** A star: full when the sentence is kept. [what] is its English and Chinese at the moment it is pressed. */
fun Ui.star(what: () -> Pair<String, String>): Button {
    lateinit var b: Button
    fun show() { val on = Lens.bank.has(what().second); picture(b, if (on) R.drawable.ic_starred else R.drawable.ic_star, if (on) "Remove from My phrases" else "Save to My phrases") }
    b = icon(R.drawable.ic_star, "Save to My phrases") {
        val (en, zh) = what()
        if (en.isNotBlank() && zh.isNotBlank()) {
            val had = Lens.bank.has(zh)
            if (had) Lens.bank.drop(zh) else Lens.bank.save(en, zh)
            Toast.makeText(b.context, if (had) "Removed from My phrases" else "Saved to My phrases", Toast.LENGTH_SHORT).show()
        }
    }
    val changed = { show() }
    b.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { Lens.bank.watchers += changed; show() }
        override fun onViewDetachedFromWindow(v: View) { Lens.bank.watchers -= changed }
    })
    return b
}

/** One sentence of the reader's own: new, or to be changed. */
class PhraseActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private val speaker by lazy { Speaker(this) }
    private lateinit var en: EditText
    private lateinit var zh: EditText
    private lateinit var note: TextView
    private lateinit var warn: TextView
    private lateinit var means: TextView
    private lateinit var translate: Button
    private lateinit var save: Button
    private var old: String? = null
    private val card get() = intent.getBooleanExtra("card", false) // for the order card, not to be kept
    private var made = "" to "" // the English and Chinese that belong together
    private var run = 0
    private var filling = false
    private val mic by lazy { Dictation(this, ui, "Speak English", start = { hideKeys(); speaker.hush(); note.text = "Say it in English." }, partial = { en.setText(it) }, trouble = { note.text = it },
        got = { en.setText(TextLogic.heard(it)); translate() }, color = Ui.RAISED) }
    private val english get() = en.text.toString().trim()
    private val chinese get() = zh.text.toString().trim()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        old = intent.getStringExtra("zh")
        with(ui) {
            val page = column().apply { setPadding(dp(16), dp(16), dp(16), dp(32)) }
            page.put(head(if (card) "Your own words" else if (old == null) "New phrase" else "Change phrase"))
            fun box(tip: String, size: Float, name: String) = style(EditText(this@PhraseActivity)).apply {
                hint = tip; contentDescription = name; textSize = size * Lens.store.textScale; isSingleLine = false; minLines = 2; maxLines = 6; gravity = Gravity.TOP; setPadding(dp(16), dp(12), dp(16), dp(12))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                    override fun afterTextChanged(s: Editable?) { if (!filling) changed() }
                })
            }
            page.put(text("English", 14f, Ui.MUTED), 20)
            en = page.put(box("Type what you want to say", 18f, "English"), 6)
            if (mic.possible) page.put(mic.button, 12)
            page.put(text("Chinese", 14f, Ui.MUTED), 20)
            zh = page.put(box("Press Translate, or paste it here", 22f, "Chinese"), 6)
            warn = page.put(text("", 15f, Ui.WARN, true), 10)
            means = page.put(text("", 15f, Ui.MUTED), 6)
            translate = button("Translate") { translate() }; save = button(if (card) "Add to card" else "Save") { keep() }
            for (b in listOf(translate, save)) { b.minHeight = dp(56); b.minimumHeight = dp(56) }
            page.put(two(translate, save), 16)
            note = page.put(text("", 14f, Ui.MUTED).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, 10)
            page.put(pictured("Hear it", R.drawable.ic_sound) { if (chinese.isNotEmpty()) speaker.say(chinese, true) else note.text = "There is no Chinese yet." }, 16)
            old?.let { was ->
                page.put(button("Move to the top") { Lens.bank.first(was); note.text = "It is the first of your phrases now." }, 12)
                lateinit var gone: Button; var sure = false
                gone = page.put(button("Remove from My phrases") { if (sure) { Lens.bank.drop(was); finish() } else { sure = true; words(gone, "Press again to remove it", R.drawable.ic_delete); ui.paint(gone, Color.rgb(176, 42, 34)) } }, 12)
                words(gone, "Remove from My phrases", R.drawable.ic_delete)
            }
            setContentView(ScrollView(this@PhraseActivity).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) })
        }
        filling = true
        en.setText(s?.getString("en") ?: intent.getStringExtra("en").orEmpty()); zh.setText(s?.getString("zh") ?: old.orEmpty())
        filling = false
        made = (s?.getString("made0") ?: english) to (s?.getString("made1") ?: chinese)
        paint()
        if (old == null && s == null) en.requestFocus()
    }

    override fun onSaveInstanceState(b: Bundle) { super.onSaveInstanceState(b); b.putString("en", english); b.putString("zh", chinese); b.putString("made0", made.first); b.putString("made1", made.second) }
    override fun onStart() { super.onStart(); Front.enter() }
    override fun onStop() { super.onStop(); Front.leave(); mic.stop(); speaker.hush() }
    override fun onDestroy() { mic.close(); speaker.close(); super.onDestroy() }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { super.onRequestPermissionsResult(code, p, r); mic.allowed(r) }
    private fun hideKeys() { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(en.windowToken, 0); en.clearFocus(); zh.clearFocus() }

    /** The English is another one than this Chinese was made from. */
    private val stale get() = english != made.first && chinese == made.second

    private fun changed() { run++; translate.isEnabled = true; if (chinese != made.second) means.text = ""; paint() }
    private fun paint() {
        val first = chinese.isEmpty() || english.isEmpty() || stale // what to press next
        ui.paint(translate, if (first) Ui.ACCENT else Ui.RAISED); ui.paint(save, if (first) Ui.RAISED else Ui.ACCENT)
        save.isEnabled = english.isNotEmpty() && chinese.isNotEmpty()
        warn.text = when {
            !save.isEnabled -> ""
            stale -> "The English has changed, but the Chinese has not. Translate it again if the meaning is different."
            !TextLogic.sameFigures(english, chinese) -> "⚠  The numbers may be wrong. Check them."
            !TextLogic.sameNot(english, chinese) -> "⚠  A “not” may be lost or added. Check it."
            else -> warned
        }
        warn.visibility = if (warn.text.isEmpty()) View.GONE else View.VISIBLE
        means.visibility = if (means.text.isEmpty()) View.GONE else View.VISIBLE
    }
    private var warned = ""

    /** Gemini or the AI when there is one, else this phone. Chinese that was typed or pasted gets its English. */
    private fun translate() {
        hideKeys(); mic.stop()
        val back = english.isEmpty() || TextLogic.isChinese(english)
        if (back && TextLogic.isChinese(english)) { filling = true; zh.setText(english); en.setText(""); filling = false }
        val t = if (back) chinese else english
        if (t.isEmpty()) { note.text = "Type or say what you want to say first."; return }
        if (t.length > 300) { note.text = "That is too long for one phrase."; return }
        val id = ++run; note.text = "Translating…"; warned = ""; means.text = ""; translate.isEnabled = false; paint()
        val gemini = Lens.store.geminiOnly && Lens.llm.online; val ai = gemini || Lens.store.talkAi && Lens.llm.usable && (Lens.llm.ready || Lens.store.phoneOnly)
        Lens.net.execute {
            val r = runCatching {
                val ready = TextLogic.phrase(t, Lens.phrases)
                val smart = if (ready != null || !ai) null else runCatching { Lens.llm.interpret(t, !back, emptyList(), only = gemini).first }.getOrNull()
                val got = ready?.let { if (back) it.english else it.zh } ?: smart ?: Lens.interpret(t, !back, Lens.phrases).first
                val checked = if (!gemini || back || smart == null) null else runCatching { Lens.llm.check(t, got).first }.getOrNull()
                Triple(got, checked, if (ready != null) "This one is ready-made." else if (smart == null) "Translated by this phone, less accurately. Look at it again when you are online." else "")
            }
            val means = r.getOrNull()?.let { (got, c, _) -> if (back) null else c?.let { "They will understand: ${it.back}" } ?: Lens.readBack(got)?.let { "Rough check: $it" } }
            runOnUiThread {
                if (isDestroyed || id != run) return@runOnUiThread
                translate.isEnabled = true
                r.fold({ (got, c, say) ->
                    filling = true; (if (back) en else zh).setText(got); filling = false
                    made = english to chinese; note.text = say; warned = c?.wrong?.takeIf { it.isNotEmpty() }?.let { "⚠  ${it.trimEnd('.')}." }.orEmpty(); this.means.text = means.orEmpty()
                }, { note.text = "Could not translate. Is the offline translation installed? You can still paste the Chinese." })
                paint()
            }
        }
    }

    private fun keep() {
        if (english.isEmpty() || chinese.isEmpty()) return
        if (card) { setResult(RESULT_OK, android.content.Intent().putExtra("en", english).putExtra("zh", chinese)); finish(); return }
        Lens.bank.save(english, chinese, old)
        Toast.makeText(this, "Saved to My phrases", Toast.LENGTH_SHORT).show(); finish()
    }
}
