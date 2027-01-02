package dev.screenlens

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.hypot

/** Looks only when asked (or in live mode), and never taps or types in another app. */
class LensService : AccessibilityService() {
    private lateinit var wm: WindowManager
    private var bubble: Bubble? = null
    private var overlay: Overlay? = null
    private var caption: Caption? = null
    private var wheel: Wheel? = null
    private var live = false
    @Volatile private var generation = 0
    private var firstChange = 0L
    private var current = ""
    private var mini = false // WeChat shows a mini program, not messages
    /** The app in front. Only what WeChat itself announced as a mini program counts as one; in doubt it is a chat. */
    private fun front(): String? = rootInActiveWindow?.packageName?.toString()?.let { if (mini && it == TripLogic.WECHAT) Lens.MINI else it }

    // Live mode. Times are uptime, so a changed clock cannot upset them.
    private var lastScroll = 0L
    private var liveSince = 0L
    private var lastShot = 0L
    private var gap = GAP // between pictures; grows while a screen never stops changing
    private var taking = false
    private var reading = 0 // the generation being read, or 0
    private var again = false
    private var looks = 0 // how often to look again until two pictures are the same: a page springing back at its end does not say so
    private var lastRows: LongArray? = null
    private val frames = Frames()
    @Volatile private var revision = 0 // goes up when saved translations are cleared
    private var failed = 0
    private class Job(val picture: Bitmap, val run: () -> Unit)
    private val waiting = java.util.concurrent.atomic.AtomicReference<Job?>()
    private val slid = Runnable { if (live) schedule(0) }
    private val tree = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val noted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>() // lines of this screen that trip memory has
    private var frameOf = -1 // the generation the newest frame belongs to
    /** Banners sliding right now, and when they last moved. */
    private val sliding = mutableMapOf<Rect, Long>()
    private val main = Handler(Looper.getMainLooper()) // our own, so everything pending dies with the service

    private val liveTick = Runnable { liveCapture() }
    private val screenState = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_OFF) { closeWheel(); setLive(false); clearOverlay() }
            // Unlocking says so itself; the lock may still be closing at that moment.
            locked = i.action != Intent.ACTION_USER_PRESENT && isLocked()
            showBubble()
            main.removeCallbacks(unlocked)
            if (locked && i.action != Intent.ACTION_SCREEN_OFF) main.postDelayed(unlocked, 1000)
        }
    }

    /** A quick fingerprint can announce the unlock before the screen turning on, so while the lock shows, look again. */
    private val unlocked: Runnable = object : Runnable {
        override fun run() {
            if (!getSystemService(PowerManager::class.java).isInteractive) return // turning the screen on starts this again
            locked = isLocked()
            if (locked) main.postDelayed(this, 1000) else showBubble()
        }
    }

    /** While the phone is turning, Android may still give the old size, so look once more when it has settled. */
    private fun turned() { bubble?.let { if (it.turned) closeWheel() }; bubble?.place(); caption?.place(); main.removeCallbacks(settled); main.postDelayed(settled, 600) }
    private val settled = Runnable { bubble?.place(); caption?.place() }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); turned() }

    private val screenSize = object : DisplayManager.DisplayListener {
        override fun onDisplayChanged(id: Int) { if (id == Display.DEFAULT_DISPLAY) turned() }
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
    }

    /** The button is not drawn on the lock screen or the always-on display. */
    private var locked = false

    private fun isLocked() = !getSystemService(PowerManager::class.java).isInteractive ||
        getSystemService(KeyguardManager::class.java).isKeyguardLocked

    override fun onServiceConnected() {
        instance = this
        setLive(false); release() // Android can connect the same service twice
        wm = getSystemService(WindowManager::class.java)
        registerReceiver(screenState, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) })
        getSystemService(DisplayManager::class.java).registerDisplayListener(screenSize, main)
        locked = isLocked()
        if (locked) main.postDelayed(unlocked, 1000)
        caption = Caption(this, wm) { w, h -> params(w, h, 0) }
        addBubble()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        instance = null
        tree.shutdown()
        live = false; generation++
        main.removeCallbacksAndMessages(null)
        release()
        super.onDestroy()
    }

    private fun release() {
        runCatching { unregisterReceiver(screenState) }
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(screenSize)
        clearOverlay(); closeWheel()
        caption?.close(); caption = null
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        // Our own labels, ring and bubble also raise events; they are not the app moving.
        // They arrive as a bare View; checking the window list instead loses a race with the window being added.
        if (pkg == packageName && moved(e) && e.className == "android.view.View") return
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            current = pkg
            if (pkg == TripLogic.WECHAT) mini = TripLogic.mini(e.className?.toString().orEmpty(), mini)
            if (locked && !isLocked()) { locked = false; showBubble() } // in case the unlock was not announced
        }
        if (pkg == packageName && e.className?.startsWith("dev.screenlens.Lens") == true) { clearOverlay(); return }
        if (!live) { if (moved(e)) clearOverlay(); return } // a ring must never sit on a screen that moved
        val toast = e.className?.startsWith("android.widget.Toast") == true
        // Apps also report a scroll when a list was only filled again.
        val still = e.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED && e.scrollDeltaX == 0 && e.scrollDeltaY == 0
        val slider = if (e.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED && !still) smallSlider(e) else null
        val now = SystemClock.uptimeMillis()
        if (slider != null) { // a sliding banner: only its own labels are out of date
            sliding[slider] = now
            overlay?.takeIf { it.ring == null }?.let { show(it.lines, Rect(it.dx, it.dy, 0, 0)) }
            schedule(QUIET, 1500)
        } else if (moved(e) && !still && !toast) { // labels must never sit on a screen that moved
            generation++ // drops a reading still in progress
            gap = GAP; firstChange = 0; sliding.clear()
            if (e.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) lastScroll = now
            looks = LOOKS
            if (overlay?.ring != null) clearOverlay() else overlay?.let { show(emptyList(), Rect(it.dx, it.dy, 0, 0)) }
            schedule(QUIET)
        } else schedule(QUIET)
    }

    private fun smallSlider(e: AccessibilityEvent): Rect? {
        val r = Rect()
        (e.source ?: return null).getBoundsInScreen(r)
        return r.takeIf { it.height() < resources.displayMetrics.heightPixels * 35 / 100 }
    }

    private fun moved(e: AccessibilityEvent) = e.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED

    // ---- live ----------------------------------------------------------------------------------

    private fun setLive(on: Boolean) {
        if (live == on) return
        live = on
        liveSince = SystemClock.uptimeMillis(); told = false
        generation++
        gap = GAP; lastShot = 0; firstChange = 0; again = false; sliding.clear(); looks = LOOKS; lastRows = null
        listen(on)
        bubble?.apply { active = on; invalidate() }
        main.removeCallbacks(liveTick)
        if (on) schedule(0) else clearOverlay()
    }

    /** Content and scroll events are frequent, so subscribe only while something needs them. */
    private fun listen(all: Boolean) {
        serviceInfo = serviceInfo.apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                if (all) AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED else 0
        }
    }

    /** Waits for [quiet] ms without a change, but not for ever: a clock or an animation would otherwise block it. A scroll is always waited out. */
    private fun schedule(quiet: Long, most: Long = 500) {
        val now = SystemClock.uptimeMillis()
        if (firstChange == 0L) firstChange = now
        val due = maxOf(minOf(now + quiet, firstChange + most), lastScroll + QUIET, lastShot + (if (saving) maxOf(gap, 1000L) else gap))
        main.removeCallbacks(liveTick)
        main.postDelayed(liveTick, maxOf(0, due - now))
    }

    /** No other app on the screen. The other half of a split screen may be a chat. */
    private fun alone() = windows.count { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } == 1

    private val saving get() = getSystemService(PowerManager::class.java).isPowerSaveMode

    private fun liveCapture() {
        if (!live) return
        val now = SystemClock.uptimeMillis()
        if (now - liveSince > 15 * 60_000) { setLive(false); toast("Live labels turned off after 15 minutes to save battery."); return }
        if (wheel != null) { schedule(300); return } // it would be in the picture
        // One at a time. A reading of a screen that has gone does not count: it stops by itself.
        if (taking || reading == generation) { again = true; return }
        firstChange = 0
        val app = front()
        if (app == packageName && current.startsWith("dev.screenlens") && (LensActivity.visible || Front.showing)) return
        val gen = generation
        gap = if (now - lastShot > gap + 600) GAP else minOf(gap * 3 / 2, if (saving) 4000L else 1500L)
        lastShot = now
        taking = true
        val window = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
        val at = Rect().also { window?.getBoundsInScreen(it) }
        val old = Build.VERSION.SDK_INT < 34 || window == null
        if (old) at.setEmpty()
        val rev = revision
        val done = { b: Bitmap?, error: Int ->
            // Too soon after the last one: again. A protected screen stays protected, so wait until something happens.
            if (b == null) { taking = false; if (live && error == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) schedule(GAP) }
            else Lens.grab.execute {
                val scan = Scan(IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }, b.width, b.height)
                val known = frames.known(scan, b.height / 27)
                main.post {
                    taking = false
                    if (!live || gen != generation) { b.recycle(); if (live) schedule(0); return@post }
                    val moving = lastRows?.contentEquals(scan.rows) != true; lastRows = scan.rows
                    if (moving && looks > 0) { looks--; schedule(400) }
                    val up = overlay?.takeIf { it.ring == null && it.dx == at.left && it.dy == at.top }?.lines.orEmpty()
                    // A changed line keeps its label for the moment it takes to read it again. A new page does not.
                    val wrong = up.count { o -> known.lines.none { it.text == o.text && it.top == o.top && it.left == o.left } }
                    if (known.bands.isEmpty() || up.isEmpty() || wrong > 3) show(known.lines, at)
                    // But an old price must not stand there while a slow reading goes on.
                    else if (wrong > 0) main.postDelayed({ if (live && gen == generation && reading == gen && overlay?.lines === up) show(known.lines, at) }, 250)
                    reading = gen
                    // Only the newest picture waits its turn; each one is 10 MB.
                    waiting.getAndSet(Job(b) {
                        val ok = runCatching { read(b, scan, known, up, at, gen, rev, app) }.isSuccess
                        if (ok) b.recycle() // after a failure the reader may still be looking at it
                        main.post {
                            if (reading == gen) reading = 0
                            if (ok) failed = 0 else if (live && gen == generation) { show(known.lines, at); if (failed++ < 2) schedule(1000) } // never leave an old price up
                            if (again && live) { again = false; schedule(0) }
                        }
                    })?.picture?.recycle()
                    Lens.work.execute { waiting.getAndSet(null)?.run?.invoke() }
                }
            }
        }
        if (!old) takeScreenshotOfWindow(window!!.id, Lens.grab, callback(done)) // does not include our own labels
        else {
            clearOverlay()
            bubble?.visibility = View.INVISIBLE; caption?.show(false)
            main.postDelayed({
                takeScreenshot(Display.DEFAULT_DISPLAY, Lens.grab, callback { b, e -> showBubble(); done(b, e) })
            }, 100)
        }
    }

    /** Reads the parts that are new, then shows everything together. */
    private fun read(b: Bitmap, scan: Scan, known: Known, up: List<Line>, at: Rect, gen: Int, rev: Int, app: String?) {
        val fresh = mutableListOf<Line>()
        // The app's own text corrects misread characters. Asking for it can be slow just after a scroll, so both go at once.
        val asked = if (known.bands.isEmpty() || at.left != 0 || at.top != 0) null else tree.submit(java.util.concurrent.Callable { nodes() })
        val boxes by lazy { runCatching { asked?.get(500, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull().orEmpty() }
        for (band in known.bands) {
            if (gen != generation) return
            val whole = band.last - band.first > b.height * 9 / 10
            fresh += Lens.read(Shot(b, "", emptyList()), band.takeIf { !whole }) { boxes }.filter { !it.state.startsWith("icon") && (whole || Lens.whole(it, band, b.height)) }
        }
        if (gen != generation) return
        val all = (known.lines + Frames.settle(up, fresh.filter { n -> known.lines.none { TextLogic.overlaps(it, n) } })).mapIndexed { i, l -> l.copy(id = i + 1) }
        val keep = app != null && Lens.mayKeep(app) && (Lens.store.trip || alone())
        val only = app != null && Lens.geminiOnly(app, Build.VERSION.SDK_INT >= 34 || alone()); val cloud = only && Lens.llm.ready
        if (cloud) blank(all) // what the phone did while Gemini was away
        // Known words appear at once; the rest fill in together.
        Lens.translateLocal(all, instant = true, cloud = cloud) { gen == generation }
        fun publish() { val now = all.map { it.copy() }; main.post { if (live && gen == generation && rev == revision) show(now, at) } }
        val missing = all.count { it.source == Source.NONE && TextLogic.hasHan(it.text) }
        if (cloud || missing !in 1..4) publish() // a few are ready so soon that the Chinese would only flash through
        if (missing > 0 && !cloud) { Lens.translateLocal(all, keep = keep, progress = ::publish) { gen == generation }; publish() }
        if (rev != revision || gen != generation && all.any { it.english == null }) return
        frames.add(Frame(scan, all), again = frameOf == gen)
        // A page that is only scrolled past is not sent.
        if (only && (missing > 0 || all.any { it.source == Source.DEVICE })) { val ask = all.map { it.copy() }.also(::blank)
            main.postDelayed({ if (live && gen == generation) Lens.net.execute { online(ask, app!!, keep, gen, rev, done = !cloud) } }, 300) }
        // Only what stayed long enough to be read is worth remembering. A ticking clock is nothing new.
        val first = frameOf != gen
        if (first) noted.clear()
        val news = all.any { TripLogic.still(it.text) !in noted }
        if (news && app != null) main.postDelayed({
            if (!live || gen != generation) return@postDelayed
            noted += all.map { TripLogic.still(it.text) }
            Lens.trip.saw(app, all)
            if (first && !cloud && Lens.store.autoImprove && (Build.VERSION.SDK_INT >= 34 || alone()) && !Lens.isPrivate(app) && Lens.llm.spare) Lens.net.execute {
                if (gen != generation || runCatching { Lens.improve(all, app, auto = true) }.getOrNull() == null) return@execute
                better(all, gen)
            }
        }, 1500)
        frameOf = gen
    }

    private fun blank(l: List<Line>) = l.forEach { if (it.source == Source.DEVICE) { it.english = null; it.source = Source.NONE } }

    /** New words for labels that are up. */
    private fun better(all: List<Line>, gen: Int) {
        val now = all.map { it.copy() }
        main.post { if (live && gen == generation) overlay?.takeIf { it.ring == null }?.let { o -> show(o.lines.map { l -> now.firstOrNull { it.text == l.text }?.takeIf { it.english != null }?.let { l.copy(english = it.english, source = it.source) } ?: l }, Rect(o.dx, o.dy, 0, 0)) } }
    }

    /** Live labels when Gemini alone translates. Without an answer the phone does it, the reader is told once, and Gemini is asked again. [done]: the phone has. */
    private fun online(all: List<Line>, app: String, keep: Boolean, gen: Int, rev: Int, done: Boolean) {
        fun wanted() = live && gen == generation && rev == revision
        // A countdown is new text at every tick; a few of those are enough.
        val some = all.filter { l -> val k = TripLogic.still(l.text).replace(figures, "0"); k == l.text || l.source != Source.NONE || (asks[k] ?: 0) < 5 }
        some.filter { it.source == Source.NONE }.map { TripLogic.still(it.text).replace(figures, "0") }.toSet().forEach { asks[it] = (asks[it] ?: 0) + 1 }
        val began = SystemClock.uptimeMillis()
        val r = if (!wanted()) return else runCatching { if (Lens.llm.ready) Lens.translateOnline(some, app, keep, all, ::wanted) else throw LlmError("", false) }
        if (r.isFailure) { if (!done) Lens.work.execute { val mine = all.map { it.copy() }; Lens.translateLocal(mine, keep = keep) { wanted() }; if (wanted()) better(mine, gen) }
        main.post {
            if (live && !told) { told = true; toast("${Lens.llm.away} The phone translates for now.") }
            main.postDelayed({ if (wanted()) Lens.net.execute { online(all, app, keep, gen, rev, done = true) } }, 15_000) // the same screen may still be there when it is back
        }; return }
        told = false
        better(all, gen)
        if (wanted() && SystemClock.uptimeMillis() - began > 1000) Lens.trip.saw(app, all) // it was noted before the English came
    }
    private val figures = Regex("\\d+(?:[.,:：]\\d+)*")
    private val asks = HashMap<String, Int>() // on [Lens.net] only
    @Volatile private var told = false

    // ---- capture on demand ---------------------------------------------------------------------

    /** [reply]: straight to an answer for the chat on the screen. [card]: onto the order card, unread. */
    private fun capture(attempt: Int = 0, reply: Boolean = false, card: Boolean = false) {
        generation++ // live work must not hold this up
        clearOverlay()
        bubble?.visibility = View.INVISIBLE; caption?.show(false)
        // Give the compositor time to drop the bubble before the picture is taken.
        main.postDelayed({
            takeScreenshot(Display.DEFAULT_DISPLAY, Lens.grab, callback { b, error ->
                if (b == null && error == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && attempt < 3) {
                    main.postDelayed({ capture(attempt + 1, reply, card) }, 350)
                    return@callback
                }
                showBubble()
                if (b == null) { toast("Could not read this screen (error $error)"); return@callback }
                if (card) { Tray.open(this); if (!Tray.add(b)) toast("A card holds ${CardLogic.MOST} pictures"); startActivity(Intent(this, CardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return@callback }
                val app = front() ?: current; val alone = alone()
                Lens.work.execute {
                    val nodes = runCatching { nodes() }.getOrDefault(emptyList())
                    main.post {
                        Lens.pending = Shot(b, app, nodes, alone = alone)
                        if (reply) startActivity(Intent(this, ReplyActivity::class.java).putExtra("screen", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                        else startActivity(Intent(this, LensActivity::class.java)
                            // An older reply page may still be there, and this must not end up on top of it.
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or if (ReplyActivity.open) Intent.FLAG_ACTIVITY_CLEAR_TASK else 0))
                    }
                }
            })
        }, 120)
    }

    private fun callback(done: (Bitmap?, Int) -> Unit) = object : TakeScreenshotCallback {
        override fun onSuccess(r: ScreenshotResult) {
            // Whoever asked must always hear back: they may have hidden the bubble for this.
            val b = try { r.hardwareBuffer.use { buf ->
                Bitmap.wrapHardwareBuffer(buf, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
            } } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            main.post { done(b, 0) }
        }
        override fun onFailure(code: Int) { main.post { done(null, code) } }
    }

    private fun nodes(): List<NodeBox> {
        val out = ArrayList<NodeBox>()
        val deadline = System.currentTimeMillis() + 400 // some apps have enormous trees
        val r = Rect()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60 || out.size > 1500 || System.currentTimeMillis() > deadline) return
            if (!n.isVisibleToUser) return
            n.getBoundsInScreen(r)
            val state = when {
                !n.isEnabled -> "disabled"
                n.isSelected -> "selected"
                n.isCheckable -> if (n.isChecked) "ticked" else "not ticked"
                else -> ""
            }
            val label = if (n.isPassword) "" else (n.text ?: n.contentDescription)?.toString().orEmpty()
            if (n.isClickable || label.isNotBlank() || state.isNotEmpty())
                out += NodeBox(r.left, r.top, r.right, r.bottom, n.isClickable, label, state)
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }.forEach { walk(it.root, 0) }
        return out
    }

    // ---- overlays ------------------------------------------------------------------------------

    /** Puts these labels up. The layer itself stays, since taking it down and adding another blanks every label for a moment. */
    private fun show(lines: List<Line>, at: Rect) {
        val now = SystemClock.uptimeMillis()
        sliding.values.removeAll { now - it > QUIET - 10 }
        val fit = if (sliding.isEmpty()) lines else lines.filterNot { l -> sliding.keys.any { it.intersects(l.left + at.left, l.top + at.top, l.right + at.left, l.bottom + at.top) } }
        if (fit.size < lines.size) { main.removeCallbacks(slid); main.postDelayed(slid, QUIET + 40) } // put them back once the banner rests
        val hole = bubble?.p?.let { p -> Rect(p.x, p.y, p.x + p.width, p.y + p.height) }
        val up = overlay?.takeIf { it.ring == null }
        if (up == null) { if (fit.isEmpty()) return; clearOverlay() }
        val o = up ?: Overlay(this)
        if (up != null && o.lines == fit && o.dx == at.left && o.dy == at.top && o.hole == hole) return
        o.lines = fit; o.dx = at.left; o.dy = at.top; o.hole = hole
        o.invalidate()
        if (up == null) { overlay = o; addOverlay(o) }
    }

    /**
     * Rings the item to tap on the real app, but only if that app is in front and still looks the same there.
     * Clears when the screen changes or after 10 seconds.
     */
    fun pointAt(r: Rect, shot: Shot, attempt: Int = 0) {
        main.postDelayed({
            val app = rootInActiveWindow?.packageName?.toString()
            if (shot.app.isNotEmpty() && app != shot.app.substringBefore(':')) {
                if (attempt < 4) pointAt(r, shot, attempt + 1) else toast("The app is not in front any more. Open it and tap the bubble again.")
                return@postDelayed
            }
            val window = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
            if (Build.VERSION.SDK_INT < 34 || window == null) { ring(r); return@postDelayed }
            val at = Rect().also { window.getBoundsInScreen(it) }
            takeScreenshotOfWindow(window.id, Lens.grab, callback { b, _ ->
                val same = b != null && looksSame(shot.bitmap, r, b, Rect(r).apply { offset(-at.left, -at.top) })
                b?.recycle()
                if (same) ring(r) else if (attempt < 4) pointAt(r, shot, attempt + 1) // still sliding back into view
                else toast("That screen has changed. Tap the bubble again.")
            })
        }, if (attempt == 0) 450L else 250L)
    }

    private fun looksSame(a: Bitmap, ra: Rect, b: Bitmap, rb: Rect): Boolean {
        fun sample(s: Bitmap, r: Rect): IntArray? {
            val c = Rect(r).apply { if (!intersect(0, 0, s.width, s.height)) return null }
            val t = Bitmap.createScaledBitmap(Bitmap.createBitmap(s, c.left, c.top, c.width(), c.height()), 32, 12, true)
            return IntArray(32 * 12).also { t.getPixels(it, 0, 32, 0, 0, 32, 12) }
        }
        val x = sample(a, ra) ?: return false; val y = sample(b, rb) ?: return false
        return x.indices.sumOf { abs(Color.luminance(x[it]) - Color.luminance(y[it])).toDouble() } / x.size < .06
    }

    private fun ring(r: Rect) {
        clearOverlay()
        val o = Overlay(this).also { it.ring = r }
        overlay = o
        addOverlay(o)
        listen(true)
        main.postDelayed({ if (overlay === o) clearOverlay() }, 10_000)
    }

    /** One of our own pages opened: labels for the app behind do not belong on it. */
    fun covered() { closeWheel(); if (live) clearOverlay(); showBubble() }

    /** The last of them closed. The app behind may say nothing about being in front again, so live labels look for themselves. */
    fun uncovered() { showBubble(); if (live) schedule(300) }

    fun showBubble() {
        if (locked) closeWheel()
        bubble?.visibility = if (locked || Front.bare) View.INVISIBLE else View.VISIBLE
        caption?.show(!locked && !Front.showing)
    }

    fun forget() { revision++; frames.clear() }
    fun renamed(zh: String, en: String) = frames.renamed(zh, en)

    private fun addOverlay(v: View) = wm.addView(v, params(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, LayoutParams.FLAG_NOT_TOUCHABLE))

    private fun clearOverlay() {
        val o = overlay ?: return
        overlay = null
        runCatching { wm.removeViewImmediate(o) }
        if (!live) listen(false)
    }

    private fun params(w: Int, h: Int, extra: Int) = LayoutParams(
        w, h, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS or extra,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        setFitInsetsTypes(0)
    }

    private fun addBubble() {
        val size = (50 * resources.displayMetrics.density).toInt()
        val p = params(size, size, 0)
        bubble = Bubble(p).also { it.settle(); runCatching { wm.addView(it, p) } } // Android may have ended this connection already; the next one adds it again
        showBubble()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---- holding the bubble --------------------------------------------------------------------

    private fun closeWheel() { wheel?.let { runCatching { wm.removeViewImmediate(it) } }; wheel = null }

    /** One choice needs no wheel. Live labels can always be stopped here, also when they are not among the choices. */
    private fun held(b: Bubble) {
        closeWheel()
        val acts = Lens.store.wheel.let { if (live && Act.LIVE !in it) it + Act.LIVE else it }
        if (acts.size == 1) return act(acts[0])
        val w = Wheel(this, acts, live, b.p.x + b.p.width / 2f, b.p.y + b.p.height / 2f, b.room.x + b.p.width, b.room.y + b.p.height,
            { startActivity(Intent(this, SettingsActivity::class.java).putExtra("wheel", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }) { closeWheel(); it?.let(::act) }
        if (runCatching { wm.addView(w, params(b.room.x + b.p.width, b.room.y + b.p.height, 0)) }.isSuccess) wheel = w else toast("Android has disconnected the bubble. Turn CanDo off and on again in Accessibility settings.")
    }

    private fun act(a: Act) {
        fun go(c: Class<*>, part: String? = null) = startActivity(Intent(this, c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply { if (c == PhrasesActivity::class.java || c == SettingsActivity::class.java) { addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK); putExtra("part", part) } })
        when (a) {
            Act.LIVE -> { Front.frozen?.away(); setLive(!live); toast(if (live) "Live labels on. Hold the bubble to stop." else "Live labels off") }
            Act.REPLY -> Front.frozen?.toReply() ?: if (Front.showing) toast("Open the chat first, then choose Reply.") else capture(reply = true)
            Act.SHOT -> shoot()
            Act.TALK -> go(TalkActivity::class.java)
            Act.CAMERA -> go(CameraActivity::class.java)
            Act.TEXT -> go(PasteActivity::class.java)
            Act.RECORD -> go(RecordActivity::class.java)
            Act.PHRASES -> go(PhrasesActivity::class.java, "phrases")
            Act.HOTEL -> go(PhrasesActivity::class.java, "hotel")
            Act.MONEY -> go(MoneyActivity::class.java)
            Act.ORDER -> Front.frozen?.toCard() ?: if (Front.showing) go(CardActivity::class.java) else capture(card = true)
            Act.TRIP -> go(TripActivity::class.java)
            Act.HELP -> go(PhrasesActivity::class.java)
            Act.SETTINGS -> go(SettingsActivity::class.java)
        }
    }

    /** The phone's own screenshot, saved with the others. Live labels stay in it, the bubble does not. */
    private fun shoot() {
        bubble?.visibility = View.INVISIBLE
        main.postDelayed({ if (!performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)) toast("This phone did not take a screenshot.") }, 150)
        main.postDelayed({ showBubble() }, 1_200)
    }

    @SuppressLint("ViewConstructor")
    private inner class Bubble(val p: LayoutParams) : View(this) {
        var active = false
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val panda = getDrawable(R.drawable.icon_front)!!
        private var downX = 0f; private var downY = 0f; private var startX = 0; private var startY = 0
        private var dragging = false; private var held = false
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val hold = Runnable {
            held = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            held(this)
        }

        // Where it rests, as a share of the room there is. In pixels it would fall outside the screen when the phone is turned.
        private var restX = .99f; private var restY = .35f

        var room = Point(); private set
        val turned get() = measure() != room

        private fun measure() = Point().also { @Suppress("DEPRECATION") getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(it); it.offset(-p.width, -p.height) }
        fun settle() { room = measure(); p.x = (room.x * restX).toInt(); p.y = (room.y * restY).toInt() }

        /** The display also reports changes of brightness or refresh rate, which must not disturb a drag. */
        fun place() { if (measure() != room) { settle(); if (isAttachedToWindow) wm.updateViewLayout(this, p) } }

        private fun move(x: Int, y: Int) {
            p.x = x.coerceIn(0, room.x); p.y = y.coerceIn(0, room.y)
            restX = p.x / room.x.toFloat(); restY = p.y / room.y.toFloat()
            wm.updateViewLayout(this, p)
        }

        init { contentDescription = getString(R.string.app_name) + ": tap to translate, hold for more" }

        /** It rests at the edge, where a swipe would otherwise mean Back. */
        override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) { systemGestureExclusionRects = listOf(Rect(0, 0, r - l, b - t)) }

        override fun onDraw(c: Canvas) {
            val r = width / 2f
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(11, 110, 99)
            c.drawCircle(r, r, r * .94f, paint)
            // The launcher icon's own art; its margin falls outside the circle, as it does on the home screen.
            val out = (width * .27f).toInt()
            panda.setBounds(-out, -out, width + out, height + out); panda.draw(c)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = r * if (active) .16f else .07f
            paint.color = if (active) Ui.CORAL else Ui.INK
            c.drawCircle(r, r, r * .92f, paint)
            if (!active) return
            paint.style = Paint.Style.FILL
            c.drawRoundRect(r * .38f, r * 1.42f, r * 1.62f, r * 1.98f, r * .28f, r * .28f, paint)
            paint.color = Ui.DARK; paint.textAlign = Paint.Align.CENTER; paint.isFakeBoldText = true; paint.textSize = r * .44f
            c.drawText("LIVE", r, r * 1.7f - (paint.ascent() + paint.descent()) / 2, paint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; dragging = false; held = false
                    postDelayed(hold, 400)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && hypot(e.rawX - downX, e.rawY - downY) > slop) { dragging = true; removeCallbacks(hold) }
                    if (held) wheel?.steer(e.rawX, e.rawY)
                    else if (dragging) {
                        move(startX + (e.rawX - downX).toInt(), startY + (e.rawY - downY).toInt())
                    }
                }
                MotionEvent.ACTION_UP -> { removeCallbacks(hold); if (held) wheel?.release() else if (!dragging) { val frozen = Front.frozen; if (frozen != null) frozen.away() else if (Front.showing) { held(this); wheel?.release() } else capture() } } // a translated screen goes away again; our other pages are in English already, so there the choices
                MotionEvent.ACTION_CANCEL -> { removeCallbacks(hold); if (held) closeWheel() }
            }
            return true
        }
    }

    private class Overlay(ctx: Context) : View(ctx) {
        var lines: List<Line> = emptyList()
        var ring: Rect? = null
        var hole: Rect? = null // the bubble, which our labels would otherwise cover
        var dx = 0; var dy = 0
        private val d = resources.displayMetrics.density
        private val labels = Labels(d)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun onDraw(c: Canvas) {
            val at = IntArray(2).also { getLocationOnScreen(it) }
            c.translate(-at[0].toFloat(), -at[1].toFloat())
            hole?.let { c.clipOutPath(Path().apply { addOval(RectF(it), Path.Direction.CW) }) }
            labels.draw(c, lines, dx.toFloat(), (width + at[0]).toFloat()) {
                RectF(it.left + dx.toFloat(), it.top + dy.toFloat(), it.right + dx.toFloat(), it.bottom + dy.toFloat())
            }
            ring?.let { drawRing(c, RectF(it), d, paint) }
        }
    }

    companion object {
        private const val LOOKS = 4
        private const val GAP = 350L // Android allows a picture every 333 ms
        private const val QUIET = 160L // scroll events come about every 120 ms while a page moves

        var instance: LensService? = null
            private set

        fun drawRing(c: Canvas, r: RectF, d: Float, p: Paint) {
            r.inset(-6 * d, -6 * d)
            p.color = Color.WHITE; p.strokeWidth = 6 * d
            c.drawRoundRect(r, 10 * d, 10 * d, p)
            p.color = Color.rgb(214, 40, 40); p.strokeWidth = 3 * d
            c.drawRoundRect(r, 10 * d, 10 * d, p)
        }
    }
}
