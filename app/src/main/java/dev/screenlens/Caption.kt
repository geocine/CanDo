package dev.screenlens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.util.concurrent.Executors
import kotlin.math.abs

/** What is being recorded, in English, over whatever app is open: a video, mostly. Drag it up or down, touch it for the recorder, or close it. */
class Caption(private val on: Context, private val wm: WindowManager, private val params: (Int, Int) -> LayoutParams) {
    private val desk = Executors.newSingleThreadExecutor()
    private var box: Box? = null
    private var free = false // our own pages, the lock screen and pictures of the screen go without
    private var tape = 0L
    private var shut = false // closed by the reader, for this recording
    private var newest = 0L
    private var said = ""
    // Each goes when it has been up long enough to read. Trouble does not bring back an old sentence, nor the other way round.
    private var linesUp = false; private var noteUp = false
    private var state = State()
    private data class State(val before: String = "", val now: String = "", val note: String = "")

    private val changed: () -> Unit = { look() }
    private val oldLines = Runnable { linesUp = false; draw() }
    private val oldNote = Runnable { noteUp = false; draw() }
    init { TapeService.watchers += changed; Lens.scribe.watchers += changed; look() }

    fun close() { TapeService.watchers -= changed; Lens.scribe.watchers -= changed; Lens.main.removeCallbacks(oldLines); Lens.main.removeCallbacks(oldNote); down(); desk.shutdown() }
    fun show(yes: Boolean) { if (free != yes) { free = yes; draw() } }
    fun place() { box?.place() }

    private fun look() {
        val id = TapeService.now
        if (id == null) { tape = 0; state = State(); draw(); return }
        if (id != tape) { tape = id; shut = false; newest = 0; said = ""; linesUp = false; noteUp = false; state = State() }
        if (shut || desk.isShutdown) return
        desk.execute {
            val want = Lens.tapes.tape(id)?.want == true
            val two = if (want) Lens.tapes.newest(id, 2) else emptyList()
            Lens.main.post { if (id == tape && !desk.isShutdown) take(want, two) }
        }
    }

    private fun take(want: Boolean, two: List<Bit>) {
        val last = two.lastOrNull()
        val note = TapeService.trouble.ifEmpty { if (want) Lens.scribe.trouble else "" }
        state = State(two.dropLast(1).lastOrNull()?.takeIf { last!!.a - it.b < 8_000 }?.let(TapeLogic::caption).orEmpty(), last?.let(TapeLogic::caption).orEmpty(), note)
        // Better words for the same sentence do not keep it up longer.
        if (last != null && last.id != newest) { newest = last.id; linesUp = true; Lens.main.removeCallbacks(oldLines); Lens.main.postDelayed(oldLines, TapeLogic.stay(state.now)) }
        if (note != said) { said = note; noteUp = true; Lens.main.removeCallbacks(oldNote); Lens.main.postDelayed(oldNote, TapeLogic.stay(note)) }
        draw()
    }

    private fun draw() {
        val s = State(if (linesUp) state.before else "", if (linesUp) state.now else "", if (noteUp) state.note else "")
        if (!free || shut || TapeService.now == null || s.now.isEmpty() && s.note.isEmpty()) return down()
        val b = box ?: Box().also { it.settle(); if (runCatching { wm.addView(it, it.p) }.isFailure) return; box = it }
        b.fill(s)
    }
    private fun down() { box?.let { runCatching { wm.removeViewImmediate(it) } }; box = null }

    @SuppressLint("ViewConstructor")
    private inner class Box : FrameLayout(on) {
        val p = params(0, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL }
        private val ui = Ui(on)
        private val before = ui.text("", 14f, Ui.MUTED).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        private val now = ui.text("", 19f, bold = true).apply { maxLines = 9; ellipsize = TextUtils.TruncateAt.END }
        private val note = ui.text("", 14f, Ui.WARN)
        private var room = Point(); private var from = 0; private var y0 = 0f; private var moved = false
        private val slop = ViewConfiguration.get(on).scaledTouchSlop

        init {
            // Its changes are no news about the app behind it.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            background = ui.box(android.graphics.Color.argb(235, 10, 11, 14), 18, Ui.LINE)
            val lines = ui.column().apply {
                setPadding(ui.dp(16), ui.dp(10), ui.dp(4), ui.dp(12))
                for (v in listOf(before, now, note)) addView(v, LinearLayout.LayoutParams(-1, -2))
            }
            addView(LinearLayout(on).apply {
                addView(lines, LinearLayout.LayoutParams(0, -2, 1f))
                val x: Button = ui.icon(R.drawable.ic_close, "Close") { shut = true; draw() }.apply { background = null; setPadding(0, 0, 0, 0); foregroundTintList = android.content.res.ColorStateList.valueOf(Ui.MUTED) }
                addView(x, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
            }, LayoutParams(-1, -2))
        }
        override fun getAccessibilityClassName(): CharSequence = "android.view.View"

        fun fill(s: State) {
            fun set(v: android.widget.TextView, t: String) { if (v.text.toString() != t) v.text = t; v.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE }
            val long = s.now.length > 130 // somebody who talks fast: all of it, in place of the line before
            now.textSize = (if (long) 17f else 19f) * Lens.store.textScale
            set(before, if (long) "" else s.before); set(now, s.now); set(note, s.note)
        }

        private fun measure() = Point().also { @Suppress("DEPRECATION") on.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(it) }
        fun settle() { room = measure(); p.width = minOf(room.x - ui.dp(24), ui.dp(620)); p.y = (room.y * Lens.store.captionAt).toInt() }
        fun place() { if (measure() != room) { settle(); if (isAttachedToWindow) wm.updateViewLayout(this, p) } }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { y0 = e.rawY; from = p.y; moved = false }
            return e.actionMasked == MotionEvent.ACTION_MOVE && abs(e.rawY - y0) > slop
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && abs(e.rawY - y0) > slop) moved = true
                    if (moved) { p.y = (from + (y0 - e.rawY).toInt()).coerceIn(0, maxOf(0, room.y - height - ui.dp(24))); wm.updateViewLayout(this, p) }
                }
                MotionEvent.ACTION_UP -> if (moved) Lens.store.captionAt = p.y / room.y.toFloat()
                    else on.startActivity(android.content.Intent(on, RecordActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            return true
        }
    }
}
