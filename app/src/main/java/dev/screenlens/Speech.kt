package dev.screenlens

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Tells speech from street noise, 32 ms at a time: the Silero VAD network (MIT licence) in plain Kotlin, so it needs no library.
 * [weights] is assets/speech.bin. About a million multiplications for each step, under 1 % of one processor core.
 */
class Speech(weights: ByteArray) {
    private val all = ByteBuffer.wrap(weights).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    private fun take(n: Int) = FloatArray(n).also { all.get(it) }
    private val waves = take(258 * 256)

    private inner class Layer(val from: Int, val to: Int, val step: Int) {
        val w = take(to * from * 3); val b = take(to)
        /** [x] holds [from] rows of [t] values. A row of width 3 slides over them. */
        fun run(x: FloatArray, t: Int): FloatArray {
            val out = (t - 1) / step + 1; val y = FloatArray(to * out)
            for (o in 0 until to) for (p in 0 until out) {
                var s = b[o]; val mid = p * step
                for (k in 0..2) { val at = mid + k - 1; if (at < 0 || at >= t) continue
                    var i = 0; while (i < from) { s += w[(o * from + i) * 3 + k] * x[i * t + at]; i++ } }
                y[o * out + p] = if (s > 0) s else 0f
            }
            return y
        }
    }
    private val layers = listOf(Layer(129, 128, 1), Layer(128, 64, 2), Layer(64, 64, 2), Layer(64, 128, 1))
    private val wi = take(512 * 128); private val wh = take(512 * 128); private val bi = take(512); private val bh = take(512)
    private val last = take(128); private val lastB = take(1)[0]

    private val h = FloatArray(128); private val c = FloatArray(128)
    private val x = FloatArray(640) // 64 old samples, 512 new ones, 64 mirrored

    fun reset() { h.fill(0f); c.fill(0f); x.fill(0f) }

    /** How likely these [STEP] samples (16 kHz, one channel) hold speech, 0 to 1. */
    fun hear(pcm: ShortArray, from: Int = 0): Float {
        System.arraycopy(x, 512, x, 0, 64)
        for (i in 0 until STEP) x[64 + i] = pcm[from + i] / 32768f
        for (i in 0 until 64) x[576 + i] = x[574 - i]
        var y = FloatArray(129 * 4)
        for (t in 0..3) for (f in 0 until 129) {
            var re = 0f; var im = 0f; val a = f * 256; val b = (f + 129) * 256; val at = t * 128
            for (i in 0 until 256) { val v = x[at + i]; re += v * waves[a + i]; im += v * waves[b + i] }
            y[f * 4 + t] = sqrt(re * re + im * im)
        }
        var t = 4
        for (l in layers) { y = l.run(y, t); t = (t - 1) / l.step + 1 }
        val g = FloatArray(512)
        for (o in 0 until 512) { var s = bi[o] + bh[o]; for (i in 0 until 128) s += wi[o * 128 + i] * y[i] + wh[o * 128 + i] * h[i]; g[o] = s }
        var out = lastB
        for (i in 0 until 128) {
            c[i] = sigmoid(g[128 + i]) * c[i] + sigmoid(g[i]) * tanh(g[256 + i])
            h[i] = sigmoid(g[384 + i]) * tanh(c[i])
            if (h[i] > 0) out += last[i] * h[i]
        }
        return sigmoid(out)
    }

    private fun sigmoid(v: Float) = 1f / (1f + exp(-v))

    companion object { const val STEP = 512 }
}
