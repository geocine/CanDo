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
        // Statistics ML Kit kept for Google. They can no longer be sent (see the manifest), but old ones would wake the phone once a day.
        // The app has no background jobs of its own.
        deleteDatabase("com.google.android.datatransport.events")
        getSystemService(android.app.job.JobScheduler::class.java).cancelAll()
        Lens.init(this)
    }
}

/** A frozen screen. Lives in memory only and is never written to disk. */
class Shot(val bitmap: Bitmap, val app: String, val nodes: List<NodeBox>, val photo: Boolean = false, val picked: Boolean = false) {
    /** How much lines climb or fall across the photo. */
    @Volatile var tilt = 0f
}

/** What the user is trying to do, so the next question does not have to repeat it. */
object Task {
    var goal = ""
    private val steps = ArrayDeque<String>()
    private var touched = 0L

    val history: List<String> get() { expire(); return steps.toList() }

    fun remember(question: String, answer: String) {
        steps += "Q ${TextLogic.mask(question).take(80)} A ${TextLogic.mask(answer).take(160)}" // sent again with the next question; mask first, or a cut number is not recognised
        while (steps.size > 3) steps.removeFirst()
        touched = System.currentTimeMillis()
    }

    fun expire() { if (System.currentTimeMillis() - touched > 20 * 60_000 && steps.isNotEmpty()) clear() }
    fun clear() { goal = ""; steps.clear() }
}

/** Our own full-screen pages hide the bubble while any of them is showing. */
object Front {
    private var count = 0
    val showing get() = count > 0
    fun enter() { count++; LensService.instance?.showBubble(false) }
    fun leave() { if (--count == 0) LensService.instance?.showBubble(true) }
}

object Lens {
    lateinit var store: Store
    lateinit var llm: Llm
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
    @Volatile var modelReady = false
        private set
    private val memory = object : LinkedHashMap<String, String>(256, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>) = size > 2000
    }

    /** One word alone is ambiguous: the offline translator reads "pharmacy" as the science. */
    private lateinit var things: Map<String, String>

    fun init(ctx: Context) {
        store = Store(ctx); llm = Llm(store)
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
    private fun whole(n: Line, band: IntRange, height: Int) = (n.top > band.first + 3 || band.first == 0) && (n.bottom < band.last - 3 || band.last >= height - 1)

    /** Blocking; call on [work]. With [band], reads only those pixel rows. */
    fun read(shot: Shot, band: IntRange? = null, zoom: Float = 1f): List<Line> {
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
        return TextLogic.merge(out, if (band == null) shot.nodes else shot.nodes.filter { (it.top + it.bottom) / 2 in band }, b.width, b.height) { drawn(b, it) }.onEach { it.background = sample(b, it) }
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

    private fun lookup(text: String): Pair<String, Source>? {
        val raw = synchronized(simplify) { simplify.transliterate(text) }
        glossary[raw]?.let { return it to Source.GLOSSARY }
        TextLogic.rule(raw)?.let { return it to Source.GLOSSARY }
        store.cached(raw)?.let { return it to Source.CACHE }
        TextLogic.compound(raw, glossary)?.let { return it to Source.GLOSSARY }
        val t = TextLogic.template(raw)
        if (t.numbers.isEmpty()) return null
        glossary[t.key]?.let { return TextLogic.fill(it, t.numbers) to Source.GLOSSARY }
        return store.cached(t.key)?.let { TextLogic.fill(it, t.numbers) to Source.CACHE }
    }

    /** Free tiers only; [instant] skips the slower offline translator. Blocking; call on [work]. */
    fun translateLocal(lines: List<Line>, instant: Boolean = false, progress: () -> Unit = {}, wanted: () -> Boolean = { true }) {
        val ready = !instant && isModelReady()
        var fresh = 0
        for (l in lines) {
            if (l.source != Source.NONE) continue
            if (!wanted()) return // the screen has moved on
            if (!TextLogic.hasHan(l.text)) continue
            val whole = lookup(l.text)
            if (whole != null) { l.english = whole.first; l.source = whole.second; continue }
            val parts = TextLogic.segments(l.text).map { p ->
                piece(p, ready)
            }
            if (parts.any { it == null }) continue // leave the Chinese rather than show half a line
            l.english = parts.joinToString("  ") { it!!.first }
            l.source = if (parts.any { it!!.second == Source.DEVICE }) Source.DEVICE else Source.CACHE
            if (++fresh % 6 == 0) progress()
        }
    }

    private fun piece(p: String, ready: Boolean): Pair<String, Source>? {
        if (!TextLogic.hasHan(p)) return p to Source.GLOSSARY
        lookup(p)?.let { return it }
        // 麻婆豆腐（微辣）: look up the name and the note separately.
        Regex("""^(.+?)[（(](.+)[）)]$""").find(p)?.let { m ->
            val a = lookup(m.groupValues[1]); val b = lookup(m.groupValues[2])
            if (a != null && b != null) return "${a.first} (${b.first})" to Source.GLOSSARY
        }
        if (!ready) return null
        val whole = onDevice(p)
        if (whole != null && !TextLogic.hasHan(whole.first)) return whole
        // The offline translator dropped a number or left Chinese in: go piece by piece and keep every number.
        val parts = TextLogic.pieces(whole?.first ?: TextLogic.countable(p))
        return parts.joinToString(" ") { x ->
            val t = x.trim()
            if (!TextLogic.hasHan(t)) t else (lookup(t) ?: onDevice(t)?.takeIf { !TextLogic.hasHan(it.first) })?.first ?: synchronized(pinyin) { pinyin.transliterate(t) }
        }.replace(Regex("""\s+([%)）,.])"""), "$1").trim() to Source.DEVICE
    }

    private val pinyin by lazy { Transliterator.getInstance("Han-Latin; Latin-ASCII; Title") } // names, mostly

    private fun onDevice(zh: String): Pair<String, Source>? {
        val en = synchronized(memory) { memory[zh] } ?: runCatching {
            TextLogic.tidy(Tasks.await(translator.translate(TextLogic.countable(zh)), 5, TimeUnit.SECONDS))
        }.getOrNull()?.takeIf { TextLogic.numbersKept(TextLogic.countable(zh), it) && !TextLogic.convertsNumbers(zh) }?.also { synchronized(memory) { memory[zh] = it } }
        return en?.let { it to Source.DEVICE }
    }

    private fun run(t: com.google.mlkit.nl.translate.Translator, s: String) = Tasks.await(t.translate(s), 10, TimeUnit.SECONDS).trim()

    /** Speech, on the phone. True when it is a ready-made sentence. Blocking; call on [work]. */
    fun interpret(text: String, fromEnglish: Boolean): Pair<String, Boolean> {
        TextLogic.phrase(text, phrases)?.let { return (if (fromEnglish) it.zh else it.english) to true }
        if (!fromEnglish) return (glossary[TextLogic.clean(text).trimEnd('。', '？', '！', '.', '?', '!')] ?: TextLogic.tidy(run(translator, TextLogic.countable(text)))) to false
        return TextLogic.sentences(text).joinToString("") { s ->
            val thing = TextLogic.pricedThing(s)
            when {
                TextLogic.phrase(s, phrases) != null -> TextLogic.phrase(s, phrases)!!.zh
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

    /** Sends only the lines the free tiers could not settle, once each. Blocking; call on [net]. */
    fun improve(lines: List<Line>, app: String, keep: Boolean = true): Reply? {
        val todo = lines.filter { TextLogic.hasHan(it.text) && (it.source == Source.DEVICE || it.source == Source.NONE) }
        val texts = todo.map { it.text }.distinct().take(80)
        if (texts.isEmpty()) return null
        val (map, reply) = llm.translate(texts)
        for ((i, en) in map) {
            val zh = texts[i]
            if (!TextLogic.numbersKept(zh, en)) continue
            todo.filter { it.text == zh }.forEach { it.english = en; it.source = Source.AI }
            if (!keep || app in CHATS || !TextLogic.mayPersist(zh)) continue
            val t = TextLogic.template(zh)
            val reusable = TextLogic.templatize(t.numbers, zh, en)
            if (reusable != null) store.cache(t.key, reusable) else store.cache(zh, en)
        }
        return reply
    }

    /** What people write to each other is never kept. */
    private val CHATS = setOf("com.tencent.mm", "com.tencent.mobileqq", "com.tencent.wework", "com.alibaba.android.rimet",
        "com.whatsapp", "org.telegram.messenger", "com.google.android.apps.messaging", "com.samsung.android.messaging",
        "com.whatsapp.w4b", "jp.naver.line.android", "com.facebook.orca", "org.thoughtcrime.securesms", "com.discord", "com.kakao.talk", "com.viber.voip", "com.ss.android.lark")

    fun isChat(app: String) = app in CHATS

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
