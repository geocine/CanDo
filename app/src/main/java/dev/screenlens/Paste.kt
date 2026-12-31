package dev.screenlens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts

/** Text or a picture from anywhere: pasted, picked, shared here, or selected in another app. Translated on the phone. Text going into Chinese is then reworded by the AI if Use AI is on; anything else only by its button. */
class PasteActivity : ComponentActivity() {
    private val ui by lazy { Ui(this) }
    private val speaker by lazy { Speaker(this) }
    private lateinit var box: EditText
    private lateinit var note: TextView
    private lateinit var result: LinearLayout
    private lateinit var scroll: ScrollView
    private fun ear(label: String, tip: String, picture: Int, language: () -> String): Dictation = Dictation(this, ui, label, start = {
        hideKeys(); speaker.hush(); (if (language() == Ears.CHINESE) english else chinese).stop(); spoken = language() == Ears.CHINESE; note.text = tip
    }, partial = { box.setText(it) }, trouble = { note.text = it }, got = { box.setText(TextLogic.heard(it)); translate() }, color = Ui.RAISED, icon = picture, language = language)
    private val english: Dictation by lazy { ear("Speak English", "Say it in English.", R.drawable.ic_mic) { Ears.english } }
    private val chinese: Dictation by lazy { ear("Hear Chinese", "Hold the phone near who is speaking.", R.drawable.ic_sound) { Ears.CHINESE } }
    private var spoken = false // which of the two asked for the microphone
    private var run = 0 // an older translation must not replace a newer one

    private val pick = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { if (it != null) picture(it) }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        with(ui) {
            val page = column().apply { setPadding(dp(16), dp(16), dp(16), dp(32)) }
            page.put(head("Text"))
            box = page.put(style(EditText(this@PasteActivity)).apply {
                hint = "Type or paste, in Chinese or English"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                isSingleLine = false; minLines = 4; maxLines = 10; gravity = Gravity.TOP
                setPadding(dp(16), dp(14), dp(16), dp(14)); textSize = 18f * Lens.store.textScale; background = box(Ui.PANEL, 20, Ui.LINE)
            }, 16)
            page.put(LinearLayout(this@PasteActivity), 12).apply {
                fun add(b: Button, w: Float) = addView(b.apply { setPadding(dp(4), 0, dp(4), 0) }, LinearLayout.LayoutParams(0, -2, w).apply { if (childCount > 0) marginStart = dp(8) })
                add(icon(R.drawable.ic_paste, "Paste") { paste() }.apply { minHeight = dp(56) }, 1f)
                add(button("Translate", Ui.ACCENT) { translate() }.apply { textSize = 17f * Lens.store.textScale; minHeight = dp(56); minimumHeight = dp(56) }, 2f)
                add(icon(R.drawable.ic_close, "Clear") { run++; box.setText(""); result.removeAllViews(); note.text = "" }.apply { minHeight = dp(56) }, 1f)
            }
            for (b in listOf(english.button, chinese.button)) b.setPadding(dp(4), 0, dp(4), 0)
            page.put(column(), 12).apply {
                put(two(pictured("Photo", R.drawable.ic_camera) { startActivity(Intent(this@PasteActivity, CameraActivity::class.java)) }.apply { minHeight = dp(64) }, pictured("Screenshot", R.drawable.ic_photos) { choose() }.apply { minHeight = dp(64) }))
                if (english.possible) put(two(english.button, chinese.button), 12)
            }
            note = page.put(text("", 14f, Ui.MUTED).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, 10)
            result = page.put(column(), 12)
            scroll = ScrollView(this@PasteActivity).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) }
            setContentView(scroll)
        }
        if (s == null) take(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); take(i) }
    override fun onStart() { super.onStart(); Front.enter() }
    override fun onStop() { super.onStop(); Front.leave(); speaker.hush(); english.stop(); chinese.stop() }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { super.onRequestPermissionsResult(code, p, r); if (p.contains(android.Manifest.permission.RECORD_AUDIO)) (if (spoken) chinese else english).allowed(r) }
    private fun hideKeys() { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(box.windowToken, 0); box.clearFocus() }
    override fun onDestroy() { english.close(); chinese.close(); speaker.close(); super.onDestroy() }

    private fun choose() = pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    /** What another app shared or had selected. */
    private fun take(i: Intent) {
        if (i.getBooleanExtra("pick", false)) { choose(); return }
        val t = i.getCharSequenceExtra(if (i.action == Intent.ACTION_PROCESS_TEXT) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT)?.toString().orEmpty()
        if (t.isNotBlank()) { box.setText(t); translate() }
    }

    private fun paste() {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        val image = item?.uri?.takeIf { clip.description.hasMimeType("image/*") }
        val t = item?.text?.toString().orEmpty()
        when {
            image != null -> picture(image)
            t.isNotBlank() -> { box.setText(t); translate() }
            else -> note.text = "Nothing to paste. Copy some text or a screenshot first."
        }
    }

    private fun picture(uri: Uri) {
        note.text = "Opening the picture…"
        Lens.grab.execute {
            val b = Lens.decode(this, uri)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                note.text = if (b == null) "That picture could not be opened." else ""
                if (b != null) {
                    Lens.pending = Shot(b, "", emptyList(), photo = true, picked = true)
                    startActivity(Intent(this, LensActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }

    private fun translate(why: String = "") {
        val t = box.text.toString().trim()
        hideKeys()
        if (t.isEmpty()) { note.text = "Paste or type something first."; return }
        if (t.length > MOST) { note.text = "That is ${t.length} characters. Up to $MOST fit at once, so paste a part of it."; return }
        val id = ++run
        val toChinese = !TextLogic.isChinese(t)
        speaker.hush(); result.removeAllViews(); note.text = "Translating…"
        val away = why.ifEmpty { if (Lens.store.geminiOnly && !Lens.llm.ready) Lens.llm.away else "" }
        if (Lens.store.geminiOnly && away.isEmpty()) { card(t, "", null, toChinese, only = true); return }
        Lens.work.execute {
            val r = runCatching { Lens.passage(t, toChinese) { id == run } }
            val back = if (toChinese && t.length <= 200 && id == run) r.getOrNull()?.let { Lens.readBack(it) } else null
            runOnUiThread {
                if (isDestroyed || id != run) return@runOnUiThread
                note.text = if (r.isSuccess && away.isNotEmpty()) "$away Translated on the phone, which makes more mistakes. Press Ask AI when it is back." else if (r.isSuccess) "Translated on the phone. Nothing sent." else if (!Lens.modelReady) "Offline translation is not installed. Download it on the first page, or press Ask AI." else "The phone could not translate this. Try again, or press Ask AI."
                card(t, r.getOrDefault(""), back, toChinese)
                r.getOrNull()?.let { Lens.trip.note("Pasted text", t.lines().first(), "$t\n= $it") }
            }
        }
    }

    private fun card(from: String, first: String, back: String?, toChinese: Boolean, only: Boolean = false) = with(ui) {
        var now = first
        val id = run
        result.put(card()).apply {
            val words = text(first, 19f).apply { setTextIsSelectable(true) }
            val star = star { if (toChinese) from to now else now to from }
            put(row()).apply { gravity = Gravity.TOP; addView(words, LinearLayout.LayoutParams(0, -2, 1f)); addView(star.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) }) }
            Lens.money.beside(from).let { if (it.isNotEmpty()) put(text(it.replace(" · ", "\n"), 16f, Ui.GOOD), 8) }
            val figures = put(text("⚠  The numbers may be wrong. Check them against the original.", 15f, Ui.WARN, true), 8)
            val means = put(text(back?.let { "Rough check: $it" }.orEmpty(), 14f, Ui.MUTED), 8)
            fun show() {
                words.visibility = if (now.isEmpty()) View.GONE else View.VISIBLE
                figures.visibility = if (now.isEmpty() || TextLogic.sameFigures(from, now) && TextLogic.sameNot(from, now)) View.GONE else View.VISIBLE
                figures.text = if (TextLogic.sameFigures(from, now)) "⚠  A “not” may be lost or added. Check it against the original." else "⚠  The numbers may be wrong. Check them against the original."
                star.visibility = if (now.isEmpty() || from.length > 200 || figures.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                means.visibility = if (back == null || now != first) View.GONE else View.VISIBLE
            }
            show()
            /** Read back by the other translator, which does not share the AI's mistakes. */
            fun check(zh: String) = Lens.work.execute { val b = Lens.readBack(zh) ?: return@execute; runOnUiThread { if (!isDestroyed && now == zh) { means.text = "Rough check: $b"; means.visibility = View.VISIBLE } } }
            fun row(vararg b: Button) = put(LinearLayout(context), 12).apply {
                b.forEach { addView(it.apply { setPadding(dp(4), 0, dp(4), 0) }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (childCount > 0) marginStart = dp(8) }) }
            }
            val more = mutableListOf<Button>()
            more += icon(R.drawable.ic_copy, "Copy", Ui.ACCENT) {
                if (now.isNotEmpty()) { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("translation", now)); Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show() }
            }
            more += icon(R.drawable.ic_sound, "Listen") { if (now.isNotEmpty()) speaker.say(now, toChinese) }
            if (toChinese) more += icon(R.drawable.ic_big, "Show big") { if (now.isNotEmpty()) Big.open(this@PasteActivity, now, from) }
            if (Lens.llm.usable) {
                lateinit var better: Button
                better = button("Ask AI") {
                    better.isEnabled = false; better.text = "Asking…"; note.text = if (Lens.llm.ready || only) "Sends this text. Phone and card numbers are hidden." else "Asking the AI on this phone. Nothing is sent."
                    Lens.net.execute {
                        val r = runCatching { Lens.llm.passage(from, toChinese) }
                        runOnUiThread {
                            if (isDestroyed || id != run) return@runOnUiThread
                            r.fold({ (t, reply) -> if (only) Lens.trip.note("Pasted text", from.lines().first(), "$from\n= $t"); now = t; words.text = t; show(); better.text = "From AI"; note.text = reply.note("text only"); if (reply.fromPhone && toChinese) check(t) },
                                { better.text = "Ask AI"; better.isEnabled = true; if (only && now.isEmpty()) { translate("Gemini did not answer."); return@fold }; note.text = if (now.isEmpty()) it.message else "The AI could not be reached, so this is the phone's own translation." })
                        }
                    }
                }
                more += better
                // The phone's own Chinese can sound translated. The AI's reads naturally, so it replaces it when Use AI is on.
                if (only || !Lens.store.geminiOnly && toChinese && Lens.store.talkAi && (Lens.llm.ready || from.length <= 400)) better.performClick()
            }
            row(*more.toTypedArray())
        }
        scroll.post { scroll.smoothScrollTo(0, maxOf(0, note.top - dp(12))) }
        Unit
    }

    private companion object { const val MOST = 3000 }
}
