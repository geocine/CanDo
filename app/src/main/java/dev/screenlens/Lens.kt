package dev.screenlens

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.icu.text.Transliterator
import android.os.Handler
import android.os.Looper
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        if (getProcessName().endsWith(":brain")) return // the phone's AI has a process of its own and needs none of this
        // Statistics ML Kit kept for Google. They can no longer be sent (see the manifest), but old ones would wake the phone once a day.
        // The app has no background jobs of its own.
        deleteDatabase("com.google.android.datatransport.events")
        getSystemService(android.app.job.JobScheduler::class.java).cancelAll()
        Lens.init(this)
    }
}

/** A frozen screen. Lives in memory only and is never written to disk. */
class Shot(val bitmap: Bitmap, val app: String, val nodes: List<NodeBox>, val photo: Boolean = false, val picked: Boolean = false, val alone: Boolean = true) {
    /** How much lines climb or fall across the photo. */
    @Volatile var tilt = 0f
}

/** What the user is trying to do, so the next question does not have to repeat it. */
object Task {
    var goal = ""
    /** The conversation so far; it goes on over the screens of one task. */
    val turns = ArrayDeque<Turn>()
    private var touched = 0L

    val history: List<String> get() { expire(); return turns.takeLast(5).map { asked(it.question) + TextLogic.mask(it.answer).take(300) + it.write.joinToString("") { w -> " TYPE ${TextLogic.mask(w.zh).take(120)}" } } }
    /** How a question begins in [history]. Masked first, or a cut number is not recognised. */
    fun asked(question: String) = "Q ${TextLogic.mask(question).take(200)} A "

    fun remember(t: Turn) {
        if (turns.lastOrNull()?.question == t.question) turns.removeLastOrNull() // asked again, with a picture
        turns += t
        while (turns.size > 12) turns.removeFirst()
        touched = System.currentTimeMillis()
    }

    fun expire() { if (System.currentTimeMillis() - touched > 20 * 60_000 && turns.isNotEmpty()) clear() }
    fun clear() { goal = ""; turns.clear() }
}

/** A page with English on a picture of the screen. There is one at a time, and the bubble that opened it also puts it away. */
interface Frozen {
    fun away()
    /** The same picture, as a chat to answer. */
    fun toReply()
    /** The same picture, as it was without our English, on an order card. */
    fun toCard()
}

/** Our own full-screen pages. The bubble stays on them, to go from one to the next; only a card held up to somebody is [bare]. */
object Front {
    private var count = 0
    val showing get() = count > 0
    /** The translated screen that is in front, if one is. */
    var frozen: Frozen? = null
    var bare = false; set(v) { field = v; LensService.instance?.showBubble() }
    fun enter() { count++; Lens.brain.stay(); LensService.instance?.covered() }
    fun leave() { if (--count == 0) { LensService.instance?.uncovered(); Lens.brain.leave() } }
}

object Lens {
    lateinit var store: Store
    lateinit var llm: Llm
    lateinit var trip: Trip
    lateinit var brain: Brain
    lateinit var places: Places
    lateinit var tapes: Tapes
    lateinit var money: Money
    lateinit var home: Home
    lateinit var scribe: Scribe
    /** The network that tells speech from noise; see [Speech]. */
    val speech by lazy { app.assets.open("speech.bin").use { it.readBytes() } }
    private lateinit var app: Context
    private lateinit var glossary: Map<String, String>
    var pending: Shot? = null

    val work = Executors.newSingleThreadExecutor()
    val net = Executors.newSingleThreadExecutor()
    val grab = Executors.newSingleThreadExecutor() // copies screenshots, so a slow translation never delays one
    val main = Handler(Looper.getMainLooper())

    private val ocr by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }
    private val translator by lazy {
        Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.CHINESE).setTargetLanguage(TranslateLanguage.ENGLISH).build())
    }
    // The same download serves both directions.
    private val toChinese by lazy {
        Translation.getClient(TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH).setTargetLanguage(TranslateLanguage.CHINESE).build())
    }
    lateinit var phrases: List<Phrase>
        private set
    lateinit var bank: Bank
        private set
    /** Sentences somebody chose or wrote by hand: the reader's own first. */
    val known get() = bank.all + phrases
    @Volatile var modelReady = false
        private set
    private val memory = object : LinkedHashMap<String, String>(256, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>) = size > 2000
    }

    /** One word alone is ambiguous: the offline translator reads "pharmacy" as the science. */
    private lateinit var things: Map<String, String>

    fun init(ctx: Context) {
        app = ctx
        store = Store(ctx); bank = Bank(store); val net = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        brain = Brain(ctx); llm = Llm(store, net, brain); trip = Trip(ctx); places = Places(ctx) { trip.file }
        tapes = Tapes(ctx); money = Money(store); home = Home(store, net); scribe = Scribe(ctx)
        val began = System.currentTimeMillis()
        Thread { runCatching { tapes.mend(began) }; scribe.kick() }.start()
        runCatching { net.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() { override fun onAvailable(n: android.net.Network) { llm.changed(); scribe.kick() } }) }
        glossary = ctx.assets.open("glossary.tsv").bufferedReader().readLines()
            .mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        things = ctx.assets.open("things.tsv").bufferedReader().readLines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        phrases = ctx.assets.open("phrases.tsv").bufferedReader().readLines()
            .mapNotNull { l -> l.split('\t').takeIf { it.size == 3 }?.let { Phrase(it[0], it[1], it[2]) } }
    }

    // ---- reading -------------------------------------------------------------------------------

    /** Blocking; call on [work]. A scrolling screenshot is read in parts, or its text would be too small to recognise. */
    fun readAll(shot: Shot): List<Line> {
        val b = shot.bitmap
        if (b.height < 3400) return read(shot)
        val out = mutableListOf<Line>()
        for (band in TextLogic.bands(b.height, 2000, 160)) out += read(shot, band).filter { n -> whole(n, band, b.height) && out.none { TextLogic.overlaps(it, n) } }
        return TextLogic.readingOrder(out).mapIndexed { i, l -> l.copy(id = i + 1) }
    }

    /** Not cut by the edge of the part that was read. */
    fun whole(n: Line, band: IntRange, height: Int) = (n.top > band.first + 3 || band.first == 0) && (n.bottom < band.last - 3 || band.last >= height - 1)

    /** Blocking; call on [work]. With [band], reads only those pixel rows. */
    fun read(shot: Shot, band: IntRange? = null, zoom: Float = 1f, nodes: () -> List<NodeBox> = { shot.nodes }): List<Line> {
        val b = shot.bitmap
        val dy = band?.first ?: 0
        val part = if (band == null) b else Bitmap.createBitmap(b, 0, dy, b.width, band.last - band.first + 1).let {
            if (zoom == 1f) it else Bitmap.createScaledBitmap(it, (it.width * zoom).toInt(), (it.height * zoom).toInt(), true)
        }
        val text = Tasks.await(ocr.process(InputImage.fromBitmap(part, 0)), 15, TimeUnit.SECONDS)
        val angles = text.textBlocks.flatMap { it.lines }.filter { it.text.length >= 4 && kotlin.math.abs(it.angle) < 20 }.map { it.angle }.sorted()
        if (shot.photo && angles.isNotEmpty()) shot.tilt = kotlin.math.tan(Math.toRadians(angles[angles.size / 2].toDouble())).toFloat()
        val out = mutableListOf<Line>()
        for (line in text.textBlocks.flatMap { it.lines }) {
            if (line.confidence < if (zoom == 1f) 0.2f else 0.4f) continue // half-hidden text at a scroll edge reads as nonsense
            val h = line.boundingBox?.height() ?: continue
            if (!shot.photo && line.boundingBox!!.bottom / zoom + dy < b.height / 27) continue // the phone's own clock and signal icons
            val glyphs = line.elements.flatMap { e -> e.symbols }.mapNotNull { x -> x.boundingBox?.let { Glyph(x.text, (it.left / zoom).toInt(), (it.top / zoom).toInt() + dy, (it.right / zoom).toInt(), (it.bottom / zoom).toInt() + dy) } }
            for (g in TextLogic.split(glyphs, (h / zoom).toInt())) {
                val t = TextLogic.clean(g.first)
                if (t.isNotEmpty()) out += Line(out.size + 1, t, g.second.minOf { it.left }, g.second.minOf { it.top }, g.second.maxOf { it.right }, g.second.maxOf { it.bottom })
            }
        }
        return TextLogic.merge(out, if (band == null) nodes() else nodes().filter { (it.top + it.bottom) / 2 in band }, b.width, b.height) { drawn(b, it) }.onEach { it.background = sample(b, it) }
    }

    /** A second, magnified look in strips for small text the first one skipped. Returns everything, in reading order. */
    fun readAgain(shot: Shot, first: List<Line>): List<Line> {
        val b = shot.bitmap; val all = first.toMutableList()
        for (band in TextLogic.bands(b.height, minOf(b.height / 3 + 1, 1200), minOf(b.height, 3600) / 40)) {
            runCatching { read(shot, band, 1.7f) }.getOrDefault(emptyList()).filter { n ->
                TextLogic.hasHan(n.text) && !n.state.startsWith("icon") && all.none { TextLogic.overlaps(it, n) && !it.state.startsWith("icon") } &&
                    whole(n, band, b.height)
            }.let { all += it }
        }
        return if (all.size == first.size) first else TextLogic.readingOrder(all).mapIndexed { i, l -> l.copy(id = i + 1) }
    }

    /** True when the box holds something with contrast, so text hidden under a dialog is not "seen". */
    private fun drawn(b: Bitmap, n: NodeBox): Boolean {
        val l = n.left.coerceIn(0, b.width - 1); val t = n.top.coerceIn(0, b.height - 1)
        val w = minOf(n.right, b.width) - l; val h = minOf(n.bottom, b.height) - t
        if (w < 8 || h < 8) return false
        val y = t + h / 2
        val row = IntArray(w); var low = 1f; var high = 0f; var edges = 0
        for (dy in listOf(-h / 8, 0, h / 8)) {
            b.getPixels(row, 0, w, l, y + dy, w, 1)
            var last = Color.luminance(row[0])
            for (p in row) { val v = Color.luminance(p); low = minOf(low, v); high = maxOf(high, v); if (kotlin.math.abs(v - last) > .12f) edges++; last = v }
        }
        return high - low > .2f && edges >= n.label.length
    }

    /** Colour just outside the text box, so a label blends into the button it covers. */
    private fun sample(b: Bitmap, l: Line): Int {
        val px = (0..8).flatMap { i ->
            val x = l.left + (l.right - l.left) * i / 8
            listOf(x to l.top - 3, x to l.bottom + 3)
        }.filter { (x, y) -> x in 0 until b.width && y in 0 until b.height }.map { (x, y) -> b.getPixel(x, y) }
        if (px.isEmpty()) return Color.WHITE
        return px.sortedBy { Color.luminance(it) }[px.size / 2] or (0xFF shl 24)
    }

    fun decode(ctx: Context, uri: android.net.Uri): Bitmap? = runCatching {
        android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
            dec.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val (w, h) = TextLogic.fitPicture(info.size.width, info.size.height)
            if (w != info.size.width) dec.setTargetSize(w, h)
        }
    }.getOrNull()

    // ---- translating ---------------------------------------------------------------------------

    private val simplify by lazy { Transliterator.getInstance("Traditional-Simplified") } // OCR sometimes reads 规 as 規

    /** Gemini alone translates what is seen in [app], as the reader chose. Chats and mail are still never sent unasked, nor is the other half of a split screen. */
    fun geminiOnly(app: String, alone: Boolean) = store.geminiOnly && alone && !isPrivate(app)

    private fun lookup(text: String, cloud: Boolean = false): Pair<String, Source>? {
        val raw = synchronized(simplify) { simplify.transliterate(text) }
        fixed(raw)?.let { return it to Source.AI }
        glossary[raw]?.let { return it to Source.GLOSSARY }
        TextLogic.rule(raw)?.let { return it to Source.GLOSSARY }
        kept(raw)?.let { return it to Source.CACHE }
        if (!cloud) TextLogic.compound(raw, glossary)?.let { return it to Source.GLOSSARY } // put together from words, so it can sound odd
        val t = TextLogic.template(raw)
        if (t.numbers.isEmpty()) return null
        glossary[t.key]?.let { return TextLogic.fill(it, t.numbers) to Source.GLOSSARY }
        return kept(t.key)?.let { TextLogic.fill(it, t.numbers) to Source.CACHE }
    }

    /** Older versions did not check for a lost "not". Such a line is thrown away and asked again. */
    private fun kept(key: String, from: IntRange = Store.AI..Store.FIXED): String? = store.cached(key, from)?.let { if (TextLogic.sameNot(key, it)) it else { store.drop(key); null } }

    /** What the AI corrected comes before everything else, even our own word list. */
    private fun fixed(raw: String): String? {
        fun find(k: String) = synchronized(fixes) { fixes[k] } ?: kept(k, Store.FIXED..Store.FIXED)
        find(raw)?.let { return it }
        val t = TextLogic.template(raw)
        return if (t.numbers.isEmpty()) null else find(t.key)?.let { TextLogic.fill(it, t.numbers) }
    }
    private val fixes = HashMap<String, String>() // corrections that may not be written down, such as words in a chat

    /** The AI's better English for one line. It is used from now on, wherever the same text appears. True when it was good enough to take. */
    fun correct(line: Line, en: String, app: String, keep: Boolean): Boolean {
        val zh = synchronized(simplify) { simplify.transliterate(line.text) }; val better = en.trim()
        if (better.isEmpty() || better.length > 80 || TextLogic.hasHan(better) || better == line.english || !TextLogic.sameNot(zh, better) || !TextLogic.numbersKept(zh, better) || TextLogic.inventsNumbers(zh, better)) return false
        line.english = better; line.source = Source.AI
        val t = TextLogic.template(zh)
        val reusable = TextLogic.templatize(t.numbers, zh, better)
        val key = if (reusable != null) t.key else zh
        if (keep && mayKeep(app) && TextLogic.mayPersist(zh)) { synchronized(fixes) { fixes.remove(key); fixes.remove(zh) }; store.cache(key, reusable ?: better, Store.FIXED)
            if (key != zh && store.cached(zh, Store.FIXED..Store.FIXED) != null) store.cache(zh, better, Store.FIXED) } // an older correction of exactly this would win
        else synchronized(fixes) { fixes.remove(zh); fixes[key] = reusable ?: better; if (key != zh) fixes[zh] = better }
        LensService.instance?.renamed(line.text, better)
        return true
    }

    /** Better English from the phone's own AI. It counts as the phone's work: our word list and the AI on the internet still come before it. */
    private fun suggest(line: Line, en: String, app: String, keep: Boolean): Boolean {
        val zh = synchronized(simplify) { simplify.transliterate(line.text) }
        if (en.isEmpty() || en.length > 80 || en == line.english || lookup(zh) != null || !TextLogic.sameNot(zh, en) || !TextLogic.numbersKept(zh, en) || TextLogic.inventsNumbers(zh, en)) return false
        line.english = en; line.source = Source.DEVICE
        val t = TextLogic.template(zh); val reusable = TextLogic.templatize(t.numbers, zh, en)
        val key = if (reusable != null) t.key else zh
        synchronized(memory) { memory[key] = reusable ?: en }
        if (keep && mayKeep(app) && TextLogic.mayPersist(zh)) store.cache(key, reusable ?: en, Store.PHONE)
        LensService.instance?.renamed(line.text, en)
        return true
    }

    /** Everything kept from translating, on the phone's storage and in memory. */
    fun clearSaved() {
        store.clearCache(); llm.forget()
        synchronized(memory) { memory.clear() }; synchronized(fixes) { fixes.clear() }; synchronized(online) { online.clear() }
        synchronized(tried) { tried.clear() }; synchronized(useless) { useless.clear() }
        LensService.instance?.forget()
    }

    /** Free tiers only; [instant] skips the slower offline translator, and [cloud] leaves out all it ever made. Blocking; call on [work]. */
    fun translateLocal(lines: List<Line>, instant: Boolean = false, keep: Boolean = false, cloud: Boolean = false, progress: () -> Unit = {}, wanted: () -> Boolean = { true }) {
        val ready = !instant && !cloud && isModelReady()
        var last = System.nanoTime()
        for (l in lines) {
            if (l.source != Source.NONE) continue
            if (!wanted()) return // the screen has moved on
            if (!TextLogic.hasHan(l.text)) continue
            val whole = lookup(l.text, cloud) ?: if (cloud) answered(l.text) else null
            if (whole != null) { l.english = whole.first; l.source = whole.second; continue }
            val parts = TextLogic.segments(l.text).map { p ->
                piece(p, ready, keep, cloud)
            }
            if (parts.any { it == null }) continue // leave the Chinese rather than show half a line
            l.english = parts.joinToString("  ") { it!!.first }
            l.source = if (parts.any { it!!.second == Source.DEVICE }) Source.DEVICE else Source.CACHE
            if (System.nanoTime() - last > 350_000_000) { progress(); last = System.nanoTime() } // few steps: each one is a flicker
        }
    }

    private fun piece(p: String, ready: Boolean, keep: Boolean, cloud: Boolean): Pair<String, Source>? {
        if (!TextLogic.hasHan(p)) return p to Source.GLOSSARY
        lookup(p, cloud)?.let { return it }
        // 麻婆豆腐（微辣）: look up the name and the note separately.
        Regex("""^(.+?)[（(](.+)[）)]$""").find(p)?.let { m ->
            val a = lookup(m.groupValues[1], cloud); val b = lookup(m.groupValues[2], cloud)
            if (a != null && b != null) return "${a.first} (${b.first})" to Source.GLOSSARY
        }
        if (cloud) return answered(p)
        remembered(p)?.takeIf { !TextLogic.hasHan(it) }?.let { return it to Source.DEVICE }
        if (!ready) return null
        val whole = onDevice(p, keep)
        if (whole != null && !TextLogic.hasHan(whole.first)) return whole
        // The offline translator dropped a number or left Chinese in: go piece by piece and keep every number.
        val parts = TextLogic.pieces(whole?.first ?: TextLogic.countable(p))
        return parts.joinToString(" ") { x ->
            val t = x.trim()
            if (!TextLogic.hasHan(t)) t else (lookup(t) ?: onDevice(t, keep)?.takeIf { !TextLogic.hasHan(it.first) })?.first ?: synchronized(pinyin) { pinyin.transliterate(t) }
        }.replace(Regex("""\s+([%)）,.])"""), "$1").trim() to Source.DEVICE
    }

    private val pinyin by lazy { Transliterator.getInstance("Han-Latin; Latin-ASCII; Title") } // names, mostly

    /** What the AI on the internet said about text that may not be written down. Kept apart from [memory], where the phone's own work is. */
    private val online = object : LinkedHashMap<String, String>(256, .75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>) = size > 2000 }
    private fun answered(zh: String): Pair<String, Source>? {
        val t = TextLogic.template(zh)
        return synchronized(online) { online[zh] ?: online[t.key]?.let { TextLogic.fill(it, t.numbers) } }?.takeIf { it.startsWith(DOUBT) || TextLogic.numbersKept(zh, it) }?.let { it to Source.AI }
    }

    /** Made on this phone before, perhaps with other numbers: a clock or a price need not be translated at every tick. */
    private fun remembered(zh: String): String? {
        fun find(k: String) = synchronized(memory) { memory[k] } ?: store.cached(k, Store.PHONE..Store.PHONE)?.also { synchronized(memory) { memory[k] = it } }
        val t = TextLogic.template(zh)
        return find(zh) ?: if (t.numbers.isEmpty()) null else find(t.key)?.let { TextLogic.fill(it, t.numbers) }?.takeIf { TextLogic.numbersKept(zh, it) }
    }

    /** [keep]: may be written to the phone's storage, so it is there after a restart. */
    private fun onDevice(zh: String, keep: Boolean): Pair<String, Source>? {
        remembered(zh)?.let { return it to Source.DEVICE }
        val en = runCatching {
            TextLogic.tidy(Tasks.await(translator.translate(TextLogic.countable(zh)), 5, TimeUnit.SECONDS))
        }.getOrNull()?.takeIf { TextLogic.numbersKept(TextLogic.countable(zh), it) && !TextLogic.convertsNumbers(zh) } ?: return null
        val t = TextLogic.template(zh); val reusable = TextLogic.templatize(t.numbers, zh, en)
        val key = if (reusable != null) t.key else zh; val value = reusable ?: en
        synchronized(memory) { memory[key] = value }
        if (keep && TextLogic.mayPersist(zh)) store.cache(key, value, Store.PHONE)
        return en to Source.DEVICE
    }

    private fun run(t: com.google.mlkit.nl.translate.Translator, s: String) = Tasks.await(t.translate(s), 10, TimeUnit.SECONDS).trim()

    /** Speech, on the phone. True when it is a ready-made sentence. Blocking; call on [work]. */
    fun interpret(text: String, fromEnglish: Boolean, ready: List<Phrase> = known): Pair<String, Boolean> {
        TextLogic.phrase(text, ready)?.let { return (if (fromEnglish) it.zh else it.english) to true }
        if (!fromEnglish) return (glossary[TextLogic.clean(text).trimEnd('。', '？', '！', '.', '?', '!')] ?: TextLogic.tidy(run(translator, TextLogic.countable(text)))) to false
        return TextLogic.sentences(text).joinToString("") { s ->
            val thing = TextLogic.pricedThing(s)
            when {
                TextLogic.phrase(s, ready) != null -> TextLogic.phrase(s, ready)!!.zh
                thing != null -> run(toChinese, thing).trimEnd('。', '.', '？') + "多少钱？"
                else -> framed(s) ?: run(toChinese, s)
            }
        } to false
    }

    private fun framed(s: String): String? {
        val (zh, thing) = TextLogic.frame(s) ?: return null
        TextLogic.phrase(s.replace(Regex("(?i)\\b(?:the )?(?:bathroom|restroom|comfort room|washroom|cr)\\b"), "the toilet"), phrases)?.let { return it.zh }
        val x = things[thing.lowercase()] ?: run(toChinese, thing.replace(Regex("(?i)(?<!mobile )\\bphone\\b"), "mobile phone")).trim('。', '.', '？', '！', ' ')
        return if (x.isEmpty() || !TextLogic.hasHan(x) || !TextLogic.sameFigures(thing, x)) null else zh.replace("{}", x)
    }

    /** Pasted text, sentence by sentence, keeping its lines. What is already in the wanted language stays. Blocking; call on [work]. */
    fun passage(text: String, toChinese: Boolean, wanted: () -> Boolean = { true }): String = text.lines().joinToString("\n") { row ->
        TextLogic.split(row).joinToString(if (toChinese) "" else " ") { s ->
            if (!wanted()) "" else if (TextLogic.hasHan(s) == toChinese && TextLogic.isChinese(s) == toChinese || s.none { it.isLetter() }) s else interpret(s, toChinese).first
        }
    }

    /** What our Chinese says when read back, so the traveller can catch a mistake. */
    fun readBack(zh: String): String? = runCatching { TextLogic.tidy(run(translator, zh)) }.getOrNull()

    /** Everything [translateLocal] left in Chinese, by the AI on the internet. What gets no usable answer stays Chinese and is not sent again unasked. Blocking; call on [net]. */
    fun translateOnline(lines: List<Line>, app: String, keep: Boolean = true, page: List<Line> = lines, wanted: () -> Boolean = { true }): Reply? {
        var all: Reply? = null
        while (wanted()) {
            translateLocal(lines, cloud = true) // may have been answered since
            val left = lines.filter { l -> TextLogic.hasHan(l.text) && l.source == Source.NONE && synchronized(useless) { l.text !in useless } }
            val some = left.map { it.text }.distinct().take(80).toSet(); if (some.isEmpty()) break
            val part = left.filter { it.text in some }
            val r = improve(part, app, keep, mark = true, page = page) ?: break
            synchronized(useless) { if (useless.size > 5000) useless.clear(); part.filter { it.source == Source.NONE }.forEach { useless += it.text } }
            all = r.copy(tokens = r.tokens + (all?.tokens ?: 0))
        }
        return all
    }
    private val useless = HashSet<String>()
    /** Before a translation whose numbers or "not" may differ from the Chinese. */
    const val DOUBT = "⚠ "

    /** Sends only the lines the free tiers could not settle, once each. Blocking; call on [net]. */
    fun improve(lines: List<Line>, app: String, keep: Boolean = true, picked: Boolean = false, auto: Boolean = false, mark: Boolean = false, page: List<Line> = lines): Reply? {
        // Lines the reader picked are asked again whatever they say now, and the answer replaces what was saved.
        val todo = lines.filter { TextLogic.hasHan(it.text) && (picked || it.source == Source.DEVICE || it.source == Source.NONE) }
        // Unasked, each text is sent once at most, even if the answer could not be used.
        val texts = todo.map { it.text }.distinct().filter { !auto || synchronized(tried) { it !in tried } }.take(80)
        if (texts.isEmpty()) return null
        val short = picked && brain.usable && texts.size <= 6
        val (map, reply) = if (short && !llm.ready) llm.translateOnPhone(texts) else runCatching { llm.translate(texts, page, app) }.getOrElse { if (short) llm.translateOnPhone(texts) else throw it }
        if (reply.fromPhone) { for ((i, en) in map) todo.filter { it.text == texts[i] }.forEach { suggest(it, en, app, keep) }; return reply }
        synchronized(tried) { if (tried.size > 5000) tried.clear(); tried += texts }
        for ((i, en) in map) {
            val zh = texts[i]; if (en.trim() == "?") continue
            if (picked) { todo.filter { it.text == zh }.forEach { correct(it, en, app, keep) }; continue }
            if (!TextLogic.numbersKept(zh, en) || TextLogic.inventsNumbers(zh, en) || TextLogic.hasHan(en) || !TextLogic.sameNot(zh, en)) {
                // Nothing else will translate it, so it is shown with a sign that says: check this. It is never written down.
                if (mark && !TextLogic.hasHan(en)) { val e = DOUBT + en; synchronized(online) { online[zh] = e }; todo.filter { it.text == zh }.forEach { it.english = e; it.source = Source.AI }; LensService.instance?.renamed(zh, e) }
                continue
            }
            todo.filter { it.text == zh }.forEach { it.english = en; it.source = Source.AI }
            LensService.instance?.renamed(zh, en)
            val t = TextLogic.template(zh)
            val reusable = TextLogic.templatize(t.numbers, zh, en)
            if (!keep || !mayKeep(app) || !TextLogic.mayPersist(zh) || todo.any { it.text == zh && TextLogic.isPiece(it, page) }) { synchronized(memory) { memory[zh] = en }; synchronized(online) { if (reusable != null) online[t.key] = reusable else online[zh] = en }; continue }
            if (reusable != null) store.cache(t.key, reusable, Store.AI) else store.cache(zh, en, Store.AI)
        }
        return reply
    }

    private val tried = HashSet<String>()

    /** What people write to each other is never kept, except in trip memory. */
    private val CHATS = setOf("com.tencent.mm", "com.tencent.mobileqq", "com.tencent.wework", "com.alibaba.android.rimet",
        "com.whatsapp", "org.telegram.messenger", "com.google.android.apps.messaging", "com.samsung.android.messaging",
        "com.whatsapp.w4b", "jp.naver.line.android", "com.facebook.orca", "org.thoughtcrime.securesms", "com.discord", "com.kakao.talk", "com.viber.voip", "com.ss.android.lark")

    /** Shops and menus inside WeChat. They are pages like any other app's, not messages. */
    const val MINI = "com.tencent.mm:mini"

    fun isChat(app: String) = app in CHATS

    /** May saved translations hold words from here? An app we do not know could be a messenger. With trip memory on, the reader wants everything kept. */
    fun mayKeep(app: String) = store.trip || app in setOf("photo", "dev.screenlens") || Trip.known(app)

    /** The AI is never sent these unasked. */
    fun isPrivate(app: String) = app in CHATS || app in setOf("com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider", "com.netease.mail", "com.tencent.androidqqmail",
        "com.google.android.contacts", "com.samsung.android.app.contacts", "com.google.android.dialer", "com.samsung.android.dialer", "com.agilebits.onepassword", "com.onepassword.android", "com.x8bit.bitwarden",
        "com.samsung.android.app.notes", "com.google.android.keep", "com.instagram.android", "com.facebook.katana", "com.twitter.android")

    fun isModelReady(): Boolean {
        if (!modelReady) modelReady = runCatching {
            Tasks.await(RemoteModelManager.getInstance().isModelDownloaded(TranslateRemoteModel.Builder(TranslateLanguage.CHINESE).build()), 5, TimeUnit.SECONDS)
        }.getOrDefault(false)
        return modelReady
    }

    fun downloadModel(done: (String?) -> Unit) {
        translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener { modelReady = true; done(null) }
            .addOnFailureListener { done(it.message ?: "Download failed") }
    }

    // ---- pictures ------------------------------------------------------------------------------

    /** Crops, paints over anything that looks personal, and shrinks. The original is untouched. */
    fun picture(b: Bitmap, lines: List<Line>, area: Rect, maxSide: Int): Bitmap {
        val r = Rect(area).apply { if (!intersect(0, 0, b.width, b.height)) set(0, 0, b.width, b.height) }
        val k = minOf(1f, maxSide.toFloat() / maxOf(r.width(), r.height()))
        val out = Bitmap.createBitmap(maxOf(1, (r.width() * k).toInt()), maxOf(1, (r.height() * k).toInt()), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.scale(k, k); c.translate(-r.left.toFloat(), -r.top.toFloat())
        c.drawBitmap(b, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        val black = Paint().apply { color = Color.BLACK }
        lines.filter { TextLogic.isSensitive(it.text) }.forEach {
            c.drawRect(it.left - 4f, it.top - 4f, it.right + 4f, it.bottom + 4f, black)
        }
        return out
    }
}
