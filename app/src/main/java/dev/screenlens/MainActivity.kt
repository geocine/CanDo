package dev.screenlens

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The first page: what do you need now? Everything about setup is in [SettingsActivity]. */
class MainActivity : Activity() {
    private val ui by lazy { Ui(this) }
    private var size = 0f
    private lateinit var setup: LinearLayout
    private lateinit var missing: TextView
    private lateinit var bubble: TextView
    private lateinit var bubbleHow: TextView
    private lateinit var record: TextView
    private lateinit var money: TextView
    private val ears by lazy { Ears(this) }

    override fun onCreate(s: Bundle?) { super.onCreate(s); build() }

    private fun build() = with(ui) {
        size = Lens.store.textScale
        val page = column().apply { setPadding(dp(16), dp(16), dp(16), dp(32)) }
        page.put(row()).apply {
            addView(ImageView(context).apply { setImageResource(R.drawable.icon_front); scaleX = 1.5f; scaleY = 1.5f; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(dp(64), dp(64)))
            addView(column().apply { put(text("CanDo 看懂", 26f, bold = true)); put(text("What do you need?", 15f, Ui.MUTED), 0) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
            // Always in sight, never searched for.
            addView(button("SOS") { go(PhrasesActivity::class.java) }.apply { ui.paint(this, Ui.PANEL, 16, Ui.CORAL); setTextColor(Ui.CORAL); typeface = android.graphics.Typeface.DEFAULT_BOLD; contentDescription = "Emergency: police, ambulance, fire"; setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(60), dp(52)).apply { marginEnd = dp(8) })
            addView(icon(R.drawable.ic_settings, "Settings") { go(SettingsActivity::class.java) }.apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(52), dp(52)))
        }
        setup = page.put(tile { go(SettingsActivity::class.java) }, 16).apply {
            visibility = View.GONE
            put(text("Finish before you fly", 17f, Ui.ACCENT, true)); missing = put(text("", 15f), 4)
        }
        // Most used first, and largest.
        page.put(tile(Ui.ACCENT) { go(TalkActivity::class.java) }, 16).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(124)
            put(row()).apply {
                addView(badge(R.drawable.ic_talk, 56, Ui.DARK), LinearLayout.LayoutParams(dp(56), dp(56)))
                addView(column().apply { put(text("Talk", 24f, Ui.DARK, true)); put(text("You speak English, they hear Chinese, and back again", 15f, Ui.DARK), 2) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(16) })
            }
        }
        fun two(a: View, b: View) = page.put(ui.two(a, b), 12)
        two(square(R.drawable.ic_camera, "Camera", "Menus and signs") { go(CameraActivity::class.java) },
            square(R.drawable.ic_mic, "Record", "Guides, videos") { go(RecordActivity::class.java) }.also { record = it.getChildAt(2) as TextView })
        two(square(R.drawable.ic_text, "Text", "Type, paste, screenshots") { go(PasteActivity::class.java) },
            square(R.drawable.ic_trip, "My trip", "Ask about what you saw") { go(TripActivity::class.java) })
        two(square(R.drawable.ic_people, "Phrases", "Ready to show and say") { startActivity(Intent(this@MainActivity, PhrasesActivity::class.java).putExtra("part", "phrases")) },
            square(R.drawable.ic_hotel, "My hotel", "Show it to a driver") { startActivity(Intent(this@MainActivity, PhrasesActivity::class.java).putExtra("part", "hotel")) })
        page.put(tile { go(MoneyActivity::class.java) }, 12).apply {
            put(row()).apply {
                addView(badge(R.drawable.ic_money, 44), LinearLayout.LayoutParams(dp(44), dp(44)))
                addView(column().apply { put(text("Money", 18f, bold = true)); money = put(text("", 14f, Ui.MUTED), 2) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
            }
        }
        page.put(tile { go(SettingsActivity::class.java) }, 12).apply {
            bubble = put(text("", 17f, bold = true)); bubbleHow = put(text("", 15f, Ui.MUTED), 4)
        }
        setContentView(ScrollView(this@MainActivity).apply { fitsSystemWindows = true; setBackgroundColor(Ui.BACK); addView(page) })
    }

    private fun context() = this
    private fun go(c: Class<*>) = startActivity(Intent(this, c))

    private fun square(res: Int, name: String, what: String, click: () -> Unit) = with(ui) {
        tile(click = click).apply {
            addView(badge(res, 44), LinearLayout.LayoutParams(dp(44), dp(44)))
            put(text(name, 18f, bold = true), 14); put(text(what, 14f, Ui.MUTED), 2)
        }
    }

    override fun onResume() {
        super.onResume()
        PlaceService.ensure(this)
        if (size != Lens.store.textScale) build()
        worth(); Lens.money.changed = ::worth
        look(LensService.instance != null || packageName in android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty())
        bubble.postDelayed({ if (!isDestroyed && hasWindowFocus()) look(LensService.instance != null) }, 2_500) // Android needs a moment to start it
    }
    private fun worth() { money.text = "¥100 ${Lens.money.beside("¥100")}" }
    override fun onPause() { super.onPause(); Lens.money.changed = null }
    private fun look(on: Boolean) {
        bubble.text = if (on) "●  Bubble is on" else "○  Bubble is off"; bubble.setTextColor(if (on) Ui.GOOD else Ui.INK)
        bubbleHow.text = if (on) "Tap it in any app to read the screen in English. Hold it for " + Lens.store.wheel.let { l -> if (l.size == 1) l[0].what else l.take(2).joinToString(", ") { it.what } + " and more" } + "." else "Turn it on to read any app in English."
        val live = TapeService.now != null
        record.text = if (live) "● Recording now" else "Guides, videos"; record.setTextColor(if (live) Ui.CORAL else Ui.MUTED)
        if (ears.possible) ears.installed { check(on, it) } else check(on, emptyList())
    }
    override fun onStop() { super.onStop(); ears.close() }

    /** Only what is really missing, in words. */
    private fun check(on: Boolean, have: List<String>?) = Lens.work.execute {
        val model = Lens.isModelReady(); val free = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        val todo = listOfNotNull("Turn on the bubble".takeIf { !on }, "Allow it to keep running".takeIf { on && !free }, "Download offline Chinese".takeIf { !model }, "Download Chinese speech".takeIf { ears.possible && have != null && Ears.CHINESE !in have })
        runOnUiThread { if (!isDestroyed) { missing.text = todo.joinToString("\n") { "•  $it" }; setup.visibility = if (todo.isEmpty()) View.GONE else View.VISIBLE } }
    }
}
