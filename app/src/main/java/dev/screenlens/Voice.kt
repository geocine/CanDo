package dev.screenlens

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ScrollView

/** Speech to text. Android's on-device recogniser, so no sound leaves the phone, unless [far] is given and the reader agreed that Gemini listens.
 * [pause]: how long somebody may think before they count as done, in milliseconds. 0: Android decides, which is after a second or so. Main thread only. */
class Ears(private val on: Activity, private val far: Far? = null, private val pause: () -> Long = { 0 }) {
    private var ear: SpeechRecognizer? = null
    private var turn = 0
    var listening = false; private set
    private var away = false // [far] is the one listening
    private var finish: (() -> Unit)? = null // the phone listens; this ends it with what was heard
    private var soon: (() -> Unit)? = null // the phone is about to take over; this gives up instead
    /** Gemini will be the one listening. */
    val online get() = far?.usable == true
    /** How loud it is, 0 to 1. */
    var level: (Float) -> Unit = {}
    /** What was said so far is certain, though more may come. */
    var settled: (String) -> Unit = {}
    /** Something to tell the reader while listening goes on. */
    var note: (String) -> Unit = {}

    val possible get() = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(on)

    private fun open(): SpeechRecognizer? {
        if (Build.VERSION.SDK_INT < 31 || !possible) return null
        return ear ?: SpeechRecognizer.createOnDeviceSpeechRecognizer(on).also { ear = it }
    }

    private fun intent(lang: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        .apply { if (Build.VERSION.SDK_INT >= 33 && lang != CHINESE) putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, TRAVEL) }

    /** Which of [CHINESE] and [english] can be heard offline now. Null when this phone cannot say. */
    fun installed(done: (List<String>?) -> Unit) {
        val e = open()
        if (Build.VERSION.SDK_INT < 33 || e == null) { done(null); return }
        e.checkRecognitionSupport(intent(CHINESE), on.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(s: RecognitionSupport) {
                val have = s.installedOnDeviceLanguages
                english = listOf("en-US", "en-GB").firstOrNull { it in have } ?: have.firstOrNull { it.startsWith("en") } ?: "en-US"
                done(have)
            }
            override fun onError(error: Int) = done(null)
        })
    }

    /** Needs the internet and Google, so before the trip. */
    fun download(lang: String, progress: (String) -> Unit) {
        val e = open()
        if (Build.VERSION.SDK_INT < 33 || e == null) { progress("Add Chinese in Android settings, under on-device speech recognition."); return }
        if (Build.VERSION.SDK_INT < 34) { e.triggerModelDownload(intent(lang)); progress("Android is downloading it. Come back in a few minutes."); return }
        e.triggerModelDownload(intent(lang), on.mainExecutor, object : ModelDownloadListener {
            override fun onProgress(percent: Int) = progress("Downloading… $percent%")
            override fun onSuccess() = progress("")
            override fun onScheduled() = progress("Android will download it when it can. Keep Wi-Fi on and check here again.")
            override fun onError(error: Int) = progress("The download failed (error $error). Check the internet and try again.")
        })
    }

    /** [done] gets the text, or nothing and why not. Two texts mean it is unsure about a "not" or a number: ask which. */
    fun listen(lang: String, partial: (String) -> Unit, ready: () -> Unit = {}, done: (List<String>, String) -> Unit) {
        if (on.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            on.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
            done(emptyList(), "Allow the microphone, then press again."); return
        }
        if (online) {
            val id = ++turn; listening = true; away = true
            far!!.listen(lang, if (lang == CHINESE) emptyList() else TRAVEL, pause(), { t, sure -> partial(t); if (sure && t.isNotEmpty()) settled(t) }, { level(it) }, ready) { o ->
                if (id != turn) return@listen
                listening = false; away = false
                if (o.again) Lens.home.listens = false // until it is looked for again
                if (o.again && possible) {
                    listening = true; note((if (lang == CHINESE) "请再说一遍。 " else "") + "${o.wrong} The phone listens now. Say it again.")
                    soon = { turn++; listening = false; done(emptyList(), o.wrong.orEmpty()) }
                    Lens.main.postDelayed({ if (id == turn && listening) { soon = null; listening = false; listen(lang, partial, ready, done) } }, 200) // the microphone is let go first
                } else if (o.wrong != null) done(emptyList(), o.wrong)
                else (if (o.doubt) o.texts.distinct() else TextLogic.choices(o.texts)).let { t -> done(t, if (t.isEmpty()) QUIET else if (o.doubt) CUT else "") }
            }
            return
        }
        if (open() == null) { done(emptyList(), "This phone cannot recognise speech offline. Type instead."); return }
        val id = ++turn
        listening = true
        fun live() = id == turn && listening
        lateinit var t: Hearing
        fun start() {
            val e = open() ?: return t.broke("Listening stopped. Press again.", false)
            e.setRecognitionListener(object : RecognitionListener {
                private fun keep(b: Bundle?) { b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.let(t::words) }
                override fun onPartialResults(b: Bundle?) { if (live()) keep(b) }
                override fun onResults(b: Bundle?) { if (live()) { keep(b); t.over(true) } }
                override fun onError(error: Int) { if (!live()) return; when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> t.over(false)
                    12, 13 -> t.broke(if (lang == CHINESE) "Chinese speech is not on this phone yet. Download it first." else "English speech is not on this phone yet.", false)
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> t.broke("Allow the microphone in Android settings.", false)
                    else -> t.broke("Listening stopped (error $error). Press again.", true)
                } }
                override fun onReadyForSpeech(p: Bundle?) { if (live() && t.ready()) ready() }
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(v: Float) { if (live()) level((v / 10f).coerceIn(0f, 1f)) }
                override fun onBufferReceived(b: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(t: Int, b: Bundle?) = Unit
            })
            e.startListening(intent(lang))
        }
        t = Hearing(pause(), android.os.SystemClock::elapsedRealtime, { ms, f -> Lens.main.postDelayed({ if (live()) f() }, ms) }, ::start, { ear?.stopListening() }, { ear?.destroy(); ear = null }, partial) { l, why -> listening = false; finish = null; done(l, why) }
        finish = t::finish
        t.begin()
    }

    /** Finish now and use what was heard. */
    fun stop() { val s = soon; soon = null; if (s != null) s() else if (listening) if (away) far?.stop() else finish?.invoke() }
    /** Destroyed, not just cancelled: a recogniser that is still stopping refuses the next speaker as busy. */
    fun cancel() { turn++; soon = null; finish = null; if (listening) { listening = false; if (away) { away = false; far?.cancel() } else { ear?.destroy(); ear = null } } }
    fun close() { cancel(); ear?.destroy(); ear = null }

    companion object {
        const val CHINESE = "cmn-Hans-CN"
        /** Words a traveller says that a recogniser may take for something else, most of all with an accent it knows less well. */
        val TRAVEL = arrayListOf("can't", "don't", "allergic", "allergic to peanuts", "seafood", "pork", "vegetarian", "not spicy", "toilet", "comfort room", "metro station", "train station", "airport",
            "platform", "ticket", "taxi", "how much", "receipt", "refund", "discount", "passport", "hotel", "reservation", "luggage", "pharmacy", "medicine", "hospital", "ambulance", "police", "embassy",
            "WeChat", "Alipay", "SIM card", "Wi-Fi", "hotpot", "Shanghai", "Beijing", "Guangzhou", "Shenzhen", "Chengdu")
        const val QUIET = "Nothing heard. Press and speak closer to the phone."
        const val CUT = "Cut off early. Is this right?"
        var english = "en-US"
    }
}

/**
 * One person speaking to Android's recogniser, which stops at the first short pause. So it is started again until no new word has come for [wait], and the parts are joined.
 * With [wait] 0 the first stop is the end. [later] runs something after some milliseconds, unless this is over by then.
 */
class Hearing(private val wait: Long, private val now: () -> Long, private val later: (Long, () -> Unit) -> Unit, private val start: () -> Unit, private val stop: () -> Unit, private val drop: () -> Unit,
    private val partial: (String) -> Unit, private val done: (List<String>, String) -> Unit) {
    private var said = emptyList<String>() // before the last pause
    private var heard = emptyList<String>() // since then
    private var last = 0L // when a new word came
    private var back = 0L // when it listened again
    private var first = true; private var ending = false; private var cut = false; private var over = false; private var tries = 0

    fun begin() { last = now(); start(); if (wait > 0) { watch(); later(120_000) { finish() } } }
    private fun all() = TextLogic.joined(said, TextLogic.choices(heard))
    private fun end(why: String, whole: Boolean) {
        if (over) return
        over = true
        val t = all()
        // Cut off before the end: the missing part could be the "not".
        done(t, if (t.isEmpty()) why else if (whole && !cut) "" else Ears.CUT)
    }
    /** How much quiet is enough now. */
    private fun enough() = all().firstOrNull().let { if (it == null) maxOf(wait, 10_000) else if (wait < 60_000 && TextLogic.unfinished(it)) wait * 7 / 4 else wait }
    private fun watch() { (last + enough() - now()).let { left -> if (left > 0) later(minOf(left, 300)) { watch() } else finish() } }

    /** The microphone is on. True the first time. */
    fun ready(): Boolean { back = now(); tries = 0; return first.also { if (it) last = now(); first = false } }
    fun words(l: List<String>) {
        // On the S22+ the last result is empty and the text is only in the partial ones, so keep the latest that says something.
        val t = l.filter { it.isNotBlank() }; if (over || t.isEmpty()) return
        if (heard.isEmpty() && said.isNotEmpty() && now() - back < 400) cut = true // they went on before it was listening again
        if (t[0] != heard.firstOrNull()) last = now()
        heard = t
        all().firstOrNull()?.let(partial)
    }
    /** The recogniser thinks they are done. */
    fun over(whole: Boolean) {
        if (wait == 0L) return end(Ears.QUIET, whole)
        if (!whole && heard.isNotEmpty()) cut = true
        said = all(); heard = emptyList()
        if (ending || now() - last > enough() - 300) end(Ears.QUIET, true) else start()
    }
    /** It failed. [again]: another start may help, when this was not the first. */
    fun broke(why: String, again: Boolean) {
        if (again) drop()
        if (again && !first && wait > 0 && heard.isEmpty() && !ending && tries++ < 3) later(150) { start() } else end(why, ending && heard.isEmpty())
    }
    /** Use what was heard. */
    fun finish() {
        if (ending) return
        ending = true; stop()
        later(3_000) { drop(); end(Ears.QUIET, heard.isEmpty()) } // it never answered
    }
}

/** One large button that turns speech into text and uses it at once, for cold or gloved hands. */
class Dictation(private val on: Activity, private val ui: Ui, private val label: String, private val start: () -> Unit, private val partial: (String) -> Unit, private val trouble: (String) -> Unit, private val got: (String) -> Unit, private val color: Int = Ui.ACCENT, private val icon: Int = R.drawable.ic_mic, private val language: () -> String = { Ears.english }) {
    private val ears = Ears(on)
    private var asking: Dialog? = null
    val button = ui.pictured(label, icon, color) { press() }.apply { minHeight = ui.dp(64); minimumHeight = ui.dp(64); visibility = if (ears.possible) View.VISIBLE else View.GONE }
    val possible get() = ears.possible
    val listening get() = ears.listening

    fun press() {
        if (ears.listening) { ears.stop(); return }
        start()
        button.text = "Getting ready…"
        fun hearing() { button.text = "Listening…\nTap to finish" }
        ears.listen(language(), { hearing(); partial(it) }, { hearing(); button.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }) { t, why ->
            ui.words(button, label, icon)
            if (t.isEmpty()) trouble(why) else if (t.size == 1 && why.isEmpty()) got(t[0]) else which(t)
        }
    }

    /** The microphone was just allowed. */
    fun allowed(r: IntArray) { if (r.firstOrNull() == PackageManager.PERMISSION_GRANTED && !ears.listening) press() }

    /** Unsure about a "not" or a number, or cut off: a person decides before it is used. */
    private fun which(guesses: List<String>) = with(ui) {
        val d = Dialog(on)
        fun large(s: String, f: () -> Unit) = button(s) { d.dismiss(); f() }.apply { minHeight = dp(64); minimumHeight = dp(64) }
        val box = card().apply {
            put(text(if (guesses.size == 1) "Is this right?" else "Which did you say?", 18f, Ui.WARN, true))
            guesses.forEach { g -> put(large(g) { got(g) }, 12) }
            put(large("No, say it again") { press() }, 12)
        }
        d.setOnCancelListener { trouble("Nothing was used. Press ${label.lowercase()} to try again.") }
        d.setContentView(ScrollView(on).apply { addView(box) })
        d.window?.setBackgroundDrawable(null)
        d.window?.setLayout(on.resources.displayMetrics.widthPixels - dp(32), -2)
        asking = d
        d.show()
    }

    fun stop() { ears.cancel(); asking?.dismiss(); asking = null; ui.words(button, label, icon) }
    fun close() { stop(); ears.close() }
}
