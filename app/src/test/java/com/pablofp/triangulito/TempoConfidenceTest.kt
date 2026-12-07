package com.pablofp.triangulito

import org.junit.Test
import kotlin.random.Random

/**
 * What confidence do real signals actually produce?
 *
 * This exists because a number was picked by feel and it silently switched the whole feature
 * off: the tracker refused to report anything below 0.25, real music never reached it, and the
 * robot kept dancing at whatever tempo was last saved. The robot's own command log showed 311
 * commands received and not one of them a tempo.
 *
 * So: measure, print, and choose the floor from the numbers. Clean pulses are the easy end,
 * white noise is the floor that has to be rejected, and the dense case in the middle is what
 * music looks like - onsets on the beat, on the eighths, on the sixteenths, plus things that
 * are not on any grid at all.
 */
class TempoConfidenceTest {

    private val blockMs = 1024f / 44100f * 1000f
    private fun blocks(seconds: Float) = (seconds * 1000f / blockMs).toInt()

    private fun confidenceOf(name: String, seconds: Float, signal: (Int) -> Float): Float {
        val t = TempoTracker()
        repeat(blocks(seconds)) { t.push(signal(it)) }
        println("CONFIANZA  %-28s %.3f   bpm=%s".format(name, t.confidence, t.bpm?.toInt()))
        return t.confidence
    }

    @Test
    fun `medir la confianza de cada tipo de señal`() {
        val beat = 21                    // about 123 BPM

        confidenceOf("pulso limpio", 10f) { i ->
            if (i % beat == 0) 1f else 0.02f * Random(i).nextFloat()
        }

        confidenceOf("pulso + corcheas", 10f) { i ->
            when {
                i % beat == 0 -> 1f
                i % (beat / 2) == 0 -> 0.7f
                else -> 0.02f * Random(i).nextFloat()
            }
        }

        // Closer to music: a grid down to sixteenths, uneven strengths, a noisy floor that is
        // not negligible, and onsets that fall off the grid entirely.
        confidenceOf("denso tipo musica", 12f) { i ->
            val rnd = Random(i * 31)
            var v = 0.15f * rnd.nextFloat()
            if (i % beat == 0) v += 1f
            if (i % (beat / 2) == 0) v += 0.55f
            if (i % (beat / 4) == 0) v += 0.3f
            if (rnd.nextFloat() < 0.04f) v += 0.5f        // off-grid hits
            v
        }

        // Same, but with the beat barely louder than everything else around it.
        confidenceOf("denso, bombo apenas arriba", 12f) { i ->
            val rnd = Random(i * 17)
            var v = 0.3f * rnd.nextFloat()
            if (i % beat == 0) v += 0.6f
            if (i % (beat / 2) == 0) v += 0.5f
            if (i % (beat / 4) == 0) v += 0.45f
            if (rnd.nextFloat() < 0.08f) v += 0.5f
            v
        }

        confidenceOf("ruido blanco", 10f) { i -> Random(i * 7).nextFloat() }

        confidenceOf("nivel constante", 10f) { 0.5f }
    }
}
