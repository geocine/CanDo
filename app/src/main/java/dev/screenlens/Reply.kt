package dev.screenlens

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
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

/** The chat behind the reply page. In memory only. */
object Chat {
    var lines: List<String> = emptyList()
    var about = ""
    var aboutEnglish = ""
}

/** Say it in English, get Chinese to paste. Nothing is typed or sent in the chat app. */
class ReplyActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private val speaker by lazy { Speaker(this) }
    private lateinit var said: TextView
    private lateinit var say: EditText
    private var sent = "" // what the last answer was for; speaking again then starts afresh
    private var before = ""
    private val mic by lazy { Dictation(this, ui, "Speak", start = {
        hideKeys(); speaker.hush(); note.text = "Say it in English."
        before = say.text.toString().trim().takeIf { it != sent }.orEmpty()
    }, partial = ::heard, trouble = { note.text = it }, got = { heard(it); write(say.text.toString()) }) }
    private lateinit var warn: TextView
    private lateinit var note: TextView
    private lateinit var results: LinearLayout
    private lateinit var scroll: ScrollView
    private val buttons = mutableListOf<Button>()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        with(ui) {
            val page = column().apply { setPadding(dp(16), dp(16), dp(16), dp(32)) }
            page.put(text("Reply", 26f, bold = true))
            said = page.put(text(if (Chat.about.isEmpty()) "" else "Answering: ${Chat.aboutEnglish}", 16f), 8)
            warn = page.put(text("", 15f, Ui.DARK, bold = true).apply { background = box(Ui.WARN, 12); setPadding(dp(14), dp(10), dp(14), dp(10)) })
            page.put(text("What do you want to say?", 14f, Ui.MUTED), 16)
            buttons += page.put(mic.button, 8)
            if (mic.possible) page.put(text("Or type it", 14f, Ui.MUTED), 14)
            say = page.put(style(EditText(this@ReplyActivity)).apply {
                hint = "In English, like: yes, but not too spicy"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
                isSingleLine = false; minLines = 2; maxLines = 5; gravity = Gravity.TOP
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }, 6)
            buttons += page.put(button("Write it in Chinese", if (mic.possible) Ui.RAISED else Ui.ACCENT) {
                if (say.text.isBlank()) { note.text = "Say or type what you want to say first, or press Suggest replies."; say.requestFocus() } else write(say.text.toString())
            }, 12)
            buttons += page.put(button("Suggest replies") { write("") }, 8)
            note = page.put(text("This sends the messages on the screen to your AI. Phone and card numbers are hidden, but names are not.", 14f, Ui.MUTED), 10)
            results = page.put(column(), 16)
            page.put(button("Close") { finish() }, 16)
            scroll = ScrollView(this@ReplyActivity).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) }
            setContentView(scroll)
        }
        fill(said, said.text.toString()); fill(warn, "")
    }

    override fun onStart() { super.onStart(); Front.enter() }
    override fun onStop() { super.onStop(); Front.leave(); mic.stop(); speaker.hush() }
    override fun onDestroy() { mic.close(); speaker.close(); super.onDestroy() }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        mic.allowed(r)
    }

    private fun hideKeys() { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(say.windowToken, 0); say.clearFocus() }

    private fun heard(t: String) { say.setText(if (before.isEmpty()) t else "$before $t"); say.setSelection(say.text.length) }

    private fun fill(v: TextView, s: String) { v.text = s; v.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE }

    private fun write(what: String) {
        mic.stop(); hideKeys()
        if (what.isNotBlank()) sent = what.trim()
        buttons.forEach { it.isEnabled = false }
        results.removeAllViews(); note.text = "Writing…"
        val chat = Chat.lines; val about = Chat.about
        Lens.net.execute {
            val r = runCatching { Lens.llm.reply(chat, about, what) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                r.fold({ (d, reply) ->
                    buttons.forEach { it.isEnabled = true }
                    d.said?.takeIf { chat.isNotEmpty() || about.isNotEmpty() }?.let { fill(said, "They said: $it") }
                    fill(warn, d.warning?.let { "⚠  $it" }.orEmpty())
                    d.replies.forEach(::card)
                    note.text = (if (d.replies.isEmpty()) "No usable reply came back. Try again.\n" else "") + "Sent text only · ${reply.tokens} tokens · ${reply.via} · ${Lens.store.tokensToday} today"
                    if (d.replies.isNotEmpty()) scroll.post { scroll.smoothScrollTo(0, maxOf(0, (if (d.warning != null) warn else note).top - ui.dp(12))) }
                }, { if (what.isBlank()) { buttons.forEach { b -> b.isEnabled = true }; note.text = it.message ?: "Something went wrong." } else offline(what, it.message.orEmpty()) })
            }
        }
    }

    /** No AI within reach: one plainer version, made on the phone. */
    private fun offline(what: String, why: String) {
        Lens.work.execute {
            val d = runCatching { val zh = Lens.interpret(what, true).first; Draft(zh, Lens.readBack(zh)?.let { "Reads back as: $it" }.orEmpty()) }.getOrNull()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                buttons.forEach { it.isEnabled = true }
                d?.let(::card)
                note.text = if (d == null) why else "The AI could not be reached, so the phone made this one. It is plainer: check what it reads back as."
            }
        }
    }

    private fun card(d: Draft) = with(ui) {
        results.put(card(), 12).apply {
            put(text(d.zh, 20f).apply { setTextIsSelectable(true) })
            put(text(d.english, 15f, Ui.MUTED), 6)
            put(LinearLayout(context), 14).apply {
                addView(button("Copy", Ui.ACCENT) { copy(d.zh) }.apply { minHeight = dp(64) }, LinearLayout.LayoutParams(0, -2, 2f))
                addView(button("Listen") { speaker.say(d.zh, true) }.apply { minHeight = dp(64) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
            }
        }
        Unit
    }

    private fun copy(zh: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("reply", zh))
        Toast.makeText(this, "Copied. Hold the message box, then Paste.", Toast.LENGTH_LONG).show()
        finishAffinity() // straight back to the chat
    }
}
