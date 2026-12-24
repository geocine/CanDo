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
class MainActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private lateinit var bubble: TextView
    private lateinit var battery: TextView
    private lateinit var model: TextView
    private lateinit var net: TextView
    private lateinit var speech: TextView
    private lateinit var hear: Button
    private val ears by lazy { Ears(this) }
    private lateinit var used: TextView
    private lateinit var turnOn: Button
    private lateinit var turnOff: Button
    private lateinit var keepRunning: Button
    private lateinit var greyedOut: View
    private lateinit var download: Button

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val st = Lens.store
        val page = ui.column().apply { setPadding(ui.dp(16), ui.dp(20), ui.dp(16), ui.dp(32)) }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) })
        with(ui) {
            page.put(text(getString(R.string.app_name) + " 看懂", 28f, bold = true))
            page.put(text("Read and use Chinese apps in English", 15f, Ui.MUTED), 4)

            page.put(card(), 20).apply {
                put(text("Talk to people", 18f, bold = true))
                put(text("Speak English, they hear Chinese, and back again. Works without internet.", 15f, Ui.MUTED), 6)
                put(button("Start talking", Ui.ACCENT) { startActivity(Intent(context, TalkActivity::class.java)) }, 16)
                put(button("Phrases and emergency") { startActivity(Intent(context, PhrasesActivity::class.java)) })
            }

            page.put(card(), 16).apply {
                put(text("Menus and signs", 18f, bold = true))
                put(text("Take a photo to translate it, see what a restaurant marks as its best dishes, and make an order card in Chinese.", 15f, Ui.MUTED), 6)
                put(button("Open the camera", Ui.ACCENT) { startActivity(Intent(context, CameraActivity::class.java)) }, 16)
            }

            page.put(card(), 16).apply {
                put(text("Text and screenshots", 18f, bold = true))
                put(text("Translate a saved screenshot, or paste any text. You can also share either one to CanDo from another app.", 15f, Ui.MUTED), 6)
                put(button("Choose a screenshot", Ui.ACCENT) { startActivity(Intent(context, PasteActivity::class.java).putExtra("pick", true)) }, 16)
                put(button("Paste text") { startActivity(Intent(context, PasteActivity::class.java)) })
            }

            page.put(card(), 16).apply {
                put(text("Bubble", 18f, bold = true))
                bubble = put(text(""), 8)
                battery = put(text(""), 4)
                turnOn = put(button("Turn on the bubble", Ui.ACCENT) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, 16)
                greyedOut = put(column().apply {
                    put(text("Switch greyed out? Open App info, tap ⋮, then Allow restricted settings.", 14f, Ui.MUTED))
                    put(button("Open App info") { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) })
                })
                keepRunning = put(button("Allow it to keep running", Ui.ACCENT) {
                    @Suppress("BatteryLife") startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                }, 16)
                turnOff = put(button("Turn the bubble off") { LensService.instance?.disableSelf(); bubble.postDelayed(::refresh, 400) }, 16)
                put(text("If an app won't open while the bubble is on, turn it off, take a screenshot and share it here.", 14f, Ui.MUTED))
            }

            page.put(card(), 16).apply {
                put(text("Offline translation", 18f, bold = true))
                model = put(text(""), 8)
                download = put(button("Download Chinese (about 30 MB)", Ui.ACCENT) {
                    status(model, null, "Downloading…")
                    Lens.downloadModel { e -> if (e == null) refresh() else status(model, false, e) }
                }, 16)
            }

            page.put(card(), 16).apply {
                put(text("Offline speech", 18f, bold = true))
                speech = put(text(""), 8)
                hear = put(button("Download Chinese speech", Ui.ACCENT) {
                    ears.download(Ears.CHINESE) { p -> if (isDestroyed) Unit else if (p.isEmpty()) refresh() else status(speech, null, p) }
                }, 16)
            }

            page.put(card(), 16).apply {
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
                val auto = more.put(choice(CheckBox(context), "Improve every screen with AI (uses more tokens)").apply { isChecked = st.autoImprove }, 0)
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

            page.put(card(), 16).apply {
                put(text("Text size", 18f, bold = true))
                val row = put(LinearLayout(context), 12)
                listOf("Normal" to 1f, "Large" to 1.25f, "Largest" to 1.5f).forEachIndexed { i, (label, size) ->
                    row.addView(button(label, if (st.textScale == size) Ui.ACCENT else Ui.RAISED) { st.textScale = size; recreate() }.apply { setPadding(0, 0, 0, 0) },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(8) })
                }
            }

            page.put(card(), 16).apply {
                put(text("How to use it", 18f, bold = true))
                put(text("Tap the bubble to translate the screen.\nHold it for live labels. Hold again to stop.\nTap any label to read it, or hold and drag it out of the way.\nPress Circle to ask about a part of the screen. Pinch to zoom.\nIn a chat, tap the bubble, then Reply."), 8)
                put(button("Open a practice screen") { startActivity(Intent(context, PracticeActivity::class.java)) }, 16)
                put(button("Open a practice chat") { startActivity(Intent(context, PracticeActivity::class.java).putExtra("chat", true)) })
                lateinit var clear: Button
                clear = put(button("Clear saved translations") { st.clearCache(); clear.text = "Saved translations cleared" })
            }
        }
    }

    override fun onStop() { super.onStop(); ears.close() }
    override fun onResume() { super.onResume(); refresh() }

    private fun refresh() {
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
        buttonTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(Ui.GOOD, Ui.MUTED))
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
