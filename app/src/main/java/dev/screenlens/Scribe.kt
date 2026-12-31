package dev.screenlens

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** What the speech model at home made of one sentence. */
class Heard(val text: String, val lang: String, val doubt: String)
class HomeError(message: String, val again: Boolean) : Exception(message)

/** The speech model on the reader's own PC. Sound goes there and nowhere else, and only for recordings the reader asked to have translated. */
class Home(private val store: Store, private val net: android.net.ConnectivityManager) {
    enum class State { NONE, AWAY, OLD, OFF, LOADING, READY, FAILED }
    @Volatile var state = State.AWAY; private set
    @Volatile var why = ""; private set
    /** The token is wrong: asking again does not help until it is changed. */
    @Volatile var refused = false; private set
    val watchers = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    /** It can pass live speech on to Gemini, and could be reached a moment ago. */
    @Volatile var listens = false

    /** Set up, and allowed: the same settings that keep text on the phone keep sound here too. */
    val allowed get() = !store.phoneOnly && store.route != "direct" && store.relayUrl.isNotEmpty() && store.relayToken.isNotEmpty() && Llm.allowedRelay(store.relayUrl)
    val works get() = allowed && state != State.OLD && state != State.FAILED && net.activeNetwork != null

    private var stuck = false // set up wrongly, so nobody is asking again
    private fun now(s: State, w: String = "") {
        val new = s != state || w != why; state = s; why = w; if (new) Lens.main.post { watchers.forEach { it() } }
        if (s == State.OLD || refused) stuck = true else if (stuck && s != State.AWAY && s != State.FAILED) { stuck = false; Lens.scribe.kick() }
    }
    private fun read(o: JSONObject?) = if (o == null) now(State.OLD) else when (o.optString("state")) {
        "ready" -> now(State.READY); "loading" -> now(State.LOADING); "off" -> now(State.OFF); "failed" -> now(State.FAILED, o.optString("why")); else -> now(State.OLD)
    }

    /** Blocking. */
    fun look() { if (!allowed) now(State.NONE) else try { val o = call("/health", null); listens = o.optBoolean("listen"); read(o.optJSONObject("speech")) } catch (_: HomeError) { listens = false } }
    /** Load it before it is needed, or give the memory back. Blocking. */
    fun load(on: Boolean) { if (allowed) try { read(call("/speech", """{"load":$on}""".toByteArray()).optJSONObject("speech")) } catch (_: HomeError) {} }

    /** One sentence of sound. Blocking. */
    fun hear(sound: ByteArray, before: String): Heard {
        if (!allowed) throw HomeError("The home PC is not set up.", false)
        val o = call("/hear", sound, before, 60_000)
        now(State.READY)
        val text = TextLogic.heard(o.optString("text").trim())
        return TapeLogic.judge(text, o.optString("language"), o.optDouble("sure", 1.0), o.optBoolean("odd"), o.optJSONArray("unsure")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList())
    }

    private fun call(path: String, body: ByteArray?, before: String = "", patience: Int = 6_000): JSONObject {
        val c = URL(store.relayUrl + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 5_000; c.readTimeout = patience; c.instanceFollowRedirects = false
            c.setRequestProperty("Authorization", "Bearer ${store.relayToken}")
            if (body != null) {
                c.requestMethod = "POST"; c.doOutput = true; c.setFixedLengthStreamingMode(body.size)
                c.setRequestProperty("Content-Type", if (path == "/hear") "audio/aac" else "application/json")
                if (before.isNotEmpty()) c.setRequestProperty("X-Before", URLEncoder.encode(before, "UTF-8").replace("+", "%20"))
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode; refused = status == 401
            val text = (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty() // read to the end, so the line stays open for the next one
            if (status == 200) return JSONObject(text)
            val said = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault("error $status")
            when (status) { 404 -> { now(State.OLD); throw HomeError("The home PC does not know speech yet. Update the relay.", false) }
                401 -> { now(State.FAILED, "The home PC token is wrong."); throw HomeError("The home PC token is wrong.", false) }
                503 -> now(if ("not set up" in said) State.OLD else State.FAILED, said) }
            throw HomeError(said, status != 400)
        } catch (e: IOException) { c.disconnect(); now(State.AWAY); throw HomeError("The home PC cannot be reached.", true) }
        catch (e: org.json.JSONException) { throw HomeError("Unreadable reply.", true) }
    }
}

/** The parts that decide something. Pure, so they can be tested. */
object TapeLogic {
    /** Below [POOR] the model is mostly guessing, as it does with wind or several voices at once. Better to say so than to show a fluent invention. */
    fun judge(text: String, lang: String, sure: Double, odd: Boolean, unsure: List<String>): Heard {
        if (text.none { it.isLetterOrDigit() }) return Heard("", lang, "")
        if (sounds.matches(text.filter { it.isLetterOrDigit() })) return Heard("", lang, "")
        val doubt = when { odd || sure < POOR -> UNCLEAR; sure < FAIR || unsure.any { u -> matters.containsMatchIn(u) } -> UNSURE + unsure.filter { it in text }.distinct().take(6).joinToString(" "); else -> "" }
        return Heard(text, lang, doubt)
    }
    private val sounds = Regex("[啊嗯呃哦哈呵呜嘿哎唉哇噢喔砰]+|(?:oh|uh|um|ah|hmm|ha|haha)+", RegexOption.IGNORE_CASE)
    private val matters = Regex("[0-9零二两三四五六七八九十百千万半不没别无未]|^一$|\\b(?:not|no|never)\\b", RegexOption.IGNORE_CASE)
    const val POOR = .8; const val FAIR = .92
    const val UNCLEAR = "unclear"; const val UNSURE = "unsure:"

    fun time(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

    /** What to show under a line, or null. */
    fun warning(b: Bit): String? = when {
        b.text.isEmpty() -> null
        b.doubt == UNCLEAR -> "Too unclear to trust. Touch to listen."
        b.en.isNotEmpty() && b.chinese && !TextLogic.sameFigures(b.text, b.en) -> "Check the numbers. Listen again."
        b.en.isNotEmpty() && b.chinese && !TextLogic.sameNot(b.text, b.en) -> "A “not” may be lost or added. Listen again."
        b.doubt.startsWith(UNSURE) -> b.doubt.removePrefix(UNSURE).trim().let { if (it.isEmpty()) "Not quite sure what was said." else "Not quite sure of: $it" }
        else -> null
    }

    /** One line of English over another app. A doubt is one sign here: there is no room for its reason. */
    fun caption(b: Bit) = (if (warning(b) != null) "⚠ " else "") + if (b.en == "…") b.text else b.en
    /** How long to leave it up: long enough to read, and not over a scene it has nothing to do with. */
    fun stay(s: String) = (2_500L + s.length * 70).coerceIn(5_000, 12_000)

    /** Steps of nothing at all while something plays, after which the app is probably keeping its sound to itself. */
    class Hush { private var n = 0
        /** Every step. [playing] is asked only when it matters. */
        fun hear(level: Float, playing: () -> Boolean): Boolean { if (level > 0f) { n = 0; return false }; n++; if (n >= LONG && (n - LONG) % 30 == 0 && !playing()) n = 0; return n >= LONG }
        companion object { const val LONG = 250 } }

    /** The whole recording as text, for copying and for the AI. */
    fun script(bits: List<Bit>, english: Boolean = true) = bits.filter { it.text.isNotEmpty() }.joinToString("\n") { if (it.doubt == UNCLEAR) "[${time(it.a)}] (unclear)" else "[${time(it.a)}] ${it.text}" + if (english && it.en.isNotEmpty()) " = ${it.en}" else "" }
}

/** Turns recordings into text and English, one sentence at a time, whenever that is possible. Everything still to do is on disk, so nothing is lost when the connection goes. */
class Scribe(private val ctx: Context) {
    private val tapes get() = Lens.tapes
    private val desk = Executors.newSingleThreadScheduledExecutor()
    private val lines = Executors.newFixedThreadPool(ATONCE)
    private val quick = Executors.newSingleThreadExecutor() // the phone's translation does not wait for an answer of the AI
    private val words = Executors.newSingleThreadExecutor()
    private var wait = 0L
    private var next: java.util.concurrent.Future<*>? = null
    /** Why nothing is happening, for the page. */
    val trouble get() = stuck.ifEmpty { silent }
    @Volatile private var stuck = ""
    @Volatile private var silent = "" // the AI that is to translate does not answer
    val watchers = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private fun tell() = Lens.main.post { watchers.forEach { it() } }

    /** There may be something to do. */
    fun kick() { desk.execute { next?.cancel(false); wait = 0; listen() }; quick.execute(::translate) }

    private fun listen() {
        while (true) {
            val todo = tapes.waiting(ATONCE)
            if (todo.isEmpty()) { stuck = ""; tell(); return }
            if (!Lens.home.works) Lens.home.look()
            if (!Lens.home.works) { stuck = why(); tell(); if (!alone(todo.first())) return if (Lens.home.state == Home.State.NONE || Lens.home.state == Home.State.OLD || Lens.home.refused) Unit else again() else continue } // not set up: waiting does not help
            val done = todo.mapIndexed { i, b -> lines.submit<HomeError?> { hear(b, if (i == 0) tapes.before(b, 1).firstOrNull()?.text.orEmpty() else "") } }.map { runCatching { it.get(100, TimeUnit.SECONDS) }.getOrElse { HomeError("The home PC took too long.", true) } }
            tell(); quick.execute(::translate)
            val bad = done.firstOrNull { it != null }
            if (bad != null) { stuck = bad.message.orEmpty(); tell(); return again() }
            stuck = ""; wait = 0
        }
    }

    private fun again() { wait = (wait * 2).coerceIn(5_000, 120_000); if (TapeService.now != null) wait = minOf(wait, 15_000); next = desk.schedule(::listen, wait, TimeUnit.MILLISECONDS) }
    private fun why() = when (Lens.home.state) {
        Home.State.NONE -> "Set up your home PC on the settings page to turn speech into text. The sound is saved."
        Home.State.OLD -> "The speech model is not set up on your home PC. The sound is saved."
        Home.State.FAILED -> Lens.home.why + " The sound is saved."
        else -> "Your home PC cannot be reached. The sound is saved, and this goes on when it can."
    }

    private fun hear(b: Bit, before: String): HomeError? { return try {
        val t = tapes.tape(b.tape); if (t?.want != true) return null // switched off, or deleted, a moment ago
        // While it is being recorded, the encoder is a moment behind. Without this the last word could be missing.
        val index = tapes.index(b.tape); if (t.open) for (n in 0 until 30) { if (index.refresh().ms >= b.b + 200) break; Thread.sleep(50) }
        val sound = try { index.slice(b.a, b.b) } catch (e: IOException) { ByteArray(0) } // a file that cannot be read must not hold up the rest
        if (tapes.tape(b.tape)?.want != true) return null // or while waiting for the last word
        val h = if (sound.isEmpty()) Heard("", "", "") else Lens.home.hear(sound, before)
        tapes.heard(b.id, h.text, h.lang, Bit.HOME, h.doubt); null
    } catch (e: HomeError) {
        if (e.again) e else if (Lens.home.works) { tapes.heard(b.id, "", "", Bit.HOME, ""); null } else e // sound nobody can read must not hold up the rest
    } }

    /** Without the home PC, the phone's own speech recogniser tries. Its text is marked, and can be made better later. */
    private fun alone(b: Bit): Boolean = false

    /** A phone with no room left cannot even be read from. That must not take the app down. */
    private fun safely(f: () -> Unit) { try { f() } catch (e: android.database.sqlite.SQLiteException) { stuck = "This phone has no room left. Free some space to go on."; tell() } }
    private fun translate() = safely {
        // The phone's own translation first: it is there at once.
        while (!Lens.store.geminiOnly || silent.isNotEmpty() || !Lens.llm.ready) {
            val b = tapes.untranslated(1, ai = false).firstOrNull() ?: break
            val en = if (!b.chinese) b.text else runCatching { Lens.interpret(b.text, false).first }.getOrDefault("")
            tapes.translated(b, en.ifEmpty { "…" }, if (b.chinese) 0 else 1)
            tell()
        }
        words.execute(::better)
    }

    private fun better() = safely {
        // Then the AI, in blocks: it knows what was said before, and a block costs less than its lines one by one.
        // Asking for a recording in English is asking for this, so it does not follow the switch for talking.
        while (true) {
            val only = Lens.store.geminiOnly
            if (!Lens.llm.ready) { if (only && tapes.untranslated(1, ai = true, first = true).isNotEmpty()) silent() else calm(); break }
            val rows = tapes.untranslated(BLOCK, ai = true, first = only); val (all, foreign) = rows.partition { it.chinese || !only }
            foreign.forEach { tapes.translated(it, it.text, 1) }; if (foreign.isNotEmpty()) tell()
            val first = all.firstOrNull() ?: if (rows.isEmpty()) { calm(); break } else continue
            val some = all.filter { it.tape == first.tape }
            val r = runCatching { Lens.llm.tape(some.map { it.text }, tapes.before(first, 3).map { it.text }) }.getOrNull() ?: run { if (only) silent(); null } ?: break
            calm()
            some.forEachIndexed { i, b -> tapes.translated(b, r.first[i] ?: b.en.ifEmpty { "…" }, 1) } // a line the AI left out keeps the phone's version, and is not paid for again
            val name = tapes.tape(first.tape)?.name ?: "Recording"
            Lens.trip.note("Recording", name, some.joinToString("\n") { b -> "${b.text} = ${r.first[some.indexOf(b)] ?: b.en}" }, join = true)
            tell()
        }
    }

    /** With Gemini alone the phone fills in while it is away. Say so and keep trying. */
    private fun silent() {
        silent = if (Lens.store.tokensToday >= Lens.store.dailyCap) "Today's token budget is used up, so the phone translates for now." else "Gemini cannot be reached, so the phone translates for now. Gemini goes over it when it is back."
        tell(); later?.cancel(false)
        if (tapes.untranslated(1, ai = false).isNotEmpty()) quick.execute(::translate) // which leaves none, so this ends
        if (Lens.store.tokensToday < Lens.store.dailyCap) later = desk.schedule({ words.execute(::better) }, 20, TimeUnit.SECONDS)
    }
    private fun calm() { if (silent.isNotEmpty()) { silent = ""; tell() } }
    private var later: java.util.concurrent.Future<*>? = null

    private companion object { const val ATONCE = 4; const val BLOCK = 12 }
}
