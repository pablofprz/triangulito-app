package com.pablofp.triangulito

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * What happens when the estimate flips between a tempo and double it.
 *
 * This is the failure that averaging cannot survive, and it is not a corner case: a backbeat
 * makes the pattern genuinely repeat every two beats, so both answers are defensible and the
 * correlation changes its mind as the arrangement does. Averaging 140 and 70 gives 105, which
 * is the tempo of nothing at all - and the robot dances to it.
 */
class OctaveTest {

    /** Drives the smoothing directly, with the estimates a flipping tracker would produce. */
    private fun feed(vararg raw: Float): List<Float> {
        val t = TempoTracker()
        return raw.map { t.settle(it) }
    }

    @Test
    fun `un parpadeo de octava no arrastra el tempo al medio`() {
        // Settled at 140, then one estimate at half, then back.
        val out = feed(140f, 140f, 140f, 70f, 140f, 140f)
        for (v in out) {
            assertTrue("se fue al medio: $v", abs(v - 140f) < 6f)
        }
    }

    @Test
    fun `alternar entre las dos octavas se queda en una, no en el promedio`() {
        val out = feed(144f, 72f, 144f, 72f, 144f, 72f, 144f, 72f)
        // Whatever it settles on has to BE one of the two, not something between them.
        val last = out.last()
        val nearOne = abs(last - 144f) < 10f || abs(last - 72f) < 10f
        assertTrue("terminó en $last, que no es ninguna de las dos", nearOne)
        // And in particular nowhere near the average of the pair.
        assertTrue("terminó en el promedio: $last", abs(last - 108f) > 15f)
    }

    @Test
    fun `si la otra octava insiste, gana, y de un salto`() {
        // Settled at 150, then the evidence keeps saying 75 and should eventually be believed.
        val out = feed(150f, 150f, 75f, 75f, 75f, 75f, 75f, 75f, 75f)
        assertEquals("no terminó aceptando la octava real", 75f, out.last(), 3f)
        // The move has to be a step, not a walk: no reported value sits in the middle.
        for (v in out) {
            assertTrue("pasó por el medio: $v", abs(v - 112.5f) > 10f)
        }
    }

    @Test
    fun `un cambio de tempo de verdad no se confunde con una octava`() {
        // 90 to 140 is not an octave of anything: half of 140 is 70, which is 22% off 90.
        val out = feed(90f, 90f, 90f, 140f, 140f, 140f, 140f, 140f)
        assertEquals("no siguió el cambio real", 140f, out.last(), 6f)
    }

    @Test
    fun `el primer valor se toma tal cual`() {
        assertEquals(128f, feed(128f).first(), 0.01f)
    }
}
