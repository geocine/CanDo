package dev.screenlens

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.os.PowerManager
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Makes a recording. It goes on with the screen off and needs nothing else to work: no internet, no home PC, no AI.
 * It hears the microphone, or what this phone is playing, as far as the app that plays it allows that.
 * The sound is saved as it came; nothing here cleans it, because that cannot be undone.
 */
class TapeService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            STOP -> if (now != null) stop() else stopSelf(startId)
            PAUSE -> if (now != null) { paused = !paused; show(); tell() } else stopSelf(startId)
            else -> if (now == null) begin(i?.getBooleanExtra("live", false) == true, @Suppress("DEPRECATION") i?.getParcelableExtra<Intent>("consent"))
        }
        return START_NOT_STICKY
    }

    /** [consent]: what Android gave when the reader allowed the sound of this phone. Without it, the microphone. */
    private fun begin(live: Boolean, consent: Intent?) {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("tape", "Recording", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        trouble = ""; paused = false; over = false; far = false; ms = 0; level = 0f; inside = consent != null
        var source: MediaProjection? = null
        try {
            if (consent == null) startForeground(1, notice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else {
                startForeground(1, notice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) // before the next line, or Android refuses it
                source = getSystemService(MediaProjectionManager::class.java).getMediaProjection(android.app.Activity.RESULT_OK, consent)!!
                source.registerCallback(object : MediaProjection.Callback() { override fun onStop() { if (now != null && !over) { trouble = "Android stopped sharing the sound. What was recorded is saved."; over = true } } }, Lens.main)
            }
        } catch (e: Exception) { runCatching { source?.stop() }; trouble = if (consent == null) "Android did not allow the microphone. Open this page and try again." else "Android did not allow the phone’s sound. Try again."; tell(); quit(); return }
        val id = Lens.tapes.start((if (inside) "Phone sound at " else "Recording at ") + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")))
        if (live) Lens.tapes.want(id, true)
        now = id
        Thread({ run(id, source, live) }, "tape").start()
        tell()
    }

    /** The ways to open the microphone. First flat sound at a known level and without noise removal: what speech models are trained on. The others are for phones that give nothing that way. */
    private val ways = listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.CAMCORDER)
    @Suppress("MissingPermission")
    private fun open(way: Int, room: Int) = AudioRecord(way, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, room)

    @Suppress("MissingPermission") // asked for in begin
    private fun run(id: Long, source: MediaProjection?, live: Boolean) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cando:tape").apply { setReferenceCounted(false); acquire(12 * 3_600_000L) }
        val audio = getSystemService(AudioManager::class.java)
        var mic: AudioRecord? = null; var chain: Chain? = null
        var way = 0; var silenced = false; val dead = Dead(); var mute = false; var since = 0
        val watch = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(c: MutableList<AudioRecordingConfiguration>) { silenced = c.any { it.clientAudioSessionId == mic?.audioSessionId && it.isClientSilenced }; say(if (silenced) "Android keeps the microphone silent: another app is using it, or microphone access is off in quick settings." else "") }
        }
        try {
            val room = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE * 2) // a second, for when the phone is busy
            mic = if (source == null) open(ways[0], room)
            else AudioRecord.Builder().setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()).setBufferSizeInBytes(room)
                .setAudioPlaybackCaptureConfig(AudioPlaybackCaptureConfiguration.Builder(source).addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).excludeUid(applicationInfo.uid).build()).build()
            check(mic.state == AudioRecord.STATE_INITIALIZED)
            chain = Chain(id, quick = live); val pcm = ShortArray(Chain.BLOCK); val hush = TapeLogic.Hush(); var closed = false
            if (source == null) audio.registerAudioRecordingCallback(watch, Lens.main)
            mic.startRecording(); check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            var step = 0
            while (!over) {
                val ear = mic!!
                if (paused) { if (ear.recordingState == AudioRecord.RECORDSTATE_RECORDING) { ear.stop(); lock.release() }; level = 0f; speaking = false; Thread.sleep(80); continue }
                if (ear.recordingState != AudioRecord.RECORDSTATE_RECORDING) { lock.acquire(12 * 3_600_000L); ear.startRecording() }
                var n = 0
                while (n < pcm.size) { val r = ear.read(pcm, n, pcm.size - n); check(r > 0); n += r }
                chain.feed(pcm); level = chain.level; speaking = chain.speaking
                if (source != null) { val c = hush.hear(chain.level) { audio.isMusicActive }; if (c != closed) { closed = c; say(if (c) SHUT else "") } }
                else if (mute && chain.level > 2 / 32768f) { mute = false; dead.again(); say("") }
                else if (dead.hear(chain.level) && !silenced) {
                    if (++way < ways.size) {
                        android.util.Log.i("CanDo", "microphone gives nothing, way $way")
                        val other = runCatching { open(ways[way], room).also { check(it.state == AudioRecord.STATE_INITIALIZED) } }.getOrNull()
                        if (other != null) { runCatching { ear.stop() }; ear.release(); mic = other; other.startRecording(); check(other.recordingState == AudioRecord.RECORDSTATE_RECORDING) }
                        dead.again()
                    } else { mute = true; say(MUTE) }
                }
                since = if (speaking) 0 else since + 1
                if ((since >= FAR) != far) { far = !far; Lens.main.post { tell() } }
                step++; ms = step * Cuts.MS.toLong()
                if (step % 300 == 0) { // about every ten seconds
                    if (filesDir.usableSpace < 200_000_000) { say("The phone is nearly full, so the recording was stopped and saved."); break }
                    if (ms > MOST) { say("Stopped and saved after 6 hours."); break }
                }
            }
        } catch (e: Exception) {
            if (trouble.isEmpty()) trouble = if (ms == 0L && source != null) "The phone’s sound could not be recorded. Try again, or use the microphone." else if (ms == 0L) "The microphone could not be used. Close other apps that record." else "The recording stopped early. What was recorded is saved."
        } finally {
            if (source == null) audio.unregisterAudioRecordingCallback(watch)
            runCatching { mic?.stop() }; mic?.release(); over = true; runCatching { source?.stop() }
            runCatching { chain?.close() } // also after a failure: what was being said is still a sentence
            speaking = false; level = 0f
            runCatching { Lens.tapes.finish(id) }
            Lens.scribe.kick(); runCatching { if (lock.isHeld) lock.release() }
            Lens.main.post { last = id; now = null; tell(); quit() } // together, so the end of this one cannot end the next
        }
    }

    private fun say(s: String) { trouble = s; Lens.main.post { tell() } }
    private fun quit() { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    override fun onDestroy() { over = true; super.onDestroy() }

    private fun show() = getSystemService(NotificationManager::class.java).notify(1, notice())
    private fun notice(): Notification {
        fun act(a: String, n: Int) = PendingIntent.getService(this, n, Intent(this, TapeService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "tape").setSmallIcon(if (inside) R.drawable.ic_sound else R.drawable.ic_mic).setContentTitle(if (paused) "Recording paused" else if (inside) "Recording this phone’s sound" else "Recording").setContentText("Touch to open CanDo")
            .setOngoing(true).setUsesChronometer(!paused).setWhen(System.currentTimeMillis() - ms).setCategory(Notification.CATEGORY_SERVICE).setColor(Ui.CORAL)
            .apply { if (android.os.Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, RecordActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, if (paused) "Go on" else "Pause", act(PAUSE, 1)).build())
            .addAction(Notification.Action.Builder(null, "Stop and save", act(STOP, 2)).build()).build()
    }

    companion object {
        const val RATE = Tapes.RATE; const val STOP = "stop"; const val PAUSE = "pause"; private const val MOST = 6 * 3_600_000L
        /** The recording being made, if any. */
        @Volatile var now: Long? = null; private set
        @Volatile var last: Long? = null; private set
        @Volatile var ms = 0L; private set
        @Volatile var level = 0f; private set
        @Volatile var speaking = false; private set
        @Volatile var paused = false; private set
        /** It hears this phone, not the microphone. */
        @Volatile var inside = false; private set
        @Volatile var trouble = ""
        /** Sound, but nobody speaking for some time: perhaps too far away. */
        @Volatile var far = false; private set
        private const val FAR = 625 // 20 seconds
        const val MUTE = "The microphone gives only silence. Check that microphone access is on in Android’s quick settings, and that no call is running."
        const val SHUT = "Only silence comes through. The video is muted, or this app does not let its sound be recorded. Then try the microphone, with the speaker on."
        @Volatile private var over = false
        val watchers = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
        private fun tell() = watchers.forEach { it() }

        /** Only from a page that is showing: Android allows the microphone to nobody else. */
        fun start(c: Context, live: Boolean, consent: Intent? = null) = c.startForegroundService(Intent(c, TapeService::class.java).putExtra("live", live).putExtra("consent", consent))
        fun pause(c: Context) { if (now != null) c.startService(Intent(c, TapeService::class.java).setAction(PAUSE)) }
        fun stop() { over = true }
    }
}

/** Everything that happens to sound on its way into a recording. */
class Chain(private val id: Long, quick: Boolean = false) {
    private val desk = java.util.concurrent.Executors.newSingleThreadExecutor() // writing to disk can take a moment, and the microphone does not wait
    private val big = Aac(Lens.tapes.raw(id), Tapes.RATE, 96_000, desk); private val small = try { Aac(Lens.tapes.small(id), Tapes.RATE / 3, 32_000, desk) } catch (e: Exception) { big.close(); throw e }
    private val ear = runCatching { Speech(Lens.speech) }.getOrNull() // the sound is saved with or without it
    private val near = Nearer(); private val cuts = Cuts(quick); private val third = Third(); private val low = ShortArray(Speech.STEP)
    var level = 0f; private set
    var speaking = false; private set

    /** [BLOCK] samples at 48 kHz. */
    fun feed(pcm: ShortArray) {
        big.feed(pcm, pcm.size)
        third.run(pcm, low); small.feed(low, low.size)
        val p = ear?.hear(near.run(low)) ?: if (level > .02f) 1f else 0f; cut(cuts.hear(p))
        var loud = 0; for (v in low) loud = maxOf(loud, kotlin.math.abs(v.toInt()))
        level = loud / 32768f; speaking = p > .5f || cuts.speaking
    }
    /** The files are finished before the last sentence is handed on: an encoder holds back the last moment. */
    fun close() { val c = runCatching { cuts.end() }.getOrNull(); runCatching { big.close() }; runCatching { small.close() }; cut(c); desk.shutdown(); desk.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS) }
    private fun cut(c: Cuts.Cut?) { if (c != null) desk.execute { runCatching { Lens.tapes.add(id, c.from * Cuts.MS.toLong(), c.to * Cuts.MS.toLong()) }; Lens.scribe.kick() } }

    companion object { const val BLOCK = Speech.STEP * 3 }
}

/** Turns a sound file or the sound of a video into a recording: a voice message somebody sent, for example. */
object Import {
    /** Blocking. The new recording's id. */
    fun run(c: Context, uri: android.net.Uri, name: String, progress: (Int) -> Unit): Long {
        var chain: Chain? = null; var id: Long? = null
        try {
            read({ it.setDataSource(c, uri, null) }, Tapes.RATE, Chain.BLOCK, progress) { (chain ?: Chain(Lens.tapes.start(name).also { n -> id = n }).also { n -> chain = n }).feed(it) }
            val made = chain ?: throw java.io.IOException("no sound")
            val quiet = ShortArray(Chain.BLOCK); repeat(25) { made.feed(quiet) } // the last word needs some quiet after it
            chain = null; made.close()
            Lens.tapes.finish(id!!)
            return id!!
        } catch (e: Exception) { chain?.close(); id?.let { Lens.tapes.delete(it) }; throw e }
    }

    /** Finds the sentences in the part of a recording that was cut off before they were noted. The quiet between them stays quiet: a model asked about silence makes something up. */
    fun rest(id: Long, from: Long) {
        val part = java.io.File.createTempFile("rest", ".aac")
        try {
            part.writeBytes(Lens.tapes.index(id).run { slice(from, refresh().ms + 1000) })
            if (part.length() == 0L) return
            val ear = Speech(Lens.speech); val near = Nearer(); val cuts = Cuts()
            fun add(c: Cuts.Cut?) { if (c != null) Lens.tapes.add(id, from + c.from * Cuts.MS, from + c.to * Cuts.MS) }
            read({ it.setDataSource(part.path) }, Tapes.RATE / 3, Speech.STEP, {}) { add(cuts.hear(ear.hear(near.run(it)))) }
            add(cuts.end())
        } finally { part.delete() }
    }

    /** Any sound as one channel at [rate], in blocks of [size]. The last one is filled up with quiet. */
    private fun read(open: (android.media.MediaExtractor) -> Unit, rate: Int, size: Int, progress: (Int) -> Unit, out: (ShortArray) -> Unit) {
        val x = android.media.MediaExtractor(); var codec: android.media.MediaCodec? = null
        try {
            open(x)
            val t = (0 until x.trackCount).firstOrNull { x.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)!!.startsWith("audio/") } ?: throw java.io.IOException("no sound")
            x.selectTrack(t); val f = x.getTrackFormat(t); val whole = runCatching { f.getLong(android.media.MediaFormat.KEY_DURATION) }.getOrDefault(0L)
            codec = android.media.MediaCodec.createDecoderByType(f.getString(android.media.MediaFormat.KEY_MIME)!!); codec.configure(f, null, null, 0); codec.start()
            val info = android.media.MediaCodec.BufferInfo(); val block = ShortArray(size); var n = 0; var ended = false
            var his = f.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE); var many = f.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)
            var at = 0.0; var last = 0f // where the next sample falls between two of the file's
            while (true) {
                if (!ended) { val i = codec.dequeueInputBuffer(5_000); if (i >= 0) { val s = x.readSampleData(codec.getInputBuffer(i)!!, 0); ended = s < 0
                    codec.queueInputBuffer(i, 0, maxOf(s, 0), maxOf(x.sampleTime, 0), if (ended) android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0); if (!ended) x.advance() } }
                val o = codec.dequeueOutputBuffer(info, 5_000)
                if (o == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { codec.outputFormat.let { his = it.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE); many = it.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT) }; continue }
                if (o < 0) continue
                val pcm = codec.getOutputBuffer(o)!!.apply { position(info.offset); limit(info.offset + info.size) }.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                val step = his / rate.toDouble()
                while (pcm.remaining() >= many) {
                    var sum = 0f; repeat(many) { sum += pcm.get() }; val now = sum / many
                    while (at < 1) { block[n++] = (last + (now - last) * at).toInt().coerceIn(-32768, 32767).toShort(); at += step; if (n == block.size) { out(block); n = 0 } }
                    at -= 1; last = now
                }
                codec.releaseOutputBuffer(o, false)
                if (whole > 0) progress((info.presentationTimeUs * 100 / whole).toInt().coerceIn(0, 100))
                if (info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            if (n > 0) { block.fill(0, n); out(block) }
        } finally { runCatching { codec?.stop() }; codec?.release(); x.release() }
    }
}

/** 48 kHz to 16 kHz: a low-pass filter, or the hiss above 8 kHz would fold down into the speech, then every third sample. */
class Third {
    private val taps = FloatArray(63).also { t ->
        val mid = 31; var sum = 0.0
        for (i in t.indices) { val x = i - mid; val sinc = if (x == 0) 2 * CUT else Math.sin(2 * Math.PI * CUT * x) / (Math.PI * x)
            val v = sinc * (.42 - .5 * Math.cos(2 * Math.PI * i / 62) + .08 * Math.cos(4 * Math.PI * i / 62)); t[i] = v.toFloat(); sum += v }
        for (i in t.indices) t[i] = (t[i] / sum).toFloat()
    }
    private var old = FloatArray(62)

    fun run(from: ShortArray, to: ShortArray) {
        val x = FloatArray(62 + from.size); old.copyInto(x); for (i in from.indices) x[62 + i] = from[i].toFloat()
        for (o in to.indices) { var s = 0f; val at = o * 3; for (i in 0 until 63) s += taps[i] * x[at + i]; to[o] = Math.round(s).coerceIn(-32768, 32767).toShort() }
        old = x.copyOfRange(from.size, from.size + 62)
    }
    private companion object { const val CUT = 7000.0 / 48_000 }
}
