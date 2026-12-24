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
    private var run = 0 // an older translation must not replace a newer one

    private val pick = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { if (it != null) picture(it) }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        with(ui) {
            val page = column().apply { setPadding(dp(16), dp(16), dp(16), dp(32)) }
            page.put(text("Text and screenshots", 26f, bold = true))
            page.put(button("Choose a screenshot or photo", Ui.ACCENT) { choose() }, 16)
            page.put(text("Or text, in Chinese or English", 14f, Ui.MUTED), 24)
            box = page.put(style(EditText(this@PasteActivity)).apply {
                hint = "Paste or type here"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                isSingleLine = false; minLines = 4; maxLines = 10; gravity = Gravity.TOP
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }, 6)
            page.put(LinearLayout(this@PasteActivity), 12).apply {
                fun add(b: Button, w: Float) = addView(b.apply { setPadding(dp(4), 0, dp(4), 0) }, LinearLayout.LayoutParams(0, -2, w).apply { if (childCount > 0) marginStart = dp(8) })
                add(button("Paste", Ui.ACCENT) { paste() }, 1f)
                add(button("Translate") { translate() }, 1f)
                add(button("Clear") { run++; box.setText(""); result.removeAllViews(); note.text = "" }, 1f)
            }
            note = page.put(text("", 14f, Ui.MUTED).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, 10)
            result = page.put(column(), 12)
            page.put(button("Close") { finish() }, 16)
            scroll = ScrollView(this@PasteActivity).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) }
            setContentView(scroll)
        }
        if (s == null) take(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); take(i) }
    override fun onStart() { super.onStart(); Front.enter() }
    override fun onStop() { super.onStop(); Front.leave(); speaker.hush() }
    override fun onDestroy() { speaker.close(); super.onDestroy() }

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

    private fun translate() {
        val t = box.text.toString().trim()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(box.windowToken, 0); box.clearFocus()
        if (t.isEmpty()) { note.text = "Paste or type something first."; return }
        if (t.length > MOST) { note.text = "That is ${t.length} characters. Up to $MOST fit at once, so paste a part of it."; return }
        val id = ++run
        val toChinese = !TextLogic.isChinese(t)
        speaker.hush(); result.removeAllViews(); note.text = "Translating…"
        Lens.work.execute {
            val r = runCatching { Lens.passage(t, toChinese) { id == run } }
            val back = if (toChinese && t.length <= 200 && id == run) r.getOrNull()?.let { Lens.readBack(it) } else null
            runOnUiThread {
                if (isDestroyed || id != run) return@runOnUiThread
                note.text = if (r.isSuccess) "Translated on the phone. Nothing sent." else if (!Lens.modelReady) "Offline translation is not installed. Download it on the first page, or press Ask AI." else "The phone could not translate this. Try again, or press Ask AI."
                card(t, r.getOrDefault(""), back, toChinese)
            }
        }
    }

    private fun card(from: String, first: String, back: String?, toChinese: Boolean) = with(ui) {
        var now = first
        val id = run
        result.put(card()).apply {
            val words = put(text(first, 19f).apply { setTextIsSelectable(true) })
            val figures = put(text("⚠  The numbers may be wrong. Check them against the original.", 15f, Ui.WARN, true), 8)
            val means = put(text(back?.let { "Rough check: $it" }.orEmpty(), 14f, Ui.MUTED), 8)
            fun show() {
                words.visibility = if (now.isEmpty()) View.GONE else View.VISIBLE
                figures.visibility = if (now.isEmpty() || TextLogic.sameFigures(from, now)) View.GONE else View.VISIBLE
                means.visibility = if (back == null || now != first) View.GONE else View.VISIBLE
            }
            show()
            fun row(vararg b: Button) = put(LinearLayout(context), 12).apply {
                b.forEach { addView(it.apply { setPadding(dp(4), 0, dp(4), 0) }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (childCount > 0) marginStart = dp(8) }) }
            }
            row(button("Copy", Ui.ACCENT) {
                if (now.isNotEmpty()) { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("translation", now)); Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show() }
            }, button("Listen") { if (now.isNotEmpty()) speaker.say(now, toChinese) })
            val more = mutableListOf<Button>()
            if (toChinese) more += button("Show big") { if (now.isNotEmpty()) Big.open(this@PasteActivity, now, from) }
            if (Lens.llm.configured) {
                lateinit var better: Button
                better = button("Ask AI") {
                    better.isEnabled = false; better.text = "Asking…"; note.text = "Sends this text. Phone and card numbers are hidden."
                    Lens.net.execute {
                        val r = runCatching { Lens.llm.passage(from, toChinese) }
                        runOnUiThread {
                            if (isDestroyed || id != run) return@runOnUiThread
                            r.fold({ (t, reply) -> now = t; words.text = t; show(); better.text = "From AI"; note.text = "Sent text only · ${reply.tokens} tokens · ${reply.via}" },
                                { better.text = "Ask AI"; better.isEnabled = true; note.text = if (now.isEmpty()) it.message else "The AI could not be reached, so this is the phone's own translation." })
                        }
                    }
                }
                more += better
                // The phone's own Chinese can sound translated. The AI's reads naturally, so it replaces it when Use AI is on.
                if (toChinese && Lens.store.talkAi) better.performClick()
            }
            if (more.isNotEmpty()) row(*more.toTypedArray())
        }
        scroll.post { scroll.smoothScrollTo(0, maxOf(0, note.top - dp(12))) }
        Unit
    }

    private companion object { const val MOST = 3000 }
}
