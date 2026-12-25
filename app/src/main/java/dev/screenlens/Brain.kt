package dev.screenlens

import android.app.ActivityManager
import android.app.DownloadManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * The AI that lives on this phone: Gemma 4 E2B, for when there is no internet or it is too slow.
 * It takes about 2 GB of memory while awake, so it is loaded when it is needed and sent back to sleep soon after.
 */
class Brain(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("brain", Context.MODE_PRIVATE)
    private val dir get() = ctx.getExternalFilesDir(null)
    private val file get() = File(dir, NAME)
    private val part get() = File(dir, "$NAME.part")
    private val downloads get() = ctx.getSystemService(DownloadManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    // ---- the file ------------------------------------------------------------------------------

    /** Downloaded and checked. The date is part of it: a file that changed is checked again. */
    @Volatile var installed = false
        private set

    private fun look() { installed = file.length() == SIZE && prefs.getLong("ok", 0) == file.lastModified() }
    init { look() }

    /** Starts the download, or picks up one that is under way. Null when it started. */
    fun download(): String? {
        if (installed || progress() != null) return null
        if ((dir ?: return "The phone's storage is not available.").usableSpace < SIZE + 1_000_000_000) return "Not enough free space. It needs about 3.5 GB."
        part.delete()
        return runCatching {
            val id = downloads.enqueue(DownloadManager.Request(Uri.parse(LINK)).setTitle("CanDo: AI for this phone").setAllowedOverMetered(false).setAllowedOverRoaming(false)
                .setDestinationInExternalFilesDir(ctx, null, part.name))
            prefs.edit().putLong("id", id).apply(); null
        }.getOrElse { "The download could not start." }
    }

    /** Percent and what is happening, or null when nothing is being downloaded. */
    fun progress(): Pair<Int, String>? {
        val id = prefs.getLong("id", -1); if (id < 0) return null
        return downloads.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (!c.moveToFirst()) { prefs.edit().remove("id").apply(); return null }
            fun n(k: String) = c.getLong(c.getColumnIndexOrThrow(k))
            val done = (100 * n(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR) / SIZE).toInt().coerceIn(0, 100)
            when (n(DownloadManager.COLUMN_STATUS).toInt()) {
                DownloadManager.STATUS_FAILED -> { cancel(); null }
                DownloadManager.STATUS_PAUSED -> done to "Waiting for Wi-Fi"
                DownloadManager.STATUS_PENDING -> done to "Waiting to start"
                DownloadManager.STATUS_SUCCESSFUL -> 100 to "Checking the file"
                else -> done to "Downloading"
            }
        }
    }

    fun cancel() { val id = prefs.getLong("id", -1); if (id >= 0) runCatching { downloads.remove(id) }; prefs.edit().remove("id").apply(); part.delete() }

    /** Checks a file that has arrived, byte for byte, before it is ever used. Blocking for some seconds. Null when all is well or there is nothing to check. */
    private val files = Any()
    /** Not behind an answer that is being made: this only looks at files. */
    fun settle(): String? = synchronized(files) { settled() }
    private fun settled(): String? {
        look()
        if (installed) return null
        val id = prefs.getLong("id", -1)
        if (id >= 0 && progress()?.first != 100) return null
        val f = listOf(part, file).firstOrNull { it.length() == SIZE }
        try {
        if (f == null) { if (id >= 0 && part.exists()) { cancel(); return "The download was not complete. Try again." }; return null }
        if (sha(f) != SHA) { cancel(); f.delete(); return "The downloaded file was damaged, so it was deleted. Try again." }
        if (f == part) part.renameTo(file)
        prefs.edit().putLong("ok", file.lastModified()).remove("id").remove("cpu").remove("broken").apply()
        look()
        return null
        } catch (e: java.io.IOException) { return null } // taken away meanwhile
    }

    private fun sha(f: File): String {
        val md = MessageDigest.getInstance("SHA-256"); val b = ByteArray(1 shl 20)
        f.inputStream().use { while (true) { val n = it.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Bytes on the phone's storage, with what the graphics chip prepared for a quicker start. */
    fun space(): Long = file.length() + part.length() + File(ctx.cacheDir, "brain").walk().filter { it.isFile }.sumOf { it.length() }

    fun delete() { sleep(); cancel(); file.delete(); File(ctx.cacheDir, "brain").deleteRecursively(); prefs.edit().clear().apply(); look() }

    // ---- asking --------------------------------------------------------------------------------

    /** Installed, and it has not kept crashing on this phone. */
    val usable get() = installed && !prefs.getBoolean("broken", false)
    /** Taken when the last answer came, for the settings page. */
    @Volatile var speed = ""
        private set

    private var link: ServiceConnection? = null
    private var there = CompletableFuture<Messenger>()
    @Volatile private var pending: CompletableFuture<Bundle>? = null
    @Volatile private var seeing = false
    private val gate = Any() // held for a moment only, never while waiting for an answer
    private val rest = Runnable { idle() }
    /** Unloads, unless somebody has just asked something. */
    fun idle() { synchronized(gate) { if (pending == null) sleep() } }

    /** Starts loading it, so it is ready by the time the question is. Returns at once. */
    fun wake() { if (usable && state == State.OFF) thread.execute { runCatching { call(Bundle(), LOAD) } } }
    private val thread = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Blocking. [system] may be empty. */
    fun ask(system: String, user: String, most: Int, picture: Bitmap? = null): String {
        if (picture != null && prefs.getInt("blind", 0) >= 2) throw LlmError("The AI on this phone cannot look at pictures here. Ask about the text instead.", false)
        val b = Bundle().apply { putString("system", system); putString("user", user); putInt("most", most) }
        if (picture != null) b.putByteArray("picture", ByteArrayOutputStream().also { fit(picture).compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray())
        val r = call(b, ASK)
        speed = "%.1f s".format(r.getLong("ms") / 1000.0)
        return r.getString("text").orEmpty().trim()
    }

    private fun fit(b: Bitmap): Bitmap { val k = 768f / maxOf(b.width, b.height); return if (k >= 1) b else Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true) }

    /** One at a time: two would need twice the memory. */
    @Synchronized private fun call(b: Bundle, what: Int): Bundle {
        if (!usable) throw LlmError("The AI on this phone is not installed.", false)
        if (!awake) {
            val m = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
            if (m.availMem < ROOM) throw LlmError("Not enough free memory for the AI on this phone. Close some apps and try again.", false)
        }
        val f = CompletableFuture<Bundle>(); synchronized(gate) { pending = f }; main.removeCallbacks(rest); seeing = b.containsKey("picture")
        try {
            now(if (awake) State.ANSWERING else State.LOADING)
            val to = connect()
            b.putString("path", file.path); b.putBoolean("cpu", prefs.getBoolean("cpu", false))
            to.send(Message.obtain(null, what).apply { data = b; replyTo = Messenger(Handler(Looper.getMainLooper()) { m -> f.complete(m.data); true }) })
            val r = f.get(if (awake) 45 else 75, TimeUnit.SECONDS)
            r.getString("error")?.let { if (!r.getBoolean("loaded")) sleep() else now(State.READY); throw LlmError(it, false) }
            val fresh = state == State.LOADING; now(State.READY); if (fresh) main.postDelayed(guard, 15_000)
            if (r.getBoolean("cpu")) prefs.edit().putBoolean("cpu", true).apply()
            prefs.edit().remove(if (seeing) "blind" else "died").apply()
            return r
        } catch (e: LlmError) { if (state == State.LOADING) sleep(); throw e }
        catch (e: Exception) { sleep(); throw LlmError("The AI on this phone stopped. Try again.", false) }
        finally { pending = null; if (Front.showing) stay() else leave() }
    }

    private fun connect(): Messenger {
        synchronized(gate) {
            if (link == null) {
                there = CompletableFuture(); val t = there
                val c = object : ServiceConnection {
                    override fun onServiceConnected(n: ComponentName, b: IBinder) { t.complete(Messenger(b)) }
                    override fun onServiceDisconnected(n: ComponentName) = gone()
                    override fun onBindingDied(n: ComponentName) = gone()
                    fun gone() { if (link === this) died() }
                }
                link = c
                // Less important than what is on the screen: when memory runs out this goes first, not the bubble.
                if (!ctx.bindService(Intent(ctx, BrainService::class.java), c, Context.BIND_AUTO_CREATE or Context.BIND_NOT_PERCEPTIBLE)) { link = null; throw LlmError("The AI on this phone could not start.", false) }
            }
        }
        return there.get(10, TimeUnit.SECONDS)
    }

    /** It was killed or crashed. While loading that points to the graphics driver: use the processor next, and give up after that. */
    private fun died() {
        val busy = pending; val loading = busy != null && !awake
        if (busy != null && seeing) prefs.edit().putInt("blind", prefs.getInt("blind", 0) + 1).apply()
        else if (loading) {
            val n = prefs.getInt("died", 0) + 1
            prefs.edit().putInt("died", n).putBoolean("cpu", n >= 2 || prefs.getBoolean("cpu", false)).putBoolean("broken", n >= 4).apply()
        }
        busy?.completeExceptionally(IllegalStateException("died")); sleep()
    }

    // ---- loaded or not --------------------------------------------------------------------------

    enum class State { OFF, LOADING, READY, ANSWERING }
    @Volatile var state = State.OFF
        private set
    /** Awake: an answer starts within about a second. */
    val awake get() = state == State.READY || state == State.ANSWERING
    /** Pages that show the state. Called on the main thread. */
    val watchers = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private fun now(s: State) { if (state != s) { state = s; main.post { watchers.forEach { it() } } } }

    /** The reader loaded it by hand, so it stays longer. */
    @Volatile var held = false
        private set

    /**
     * Hot while it is being used, so only the first question waits for loading. Every use, and every page of ours that opens, starts the time again.
     * It goes sooner when CanDo is off the screen, much sooner when the screen is off, and at once when the phone runs short of memory.
     */
    private fun restIn(ms: Long) { main.post { main.removeCallbacks(rest); if (awake && pending == null) main.postDelayed(rest, ms) } }
    fun stay() = restIn(if (held) HELD else REST)
    fun leave() = restIn(if (held) HELD else AWAY)
    private val guard = object : Runnable { override fun run() {
        if (!awake) return
        if (pending == null && ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.lowMemory) idle() else main.postDelayed(this, 15_000)
    } }
    init {
        ctx.registerReceiver(object : android.content.BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { restIn(DARK) } }, android.content.IntentFilter(Intent.ACTION_SCREEN_OFF))
    }

    /** Asked for by hand: once more after giving up, on the processor. */
    private fun retry() { if (prefs.getBoolean("broken", false)) prefs.edit().remove("broken").putInt("died", 2).putBoolean("cpu", true).remove("blind").apply() }

    /** By hand. Blocking; throws [LlmError] when it cannot. */
    fun load() { retry(); call(Bundle(), LOAD); held = true; stay() }

    /** Frees the memory. */
    fun sleep() { synchronized(gate) { main.removeCallbacks(rest); main.removeCallbacks(guard); held = false; now(State.OFF); val c = link; link = null; if (c != null) runCatching { ctx.unbindService(c) } } }

    /** Tries it out, for the settings page: loads it and has it translate a known sentence. Blocking. */
    fun test(): String {
        retry()
        val t = SystemClock.elapsedRealtime(); val cold = !awake
        call(Bundle(), LOAD); val load = SystemClock.elapsedRealtime() - t
        val en = ask("", Llm.PHONE_TO_ENGLISH + "这个不能退。", 40)
        if (!en.contains(Regex("(?i)\\b(return|refund)")) || TextLogic.hasHan(en)) throw LlmError("It ran, but its test answer was wrong: $en", false)
        return (if (cold) "Loaded in %.0f s, ".format(load / 1000.0) else "") + "answered in $speed. Ready for airplane mode."
    }

    companion object {
        const val NAME = "gemma-4-E2B-it.litertlm"
        const val SIZE = 2_481_831_936L
        const val SHA = "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415"
        const val LINK = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/$NAME"
        const val LOAD = 1; const val ASK = 2
        private const val REST = 5 * 60_000L; private const val AWAY = 3 * 60_000L; private const val DARK = 60_000L
        private const val HELD = 20 * 60_000L
        private const val ROOM = 1_300_000_000L
    }
}

/** Runs in a process of its own (see the manifest): a crash in the graphics driver, or Android taking the memory back, cannot stop the bubble. */
class BrainService : Service() {
    private val worker = HandlerThread("brain").apply { start() }
    private var engine: Engine? = null
    private var sees = false
    private var onCpu = false
    @Volatile private var talk: Conversation? = null

    override fun onBind(i: Intent): IBinder = Messenger(Handler(worker.looper) { m -> answer(m); true }).binder

    private fun answer(m: Message) {
        val b = m.data; val to = m.replyTo; val out = Bundle()
        try {
            val picture = b.getByteArray("picture")
            val e = ready(b.getString("path")!!, picture != null, b.getBoolean("cpu"))
            if (m.what == Brain.ASK) {
                val t = SystemClock.elapsedRealtime()
                val system = b.getString("system").orEmpty(); val user = b.getString("user").orEmpty()
                e.createConversation(ConversationConfig(
                    systemInstruction = if (system.isEmpty()) null else Contents.of(system),
                    samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 1.0), // the likeliest word each time: no surprises
                    maxOutputToken = b.getInt("most"),
                )).use { c ->
                    talk = c
                    val r = if (picture == null) c.sendMessage(user) else c.sendMessage(Contents.of(Content.ImageBytes(picture), Content.Text(user)))
                    out.putString("text", r.toString())
                }
                talk = null
                out.putLong("ms", SystemClock.elapsedRealtime() - t)
            }
            out.putBoolean("cpu", onCpu)
        } catch (x: Throwable) {
            android.util.Log.w("CanDo", "phone AI: ${x.message}")
            out.putString("error", if (x.message.orEmpty().contains("token", true)) "That is too much text for the AI on this phone. Circle a part of it." else "The AI on this phone could not answer.")
        }
        out.putBoolean("loaded", engine != null)
        runCatching { to.send(Message.obtain().apply { data = out }) }
    }

    private fun ready(path: String, eyes: Boolean, cpu: Boolean): Engine {
        engine?.let { if (sees || !eyes) return it; it.close(); engine = null }
        val cache = File(cacheDir, "brain").apply { mkdirs() }.path
        fun open(gpu: Boolean): Engine {
            // The part that sees costs another gigabyte, so it is loaded only when there is a picture.
            fun on() = if (gpu) Backend.GPU() else Backend.CPU()
            return Engine(EngineConfig(modelPath = path, backend = on(), visionBackend = if (eyes) on() else null, maxNumTokens = 4096, cacheDir = cache)).also { it.initialize() }
        }
        val e = if (cpu) open(false).also { onCpu = true } else runCatching { open(true) }.getOrElse { onCpu = true; open(false) }
        engine = e; sees = eyes
        return e
    }

    /** Nobody needs it any more. Ending the process gives every byte back, which closing the engine alone does not. */
    override fun onDestroy() { runCatching { talk?.cancelProcess() }; exitProcess(0) }
}
