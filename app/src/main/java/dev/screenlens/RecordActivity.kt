package dev.screenlens

import android.Manifest
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaPlayer
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Records what is said around you, or in a video on this phone. Translates it while it is said, or later. */
class RecordActivity : androidx.activity.ComponentActivity() {
    private val ui by lazy { Ui(this) }
    private lateinit var title: TextView
    private lateinit var back: Button
    private lateinit var edit: Button
    private lateinit var bin: Button
    private lateinit var pc: TextView
    private lateinit var status: TextView
    private lateinit var rows: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var bar: LinearLayout
    private var tape: Long? = null // the recording on the page; null for the list
    private var drawn = "" // what the page was built for
    private val shown = LinkedHashMap<Long, Pair<Bit, Row>>()
    private var player: Player? = null
    private var tick: (() -> Unit)? = null
    private val pulse = object : Runnable { override fun run() { tick?.invoke(); scroll.postDelayed(this, 60) } }
    private val ask = object : Runnable { override fun run() { Lens.net.execute { Lens.home.look() }; scroll.postDelayed(this, if (Lens.home.state == Home.State.LOADING) 1_500 else 20_000) } }
    private val allow = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode == RESULT_OK && d != null) go(d) else Toast.makeText(this, "Android has to allow it each time. Nothing was recorded.", Toast.LENGTH_LONG).show()
    }
    private val pick = registerForActivityResult(object : androidx.activity.result.contract.ActivityResultContracts.GetContent() {
        override fun createIntent(context: Context, input: String) = super.createIntent(context, input).putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*"))
    }) { if (it != null) take(it) }
    private var taking = ""
    private val changed = { if (!isDestroyed) refresh() }
    private val pcChanged = { if (!isDestroyed) paintPc() }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        with(ui) {
            val head = column().apply { setPadding(dp(16), dp(12), dp(16), dp(8)) }
            head.put(row()).apply {
                back = icon(R.drawable.ic_back, "Back") { leave() }.apply { setPadding(0, 0, 0, 0) }
                addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
                title = text("Recorder", 24f, bold = true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
                addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12); marginEnd = dp(8) })
                edit = icon(R.drawable.ic_edit, "Rename") { rename() }
                addView(edit, LinearLayout.LayoutParams(dp(48), dp(48)))
                bin = icon(R.drawable.ic_delete, "Delete") { Lens.work.execute { tape?.let { Lens.tapes.tape(it) }?.let { t -> runOnUiThread { delete(t) } } } }
                addView(bin, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
                pc = chip("").apply { setOnClickListener { touchPc() } }
                addView(pc, LinearLayout.LayoutParams(-2, dp(40)).apply { marginStart = dp(8) })
            }
            status = head.put(text("", 14f, Ui.MUTED).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, 6)
            rows = column().apply { setPadding(dp(16), dp(8), dp(16), dp(24)) }
            scroll = ScrollView(this@RecordActivity).apply { addView(rows); isFillViewport = true }
            bar = column().apply { setPadding(dp(16), dp(12), dp(16), dp(16)); setBackgroundColor(Ui.PANEL) }
            setContentView(LinearLayout(this@RecordActivity).apply {
                orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(Ui.BACK)
                addView(head); addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); addView(bar)
            })
        }
        tape = s?.getLong("tape", 0)?.takeIf { it != 0L } ?: TapeService.now
        if (s == null) shared(intent)
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); shared(i) }
    /** A sound file sent here from another app. */
    private fun shared(i: Intent) { if (i.action == Intent.ACTION_SEND) @Suppress("DEPRECATION") i.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let(::take) }

    private fun take(uri: android.net.Uri) {
        if (taking.isNotEmpty() || TapeService.now != null) return
        tape = null; taking = "Opening the sound…"; refresh()
        Lens.grab.execute {
            val name = runCatching { contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()?.substringBeforeLast('.')?.take(60) ?: "Sound file"
            var last = -1
            val r = runCatching { Import.run(this, uri, name) { p -> if (p / 5 != last) { last = p / 5; runOnUiThread { taking = "Opening the sound… $p%"; if (!isDestroyed) refresh() } } } }
            runOnUiThread {
                taking = ""; if (isDestroyed) return@runOnUiThread
                r.fold({ id -> if (Lens.store.liveTape && !Lens.store.phoneOnly) begunLater(id); show(id) }, { refresh(); Toast.makeText(this, "This file has no sound that can be read.", Toast.LENGTH_LONG).show() })
            }
        }
    }

    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putLong("tape", tape ?: 0) }
    override fun onStart() {
        super.onStart(); Front.enter()
        TapeService.watchers += changed; Lens.scribe.watchers += changed; Lens.home.watchers += pcChanged
        refresh(); paintPc(); Lens.scribe.kick(); scroll.post(pulse); scroll.post(ask)
    }
    override fun onStop() {
        super.onStop(); Front.leave()
        TapeService.watchers -= changed; Lens.scribe.watchers -= changed; Lens.home.watchers -= pcChanged
        scroll.removeCallbacks(pulse); scroll.removeCallbacks(ask); player?.pause()
    }
    override fun onDestroy() { player?.close(); super.onDestroy() }
    @Deprecated("Deprecated in Java") override fun onBackPressed() = leave()
    private fun leave() { if (tape == null || tape == TapeService.now) finish() else show(null) }
    private fun show(id: Long?) { player?.close(); player = null; tape = id; refresh() }

    // ---- the page ------------------------------------------------------------------------------

    private fun refresh() {
        if (TapeService.now != null && tape != TapeService.now) { player?.close(); player = null; tape = TapeService.now }
        Lens.work.execute {
            val id = tape; val t = id?.let { Lens.tapes.tape(it) }; val bits = id?.let { Lens.tapes.bits(it) }.orEmpty()
            val all = if (t == null) Lens.tapes.all().map { Triple(it, Lens.tapes.count(it.id, Bit.WAITING), Lens.tapes.count(it.id, Bit.HEARD)) } else emptyList()
            runOnUiThread { if (!isDestroyed && id == tape) { if (t == null) { tape = null; list(all) } else page(t, bits) } }
        }
    }

    /** Rebuilds the page only when it is about something else, so what is being read never jumps. */
    private fun fresh(what: String): Boolean { if (what == drawn) return false; drawn = what; rows.removeAllViews(); bar.removeAllViews(); scroll.scrollTo(0, 0); shown.clear(); tick = null; gist = null; hint = null; translate = null; search = null; return true }

    private fun list(all: List<Triple<Tape, Int, Int>>) {
        title.text = "Recorder"; edit.visibility = View.GONE; bin.visibility = View.GONE; pc.visibility = View.VISIBLE; status.text = taking.ifEmpty { TapeService.trouble }; status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        if (!fresh("list $all ${Lens.store.liveTape} ${Lens.store.phoneSound}")) return
        with(ui) {
            if (all.isEmpty()) {
                rows.gravity = Gravity.CENTER_VERTICAL
                rows.put(android.widget.ImageView(this@RecordActivity).apply { setImageResource(R.drawable.icon_front); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }).layoutParams = LinearLayout.LayoutParams(dp(144), dp(144)).apply { gravity = Gravity.CENTER_HORIZONTAL }
                rows.put(text("Record a guide, an announcement, or somebody explaining something.", 19f, bold = true).apply { gravity = Gravity.CENTER }, 8)
                rows.put(text("Read it in English while they speak, or later. The recording is always saved on this phone first, with no internet too.", 15f, Ui.MUTED).apply { gravity = Gravity.CENTER }, 10)
            } else rows.gravity = Gravity.TOP
            for ((t, waiting, heard) in all) rows.put(card(), 12).apply {
                isClickable = true; setOnClickListener { show(t.id) }
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Ui.LINE), background, null)
                val (s, c) = when { t.open -> "Opening…" to Ui.ACCENT; t.want && waiting > 0 -> "$waiting parts still to do" to Ui.ACCENT; heard > 0 -> "In English" to Ui.GOOD; waiting > 0 -> "Sound only" to Ui.MUTED; else -> "No speech found" to Ui.MUTED }
                put(row()).apply {
                    addView(badge(R.drawable.ic_mic, 48), LinearLayout.LayoutParams(dp(48), dp(48)))
                    addView(column().apply {
                        put(text(t.name, 17f, bold = true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                        put(text("${date(t.at)} · ${TapeLogic.time(t.ms)}", 14f, Ui.MUTED), 2); put(text(s, 14f, c), 2)
                    }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
                }
            }
            // The one thing to do here.
            bar.put(sources())
            bar.put(liveRow(null))
            bar.put(row(), 12).apply {
                addView(big("Start recording", if (Lens.store.phoneSound) R.drawable.ic_sound else R.drawable.ic_mic, Ui.ACCENT) { begin() }, LinearLayout.LayoutParams(0, dp(72), 1f))
                addView(icon(R.drawable.ic_folder, "Open a sound or video file") { pick.launch("*/*") }, LinearLayout.LayoutParams(dp(72), dp(72)).apply { marginStart = dp(12) })
            }
        }
    }

    private fun page(t: Tape, bits: List<Bit>) = with(ui) {
        val on = t.id == TapeService.now
        title.text = if (on) "Recording" else t.name; edit.visibility = if (on) View.GONE else View.VISIBLE; bin.visibility = edit.visibility
        val left = bits.count { it.state == Bit.WAITING }
        pc.visibility = if (on || left > 0) View.VISIBLE else View.GONE // nothing more is asked of it here
        if (left > 0) edit.visibility = View.GONE // room for the name
        status.text = listOf(TapeService.trouble.takeIf { on }.orEmpty(), if (t.want && left > 0) Lens.scribe.trouble else "").firstOrNull { it.isNotEmpty() }
            ?: if (t.open && !on) "Putting this recording back together…" else if (on && TapeService.inside) "Recording what this phone plays. Saved as it goes." else if (on) "Saved on this phone as you record." else "${date(t.at)} · ${TapeLogic.time(t.ms)}" + if (t.want && left > 0) " · $left parts to do" else ""
        status.visibility = View.VISIBLE
        status.setTextColor(if (on && TapeService.trouble.isNotEmpty()) Ui.WARN else Ui.MUTED)
        val done = !on && !t.open
        if (fresh("tape ${t.id} $on $done")) { rows.gravity = Gravity.TOP; if (on) recording(t) else if (done) playing(t) }
        val near = scroll.height + scroll.scrollY > rows.height - dp(160)
        val lines = bits.filter { it.state == Bit.HEARD || it.state == Bit.WAITING && t.want }
        for (b in lines) {
            val had = shown[b.id]
            if (had == null) {
                val r = Row(t.id); rows.put(r.view, if (shown.isEmpty()) 12 else 10); r.show(b); shown[b.id] = b to r
            } else if (had.first != b) { had.second.show(b); shown[b.id] = b to had.second }
        }
        for (id in shown.keys - lines.map { it.id }.toSet()) shown.remove(id)?.let { rows.removeView(it.second.view) }
        gist?.show(t, bits); hint?.apply { text = if (lines.isNotEmpty()) "" else if (on && TapeService.inside) inside(t.want) else if (on && TapeService.far) "No clear speech yet. Hold the phone closer to whoever speaks." else if (on && t.want) "Listening. Each sentence appears here a moment after it is said." else if (on) "Recording only. Turn on English to read it now, or translate it later." else if (bits.isEmpty()) "No speech was found in this recording." else ""; visibility = if (text.isEmpty()) View.GONE else View.VISIBLE }
        search?.visibility = if (bits.all { it.state != Bit.WAITING && it.text.isEmpty() }) View.VISIBLE else View.GONE
        translate?.visibility = if (!t.want && left > 0) View.VISIBLE else View.GONE
        if (on && near) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun inside(live: Boolean) = if (!live) "Now play the video. Stop here or in the notification, then translate it." else if (LensService.instance != null) "Now play the video. The English appears over it, a few seconds behind. Drag it up or down; touch it to come back here."
        else "Now play the video. To see the English over it, turn on the CanDo bubble in Settings. Without it, the English is only here."

    private var hint: TextView? = null
    private var gist: Gist? = null
    private var translate: View? = null
    private var search: Button? = null // for speech, where none was found

    private fun recording(t: Tape) = with(ui) {
        gist = null; translate = null
        hint = rows.put(text("", 16f, Ui.MUTED), 4)
        val clock = text("0:00", 22f, bold = true).apply { fontFeatureSettings = "tnum"; gravity = Gravity.CENTER_VERTICAL }
        val wave = Wave(this@RecordActivity, dp(1).toFloat())
        bar.put(row()).apply { addView(clock, LinearLayout.LayoutParams(-2, dp(44)).apply { marginEnd = dp(14) }); addView(wave, LinearLayout.LayoutParams(0, dp(44), 1f)) }
        bar.put(liveRow(t), 8)
        bar.put(row(), 12).apply {
            lateinit var pause: Button
            pause = icon(R.drawable.ic_pause, "Pause") { TapeService.pause(this@RecordActivity) }
            addView(pause, LinearLayout.LayoutParams(dp(72), dp(72)))
            addView(big("Stop and save", R.drawable.ic_stop, Ui.CORAL) { it.isEnabled = false; it.performHapticFeedback(HapticFeedbackConstants.CONFIRM); TapeService.stop() }, LinearLayout.LayoutParams(0, dp(72), 1f).apply { marginStart = dp(12) })
            var was: Boolean? = null
            tick = {
                clock.text = TapeLogic.time(TapeService.ms); wave.add(TapeService.level, TapeService.speaking)
                val p = TapeService.paused
                if (p != was) { was = p; picture(pause, if (p) R.drawable.ic_play else R.drawable.ic_pause, if (p) "Go on" else "Pause"); paint(pause, if (p) Ui.ACCENT else Ui.RAISED); clock.setTextColor(if (p) Ui.MUTED else Ui.INK) }
            }
        }
        Unit
    }

    private fun playing(t: Tape) = with(ui) {
        gist = Gist(t).also { rows.put(it.view) }
        translate = rows.put(card(), 12).apply {
            put(text("Not translated yet", 17f, bold = true))
            put(text("Sound goes to your home PC and nowhere else. The text goes to your AI for the English.", 14f, Ui.MUTED), 6)
            put(button("Translate this recording", Ui.ACCENT) { begunLater(t.id) }.apply { minHeight = dp(56) }, 14)
        }
        hint = rows.put(text("", 16f, Ui.MUTED), 12)
        search = rows.put(button("Look for speech again", Ui.ACCENT) { val b = search ?: return@button
            b.isEnabled = false; b.text = "Looking…"
            Lens.work.execute {
                val n = runCatching { Lens.tapes.search(t.id) }.getOrDefault(0)
                runOnUiThread { if (n > 0) begunLater(t.id) else if (!isDestroyed) { b.isEnabled = true; b.text = "Look for speech again"; Toast.makeText(this@RecordActivity, "Still no clear speech in it. Listen with Clear voice on.", Toast.LENGTH_LONG).show() } }
            }
        }, 12)
        val p = Player(Lens.tapes.playable(t.id).path); player = p
        val at = text("0:00", 14f, Ui.MUTED).apply { fontFeatureSettings = "tnum" }; val all = text(TapeLogic.time(t.ms), 14f, Ui.MUTED).apply { fontFeatureSettings = "tnum" }
        var held = false
        val slide = SeekBar(this@RecordActivity).apply {
            max = t.ms.toInt(); minimumHeight = dp(48); thumb = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setSize(dp(24), dp(24)); setColor(Ui.ACCENT) }; splitTrack = false; progressTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT); thumbTintList = progressTintList; contentDescription = "Position"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, mine: Boolean) { if (mine) { at.text = TapeLogic.time(v.toLong()); if (!held) p.seek(v) } }
                override fun onStartTrackingTouch(s: SeekBar) { held = true }
                override fun onStopTrackingTouch(s: SeekBar) { held = false; p.seek(s.progress) }
            })
        }
        bar.put(row()).apply { addView(at); addView(slide, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(all) }
        bar.put(row(), 4).apply {
            fun small(b: View) = addView(b, LinearLayout.LayoutParams(0, dp(56), 1f).apply { if (childCount > 0) marginStart = dp(8) })
            lateinit var voice: Button; lateinit var go: Button
            voice = button("Clear voice") { p.clear = !p.clear; paint(voice, if (p.clear) Ui.ACCENT else Ui.RAISED) }.apply { setPadding(dp(4), 0, dp(4), 0); contentDescription = "Clear voice: less rumble, louder speech" }
            go = icon(R.drawable.ic_play, "Play", Ui.ACCENT) { p.toggle() }
            addView(voice, LinearLayout.LayoutParams(0, dp(56), 1.6f)); addView(go, LinearLayout.LayoutParams(0, dp(56), 1.4f).apply { marginStart = dp(8) })
            small(icon(R.drawable.ic_share, "Share the text") { share(t) }) // Delete is far away, beside the name
            var was = false; var line: Row? = null
            tick = {
                val now = p.at
                if (!held) { slide.progress = now; at.text = TapeLogic.time(now.toLong()) }
                if (p.playing != was) { was = p.playing; picture(go, if (was) R.drawable.ic_pause else R.drawable.ic_play, if (was) "Pause" else "Play") }
                val l = if (was) shown.values.lastOrNull { now >= it.first.a && now < it.first.b + 400 }?.second else null
                if (l !== line) { line?.light(false); l?.light(true); line = l }
            }
        }
        Unit
    }

    /** One sentence: English to read, the Chinese under it, and the sound when it is touched. */
    private inner class Row(private val tape: Long) {
        private val time = ui.text("", 13f, Ui.MUTED); private val en = ui.text("", 19f); private val zh = ui.text("", 15f, Ui.MUTED); private val doubt = ui.text("", 14f, Ui.WARN)
        val view = with(ui) { card().apply { put(time); put(en, 4); put(zh, 6); put(doubt, 6) } }
        private var bit: Bit? = null
        init { view.setOnClickListener { val b = bit; if (b != null) player?.piece(b.a, b.b) }
            view.setOnLongClickListener { val b = bit; if (b != null && b.text.isNotEmpty()) { copy("${b.text}\n${b.en}"); true } else false } }
        fun light(on: Boolean) { view.background = ui.box(Ui.PANEL, 20, if (on) Ui.ACCENT else Ui.LINE) }
        fun show(b: Bit) {
            bit = b; val waits = b.state == Bit.WAITING; val lost = b.doubt == TapeLogic.UNCLEAR && !waits // a guess in good English would be believed
            time.text = TapeLogic.time(b.a) + when { waits -> " · waiting"; !b.chinese -> ""; b.by == Bit.PHONE -> " · heard by this phone"; b.ai || lost -> ""; b.en.isEmpty() -> " · translating"; else -> " · quick translation" }
            en.text = b.en.ifEmpty { "…" }; en.visibility = if (waits || lost) View.GONE else View.VISIBLE
            zh.text = if (lost) "Perhaps: ${b.text}" else b.text; zh.visibility = if (b.text.isEmpty() || !b.chinese && !lost) View.GONE else View.VISIBLE
            doubt.text = TapeLogic.warning(b)?.let { "⚠  $it" }.orEmpty(); doubt.visibility = if (doubt.text.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** The main points, made when asked for. */
    private inner class Gist(private val t: Tape) {
        private val out = ui.text("", 16f).apply { setTextIsSelectable(true) }
        private val note = ui.text("", 13f, Ui.MUTED)
        private var script = ""; private var script2 = 0
        private val head = ui.text("In short", 17f, bold = true)
        private val go: Button = ui.big(SHORT, R.drawable.ic_spark, Ui.RAISED) { make() }.apply { minHeight = ui.dp(56); minimumHeight = ui.dp(56); textSize = 16f * Lens.store.textScale }
        val view = with(ui) { column().apply { put(head); put(out, 8); put(go, 0); put(note, 8) } }
        private var made = t.gist
        fun show(t: Tape, bits: List<Bit>) {
            script = TapeLogic.script(bits); script2 = bits.count { it.state == Bit.HEARD }
            if (made.isEmpty()) made = t.gist
            out.text = made; out.visibility = if (made.isEmpty()) View.GONE else View.VISIBLE; note.visibility = if (note.text.isEmpty()) View.GONE else View.VISIBLE
            view.visibility = if (made.isEmpty() && (script2 < 3 || !Lens.llm.usable || bits.any { it.state == Bit.WAITING })) View.GONE else View.VISIBLE
            look()
        }
        /** One button until it is made, then a card to read. */
        private fun look() { val m = made.isNotEmpty(); go.visibility = if (m) View.GONE else View.VISIBLE; head.visibility = if (m) View.VISIBLE else View.GONE; view.background = if (m) ui.box(Ui.PANEL, 20, Ui.LINE) else null; val e = if (m) ui.dp(16) else 0; view.setPadding(e, e, e, e) }
        private fun make() {
            go.isEnabled = false; go.text = "Reading it…"; val s = script
            Lens.net.execute {
                val r = runCatching { Lens.llm.gist(s) }
                r.getOrNull()?.let { Lens.tapes.gist(t.id, it.text.trim()); Lens.trip.note("Recording", t.name, it.text.trim()) }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    go.isEnabled = true; go.text = SHORT
                    note.text = r.fold({ it.note("the text of this recording") }, { it.message ?: "The AI could not be reached." }); note.visibility = View.VISIBLE
                    r.getOrNull()?.let { made = it.text.trim(); out.text = made; out.visibility = View.VISIBLE; look() }
                }
            }
        }
    }

    // ---- doing things --------------------------------------------------------------------------

    private fun liveRow(t: Tape?) = ui.switch("Live translation", { Lens.store.liveTape }, { if (Lens.store.phoneOnly) "“Use only this AI” is on in Settings, so this only records." else if (Lens.store.liveTape) "Sound goes to your home PC, its text to your AI." else "Records only. Nothing leaves this phone." }) { on ->
        Lens.store.liveTape = on
        if (t != null) Lens.work.execute { Lens.tapes.want(t.id, on && !Lens.store.phoneOnly); if (on) { Lens.scribe.kick(); Lens.net.execute { Lens.home.load(true) } }; runOnUiThread(::refresh) }
    }

    /** What to listen to. */
    private fun sources() = with(ui) {
        fun one(s: String, res: Int, inside: Boolean) = button("") { Lens.store.phoneSound = inside; refresh() }.apply {
            val on = Lens.store.phoneSound == inside; isSelected = on; minHeight = dp(52)
            paint(this, if (on) Ui.RAISED else Ui.PANEL, 12, if (on) Ui.ACCENT else Ui.LINE); if (!on) setTextColor(Ui.MUTED); words(this, s, res)
        }
        two(one("Around me", R.drawable.ic_mic, false), one("Phone sound", R.drawable.ic_sound, true))
    }

    private fun begin() {
        val need = buildList { add(Manifest.permission.RECORD_AUDIO); if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS) }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (Manifest.permission.RECORD_AUDIO in need) { requestPermissions(need.toTypedArray(), 9); return }
        scroll.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        if (!Lens.store.phoneSound) return go(null)
        val m = getSystemService(android.media.projection.MediaProjectionManager::class.java)
        // The whole phone: with one app chosen, nothing else could be heard.
        allow.launch(if (Build.VERSION.SDK_INT >= 34) m.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()) else m.createScreenCaptureIntent())
    }
    private fun go(consent: Intent?) {
        TapeService.start(this, Lens.store.liveTape && !Lens.store.phoneOnly, consent)
        if (Lens.store.liveTape) Lens.net.execute { Lens.home.load(true) }
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
        else { status.visibility = View.VISIBLE; status.setTextColor(Ui.WARN); status.text = "The microphone is not allowed. Allow it in Android settings, under Apps, CanDo, Permissions." }
    }

    private fun begunLater(id: Long) {
        if (Lens.store.phoneOnly) { Toast.makeText(this, "“Use only this AI” is on in Settings, so nothing is sent.", Toast.LENGTH_LONG).show(); return }
        Lens.net.execute { Lens.home.load(true) }
        Lens.work.execute { Lens.tapes.want(id, true); Lens.scribe.kick(); runOnUiThread(::refresh) }
    }

    private fun touchPc() {
        val s = Lens.home.state
        if (s == Home.State.READY || s == Home.State.LOADING) Lens.net.execute { Lens.home.load(false) }
        else if (s == Home.State.OFF || s == Home.State.FAILED) { Lens.net.execute { Lens.home.load(true) }; scroll.removeCallbacks(ask); scroll.postDelayed(ask, 1_500) }
        else Lens.net.execute { Lens.home.look() }
    }
    private fun paintPc() {
        val (s, c, d) = when (Lens.home.state) {
            Home.State.READY -> Triple("●  PC ready", Ui.GOOD, "The speech model on your home PC is loaded. Touch to unload it.")
            Home.State.LOADING -> Triple("◌  PC loading", Ui.ACCENT, "The speech model on your home PC is loading.")
            Home.State.OFF -> Triple("○  PC resting", Ui.MUTED, "The speech model on your home PC is not loaded. Touch to load it.")
            Home.State.FAILED -> Triple("!  PC trouble", Ui.WARN, Lens.home.why)
            Home.State.OLD -> Triple("No speech on PC", Ui.MUTED, "Speech is not set up on your home PC.")
            Home.State.AWAY -> Triple("PC offline", Ui.MUTED, "Your home PC cannot be reached. Touch to try again.")
            Home.State.NONE -> Triple("No home PC", Ui.MUTED, "Set up your home PC on the settings page.")
        }
        pc.text = s; pc.setTextColor(c); pc.contentDescription = d; pc.tooltipText = d
        if (Lens.home.state == Home.State.LOADING) { scroll.removeCallbacks(ask); scroll.postDelayed(ask, 1_500) }
    }

    private fun copy(s: String) { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("recording", s)); Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show() }
    private fun share(t: Tape) = Lens.work.execute {
        val s = TapeLogic.script(Lens.tapes.bits(t.id)); val g = Lens.tapes.tape(t.id)?.gist.orEmpty()
        runOnUiThread { if (s.isEmpty()) Toast.makeText(this, "Translate it first", Toast.LENGTH_SHORT).show() else startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "${t.name}, ${date(t.at)}\n\n" + (if (g.isEmpty()) "" else "$g\n\n") + s), null)) }
    }

    private fun box(fill: Ui.(LinearLayout, Dialog) -> Unit) {
        val d = Dialog(this)
        d.setContentView(ScrollView(this).apply { addView(ui.card().also { ui.fill(it, d) }) })
        d.window?.setBackgroundDrawable(null); d.show(); d.window?.setLayout(resources.displayMetrics.widthPixels - ui.dp(32), -2)
    }
    private fun delete(t: Tape) = box { page, d -> with(page) {
        put(text("Delete “${t.name}”, its sound and its text? This cannot be undone.", 17f))
        put(button("Delete it", Ui.CORAL) { d.dismiss(); player?.close(); player = null; Lens.work.execute { Lens.tapes.delete(t.id); runOnUiThread { show(null) } } }, 16)
        put(button("Keep it") { d.dismiss() }, 10)
    } }
    private fun rename() { val id = tape ?: return; box { page, d -> with(page) {
        put(text("Name", 17f, bold = true)); val e = put(style(EditText(this@RecordActivity)).apply { setText(title.text); selectAll() })
        put(button("Save", Ui.ACCENT) { val n = e.text.toString(); d.dismiss(); if (n.isNotBlank()) Lens.work.execute { Lens.tapes.rename(id, n); runOnUiThread(::refresh) } }, 16)
    } } }

    private fun date(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ENGLISH))
}

private const val SHORT = "What was said, in short"

/** Plays a recording. [clear] takes away rumble and wind and lifts the voice, for the ear only: the file stays as it is. */
class Player(path: String) {
    private val p: MediaPlayer? = runCatching { MediaPlayer().apply { setDataSource(path); prepare() } }.getOrNull()
    private var until = -1
    private var eq: Equalizer? = null; private var loud: LoudnessEnhancer? = null
    var clear = false; set(v) { field = v; runCatching { effects(v) } }
    val playing get() = runCatching { p?.isPlaying == true }.getOrDefault(false)
    val at: Int get() { val n = runCatching { p?.currentPosition ?: 0 }.getOrDefault(0); if (until in 0..n && playing) { until = -1; p?.pause() }; return n }

    private fun effects(on: Boolean) {
        val id = p?.audioSessionId ?: return
        if (on && eq == null) {
            eq = Equalizer(0, id).apply { for (b in 0 until numberOfBands) { val hz = getCenterFreq(b.toShort()) / 1000; setBandLevel(b.toShort(), (if (hz < 120) bandLevelRange[0].toInt() else if (hz < 350) -500 else if (hz in 900..5000) 500 else 0).toShort()) } }
            loud = LoudnessEnhancer(id).apply { setTargetGain(900) }
        }
        eq?.enabled = on; loud?.enabled = on
    }
    fun toggle() { until = -1; p?.setOnSeekCompleteListener(null); if (playing) p?.pause() else p?.start() }
    fun pause() { p?.setOnSeekCompleteListener(null); if (playing) p?.pause() }
    fun seek(ms: Int) { until = -1; p?.setOnSeekCompleteListener(null); p?.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST) }
    fun piece(a: Long, b: Long) { until = -1; p?.setOnSeekCompleteListener { it.setOnSeekCompleteListener(null); until = b.toInt(); it.start() }; p?.seekTo(a, MediaPlayer.SEEK_CLOSEST) } // not before it is there, or the old place would end it
    fun close() { eq?.release(); loud?.release(); p?.release() }
}

/** The last few seconds of sound. Yellow is speech, grey is everything else, so it shows that the phone hears the person and not only the street. */
class Wave(c: Context, private val unit: Float) : View(c) {
    private val size = FloatArray(90); private val voice = BooleanArray(90); private var n = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeWidth = 3 * unit }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    fun add(level: Float, speech: Boolean) { size[n % 90] = Math.sqrt(level.toDouble()).toFloat(); voice[n % 90] = speech; n++; invalidate() }
    override fun onDraw(c: Canvas) {
        val step = 6 * unit; val many = minOf((width / step).toInt(), 90); val mid = height / 2f
        for (i in 0 until many) {
            val k = n - many + i; val v = if (k < 0) 0f else size[k % 90]
            paint.color = if (k >= 0 && voice[k % 90]) Ui.ACCENT else Ui.LINE
            val h = maxOf(unit, v * (height / 2f - 2 * unit)); val x = i * step + step / 2
            c.drawLine(x, mid - h, x, mid + h, paint)
        }
    }
}
