package dev.screenlens

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Something that holding the bubble can do. [label] has to fit in a small circle. */
enum class Act(val id: String, val label: String, val what: String, val icon: Int) {
    TALK("talk", "Talk", "Talk", R.drawable.ic_talk),
    REPLY("reply", "Reply", "Quick reply", R.drawable.ic_reply),
    CAMERA("camera", "Camera", "Camera", R.drawable.ic_camera),
    SHOT("shot", "Screenshot", "Screenshot", R.drawable.ic_shot),
    TEXT("text", "Text", "Text", R.drawable.ic_text),
    LIVE("live", "Live", "Live labels", R.drawable.ic_live),
    RECORD("record", "Record", "Record", R.drawable.ic_mic),
    PHRASES("phrases", "Phrases", "Phrases", R.drawable.ic_people),
    HOTEL("hotel", "Hotel", "My hotel", R.drawable.ic_hotel),
    MONEY("money", "Money", "Money", R.drawable.ic_money),
    ORDER("order", "Order", "Order card", R.drawable.ic_order),
    TRIP("trip", "Trip", "My trip", R.drawable.ic_trip),
    HELP("help", "Emergency", "Emergency", R.drawable.ic_help),
    SETTINGS("settings", "Settings", "Settings", R.drawable.ic_settings),
}

/** Where the choices stand and which one is meant. Nothing here needs Android. */
object WheelLogic {
    const val MOST = 6
    val FIRST = listOf(Act.TALK, Act.REPLY, Act.CAMERA, Act.SHOT, Act.LIVE, Act.SETTINGS)

    /** Never empty: a hold that does nothing looks broken. */
    fun read(s: String) = s.split(',').mapNotNull { id -> Act.entries.firstOrNull { it.id == id } }.distinct().take(MOST).ifEmpty { FIRST }
    fun write(l: List<Act>) = l.joinToString(",") { it.id }
    /** Pressed in Settings: in at the end, or out. The last one stays, and no more than [MOST] go in. */
    fun toggle(l: List<Act>, a: Act) = if (a in l) (l - a).ifEmpty { l } else if (l.size < MOST) l + a else l

    class Spots(val radius: Float, val angles: List<Float>) {
        fun x(i: Int) = radius * cos(angles[i] * PI / 180).toFloat()
        fun y(i: Int) = radius * sin(angles[i] * PI / 180).toFloat()
    }

    /**
     * [n] places around ([cx], [cy]), all of them on a screen of [w] by [h] with [side] free beside and [ends] above and below their middles.
     * At an edge they fan out to where there is room; in a corner they stand further away. [apart] is the least distance between two.
     * Angles are in degrees, clockwise from the right, as the screen counts. The first is the highest, or the leftmost of a flat fan.
     */
    fun place(cx: Float, cy: Float, w: Float, h: Float, n: Int, near: Float, apart: Float, side: Float, ends: Float): Spots {
        var best = Spots(near, emptyList()); var most = -1f
        var r = near
        while (r <= maxOf(near, minOf(w, h))) {
            val fits = BooleanArray(360) { val a = it * PI / 180; val x = cx + r * cos(a); val y = cy + r * sin(a); x >= side && x <= w - side && y >= ends && y <= h - ends }
            var from = 270 - 180; var room = 360 // all around: a fan above the finger, where the hand hides nothing
            if (fits.any { !it }) {
                from = 0; room = 0
                for (s in 0 until 360) if (fits[s] && !fits[(s + 359) % 360]) { var k = 1; while (fits[(s + k) % 360]) k++; if (k > room) { room = k; from = s } }
            }
            val span = minOf(room - 1, 180).toFloat(); val middle = from + (if (room == 360) 180f else (room - 1) / 2f)
            val step = if (n < 2) 0f else minOf(span / (n - 1), 50f)
            val gap = if (n < 2) apart else 2 * r * sin(step / 2 * PI / 180).toFloat()
            if (room > 0 && gap > most) { most = gap; best = Spots(r, List(n) { middle + (it - (n - 1) / 2f) * step }) }
            if (most >= apart) break
            r += near / 20
        }
        if (best.angles.isEmpty()) return best
        val l = best.angles.size - 1
        val dx = best.x(l) - best.x(0); val dy = best.y(l) - best.y(0)
        return if (if (abs(dy) > abs(dx)) dy < 0 else dx < 0) Spots(best.radius, best.angles.reversed()) else best
    }

    /** The choice the finger went towards, or -1 while it has not left the middle or goes where there is none. */
    fun aim(s: Spots, dx: Float, dy: Float, dead: Float): Int {
        if (hypot(dx, dy) < dead) return -1
        val a = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
        fun off(i: Int) = abs(((a - s.angles[i]) % 360 + 540) % 360 - 180)
        return s.angles.indices.minByOrNull(::off)?.takeIf { off(it) <= 40 } ?: -1
    }

    /** The choice under a finger that taps, or -1. */
    fun under(s: Spots, dx: Float, dy: Float, reach: Float) = s.angles.indices.firstOrNull { hypot(dx - s.x(it), dy - s.y(it)) <= reach } ?: -1
}

/**
 * The choices around the held bubble, over the whole screen. The finger that opened it steers it through [steer]; when that finger lets go
 * without having gone anywhere, the choices stay and can be tapped. [cx], [cy]: the middle of the bubble.
 */
@SuppressLint("ViewConstructor")
class Wheel(ctx: Context, private val acts: List<Act>, private val live: Boolean, private val cx: Float, private val cy: Float, private val w: Int, private val h: Int, private val edit: () -> Unit, private val done: (Act?) -> Unit) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val spots = WheelLogic.place(cx, cy, w.toFloat(), h.toFloat(), acts.size, 116 * d, 78 * d, 40 * d, (if (w > h) 44 else 64) * d)
    private val icons = acts.map { ctx.getDrawable(it.icon)!!.mutate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val hole = Path().apply { addCircle(cx, cy, 25 * d, Path.Direction.CW) }
    private var on = -1
    private var went = false // out of the middle at least once
    private var open = 0f
    private var stays = false // the finger is off, so there is time to change what is here
    private val change = android.graphics.RectF().apply { val y = if (cy > h * .7f) 110 * d else h - 110 * d; set(w / 2f - 84 * d, y - 26 * d, w / 2f + 84 * d, y + 26 * d) }
    private val grow = ValueAnimator.ofFloat(0f, 1f).apply { duration = 140; interpolator = DecelerateInterpolator(); addUpdateListener { open = it.animatedValue as Float; invalidate() } }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO } // it is no news about the app behind it
    override fun onAttachedToWindow() { super.onAttachedToWindow(); grow.start() }
    override fun onDetachedFromWindow() { grow.cancel(); super.onDetachedFromWindow() }

    private fun choose(i: Int) { if (i == on) return; on = i; if (i >= 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); invalidate() }

    fun steer(x: Float, y: Float) { val dx = x - cx; val dy = y - cy; if (hypot(dx, dy) >= DEAD * d) went = true; choose(WheelLogic.aim(spots, dx, dy, DEAD * d)) }
    fun release() { if (on >= 0) done(acts[on]) else if (went) done(null) else { stays = true; invalidate() } }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = WheelLogic.under(spots, e.rawX - cx, e.rawY - cy, 42 * d)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> choose(i)
            MotionEvent.ACTION_UP -> if (i < 0 && stays && change.contains(e.rawX, e.rawY)) { done(null); edit() } else done(acts.getOrNull(i))
            MotionEvent.ACTION_CANCEL -> choose(-1)
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        val at = IntArray(2).also { getLocationOnScreen(it) }
        c.translate(-at[0].toFloat(), -at[1].toFloat())
        c.save(); c.clipOutPath(hole); c.drawColor(Color.argb((190 * open).toInt(), 10, 11, 14)); c.restore()
        for (i in acts.indices) {
            val a = acts[i]; val hot = i == on; val running = a == Act.LIVE && live
            val x = cx + spots.x(i) * open; val y = cy + spots.y(i) * open; val r = (if (hot) 40 else 35) * d * open
            val fill = if (hot) Ui.ACCENT else if (running) Ui.CORAL else Ui.RAISED; val ink = Ui.onto(fill)
            paint.style = Paint.Style.FILL; paint.color = fill; c.drawCircle(x, y, r, paint)
            if (!hot) { paint.style = Paint.Style.STROKE; paint.strokeWidth = d; paint.color = Ui.LINE; c.drawCircle(x, y, r, paint) }
            val s = (12 * d * open).toInt(); val up = (9 * d * open).toInt()
            icons[i].apply { setTint(ink); setBounds(x.toInt() - s, y.toInt() - up - s, x.toInt() + s, y.toInt() - up + s); draw(c) }
            val t = if (running) "Stop live" else a.label
            words.color = ink; words.textSize = 12.5f * d * Lens.store.textScale * open
            val wide = words.measureText(t); val fit = 58 * d * open
            if (wide > fit) words.textSize *= fit / wide
            c.drawText(t, x, y + 17 * d * open, words)
        }
        if (!stays) return
        paint.style = Paint.Style.FILL; paint.color = Ui.RAISED; c.drawRoundRect(change, 26 * d, 26 * d, paint)
        words.color = Ui.INK; words.textSize = 15 * d; c.drawText("Change choices", change.centerX(), change.centerY() - (words.ascent() + words.descent()) / 2, words)
    }

    private companion object { const val DEAD = 38 }
}
