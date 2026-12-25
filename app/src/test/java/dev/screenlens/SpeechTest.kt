package dev.screenlens

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import kotlin.math.sin

class SpeechTest {
    /** The original network's own answers to the same made-up sound. */
    private val original = floatArrayOf(0.9461f, 0.9338f, 0.8977f, 0.8236f, 0.8044f, 0.6436f, 0.4574f, 0.1621f, 0.1584f, 0.0939f, 0.1054f, 0.1602f, 0.1065f, 0.3533f, 0.7838f, 0.7856f, 0.4319f, 0.2755f, 0.3577f, 0.1596f, 0.1883f, 0.4474f, 0.3076f, 0.1139f, 0.0817f, 0.0517f, 0.039f, 0.0862f, 0.0474f, 0.0576f)

    @Test fun `hears what the original network hears`() {
        val ear = Speech(File("src/main/assets/speech.bin").readBytes())
        val x = ShortArray(32000) { i -> ((sin(i * .05) * sin(i * .0011) * .3 + sin(i * .13 + 3 * sin(i * .0007)) * .2 * (if (sin(i * .0009) > 0) 1 else 0)) * 32768).toInt().toShort() }
        original.forEachIndexed { i, want -> assertEquals("step $i", want, ear.hear(x, i * Speech.STEP), .001f) }
        ear.reset()
        assertEquals("the same after a reset", original[0], ear.hear(x), .001f)
        val t = System.nanoTime(); repeat(300) { ear.hear(x, 512) }; println("one step: ${(System.nanoTime() - t) / 300_000} us")
    }
}
