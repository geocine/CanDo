package dev.screenlens

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Cuts speech into sentences by its pauses. Pure, so it can be tested. Times are in steps of [Speech.STEP] samples (32 ms).
 * The longer somebody talks, the shorter a pause is enough, so a translation never waits long.
 * [quick]: shorter pieces, for English over a video, where every second of waiting is one behind the picture.
 */
class Cuts(quick: Boolean = false) {
    private val soon = if (quick) 125 else 250; private val later = if (quick) 200 else 340; private val most = if (quick) 280 else MOST; private val pause = if (quick) 14 else 20
    data class Cut(val from: Int, val to: Int)
    private var at = -1; private var start = -1; private var spoke = 0; private var quiet = 0; private var free = 0; private var tail = false
    private val chances = ArrayList<Float>()
    val speaking get() = start >= 0

    fun hear(p: Float): Cut? {
        at++
        if (start < 0) {
            if (p > .5f) { start = maxOf(free, at - BEFORE); spoke = 1; tail = false; quiet = 0; chances.clear(); repeat(at - start) { chances += 0f }; chances += p }
            return null
        }
        chances += p
        if (p > .35f) { spoke++; quiet = 0 } else quiet++
        val long = at - start + 1
        if (quiet >= (if (long < soon) pause else if (long < later) 10 else 5)) return close(at - quiet + 1 + minOf(quiet, AFTER))
        if (long < most) return null
        // No pause at all: cut where it was quietest, and go on from there, so nothing is lost and nothing is said twice.
        val low = (long - 125 until long - 2).minBy { chances[it - 1] + chances[it] + chances[it + 1] }
        val cut = Cut(start, start + low)
        val rest = chances.subList(low, chances.size).toList()
        chances.clear(); chances += rest; start = cut.to; free = cut.to; spoke = rest.count { it > .35f }; tail = true
        return cut
    }

    /** The recording stopped. */
    fun end(): Cut? = if (start < 0) null else close(at + 1)

    private fun close(to: Int): Cut? {
        val cut = Cut(start, minOf(to, at + 1)).takeIf { spoke >= LEAST || tail && spoke > 0 } // the end of a word that was cut is short, but it counts
        start = -1; free = minOf(to, at + 1)
        return cut
    }

    companion object { const val BEFORE = 10; const val AFTER = 8; const val LEAST = 6; const val MOST = 470; const val MS = 32 }
}

/**
 * Brings quiet sound up for [Speech], which misses a voice across a noisy street otherwise: phones give raw sound at a very low level.
 * Only for telling speech from noise; what is saved stays as it came. Pure, so it can be tested.
 */
class Nearer {
    private var around = .003f // how loud it is here, quickly up and slowly down
    private val out = ShortArray(Speech.STEP)
    fun run(x: ShortArray): ShortArray {
        var s = 0f; for (v in x) { val a = v / 32768f; s += a * a }
        val now = kotlin.math.sqrt(s / x.size)
        around = if (now > around) around + (now - around) * .3f else maxOf(around * .997f, 1e-5f)
        val gain = (.06f / around).coerceIn(1f, MOST)
        for (i in x.indices) out[i] = (x[i] * gain).toInt().coerceIn(-32768, 32767).toShort()
        return out
    }
    companion object { const val MOST = 100f }
}

/** A microphone that works always gives some noise. True once after [LONG] steps of nothing at all. */
class Dead { private var n = 0
    fun hear(level: Float): Boolean { if (level > 2 / 32768f) n = 0 else n++; return n == LONG }
    fun again() { n = 0 }
    companion object { const val LONG = 60 } }

/** AAC frames one after another, each with its own header. Nothing at the end has to be written, so a dead battery costs the last moment at most. */
object Adts {
    const val FRAME = 1024
    private val rates = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000)

    fun header(size: Int, rate: Int): ByteArray {
        val all = size + 7; val r = rates.indexOf(rate)
        return byteArrayOf(0xFF.toByte(), 0xF1.toByte(), ((1 shl 6) or (r shl 2)).toByte(), ((1 shl 6) or (all shr 11)).toByte(), (all shr 3).toByte(), (((all and 7) shl 5) or 0x1F).toByte(), 0xFC.toByte())
    }

    /** The length of the frame starting here, or 0 when there is none. */
    fun size(b: ByteArray, at: Int = 0): Int {
        if (at + 7 > b.size || b[at] != 0xFF.toByte() || b[at + 1].toInt() and 0xF0 != 0xF0) return 0
        return ((b[at + 3].toInt() and 3) shl 11) or ((b[at + 4].toInt() and 0xFF) shl 3) or ((b[at + 5].toInt() and 0xFF) shr 5)
    }

    /** Where every frame of a file starts. Can be asked again while the file grows. */
    class Index(private val file: File, private val rate: Int) {
        private val starts = ArrayList<Int>(); private var end = 0
        val ms get() = starts.size * FRAME * 1000L / rate

        @Synchronized fun refresh(): Index {
            if (file.length() <= end) return this
            RandomAccessFile(file, "r").use { f ->
                val total = f.length().toInt(); val block = ByteArray(1 shl 16)
                while (end + 7 <= total) {
                    f.seek(end.toLong()); val n = f.read(block); var p = 0
                    while (p + 7 <= n) {
                        val s = size(block, p)
                        if (s < 8 || end + s > total) return this // not all of it is written yet
                        starts += end; end += s; p += s
                    }
                    if (p == 0) return this
                }
            }
            return this
        }

        /** The frames from [a] to [b] ms, which can be played and read like a file of their own. */
        @Synchronized fun slice(a: Long, b: Long): ByteArray {
            refresh()
            if (starts.isEmpty()) return ByteArray(0)
            // An encoder gives everything back two frames late.
            val i = (a * rate / 1000 / FRAME + 2).toInt().coerceIn(0, starts.size); val j = ((b * rate / 1000 + FRAME - 1) / FRAME + 2).toInt().coerceIn(i, starts.size)
            val from = if (i == starts.size) end else starts[i]; val to = if (j == starts.size) end else starts[j]
            return ByteArray(to - from).also { d -> RandomAccessFile(file, "r").use { it.seek(from.toLong()); it.readFully(d) } }
        }
    }
}

/** Sound into AAC, straight into a file. One thread only. */
class Aac(file: File, private val rate: Int, bits: Int, private val desk: java.util.concurrent.Executor) {
    private val out = FileOutputStream(file, true)
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { try {
        configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC); setInteger(MediaFormat.KEY_BIT_RATE, bits); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 shl 14)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        start()
    } catch (e: Exception) { release(); out.close(); throw e } }
    private val info = MediaCodec.BufferInfo()
    private var fed = 0L
    private var safe = 0L

    fun feed(pcm: ShortArray, n: Int) {
        var at = 0
        while (at < n) {
            val i = codec.dequeueInputBuffer(10_000)
            if (i >= 0) {
                val b = codec.getInputBuffer(i)!!; b.clear(); val k = minOf(n - at, b.remaining() / 2)
                b.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().put(pcm, at, k)
                codec.queueInputBuffer(i, 0, k * 2, fed * 1_000_000 / rate, 0); fed += k; at += k
            }
            drain(0)
        }
    }

    private fun drain(wait: Long): Boolean {
        while (true) {
            val o = codec.dequeueOutputBuffer(info, wait)
            if (o == MediaCodec.INFO_TRY_AGAIN_LATER) return false
            if (o < 0) continue
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val d = ByteArray(info.size + 7); Adts.header(info.size, rate).copyInto(d)
                codec.getOutputBuffer(o)!!.apply { position(info.offset); get(d, 7, info.size) }
                out.write(d) // in one piece, so a frame is there or it is not
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - safe > 5_000) { safe = now; desk.execute { runCatching { out.fd.sync() } } } // even an empty battery takes only the last seconds
            }
            codec.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
        }
    }

    fun close() {
        runCatching {
            val i = codec.dequeueInputBuffer(200_000)
            if (i >= 0) { codec.queueInputBuffer(i, 0, 0, fed * 1_000_000 / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM); var n = 0; while (!drain(20_000) && n++ < 50) Unit }
        }
        runCatching { codec.stop() }; codec.release()
        runCatching { out.fd.sync() }; out.close()
    }
}

/** One recording. [open] while it is being made. [want]: it should be turned into text. */
data class Tape(val id: Long, val at: Long, val name: String, val ms: Long, val open: Boolean, val want: Boolean, val gist: String = "")

/** One sentence of a recording: from [a] to [b] ms. */
data class Bit(val id: Long, val tape: Long, val a: Long, val b: Long, val state: Int, val text: String, val en: String, val lang: String, val by: Int, val ai: Boolean, val doubt: String) {
    val chinese get() = TextLogic.hasHan(text)
    companion object { const val WAITING = 0; const val HEARD = 1; const val EMPTY = 2; const val HOME = 1; const val PHONE = 2 }
}

/** All recordings, in the app's private storage. Two sound files each: [sound] for listening, [small] for the speech model. */
class Tapes(private val ctx: Context) {
    private val db = object : SQLiteOpenHelper(ctx, "tapes.db", null, 1) {
        // Written through at once: a recording nobody remembers is a lost one, also when the power goes.
        init { setOpenParams(SQLiteDatabase.OpenParams.Builder().addOpenFlags(SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).setSynchronousMode("FULL").build()) }
        override fun onCreate(d: SQLiteDatabase) {
            d.execSQL("CREATE TABLE tape(id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, name TEXT NOT NULL, ms INTEGER NOT NULL DEFAULT 0, open INTEGER NOT NULL DEFAULT 1, want INTEGER NOT NULL DEFAULT 0, gist TEXT NOT NULL DEFAULT '')")
            d.execSQL("CREATE TABLE bit(id INTEGER PRIMARY KEY AUTOINCREMENT, tape INTEGER NOT NULL, a INTEGER NOT NULL, b INTEGER NOT NULL, state INTEGER NOT NULL DEFAULT 0, text TEXT NOT NULL DEFAULT '', en TEXT NOT NULL DEFAULT '', lang TEXT NOT NULL DEFAULT '', heardby INTEGER NOT NULL DEFAULT 0, ai INTEGER NOT NULL DEFAULT 0, doubt TEXT NOT NULL DEFAULT '')")
            d.execSQL("CREATE INDEX of ON bit(tape, a)")
        }
        override fun onUpgrade(d: SQLiteDatabase, a: Int, b: Int) = Unit
    }
    private val home = File(ctx.filesDir, "tapes").apply { mkdirs() }
    private val indexes = java.util.concurrent.ConcurrentHashMap<Long, Adts.Index>()

    fun folder(id: Long) = File(home, "$id")
    fun raw(id: Long) = File(folder(id), "sound.aac")
    fun small(id: Long) = File(folder(id), "small.aac")
    /** What to play: complete, with exact times. Made from [raw] when the recording is over. */
    fun sound(id: Long) = File(folder(id), "sound.m4a")
    /** [raw] can be played too, for when there was no room to make the other. */
    fun playable(id: Long) = sound(id).takeIf { it.exists() } ?: raw(id)
    fun index(id: Long) = indexes.getOrPut(id) { Adts.Index(small(id), 16_000) }

    fun start(name: String): Long {
        val id = db.writableDatabase.insertOrThrow("tape", null, ContentValues().apply { put("at", System.currentTimeMillis()); put("name", name) })
        folder(id).run { deleteRecursively(); mkdirs() }
        return id
    }
    fun add(tape: Long, a: Long, b: Long) { db.writableDatabase.insertOrThrow("bit", null, ContentValues().apply { put("tape", tape); put("a", a); put("b", b) }) }

    private fun set(table: String, id: Long, fill: ContentValues.() -> Unit) = db.writableDatabase.update(table, ContentValues().apply(fill), "id=?", arrayOf("$id"))
    fun want(id: Long, on: Boolean) = set("tape", id) { put("want", on) }
    fun rename(id: Long, name: String) = set("tape", id) { put("name", name.trim().take(80)) }
    fun gist(id: Long, s: String) = set("tape", id) { put("gist", s) }

    /** The recording is over, or the app was closed in the middle of one: what is on disk counts. Blocking. */
    fun finish(id: Long) { if (close(id)) set("tape", id) { put("open", 0) } }
    /** Makes the sound file whole. False when there was nothing in it. */
    private fun close(id: Long): Boolean {
        if (raw(id).exists() && ctx.filesDir.usableSpace > raw(id).length() * 11 / 10) runCatching { wrap(raw(id), sound(id)) }.onSuccess { raw(id).delete() }.onFailure { sound(id).delete() }
        val ms = index(id).refresh().ms
        if (ms < 300 && !sound(id).exists() && raw(id).length() < 4_000) { delete(id); return false }
        set("tape", id) { put("ms", ms) }
        return true
    }

    /** Recordings that were cut off by a crash or an empty battery. */
    fun mend(before: Long) = all().filter { (it.open || raw(it.id).exists()) && it.at < before }.forEach { t ->
        if (!close(t.id) || !t.open) return@forEach
        val noted = bits(t.id).maxOfOrNull { it.b } ?: 0
        runCatching { Import.rest(t.id, noted) }
        set("tape", t.id) { put("open", 0) }
    }

    fun all(): List<Tape> = tapes("ORDER BY id DESC")
    fun tape(id: Long) = tapes("WHERE id=$id").firstOrNull()
    private fun tapes(where: String) = db.readableDatabase.rawQuery("SELECT id,at,name,ms,open,want,gist FROM tape $where", null).use { c -> buildList { while (c.moveToNext()) add(Tape(c.getLong(0), c.getLong(1), c.getString(2), c.getLong(3), c.getInt(4) == 1, c.getInt(5) == 1, c.getString(6))) } }

    fun bits(tape: Long) = read("WHERE tape=$tape ORDER BY a")
    /** The newest sentences there is English for, oldest first. */
    fun newest(tape: Long, most: Int) = read("WHERE tape=$tape AND state=${Bit.HEARD} AND en<>'' ORDER BY a DESC LIMIT $most").reversed()
    fun bit(id: Long) = read("WHERE id=$id").firstOrNull()
    /** Next to turn into text: the recording being made first, then the newest. */
    fun waiting(most: Int) = read("WHERE state=${Bit.WAITING} AND tape IN (SELECT id FROM tape WHERE want=1) ORDER BY tape DESC, a LIMIT $most")
    fun count(tape: Long, state: Int) = db.readableDatabase.rawQuery("SELECT COUNT(*) FROM bit WHERE tape=$tape AND state=$state", null).use { it.moveToFirst(); it.getInt(0) }
    /** In words, but not translated yet: at all, or not by the AI, which comes second, or [first] when it is the only one. */
    fun untranslated(most: Int, ai: Boolean, first: Boolean = false) = read("WHERE state=${Bit.HEARD} AND tape IN (SELECT id FROM tape WHERE want=1) AND " + (if (first) "ai=0" else if (ai) "ai=0 AND en<>''" else "en=''") + " AND doubt<>'${TapeLogic.UNCLEAR}'" + " ORDER BY tape DESC, a LIMIT $most")
    fun before(b: Bit, most: Int) = read("WHERE tape=${b.tape} AND a<${b.a} AND state=${Bit.HEARD} ORDER BY a DESC LIMIT $most").reversed()
    private fun read(where: String) = db.readableDatabase.rawQuery("SELECT id,tape,a,b,state,text,en,lang,heardby,ai,doubt FROM bit $where", null).use { c ->
        buildList { while (c.moveToNext()) add(Bit(c.getLong(0), c.getLong(1), c.getLong(2), c.getLong(3), c.getInt(4), c.getString(5), c.getString(6), c.getString(7), c.getInt(8), c.getInt(9) != 0, c.getString(10))) }
    }

    fun heard(id: Long, text: String, lang: String, by: Int, doubt: String) = set("bit", id) { put("state", if (text.isEmpty()) Bit.EMPTY else Bit.HEARD); put("text", text); put("lang", lang); put("heardby", by); put("doubt", doubt); put("en", ""); put("ai", 0) }
    /** Only while the words are still the ones that were translated. */
    fun translated(b: Bit, en: String, ai: Int) { db.writableDatabase.update("bit", ContentValues().apply { put("en", en); put("ai", ai) }, "id=? AND text=?", arrayOf("${b.id}", b.text)) }
    /** Listen again with the better model at home, to what the phone heard itself or was unsure about. */
    fun again(tape: Long) = db.writableDatabase.execSQL("UPDATE bit SET state=${Bit.WAITING} WHERE tape=$tape AND (heardby=${Bit.PHONE} OR state=${Bit.EMPTY} AND heardby=${Bit.PHONE})")

    /** Looks for speech in a finished recording where none was found. How many sentences there are now. Blocking. */
    fun search(id: Long): Int { db.writableDatabase.delete("bit", "tape=? AND text='' AND state<>${Bit.WAITING}", arrayOf("$id")); if (bits(id).isEmpty()) Import.rest(id, 0); return bits(id).size }
    fun delete(id: Long) {
        db.writableDatabase.run { beginTransaction(); try { delete("bit", "tape=?", arrayOf("$id")); delete("tape", "id=?", arrayOf("$id")); setTransactionSuccessful() } finally { endTransaction() } }
        indexes.remove(id); folder(id).deleteRecursively()
    }
    /** How many, and their size in bytes. */
    fun size(): Pair<Int, Long> = all().size to home.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
    fun space(id: Long) = folder(id).walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** From frames in a row to a normal file. The sound itself is not touched. */
    private fun wrap(from: File, to: File) {
        val x = MediaExtractor(); val part = File(to.path + ".part")
        try {
            x.setDataSource(from.path); x.selectTrack(0)
            val m = MediaMuxer(part.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val t = m.addTrack(x.getTrackFormat(0)); m.start()
                val b = ByteBuffer.allocate(1 shl 14); val info = MediaCodec.BufferInfo(); var n = 0L
                while (true) {
                    val s = x.readSampleData(b, 0); if (s < 0) break
                    info.set(0, s, n++ * Adts.FRAME * 1_000_000 / RATE, MediaCodec.BUFFER_FLAG_KEY_FRAME); m.writeSampleData(t, b, info); x.advance()
                }
                check(n > 0); m.stop()
            } finally { m.release() }
            check(part.renameTo(to))
        } finally { x.release(); part.delete() }
    }

    companion object { const val RATE = 48_000 }
}
