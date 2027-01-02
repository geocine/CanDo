package dev.screenlens

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.HapticFeedbackConstants
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.hypot

/** The frozen screen: read it, circle something, ask. Opened by the bubble or by sharing a screenshot. */
class LensActivity : Activity(), Frozen {
    private lateinit var view: LensView
    private lateinit var out: TextView
    private lateinit var warn: TextView
    private lateinit var note: TextView
    private lateinit var goal: EditText
    private lateinit var before: LinearLayout // the conversation above the newest answer
    private lateinit var chinese: LinearLayout // Chinese to copy, under it
    private lateinit var scroll: ScrollView
    private lateinit var showMe: Button
    private lateinit var improve: Button
    private lateinit var phone: Button
    private lateinit var original: Button
    private val chipRow by lazy { HorizontalScrollView(this) }
    private lateinit var next: Button
    private lateinit var list: Button
    private lateinit var write: Button
    private lateinit var panel: View
    private lateinit var mode: Button
    private lateinit var full: Button
    private val speaker by lazy { Speaker(this) }
    private val askButtons = mutableListOf<Button>()
    private var shot: Shot? = null
    private lateinit var copy: Button; private lateinit var map: Button
    private var lines: List<Line> = emptyList()
    @Volatile private var run = 0
    private var lastQuestion: String? = null; private var lastSaid: String? = null
    private val ui by lazy { Ui(this) }
    private fun dp(v: Int) = ui.dp(v)
    private var waiting: String? = null // said while an answer was still on its way
    private val mic by lazy { Dictation(this, ui, "Speak", {
        hideKeys(); speaker.hush(); out.text = "Ask a question, or say what you want to do."
    }, { out.text = "“$it”" }, { out.text = it }, ::go) }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        build()
        open(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); open(i) }
    override fun onStart() { super.onStart(); visible = true; Front.frozen = this; Front.enter(); PlaceService.ensure(this) }
    override fun onDestroy() { mic.close(); speaker.close(); super.onDestroy() }
    override fun onStop() { super.onStop(); visible = false; if (Front.frozen === this) Front.frozen = null; Front.leave(); mic.stop() }
    override fun away() { finish(); still() }
    override fun toReply() { Chat.go = true; reply() }
    override fun toCard() { order(shot ?: return) }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        mic.allowed(r)
    }


    private fun build() {
        view = LensView(this) { onSelection() }
        out = TextView(this).apply { textSize = 16f; setTextColor(Ui.INK); setLineSpacing(0f, 1.12f); setTextIsSelectable(true) }
        warn = ui.text("", 15f, Ui.DARK, bold = true).apply { background = ui.box(Ui.WARN, 12); setPadding(dp(14), dp(10), dp(14), dp(10)); visibility = View.GONE }
        note = TextView(this).apply { textSize = 13f; setTextColor(Ui.MUTED); setPadding(0, dp(4), 0, 0) }
        goal = EditText(this).apply {
            hint = ASK
            ui.style(this)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, _, _ -> go(goal.text.toString()); true }
        }
        showMe = ui.button("Show me where", Ui.ACCENT) { pointAtTarget() }
        improve = ui.button("Better translation") { improveNow() }
        phone = ui.button("Phone translation") { byPhone() }.apply { visibility = View.GONE }
        original = ui.button("Show original") {
            view.translated = !view.translated
            original.text = if (view.translated) "Show original" else "Show English"
        }
        list = ui.picture(small("") { openList() }, R.drawable.ic_list, "List")
        write = ui.picture(small("") { reply() }, R.drawable.ic_reply, "Reply").apply { visibility = View.GONE }
        val writeAnywhere = ui.button("Write a reply") { reply() }
        next = ui.button("What do I tap next?") { next() }
        val say = ui.button("Say it in Chinese") {
            val zh = view.selected.filter { TextLogic.hasHan(it.text) }.joinToString("，") { it.text }
            if (zh.isEmpty()) note.text = "Tap some Chinese first" else speaker.say(zh, true)
        }
 // In one line, so a map or a search box takes it as it is.
        fun chinese() = view.selected.filter { TextLogic.hasHan(it.text) }.joinToString(" ") { it.text }
        copy = ui.icon(R.drawable.ic_copy, "Copy the Chinese") { Places.copy(this, chinese(), "Chinese copied"); note.text = "Chinese copied. Paste it into any app." }.apply { visibility = View.GONE }
        map = ui.icon(R.drawable.ic_trip, "Find it in Amap") { Places.search(this, chinese()) }.apply { visibility = View.GONE }
        val ask = listOf(
            ui.button("What is this?") { ask(explain(), false, "What is this?") },
            next,
            ui.button("Look at picture") { ask(lastQuestion ?: explain(), true, lastSaid ?: "What is this?") },
        )
        val fresh = ui.button("New task") { Task.clear(); goal.setText(""); goal.hint = ASK; lastQuestion = null; talk(); out.text = "Ask something, or say what you want to do."; note.text = "Goal and conversation cleared" }
        askButtons += ask + improve + write + writeAnywhere
        val chips = LinearLayout(this).apply { (listOf(showMe, phone, improve, copy, map) + ask + writeAnywhere + ui.button("Order card") { toCard() } + say + original + fresh).forEach { addView(it, LinearLayout.LayoutParams(if (it === copy || it === map) dp(56) else -2, dp(48)).apply { marginEnd = dp(8) }) } }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.box(Ui.PANEL, 20, Ui.LINE)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true // touches here are not for the picture
            visibility = View.GONE
            addView(warn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            before = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }; chinese = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            scroll = object : ScrollView(context) {
                override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(if (View.MeasureSpec.getMode(h) == View.MeasureSpec.UNSPECIFIED) dp(260) else minOf(dp(260), View.MeasureSpec.getSize(h)), View.MeasureSpec.AT_MOST))
            }.apply { addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(before); addView(out); addView(chinese) }) }
            addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f)) // gives way when the keyboard needs the room
            addView(note)
            addView(ui.brain(), LinearLayout.LayoutParams(-1, -2))
            addView(chipRow.apply { isHorizontalScrollBarEnabled = false; addView(chips) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            addView(goal, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
            addView(mic.button, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        mode = small("") {
            view.circling = !view.circling
            ui.paint(mode, if (view.circling) Ui.ACCENT else GLASS, 14, Ui.LINE)
            if (view.circling) showPanel(false)
        }
        ui.picture(mode, R.drawable.ic_lasso, "Circle")
        full = small("Ask") { showPanel(panel.visibility != View.VISIBLE); if (panel.visibility == View.VISIBLE) Lens.llm.wake() }
        val bar = LinearLayout(this).apply {
            listOf(full, mode, list, write, ui.picture(small("") { finish() }, R.drawable.ic_close, "Close")).forEachIndexed { i, b ->
                b.setPadding(dp(4), 0, dp(4), 0); b.maxLines = 1
                addView(b, LinearLayout.LayoutParams(if (b === full) dp(104) else dp(60), dp(48)).apply { if (i > 0) marginStart = dp(8) })
            }
        }
        // The picture covers the whole display, pixel for pixel, so it looks like the app itself with English on it.
        val controls = FrameLayout(this).apply {
            addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(dp(12), 0, dp(12), dp(10)) })
            addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(8), dp(8), dp(8), dp(68)) })
            setOnApplyWindowInsetsListener { v, x ->
                val i = x.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                v.setPadding(i.left, i.top, i.right, i.bottom)
                view.edgeTop = i.top.toFloat(); view.edgeBottom = i.bottom + dp(68).toFloat()
                x
            }
        }
        window.setDecorFitsSystemWindows(false)
        window.decorView.post { window.insetsController?.hide(WindowInsets.Type.statusBars()) } // the picture has its own
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT
        window.isNavigationBarContrastEnforced = false
        setContentView(FrameLayout(this).apply { setBackgroundColor(Color.BLACK); addView(view); addView(controls) })
    }

    /** Opens away from what it is about, so it never hides it. */
    private fun showPanel(on: Boolean, about: Line? = null) {
        panel.visibility = if (on) View.VISIBLE else View.GONE
        ui.paint(full, if (on) Ui.ACCENT else GLASS, 14, Ui.LINE)
        if (on) scroll.post { scroll.scrollTo(0, out.top) }
        if (!on || about == null) return
        val top = view.isLow(about)
        (panel.layoutParams as FrameLayout.LayoutParams).let { it.gravity = if (top) Gravity.TOP else Gravity.BOTTOM; panel.layoutParams = it }
    }

    private fun small(s: String, f: () -> Unit) = ui.button(s, GLASS) { f() }.apply { ui.paint(this, GLASS, 14, Ui.LINE) }

    /** The same text without the picture: large, scrollable, and a menu when there are prices. */
    private fun openList() {
        Order.lines = lines; Order.tilt = shot?.tilt ?: 0f; Order.tokens = ""
        val found = if (shot?.photo == true) TextLogic.dishes(lines, Order.tilt) else emptyList()
        Order.dishes = if (found.count { it.price != null } >= 2) found
            else lines.filter { TextLogic.hasHan(it.text) }.map { Dish(it.id, it.text, it.english?.takeIf { e -> e != it.text }, null, null) }
        if (Order.dishes.isEmpty()) { out.text = "No Chinese text found"; showPanel(true) } else startActivity(Intent(this, ListActivity::class.java))
    }

    private fun reply() {
        val s = shot ?: return
        Chat.shot = s; Chat.read = lines.ifEmpty { null }
        val about = view.selected.takeUnless { TextLogic.isMine(it, s.bitmap.width) }.orEmpty() // nobody answers their own message
        Chat.about = about.joinToString(" ") { it.text }
        startActivity(Intent(this, ReplyActivity::class.java)); finish(); still() // in its place, not on top of it
    }

    private fun open(i: Intent) {
        val id = ++run
        mic.stop(); waiting = null
        Task.expire()
        goal.setText(""); talk()
        lines = emptyList(); shot = null; lastQuestion = null
        showMe.visibility = View.GONE; phone.visibility = View.GONE
        chipRow.scrollTo(0, 0)
        original.text = "Show original"
        note.text = ""; caution(null)
        out.text = "Reading…"
        enable(false); showPanel(false)
        val shared = if (i.action == Intent.ACTION_SEND) @Suppress("DEPRECATION") i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) else null
        val taken = Lens.pending
        val known = Chat.read.takeIf { shared == null }; Chat.read = null // read already, by the reply page
        if (known == null) Chat.meant.clear()
        Lens.pending = null
        if (shared == null && taken == null) { finish(); return }
        Lens.work.execute {
            val s = if (shared == null) taken else Lens.decode(this, shared)?.let { Shot(it, "", emptyList(), photo = true, picked = true) }
            if (s == null) { ui(id) { out.text = "That picture could not be opened."; showPanel(true) }; return@execute }
            ui(id) { shot = s; view.show(s.bitmap); next.visibility = if (s.photo) View.GONE else View.VISIBLE
                // In a chat, Reply takes the place of List.
                val chat = Lens.isChat(s.app) || (s.app == packageName && PracticeActivity.chatting)
                write.visibility = if (chat) View.VISIBLE else View.GONE; list.visibility = if (chat) View.GONE else View.VISIBLE
                goal.hint = if (s.picked) "Ask about this picture" else if (s.photo) "Ask about this photo" else if (Task.goal.isEmpty()) ASK else "Goal: ${Task.goal}. Ask more" }
            val read = runCatching { known ?: Lens.readAll(s) }
            val quick = read.getOrDefault(emptyList())
            ui(id) { lines = quick; view.lines = quick; if (quick.isNotEmpty()) write.isEnabled = true } // Reply needs no translation
            val only = Lens.geminiOnly(s.app, s.alone); val cloud = only && Lens.llm.ready; var failed: Throwable? = null; var sent: Reply? = null // set and read on [Lens.net]
            Lens.translateLocal(quick, cloud = cloud, progress = { ui(id) { view.invalidate() } }) { id == run }
            ui(id) { view.invalidate(); if (cloud) note.text = ASKING }
            fun online(l: List<Line>) = failed?.let { Result.failure(it) } ?: runCatching { Lens.translateOnline(l, place(s), keep = !s.picked) { id == run }?.let { r -> sent = r.copy(tokens = r.tokens + (sent?.tokens ?: 0)) }; sent }.onFailure { failed = it }
            // Gemini starts on what was read first, while the phone looks closer for small text.
            if (cloud) Lens.net.execute { online(quick); ui(id) { view.invalidate() } }
            val found = if (read.isFailure || id != run) quick else Lens.readAgain(s, quick)
            if (found !== quick) Lens.translateLocal(found, cloud = cloud) { id == run }
            val missing = found.count { TextLogic.hasHan(it.text) && it.english == null }
            ui(id) {
                if (found !== quick) { lines = found; view.swap(found) }
                view.invalidate(); enable(true)
                if (read.isFailure || found.isEmpty() || (missing > 0 && !cloud && !Lens.modelReady)) showPanel(true)
                if (s.photo && TextLogic.dishes(found, s.tilt).count { it.price != null } >= 2) { list.foreground = null; list.text = "Menu"; list.contentDescription = "Menu" } else ui.picture(list, R.drawable.ic_list, "List")
                if (!mic.listening) out.text = when { // not over what is being said
                    read.isFailure -> "Reading the text failed. You can still press Look at picture."
                    found.isEmpty() -> if (s.picked) "No text found in this picture." else if (s.photo) "No text found. Try again closer, with more light and less shine." else "No text found. If the screen looks black, this app blocks screenshots."
                    s.photo -> "Tap any text to read it, or ask below."
                    else -> "Ask anything about this screen, or tap or circle something."
                }
                if (cloud) { note.text = ASKING; finish(id, s, found) { online(found) }; return@ui }
                note.text = when {
                    missing > 0 && !Lens.modelReady -> "$missing items not translated: the offline model is not installed"
                    only -> "${Lens.llm.away} $INSTEAD"
                    Lens.store.geminiOnly -> "Chats, mail and split screens are translated on the phone. Press Better translation to send this one to Gemini."
                    else -> "Translated on the phone. Nothing sent."
                }
                if (only && found.any { it.source == Source.DEVICE }) told(Lens.llm.away)
                Lens.trip.saw(place(s), found)
                if (Lens.store.autoImprove && !Lens.isPrivate(s.app) && !s.picked && s.alone && Lens.llm.spare) improveNow(auto = true)
            }
        }
    }

    /** The last step when Gemini alone translates. Without an answer the phone does it, and the reader is told. What Gemini answered but got wrong stays Chinese, with the phone's version to choose. */
    private fun finish(id: Int, s: Shot, found: List<Line>, ask: () -> Result<Reply?>) = Lens.net.execute {
        val r = ask()
        ui(id) {
            view.invalidate()
            if (view.selected.isNotEmpty() && lastQuestion == null) onSelection()
            val left = found.count { TextLogic.hasHan(it.text) && it.english == null }; val doubt = found.any { it.english?.startsWith(Lens.DOUBT) == true }
            if (note.text == ASKING || r.isFailure) note.text = r.fold({ (if (it == null) "Saved translations. Nothing sent." else usage("text only", it)) + (if (left > 0) "\n$left left in Chinese: no usable answer." else "") + (if (doubt) "\n⚠ marks a number or a “not” that may be wrong." else "") },
                { "Gemini did not answer. ${it.message}" })
            if (left > 0) { if (r.isFailure) { byPhone("Gemini did not answer. $INSTEAD"); told("Gemini did not answer.") } else phone.visibility = View.VISIBLE }
            Lens.trip.saw(place(s), found)
        }
    }

    /** The phone's own translation, only for this screen: the reader pressed for it, or Gemini cannot be reached. */
    private fun byPhone(say: String = "The rest is translated on the phone. Nothing sent.") {
        val id = run; val these = lines; phone.visibility = View.GONE
        Lens.work.execute {
            Lens.translateLocal(these) { id == run }
            ui(id) { view.invalidate(); if (view.selected.isNotEmpty() && lastQuestion == null) onSelection(); note.text = if (Lens.modelReady) say else "The offline translation is not installed."; if (!Lens.modelReady) showPanel(true); shot?.let { Lens.trip.saw(place(it), these) } }
        }
    }

    /** The panel is closed, so the note in it is not seen. */
    private fun told(why: String) = android.widget.Toast.makeText(this, "$why Translated on the phone.", android.widget.Toast.LENGTH_SHORT).show()

    private fun ui(id: Int, f: () -> Unit) = runOnUiThread { if (id == run && !isDestroyed) f() }

    private fun caution(s: String?) { warn.text = s?.let { "⚠  $it" }; warn.visibility = if (s == null) View.GONE else View.VISIBLE }

    private fun enable(on: Boolean) {
        askButtons.forEach { it.isEnabled = on }
        if (on) view.post { if (askButtons[0].isEnabled) waiting?.let { waiting = null; go(it) } } // after whatever just finished has been shown
    }

    private fun hideKeys() { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(goal.windowToken, 0); goal.clearFocus() }

    /** Shows the conversation so far above [out], which is about to say something new. */
    private fun talk() {
        before.removeAllViews(); chinese.removeAllViews()
        for (t in Task.turns) {
            before.addView(ui.text("“${t.question}”", 14f, Ui.ACCENT))
            before.addView(ui.text(t.answer, 14f, Ui.MUTED).apply { setTextIsSelectable(true) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
            t.write.forEach { copyable(before, it) }
            before.addView(View(this), LinearLayout.LayoutParams(-1, dp(14)))
        }
        scroll.post { scroll.scrollTo(0, out.top) }
    }

    /** Chinese in large characters. Copying it leads straight back to the app it is for. */
    private fun copyable(to: LinearLayout, w: Write) {
        to.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = ui.box(Ui.RAISED, 14); setPadding(dp(14), dp(10), dp(8), dp(10))
            addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL
                addView(ui.text(w.zh, 22f, Ui.INK, bold = true).apply { setTextIsSelectable(true) })
                if (w.en.isNotEmpty()) addView(ui.text(w.en, 14f, Ui.MUTED))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(ui.icon(R.drawable.ic_sound, "Say it") { speaker.say(w.zh, true) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
            addView(ui.icon(R.drawable.ic_copy, "Copy ${w.zh}", Ui.ACCENT) {
                Places.copy(this@LensActivity, w.zh, "Copied. Hold the text box, then Paste.")
                if (shot?.photo != true) finish()
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    /** What was said or typed is asked as it is. The first thing they want to do is also kept as the goal. */
    private fun go(said: String) {
        val q = said.trim()
        if (q.isEmpty()) { next(); return }
        if (!askButtons[0].isEnabled) { waiting = q; note.text = "Next: “$q”"; return }
        if (shot?.photo != true && view.selected.isEmpty() && !view.hasLoop && Task.turns.isEmpty() && TextLogic.isGoal(q)) { Task.goal = q; goal.hint = "Goal: $q. Ask more" }
        goal.setText("")
        lastQuestion = q; lastSaid = q // for Look at picture, if there is no text to go by
        ask(q, false, q)
    }

    private fun onSelection() {
        lastQuestion = null; talk()
        showMe.visibility = View.GONE
        view.target = null
        val sel = view.selected
        listOf(copy, map).forEach { b -> b.visibility = if (sel.any { TextLogic.hasHan(it.text) }) View.VISIBLE else View.GONE }
        caution(if (sel.any { TextLogic.spendsMoney(it.text) }) PAYS else null)
        if (sel.isEmpty() && !view.hasLoop) { // a tap on nothing clears the view
            out.text = "Ask anything about this screen, or tap or circle something."; showPanel(false); return
        }
        Lens.llm.wake()
        showPanel(true, sel.maxByOrNull { it.bottom } ?: view.loopLine())
        if (sel.isEmpty()) { out.text = if (view.hasLoop) "No text in there. Press “What is this?” to send a small picture of it." else "Nothing selected"; return }
        out.text = sel.take(12).joinToString("\n") { (if (it.english == null || it.english == it.text) it.text else "${it.text}  →  ${it.english}") + Lens.money.beside(it.text).let { m -> if (m.isEmpty()) "" else "  ($m)" } }
    }

    private fun place(s: Shot) = s.app.ifEmpty { if (s.picked) "picture" else if (s.photo) "photo" else "" }

    private fun improveNow(auto: Boolean = false) {
        val id = run
        val only = view.selected.filter { TextLogic.hasHan(it.text) }
        if (!auto) enable(false) // nobody waits for what they did not ask for
        note.text = "Improving…"
        val s = shot; val these = only.ifEmpty { lines } // of this screen, whatever is open by the time it is sent
        Lens.net.execute {
            if (id != run) return@execute
            val r = runCatching { Lens.improve(these, page = lines, app = s?.app.orEmpty().ifEmpty { "photo" }, keep = s?.picked != true, picked = only.isNotEmpty(), auto = auto) }
            ui(id) {
                if (!auto) enable(true)
                view.invalidate()
                if (auto) { if (note.text == "Improving…") note.text = r.getOrNull()?.let { usage("text only", it) } ?: "Translated on the phone."; Lens.trip.saw(place(shot ?: return@ui), lines); return@ui }
                if (view.selected.isNotEmpty() && lastQuestion == null) onSelection()
                note.text = r.fold({ if (it == null) "Already as good as it gets. Nothing sent." else usage("text only", it) }, { it.message ?: "Failed" })
            }
        }
    }

    private fun explain() = if (view.selected.isNotEmpty() || view.hasLoop) "What is the circled item, and what happens if I tap it? Only the circled item."
        else if (shot?.photo == true) "What is this, and what matters most in it for a traveller?"
        else "What is this screen for, and what are the main choices?"

    private fun next() {
        if (goal.text.isNotBlank()) { go(goal.text.toString()); return }
        if (shot?.photo == true) { ask(explain(), false, "What is this?"); return }
        val q = if (Task.goal.isEmpty()) "What are the sensible next steps on this screen, and which one item is the main one?"
        else "What one thing do I tap or do next to reach my goal?"
        ask(q, false, "What do I tap next?")
    }

    /** [said]: the question as the reader sees it. */
    private fun ask(question: String, wantPicture: Boolean, said: String) {
        val s = shot ?: return
        if (!askButtons[0].isEnabled) return // the keyboard's Send key while an answer is on its way
        val id = run; val head = "“$said”\n\n"
        mic.stop(); hideKeys()
        val selected = view.selected.map { it.id }
        val loop = view.loopBounds
        val icon = selected.isEmpty() && loop != null
        val sendPicture = wantPicture || icon
        if (lines.isEmpty() && !sendPicture) {
            out.text = "No text was found, so there is nothing to ask about yet. Press “Look at picture” to send a screenshot instead. Private details in it cannot be hidden."
            return
        }
        lastQuestion = question; lastSaid = said; Task.expire(); talk()
        enable(false); showMe.visibility = View.GONE; view.target = null
        out.text = head + if (Lens.llm.quick) "Thinking…" else "Thinking… The AI on this phone needs about 10 seconds to start."; note.text = ""; caution(null)
        val snapshot = lines
        val circled = view.selected.filter { TextLogic.hasHan(it.text) && it.english != null }.take(8).associate { it.id to it.english!! }
        Lens.net.execute {
            val r = runCatching {
                val pic: Bitmap?; val about: String
                if (!sendPicture) { pic = null; about = "" }
                else if (loop != null) {
                    val m = maxOf(loop.width(), loop.height()) * 3 / 10
                    pic = Lens.picture(s.bitmap, snapshot, Rect(loop).apply { inset(-m, -m) }, 512)
                    about = "is the circled part, centred at ${100 * loop.centerX() / s.bitmap.width},${100 * loop.centerY() / s.bitmap.height}"
                } else { pic = Lens.picture(s.bitmap, snapshot, Rect(0, 0, s.bitmap.width, s.bitmap.height), 1000); about = "is the whole screen" }
                Lens.llm.ask(question, if (s.picked) "none. This is a saved picture, maybe a screenshot, so nothing can be tapped" else if (s.photo) "none. This is a camera photo of a menu, sign, receipt or package, so nothing can be tapped" else s.app, TextLogic.encodeScreen(snapshot, s.bitmap.width, s.bitmap.height), selected, Task.goal, Task.history, pic, about, circled, snapshot)
            }
            ui(id) {
                enable(true)
                r.fold({ (a, reply) ->
                    // The AI saw that a label was wrong: put it right here and for next time.
                    val better = a.labels.count { (i, en) -> i in circled && snapshot.firstOrNull { it.id == i }?.let { l -> Lens.correct(l, en, s.app.ifEmpty { "photo" }, !s.picked) } == true }
                    if (better > 0) view.invalidate()
                    val target = snapshot.firstOrNull { it.id == a.targetId }
                    val moved = view.selected.map { it.id } != selected
                    caution(a.warning ?: if (target != null && TextLogic.spendsMoney(target.text)) PAYS else null)
                    out.text = (if (moved) "About what you had circled before:\n" else "") + head + a.text +
                        (if (a.needsImage && !sendPicture) "\n\nPress “Look at picture” for a surer answer." else "")
                    note.text = (if (better > 0) "Label corrected and saved · " else "") + usage(if (sendPicture) "text and a picture" else "text only", reply)
                    view.target = target; showPanel(true, target)
                    showMe.visibility = if (view.target != null && LensService.instance != null && !s.photo) View.VISIBLE else View.GONE
                    chipRow.post { chipRow.smoothScrollTo(0, 0) } // Show me where is the first button
                    a.write.forEach { copyable(chinese, it) }
                    Task.remember(Turn(said, a.text, a.write))
                    Lens.trip.asked(place(s), question, a.text + a.write.joinToString("") { "\n${it.zh} = ${it.en}" })
                }, { out.text = head + (it.message ?: "Something went wrong."); if (said == question && goal.text.isEmpty()) goal.setText(said) })
                scroll.post { scroll.scrollTo(0, out.top) }
            }
        }
    }

    private fun usage(what: String, r: Reply) = r.note(what) + if (r.fromPhone) "" else " · ${Lens.store.tokensToday} today"

    private fun pointAtTarget() {
        val t = view.target ?: return
        val s = shot ?: return
        LensService.instance?.pointAt(t.button?.let { Rect(it.left, it.top, it.right, it.bottom) } ?: Rect(t.left, t.top, t.right, t.bottom), s)
        finish()
    }

    companion object {
        var visible = false
        private val GLASS = Color.rgb(24, 26, 32)
        private const val INSTEAD = "Translated on the phone, which makes more mistakes. Press Better translation when it is back."
        private const val ASKING = "Asking Gemini…"
        private const val ASK = "Ask, or say what you want to do"
        private const val PAYS = "This may spend money or start a subscription. Check the amount first."
    }
}

@SuppressLint("ViewConstructor")
class LensView(ctx: Context, private val onSelect: () -> Unit) : View(ctx) {
    private var bitmap: Bitmap? = null
    private val base = Matrix(); private val zoom = Matrix(); private val all = Matrix(); private val inverse = Matrix()
    private val d = resources.displayMetrics.density
    private val labels = Labels(d)
    private val photo = Paint(Paint.FILTER_BITMAP_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private var loop = mutableListOf<Pair<Float, Float>>() // bitmap pixels
    private var multi = false
    var circling = false // one finger draws; otherwise it moves the picture
    private var start = 1f; private var placed = false; private var panning = false; private var lastTap = 0L; private var lastX = 0f; private var lastY = 0f
    private var downX = 0f; private var downY = 0f; private var focusX = 0f; private var focusY = 0f

    var lines: List<Line> = emptyList(); set(v) { field = v; invalidate() }
    var selected: List<Line> = emptyList(); private set
    var target: Line? = null; set(v) { field = v; if (v != null) reveal(v) else invalidate() }
    var translated = true; set(v) { field = v; invalidate() }
    val hasLoop get() = loop.size > 2

    /** More lines were found: keep what the reader already moved or picked. */
    fun swap(new: List<Line>) {
        fun twin(l: Line) = new.firstOrNull { it.left == l.left && it.top == l.top && it.text == l.text }
        lines.forEach { o -> if (o.moveX != 0f || o.moveY != 0f) twin(o)?.let { it.moveX = o.moveX; it.moveY = o.moveY } }
        selected = selected.mapNotNull(::twin); held = null
        lines = new
    }
    /** Space the floating controls cover; the picture can be dragged clear of it. */
    var edgeTop = 0f; var edgeBottom = 0f
    private var held: Line? = null
    private val grab = Runnable {
        held = labels.placed.lastOrNull { it.second.contains(downX, downY) }?.first
        if (held != null) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
    fun isLow(l: Line) = box(l).centerY() > height * .5f
    fun loopLine() = loopBounds?.let { Line(0, "", it.left, it.top, it.right, it.bottom) }
    val loopBounds: Rect? get() = if (!hasLoop) null else Rect(
        loop.minOf { it.first }.toInt(), loop.minOf { it.second }.toInt(), loop.maxOf { it.first }.toInt(), loop.maxOf { it.second }.toInt())

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(g: ScaleGestureDetector): Boolean {
            zoom.postScale(g.scaleFactor, g.scaleFactor, g.focusX, g.focusY)
            limit(); return true
        }
    })

    fun show(b: Bitmap) {
        bitmap = b; zoom.reset(); lines = emptyList(); selected = emptyList(); target = null; translated = true; loop = mutableListOf()
        placed = false
        fit()
    }

    /** Stays in sight at the lower edge, also when the keyboard takes half of the room. */
    var follow: Line? = null; set(v) { field = v; placed = false; fit() }

    fun pick(l: Line?) { selected = listOfNotNull(l); invalidate() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { if (follow != null) placed = false; fit() }

    private fun fit() {
        val b = bitmap ?: return
        if (width == 0 || height == 0) return
        base.setRectToRect(RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()), RectF(0f, 0f, width.toFloat(), height.toFloat()), Matrix.ScaleToFit.CENTER)
        if (!placed) { // begin at full width, from the top
            placed = true
            start = (width / RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()).also { base.mapRect(it) }.width()).coerceIn(1f, 16f) // a scrolling screenshot is very tall
            zoom.setScale(start, start)
            follow?.let { limit(); zoom.postTranslate(0f, height - 28 * d - box(it).bottom) }
        }
        limit()
    }

    private fun scale() = FloatArray(9).also { zoom.getValues(it) }[Matrix.MSCALE_X]

    /** Keeps the zoom sensible and the picture on the screen. */
    private fun limit() {
        val b = bitmap ?: return
        val s = scale()
        val ok = s.coerceIn(1f, maxOf(8f, start * 3))
        if (ok != s) zoom.postScale(ok / s, ok / s, width / 2f, height / 2f)
        all.setConcat(zoom, base)
        val r = RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()).also { all.mapRect(it) }
        fun shift(lo: Float, len: Float, size: Float, before: Float, after: Float) =
            lo.coerceIn(minOf(0f, size - len) - after, maxOf(0f, size - len) + before) - lo
        zoom.postTranslate(if (r.width() <= width + 1) (width - r.left - r.right) / 2 else shift(r.left, r.width(), width.toFloat(), 0f, 0f),
            shift(r.top, r.height(), height.toFloat(), edgeTop, edgeBottom))
        all.setConcat(zoom, base); all.invert(inverse)
        invalidate()
    }

    private fun unit() = FloatArray(9).also { all.getValues(it) }[Matrix.MSCALE_X]

    private fun reveal(l: Line) {
        val r = box(l)
        if (r.top < 0 || r.bottom > height || r.left < 0 || r.right > width) zoom.postTranslate(width / 2f - r.centerX(), height / 2f - r.centerY())
        limit()
    }

    private fun box(l: Line) = RectF(l.left.toFloat(), l.top.toFloat(), l.right.toFloat(), l.bottom.toFloat()).also { all.mapRect(it) }

    override fun onDraw(c: Canvas) {
        val b = bitmap ?: return
        c.drawBitmap(b, all, photo)
        if (translated) RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()).let { all.mapRect(it); labels.draw(c, lines, it.left, it.right, scale() / start, unit(), ::box) }
        stroke.color = Ui.ACCENT; stroke.strokeWidth = 2 * d
        selected.forEach { l -> // around the words shown, which can be wider than the Chinese was
            c.drawRoundRect(box(l).apply { if (translated) labels.placed.firstOrNull { it.first === l }?.let { union(it.second) }; inset(-4 * d, -4 * d) }, 6 * d, 6 * d, stroke) }
        if (loop.size > 1) {
            val p = Path()
            loop.forEachIndexed { i, (x, y) -> if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }
            p.transform(all); stroke.strokeWidth = 3 * d
            c.drawPath(p, stroke)
        }
        target?.let { t ->
            val r = t.button?.let { RectF(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()).also { m -> all.mapRect(m) } } ?: box(t)
            LensService.drawRing(c, r, d, Paint(stroke))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (bitmap == null) return false
        pinch.onTouchEvent(e)
        val pt = floatArrayOf(e.x, e.y).also { inverse.mapPoints(it) }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { held = null; if (!circling && translated) postDelayed(grab, 250); multi = false; panning = false; downX = e.x; downY = e.y; lastX = e.x; lastY = e.y; if (circling) { loop = mutableListOf(pt[0] to pt[1]); selected = emptyList() } }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(grab); held = null }
            MotionEvent.ACTION_POINTER_DOWN -> { removeCallbacks(grab); held = null; multi = true; if (circling) loop = mutableListOf(); focusX = pinch.focusX; focusY = pinch.focusY }
            MotionEvent.ACTION_MOVE -> if (multi) {
                if (e.pointerCount > 1) { zoom.postTranslate(pinch.focusX - focusX, pinch.focusY - focusY); focusX = pinch.focusX; focusY = pinch.focusY; limit() }
            } else if (circling) loop += pt[0] to pt[1]
            else if (held != null) {
                held!!.moveX += (e.x - lastX) / unit(); held!!.moveY += (e.y - lastY) / unit()
                lastX = e.x; lastY = e.y; panning = true
            } else {
                if (hypot(e.x - downX, e.y - downY) > ViewConfiguration.get(context).scaledTouchSlop) { panning = true; removeCallbacks(grab) }
                if (panning) { zoom.postTranslate(e.x - lastX, e.y - lastY); limit() }
                lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_UP -> if (!multi && !panning) {
                removeCallbacks(grab)
                val spread = loop.maxOfOrNull { (x, y) -> hypot(x - loop[0].first, y - loop[0].second) } ?: 0f
                val tapSize = ViewConfiguration.get(context).scaledTouchSlop * 1.5f / FloatArray(9).also { all.getValues(it) }[Matrix.MSCALE_X]
                if (!circling || spread < tapSize) {
                    if (e.eventTime - lastTap < ViewConfiguration.getDoubleTapTimeout()) {
                        val s = scale(); val to = if (s > start * 1.3f) start else start * 2.5f
                        zoom.postScale(to / s, to / s, e.x, e.y); limit(); lastTap = 0
                        return true
                    }
                    lastTap = e.eventTime
                    loop = mutableListOf()
                    val reach = 14 * d
                    selected = lines.filter { box(it).apply { inset(-reach / 2, -reach / 2) }.contains(e.x, e.y) }
                        .minByOrNull { hypot(box(it).centerX() - e.x, box(it).centerY() - e.y) }?.let { listOf(it) } ?: emptyList()
                } else selected = TextLogic.insideLoop(lines, loop)
                onSelect()
            }
        }
        invalidate()
        return true
    }
}
