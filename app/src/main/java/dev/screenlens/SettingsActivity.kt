package dev.screenlens

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView

/** Setup and the before-you-fly check. Steps that are done hide their buttons. */
class SettingsActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private lateinit var bubble: TextView
    private lateinit var battery: TextView
    private lateinit var model: TextView
    private lateinit var net: TextView
    private lateinit var speech: TextView
    private lateinit var hear: Button
    private val ears by lazy { Ears(this) }
    private lateinit var used: TextView
    private lateinit var brain: TextView
    private lateinit var fetch: Button
    private lateinit var stop: Button
    private lateinit var tryIt: Button
    private lateinit var load: Button
    private val stateChanged = { if (!isDestroyed) paintBrain() }
    private lateinit var remove: Button
    private lateinit var only: CheckBox
    private lateinit var gem: CheckBox
    private val watch = Runnable { showBrain() }
    private lateinit var turnOn: Button
    private lateinit var turnOff: Button
    private lateinit var keepRunning: Button
    private lateinit var greyedOut: View
    private lateinit var download: Button
    private lateinit var space: TextView
    private lateinit var clear: Button

    private fun appsList() {
        for (a in listOf(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS, Settings.ACTION_APPLICATION_SETTINGS, Settings.ACTION_SETTINGS)) if (runCatching { startActivity(Intent(a)) }.isSuccess) return
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val st = Lens.store
        val page = ui.column().apply { setPadding(ui.dp(16), ui.dp(20), ui.dp(16), ui.dp(32)) }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) })
        with(ui) {
            page.put(head("Settings"))
            fun part(s: String, first: Boolean = false) = page.put(text(s, 14f, Ui.ACCENT, true).apply { setPadding(dp(4), 0, 0, 0); if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }, if (first) 20 else 32)

            part("Before you fly", first = true)
            page.put(card(), 12).apply {
                put(text("Bubble", 18f, bold = true))
                bubble = put(text(""), 8)
                battery = put(text(""), 4)
                turnOn = put(button("Turn on the bubble", Ui.ACCENT) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, 16)
                greyedOut = put(column().apply {
                    put(text("Is CanDo greyed out there?", 15f, bold = true))
                    // Android adds "Allow restricted settings" only after the greyed-out app was pressed, and Samsung leaves it out when App info is opened directly.
                    put(text("1. Tap the greyed-out CanDo once and close the message.\n2. Come back here and open the apps list.\n3. Choose CanDo, tap ⋮ at the top, then Allow restricted settings.\n4. Come back and turn on the bubble.", 15f, Ui.MUTED), 6)
                    put(button("Open the apps list") { appsList() }, 12)
                })
                keepRunning = put(button("Allow it to keep running", Ui.ACCENT) {
                    @Suppress("BatteryLife") startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                }, 16)
                turnOff = put(button("Turn the bubble off") { LensService.instance?.disableSelf(); bubble.postDelayed(::refresh, 400) }, 16)
                put(text("If an app won't open while the bubble is on, turn it off, take a screenshot and share it here.", 14f, Ui.MUTED))
            }

            page.put(card(), 12).apply {
                put(text("Hold the bubble", 18f, bold = true))
                put(text("Hold it, swipe towards a choice and let go. Choose up to ${WheelLogic.MOST}, in the order you want them. With only one, holding does it at once.\n\nQuick reply sends the messages on the screen to your AI and suggests answers.", 15f, Ui.MUTED), 6)
                val all = mutableMapOf<Act, Button>()
                fun paintAll() = all.forEach { (a, b) ->
                    val n = st.wheel.indexOf(a)
                    ui.paint(b, if (n < 0) Ui.RAISED else Ui.ACCENT); words(b, if (n < 0) a.what else "${n + 1}. ${a.what}", a.icon)
                    b.contentDescription = a.what + if (n < 0) ", not chosen" else ", number ${n + 1}"
                }
                fun press(a: Act) {
                    val was = st.wheel; st.wheel = WheelLogic.toggle(was, a); paintAll()
                    if (st.wheel == was) android.widget.Toast.makeText(context, if (a in was) "Keep at least one." else "That is ${WheelLogic.MOST} already. Take one out first.", android.widget.Toast.LENGTH_SHORT).show()
                }
                for ((i, pair) in Act.entries.chunked(2).withIndex()) {
                    val b = pair.map { a -> pictured(a.what, a.icon) { press(a) }.also { all[a] = it } }
                    put(if (b.size == 2) two(b[0], b[1]) else b[0], if (i == 0) 12 else 8)
                }
                paintAll()
                if (s == null && intent.getBooleanExtra("wheel", false)) post { (page.parent as ScrollView).scrollTo(0, top - dp(24)) }
            }

            page.put(card(), 12).apply {
                put(text("Offline translation", 18f, bold = true))
                model = put(text(""), 8)
                download = put(button("Download Chinese (about 30 MB)", Ui.ACCENT) {
                    status(model, null, "Downloading…")
                    Lens.downloadModel { e -> if (e == null) refresh() else status(model, false, e) }
                }, 16)
            }

            page.put(card(), 12).apply {
                put(text("Offline speech", 18f, bold = true))
                speech = put(text(""), 8)
                hear = put(button("Download Chinese speech", Ui.ACCENT) {
                    ears.download(Ears.CHINESE) { p -> if (isDestroyed) Unit else if (p.isEmpty()) refresh() else status(speech, null, p) }
                }, 16)
            }

            page.put(card(), 12).apply {
                put(text("AI on this phone", 18f, bold = true))
                put(text("A smaller AI for when there is no internet or it is too slow. It answers questions, translates and looks at pictures. It makes more mistakes than the AI online. It loads when it is needed, stays ready while you use it, and unloads after 5 minutes without use.", 15f, Ui.MUTED), 6)
                brain = put(text(""), 12)
                fetch = put(button("Download it (2.5 GB, Wi-Fi only)", Ui.ACCENT) { val e = Lens.brain.download(); if (e != null) status(brain, false, e) else showBrain() }, 16)
                stop = put(button("Stop the download") { Lens.brain.cancel(); showBrain() }, 16)
                load = put(button("Load it now", Ui.ACCENT) {
                    if (Lens.brain.awake) Lens.brain.idle()
                    else Lens.net.execute { val r = runCatching { Lens.brain.load() }; runOnUiThread { if (r.isFailure) status(brain, false, r.exceptionOrNull()?.message ?: "It did not load.") } }
                }, 16)
                tryIt = put(button("Test it") {
                    tryIt.isEnabled = false
                    Lens.net.execute { val r = runCatching { Lens.brain.test() }; runOnUiThread { tryIt.isEnabled = true; if (!isDestroyed) status(brain, r.isSuccess, r.getOrElse { it.message ?: "It did not work." }) } }
                })
                only = put(choice(CheckBox(context), "Use only this AI. Nothing is sent to an AI online").apply { isChecked = st.phoneOnly; setOnCheckedChangeListener { _, on -> st.phoneOnly = on; if (on) gem.isChecked = false; Task.clear() } }, 8)
                remove = put(button("Delete it and free 2.5 GB") { Lens.brain.delete(); showBrain() }, 8)
            }

            part("Online")
            page.put(card(), 12).apply {
                put(text("Gemini only", 18f, bold = true))
                put(text("Better English, about a second later. It needs your home PC, and the phone's own translation is left out.\n\nIn Talk, Gemini also checks your Chinese before it is spoken. Without internet, Talk uses the phone and says so.\n\nChats, mail and split screens are not sent until you press Better translation there.", 15f, Ui.MUTED), 6)
                val said = text("")
                gem = put(choice(CheckBox(context), "Translate with Gemini only").apply { isChecked = st.wantGemini; setOnCheckedChangeListener { b, on ->
                    val ok = st.relayUrl.isNotEmpty() && st.relayToken.isNotEmpty()
                    if (on && !ok) { b.isChecked = false; status(said, false, "First save your home PC address and token below."); said.visibility = View.VISIBLE; return@setOnCheckedChangeListener }
                    st.wantGemini = on; said.visibility = View.GONE; if (on) only.isChecked = false
                    LensService.instance?.forget(); Lens.scribe.kick()
                } }, 8)
                put(said.apply { visibility = View.GONE }, 4)
                put(choice(CheckBox(context), "Gemini listens in Talk").apply { isChecked = st.hearing == Store.GEMINI; setOnCheckedChangeListener { _, on -> st.hearing = if (on) Store.GEMINI else Store.HERE } }, 8)
                put(text("It writes down what both of you say, better than this phone in noise. Voices go through your home PC to Google, for about 1 cent a minute. Without internet, this phone listens.", 14f, Ui.MUTED), 4)
            }

            page.put(card(), 12).apply {
                put(text("AI answers", 18f, bold = true))
                used = put(text("", 14f, Ui.MUTED), 8)
                val key = field("DeepSeek API key", "Works without your home PC", st.deepseekKey, true)
                val url = field("Home PC address", "http://100.x.y.z:8787", st.relayUrl, false)
                val token = field("Home PC token", "From relay/.env", st.relayToken, true)

                val more = column().apply { visibility = View.GONE }
                val routes = listOf("auto" to "Automatic, try every route", "home" to "Home PC only", "direct" to "DeepSeek directly only")
                more.put(text("Route", 14f, Ui.MUTED))
                val group = more.put(RadioGroup(context), 4)
                routes.forEachIndexed { i, (_, label) -> group.addView(choice(RadioButton(context), label).apply { id = i + 1 }, LinearLayout.LayoutParams(-1, -2)) }
                group.check(routes.indexOfFirst { it.first == st.route } + 1)
                val gemini = more.put(choice(CheckBox(context), "Try Gemini before DeepSeek").apply { isChecked = st.geminiFirst }, 8)
                val auto = more.put(choice(CheckBox(context), "Improve translations with AI when the connection is good. Sends new text on screens you translate, once each, but not chats").apply { isChecked = st.autoImprove }, 0)
                val cap = more.field("Daily token limit", "200000", st.dailyCap.toString(), false).apply { inputType = InputType.TYPE_CLASS_NUMBER }

                lateinit var toggle: Button
                toggle = put(button("More options") {
                    val show = more.visibility != View.VISIBLE
                    more.visibility = if (show) View.VISIBLE else View.GONE
                    toggle.text = if (show) "Fewer options" else "More options"
                }, 16)
                put(more, 16)
                put(button("Save and test", Ui.ACCENT) {
                    st.deepseekKey = key.text.toString(); st.relayUrl = url.text.toString(); st.relayToken = token.text.toString()
                    st.route = routes[(group.checkedRadioButtonId - 1).coerceAtLeast(0)].first
                    st.geminiFirst = gemini.isChecked; st.autoImprove = auto.isChecked
                    st.dailyCap = cap.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: st.dailyCap
                    currentFocus?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0); it.clearFocus() }
                    net.visibility = View.VISIBLE
                    status(net, null, "Saved. Testing…")
                    Lens.net.execute { val r = Lens.llm.testRoutes(); runOnUiThread { net.setTextColor(if ('✗' in r) Ui.WARN else Ui.GOOD); net.text = r } }
                })
                net = put(text("").apply { visibility = View.GONE })
            }

            part("Reading and space")
            page.put(card(), 12).apply {
                put(text("Text size", 18f, bold = true))
                val row = put(LinearLayout(context), 12)
                listOf("Normal" to 1f, "Large" to 1.25f, "Largest" to 1.5f).forEachIndexed { i, (label, size) ->
                    row.addView(button(label, if (st.textScale == size) Ui.ACCENT else Ui.RAISED) { st.textScale = size; recreate() }.apply { setPadding(0, 0, 0, 0) },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(8) })
                }
            }

            page.put(card(), 12).apply {
                put(text("Saved on this phone", 18f, bold = true))
                put(text("What was translated once is kept, so it shows at once next time, works offline and costs nothing.", 15f, Ui.MUTED), 6)
                space = put(text(""), 12)
                clear = put(button("Clear saved translations") { clear.isEnabled = false; Lens.work.execute { Lens.clearSaved(); runOnUiThread { showSpace() } } }, 16)
                put(text("Delete your trip on the My trip page, places on the Places page, and each recording on its own page.", 14f, Ui.MUTED))
            }

            part("Help")
            page.put(card(), 12).apply {
                put(text("How to use it", 18f, bold = true))
                put(text("Tap the bubble to translate the screen.\nHold it and swipe for Talk, Quick reply and the rest.\nTap any label to read it, or hold and drag it out of the way.\nPress Circle to ask about a part of the screen. Pinch to zoom.\nIn a chat, hold the bubble and choose Reply."), 8)
                put(button("Open a practice screen") { startActivity(Intent(context, PracticeActivity::class.java)) }, 16)
                put(button("Open a practice chat") { startActivity(Intent(context, PracticeActivity::class.java).putExtra("chat", true)) })
            }

        }
    }

    override fun onStop() { super.onStop(); ears.close(); brain.removeCallbacks(watch); Lens.brain.watchers -= stateChanged; Lens.brain.leave() }
    override fun onResume() { super.onResume(); Lens.brain.watchers += stateChanged; Lens.brain.stay(); refresh() }

    private fun showSpace() = Lens.work.execute {
        fun size(kb: Long) = Ui.size(kb * 1024)
        fun count(n: Int, one: String) = "%,d %s".format(n, if (n == 1) one else one + "s")
        val (n, kb) = Lens.store.cacheSize(); val (t, tkb) = Lens.trip.size(); val ai = Lens.brain.space() / 1024; val (r, bytes) = Lens.tapes.size(); val rkb = bytes / 1024
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            space.text = "Saved translations: ${size(kb)} (${count(n, "text")})\nMy trip: ${size(tkb)} (${count(t, "note")}, ${count(Lens.places.count(), "place")})\nRecordings: ${size(rkb)} (${count(r, "recording")})\nAI on this phone: ${if (ai == 0L) "not installed" else size(ai)}\nTotal: ${size(kb + tkb + rkb + ai)}"
            clear.isEnabled = n > 0; clear.text = if (n > 0) "Clear saved translations (${size(kb)})" else "No saved translations"
        }
    }

    private fun paintBrain() {
        if (!Lens.brain.installed) return
        val s = Lens.brain.state
        when (s) {
            Brain.State.OFF -> status(brain, null, "Not loaded. Uses no memory or battery. It loads by itself when needed, in about 10 seconds.")
            Brain.State.LOADING -> status(brain, null, "Loading…")
            Brain.State.READY -> status(brain, true, "Loaded and ready, using about 2 GB of memory. Unloads " + if (Lens.brain.held) "20 minutes after you last use it." else "5 minutes after you last use it.")
            Brain.State.ANSWERING -> status(brain, true, "Answering…")
        }
        load.text = when (s) { Brain.State.OFF -> "Load it now"; Brain.State.LOADING -> "Loading…"; else -> "Unload it" }
        load.isEnabled = s == Brain.State.OFF || s == Brain.State.READY
        ui.paint(load, if (s == Brain.State.OFF) Ui.ACCENT else Ui.RAISED)
    }

    /** Follows the download, then checks the file. */
    private fun showBrain() {
        brain.removeCallbacks(watch)
        Lens.work.execute {
            val now = Lens.brain.progress()
            if (now?.first == 100) runOnUiThread { status(brain, null, "Checking the file…") }
            val wrong = Lens.brain.settle(); val on = Lens.brain.installed; val p = if (on) null else Lens.brain.progress()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                status(brain, if (p != null) null else on, p?.let { "${it.second}, ${it.first}%" } ?: wrong ?: if (on) "Installed. Works in airplane mode." else "Not installed. Do this before you fly: the site it comes from is blocked in mainland China.")
                if (on) paintBrain(); show(load, on)
                show(fetch, !on && p == null); show(stop, p != null); show(tryIt, on); show(remove, on); show(only, on || only.isChecked) // deleting the AI must not quietly allow sending
                if (p != null) brain.postDelayed(watch, 1_500)
            }
        }
    }

    private fun refresh() {
        showBrain(); showSpace()
        val on = LensService.instance != null
        val free = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        status(bubble, on, if (on) "Bubble is on" else "Bubble is off")
        status(battery, free, if (free) "Allowed to keep running" else "Android may stop it to save battery")
        show(turnOn, !on); show(greyedOut, !on); show(turnOff, on); show(keepRunning, !free)
        used.text = "%,d of %,d tokens used today".format(Lens.store.tokensToday, Lens.store.dailyCap)
        if (!ears.possible) { status(speech, false, "This phone cannot recognise speech offline. Typing works."); show(hear, false) }
        else ears.installed { have ->
            if (isDestroyed) return@installed
            val ok = have != null && Ears.CHINESE in have
            status(speech, if (have == null) null else ok, if (ok) "Chinese and English installed. Works in airplane mode." else if (have == null) "Android does not say which languages are installed." else "Chinese not installed. Do this before you fly.")
            show(hear, !ok)
        }
        Lens.work.execute {
            val ok = Lens.isModelReady()
            runOnUiThread {
                status(model, ok, if (ok) "Installed. Works in airplane mode." else "Not installed. Do this before you fly: Google is blocked in mainland China.")
                show(download, !ok)
            }
        }
    }

    private fun show(v: View, on: Boolean) { v.visibility = if (on) View.VISIBLE else View.GONE }

    private fun status(v: TextView, ok: Boolean?, s: String) {
        v.setTextColor(when (ok) { true -> Ui.GOOD; false -> Ui.WARN; null -> Ui.INK })
        v.text = when (ok) { true -> "✓  $s"; false -> "!  $s"; null -> s }
    }

    private fun <T : CompoundButton> choice(b: T, s: String) = b.apply {
        text = s; textSize = 15f; setTextColor(Ui.INK); minHeight = ui.dp(48); minimumHeight = ui.dp(48)
        buttonTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Ui.ACCENT, Ui.MUTED))
        setPadding(ui.dp(8), 0, 0, 0)
    }

    private fun LinearLayout.field(label: String, example: String, value: String, secret: Boolean): EditText = with(ui) {
        val name = put(text(label, 14f, Ui.MUTED), 16)
        val e = put(style(EditText(context)), 6)
        e.hint = example; e.id = View.generateViewId(); name.labelFor = e.id
        e.inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI
        e.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        e.isSaveEnabled = false
        e.setText(value)
        e
    }
}
