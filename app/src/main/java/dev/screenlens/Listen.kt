package dev.screenlens

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/** Gemini listens, through the home PC: words appear while they are spoken, and are settled a moment after the last one. Main thread only. */
class Far {
    /** The reader agreed to send voices there, and the home PC knows how. */
    val usable get() = Lens.store.hearing == Store.GEMINI && Lens.home.allowed && Lens.home.listens && Lens.llm.online

    @Volatile private var turn = 0
    @Volatile private var ending = false
    private var line: WebSocket? = null

    /** What came of it. [texts]: the words, and a second version when the two listeners differ. [wrong]: why there are none. [again]: another listener may try. */
    class Outcome(val texts: List<String>, val doubt: Boolean, val wrong: String? = null, val again: Boolean = false)

    @SuppressLint("MissingPermission") // asked for in Ears
    fun listen(lang: String, words: List<String>, pause: Long, live: (String, Boolean) -> Unit, level: (Float) -> Unit, ready: () -> Unit, done: (Outcome) -> Unit) {
        val id = ++turn; ending = false
        var latest = ""
        fun here(f: () -> Unit) { Lens.main.post { if (id == turn) f() } }
        var open = false; var recording = false
        fun both() { if (open && recording) ready() } // only now does a word reach somebody who writes it down
        fun end(o: Outcome) = here { turn++; line?.cancel(); line = null; done(if (o.wrong != null && latest.isNotEmpty()) Outcome(listOf(latest), true) else o) }
        // Whoever has pressed "finish" is done speaking, so the microphone must not open again by itself.
        fun lost(why: String) = end(Outcome(emptyList(), false, why, again = !ending))
        val ws = client.newWebSocket(Request.Builder().url(Lens.store.relayUrl + "/listen").header("Authorization", "Bearer ${Lens.store.relayToken}").build(), object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) = here { open = true; both() }
            override fun onMessage(w: WebSocket, text: String) {
                val o = runCatching { JSONObject(text) }.getOrNull() ?: return
                if (o.has("live")) { val t = TextLogic.heard(o.getString("live")); val sure = o.optBoolean("settled"); here { latest = t; live(t, sure) } }
                else if (o.has("final")) { Lens.store.spend(o.optInt("tokens")); end(Outcome(listOf(o.getString("final"), o.optString("other")).map(TextLogic::heard).filter { it.isNotEmpty() }, o.optBoolean("doubt"))) }
                else lost(o.optString("error"))
            }
            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) = lost(if (r?.code == 429) "Today's token budget on your home PC is used up." else "No connection.")
            override fun onClosing(w: WebSocket, code: Int, reason: String) { w.close(1000, null); lost("The connection was lost.") }
        })
        line = ws
        ws.send(JSONObject().put("lang", lang).put("words", JSONArray(words)).put("pause", pause).toString()) // waits in line until the connection is there, and so does the sound
        Thread { synchronized(MIC) { // whoever listened before has let go of it
            if (id != turn) return@Thread
            val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE * 2)
            val mic = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size) }.getOrNull()
            try {
                if (mic?.state == AudioRecord.STATE_INITIALIZED) mic.startRecording()
                if (mic?.recordingState != AudioRecord.RECORDSTATE_RECORDING) { end(Outcome(emptyList(), false, "Another app is using the microphone. Try again.")); return@Thread }
                here { recording = true; both() }
                val piece = ByteArray(RATE / 10 * 2)
                while (id == turn) {
                    val last = ending; val n = mic.read(piece, 0, piece.size)
                    if (n <= 0) { end(Outcome(emptyList(), false, "The microphone stopped. Try again.")); break }
                    if (ws.queueSize() > BEHIND) { lost("The connection is too slow."); break }
                    ws.send(piece.toByteString(0, n))
                    var sum = 0.0; for (i in 0 until n - 1 step 2) { val v = (piece[i].toInt() and 255 or (piece[i + 1].toInt() shl 8)) / 32768.0; sum += v * v }
                    val loud = (sqrt(sum / (n / 2)) * 8).toFloat().coerceAtMost(1f); here { level(loud) }
                    if (last) { ws.send("end"); break }
                }
            } catch (e: IllegalStateException) { end(Outcome(emptyList(), false, "The microphone did not start. Try again."))
            } finally { runCatching { mic?.stop() }; mic?.release() }
        } }.start()
    }

    /** Finish now and use what was heard. */
    fun stop() { if (ending) return; ending = true; val id = turn; val w = line; Lens.main.postDelayed({ if (id == turn) w?.close(1000, null).also { w?.cancel() } }, 9_000) }
    fun cancel() { turn++; line?.cancel(); line = null }

    private companion object {
        val MIC = Any()
        const val RATE = 16_000
        const val BEHIND = RATE * 2 * 8L // eight seconds of sound still to send
        val client by lazy { OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).pingInterval(6, TimeUnit.SECONDS).followRedirects(false).build() }
    }
}
