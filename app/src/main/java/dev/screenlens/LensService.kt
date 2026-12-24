package dev.screenlens

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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
    private var live = false
    @Volatile private var generation = 0
    private var firstChange = 0L
    private var busy = false
    @Volatile private var lastGrid: IntArray? = null
    private var current = ""
    private var settleUntil = 0L

    private var lastScroll = 0L
    private var liveSince = 0L
    /** Cells whose labels were taken down because a banner slid, even if the picture ends up the same. */
    @Volatile private var dirty: BooleanArray? = null
    private val main = Handler(Looper.getMainLooper()) // our own, so everything pending dies with the service

    private val liveTick = Runnable { liveCapture() }
    private val screenState = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_OFF) { setLive(false); clearOverlay() }
            // Unlocking says so itself; the lock may still be closing at that moment.
            locked = i.action != Intent.ACTION_USER_PRESENT && isLocked()
            showBubble(!Front.showing)
        }
    }

    /** The button is not drawn on the lock screen or the always-on display. */
    private var locked = false

    private fun isLocked() = !getSystemService(PowerManager::class.java).isInteractive ||
        getSystemService(KeyguardManager::class.java).isKeyguardLocked

    override fun onServiceConnected() {
        instance = this
        wm = getSystemService(WindowManager::class.java)
        registerReceiver(screenState, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) })
        locked = isLocked()
        addBubble()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        instance = null
        live = false; generation++
        main.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(screenState) }
        clearOverlay()
        bubble?.let { runCatching { wm.removeView(it) } }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        // Our own labels, ring and bubble also raise events; they are not the app moving.
        // They arrive as a bare View; checking the window list instead loses a race with the window being added.
        if (pkg == packageName && moved(e) && e.className == "android.view.View") return
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            current = pkg
            if (locked && !isLocked()) { locked = false; showBubble(!Front.showing) } // in case the unlock was not announced
        }
        if (pkg == packageName && e.className?.startsWith("dev.screenlens.Lens") == true) { clearOverlay(); return }
        val slider = if (e.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) smallSlider(e) else null
        if (slider != null) { // a sliding banner: only its own labels are out of date
            generation++
            overlay?.let { markDirty(Rect(slider).apply { offset(-it.dx, -it.dy) }) }
            overlay?.apply { lines = lines.filterNot { slider.contains(it.cx.toInt() + dx, it.cy.toInt() + dy) }; invalidate() }
        } else if (moved(e) && System.currentTimeMillis() > settleUntil) { // labels must never sit on a screen that moved
            generation++ // drops a reading still in progress
            lastGrid = null; dirty = null
            if (e.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) lastScroll = System.currentTimeMillis()
            clearOverlay()
        }
        if (live) schedule()
    }

    private fun markDirty(r: Rect) {
        val w = resources.displayMetrics.widthPixels; val h = maxOf(resources.displayMetrics.heightPixels, r.bottom)
        dirty = (dirty?.clone() ?: BooleanArray(COLS * ROWS)).also { d ->
            for (y in (r.top * ROWS / h - 1).coerceAtLeast(0)..(r.bottom * ROWS / h + 1).coerceAtMost(ROWS - 1))
                for (x in (r.left * COLS / w).coerceIn(0, COLS - 1)..(r.right * COLS / w).coerceIn(0, COLS - 1)) d[y * COLS + x] = true
        }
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
        liveSince = System.currentTimeMillis()
        generation++
        lastGrid = null
        listen(on)
        bubble?.apply { active = on; invalidate() }
        main.removeCallbacks(liveTick)
        if (on) schedule() else clearOverlay()
    }

    /** Content and scroll events are frequent, so subscribe only while something needs them. */
    private fun listen(all: Boolean) {
        serviceInfo = serviceInfo.apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                if (all) AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED else 0
        }
    }

    /** Waits for quiet, but not for ever: an animated banner would otherwise block it. */
    private fun schedule() {
        val now = System.currentTimeMillis()
        if (firstChange == 0L) firstChange = now
        main.removeCallbacks(liveTick)
        main.postDelayed(liveTick, (firstChange + (if (saving) 4000 else 1500) - now).coerceIn(50, if (now - lastScroll < 500) 250 else if (saving) 1500 else 600)) // a scroll that stopped is ready at once
    }

    private val saving get() = getSystemService(PowerManager::class.java).isPowerSaveMode

    private fun liveCapture() {
        firstChange = 0
        if (!live) return
        if (System.currentTimeMillis() - liveSince > 15 * 60_000) { setLive(false); toast("Live labels turned off after 15 minutes to save battery."); return }
        if (busy) { schedule(); return }
        if (rootInActiveWindow?.packageName == packageName && current.startsWith("dev.screenlens") && (LensActivity.visible || Front.showing)) return
        val gen = ++generation
        busy = true
        val window = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
        val at = Rect().also { window?.getBoundsInScreen(it) }
        val shown = overlay?.takeIf { it.ring == null && it.dx == at.left && it.dy == at.top }?.lines
        val before = lastGrid; val stale = dirty
        val done = { b: Bitmap?, error: Int ->
            if (b == null) { busy = false; if (live && error == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) schedule() }
            else Lens.work.execute {
                var grid: IntArray? = null
                val lines = runCatching {
                    val now = grid(b); grid = now
                    val cells = if (before == null || shown == null) null else changes(before, now).also { c -> stale?.forEachIndexed { i, s -> if (s) c[i] = true } }
                    // Only the rows that changed are read again; a moving banner should not cost a whole screen.
                    val band = if (cells == null) 0 until b.height else TextLogic.band(shown!!, cells, COLS, ROWS, b.height)
                    if (band == null) null else {
                        val nodes = if (at.left == 0 && at.top == 0) runCatching { nodes() }.getOrDefault(emptyList()) else emptyList()
                        val new = Lens.read(Shot(b, "", nodes), band.takeIf { cells != null && it.last - it.first > 40 && it.last - it.first < b.height * 7 / 10 })
                        // Known words appear at once; the rest fill in as they are translated.
                        Lens.translateLocal(new, instant = true) { gen == generation }
                        val all = if (cells == null) new else TextLogic.steady(shown!!, new, cells, COLS, ROWS, b.width, b.height)
                        main.post { if (live && gen == generation) showLabels(all, at) }
                        Lens.translateLocal(new, progress = { main.post { if (gen == generation) overlay?.invalidate() } }) { gen == generation }
                        all
                    }
                }.getOrNull()
                b.recycle()
                main.post {
                    busy = false
                    if (lines != null && live && gen == generation) { showLabels(lines, at); lastGrid = grid; dirty = null }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 34 && window != null) {
            takeScreenshotOfWindow(window.id, Lens.grab, callback(done)) // does not include our own labels
        } else {
            at.setEmpty()
            clearOverlay()
            bubble?.visibility = View.INVISIBLE
            main.postDelayed({
                takeScreenshot(Display.DEFAULT_DISPLAY, Lens.grab, callback { b, e -> showBubble(!Front.showing); done(b, e) })
            }, 100)
        }
    }

    /** Averages of about 4x4 pixels, fine enough that one changed digit in a price is noticed. */
    private fun grid(b: Bitmap): IntArray {
        val half = Bitmap.createScaledBitmap(b, COLS * FINE * 2, ROWS * FINE * 2, true)
        val s = Bitmap.createScaledBitmap(half, COLS * FINE, ROWS * FINE, true)
        return IntArray(s.width * s.height).also { s.getPixels(it, 0, s.width, 0, 0, s.width, s.height) }
    }

    private fun changes(a: IntArray, b: IntArray) = BooleanArray(COLS * ROWS).also { out ->
        for (i in a.indices) if (a[i] != b[i] &&
            abs(Color.red(a[i]) - Color.red(b[i])) + abs(Color.green(a[i]) - Color.green(b[i])) + abs(Color.blue(a[i]) - Color.blue(b[i])) > 60)
            out[i / (COLS * FINE) / FINE * COLS + i % (COLS * FINE) / FINE] = true
    }

    // ---- capture on demand ---------------------------------------------------------------------

    private fun capture(attempt: Int = 0) {
        generation++ // live work must not hold this up
        lastGrid = null; dirty = null
        clearOverlay()
        bubble?.visibility = View.INVISIBLE
        // Give the compositor time to drop the bubble before the picture is taken.
        main.postDelayed({
            takeScreenshot(Display.DEFAULT_DISPLAY, Lens.grab, callback { b, error ->
                if (b == null && error == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && attempt < 3) {
                    main.postDelayed({ capture(attempt + 1) }, 350)
                    return@callback
                }
                showBubble(!Front.showing)
                if (b == null) { toast("Could not read this screen (error $error)"); return@callback }
                val app = rootInActiveWindow?.packageName?.toString() ?: current
                Lens.work.execute {
                    val nodes = runCatching { nodes() }.getOrDefault(emptyList())
                    main.post {
                        Lens.pending = Shot(b, app, nodes)
                        startActivity(Intent(this, LensActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
                    }
                }
            })
        }, 120)
    }

    private fun callback(done: (Bitmap?, Int) -> Unit) = object : TakeScreenshotCallback {
        override fun onSuccess(r: ScreenshotResult) {
            val b = r.hardwareBuffer.use { buf ->
                Bitmap.wrapHardwareBuffer(buf, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
            }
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

    private fun showLabels(lines: List<Line>, at: Rect) {
        // Reuse the layer that is up: taking it down and adding another blanks every label for a moment.
        val up = overlay?.takeIf { it.ring == null }
        if (up == null) clearOverlay()
        val o = up ?: Overlay(this)
        o.lines = lines; o.dx = at.left; o.dy = at.top
        o.hole = bubble?.p?.let { p -> Rect(p.x, p.y, p.x + p.width, p.y + p.height) }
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
            if (shot.app.isNotEmpty() && app != shot.app) {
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
        lastGrid = null; dirty = null
        val o = Overlay(this).also { it.ring = r }
        overlay = o
        settleUntil = System.currentTimeMillis() + 500 // the app underneath is still coming back
        addOverlay(o)
        listen(true)
        main.postDelayed({ if (overlay === o) clearOverlay() }, 10_000)
    }

    fun showBubble(on: Boolean) { if (!on && live) clearOverlay() // labels for the app behind do not belong on our own page
        bubble?.visibility = if (on && !locked) View.VISIBLE else View.INVISIBLE }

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
        val d = resources.displayMetrics
        val size = (50 * d.density).toInt()
        val p = params(size, size, 0).apply { x = d.widthPixels - size - 8; y = d.heightPixels / 3 }
        bubble = Bubble(p).also { wm.addView(it, p) }
        showBubble(!Front.showing)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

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
            setLive(!live)
            toast(if (live) "Live labels on. Hold the bubble to stop." else "Live labels off")
        }

        init { contentDescription = getString(R.string.app_name) + ": tap to translate, hold for live labels" }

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
                    postDelayed(hold, 500)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && hypot(e.rawX - downX, e.rawY - downY) > slop) { dragging = true; removeCallbacks(hold) }
                    if (dragging && !held) {
                        p.x = startX + (e.rawX - downX).toInt(); p.y = startY + (e.rawY - downY).toInt()
                        wm.updateViewLayout(this, p)
                    }
                }
                MotionEvent.ACTION_UP -> { removeCallbacks(hold); if (!dragging && !held) capture() }
                MotionEvent.ACTION_CANCEL -> removeCallbacks(hold)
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
        private const val COLS = 54
        private const val ROWS = 120
        private const val FINE = 5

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
