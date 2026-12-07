package com.pablofp.triangulito

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * "El tempo no es estable, cambia todo el tiempo o no cambia."
 *
 * Each of these is a thing a threshold beat detector really does to you: jitter on every beat,
 * a beat it misses, a beat it counts twice. The estimate has to survive all three and still
 * follow a tempo that genuinely changes.
 */
class TempoTest {

    private class Rig(val tempo: Tempo = Tempo()) {
        var now = 0L
        fun beat(): Float? = tempo.onBeat(now)
        fun advance(ms: Long) { now += ms }
    }

    /** 120 BPM is a gap of 500 ms. */
    private val gap120 = 500L

    @Test
    fun `no dice nada hasta tener suficientes intervalos`() {
        val r = Rig()
        r.beat()
        r.advance(gap120); r.beat()
        r.advance(gap120); r.beat()
        assertNull("se apuro a estimar con dos intervalos", r.tempo.bpm)
    }

    @Test
    fun `tempo estable con jitter`() {
        val r = Rig()
        val jitter = longArrayOf(0, 14, -11, 9, -15, 6, -8, 12, -6, 10, -13, 7, 0, -9, 11, -4)
        r.beat()
        for (j in jitter) { r.advance(gap120 + j); r.beat() }
        val bpm = r.tempo.bpm!!
        assertTrue("se fue a $bpm con jitter de ±15 ms", abs(bpm - 120f) < 4f)
    }

    /** One missed beat doubles the gap. This used to halve the tempo. */
    @Test
    fun `un golpe perdido no descalabra el tempo`() {
        val r = Rig()
        r.beat()
        repeat(8) { r.advance(gap120); r.beat() }
        val before = r.tempo.bpm!!

        r.advance(gap120 * 2)          // the detector missed one
        r.beat()
        repeat(4) { r.advance(gap120); r.beat() }

        val after = r.tempo.bpm!!
        assertTrue("paso de $before a $after por un golpe perdido", abs(after - before) < 4f)
    }

    /** One spurious beat halves the gap. This used to double the tempo. */
    @Test
    fun `un golpe de mas no descalabra el tempo`() {
        val r = Rig()
        r.beat()
        repeat(8) { r.advance(gap120); r.beat() }
        val before = r.tempo.bpm!!

        r.advance(gap120 / 2); r.beat()   // counted twice
        r.advance(gap120 / 2); r.beat()
        repeat(4) { r.advance(gap120); r.beat() }

        val after = r.tempo.bpm!!
        assertTrue("paso de $before a $after por un golpe de mas", abs(after - before) < 6f)
    }

    @Test
    fun `sigue un cambio real de tempo`() {
        val r = Rig()
        r.beat()
        repeat(8) { r.advance(gap120); r.beat() }
        assertTrue(abs(r.tempo.bpm!! - 120f) < 3f)

        repeat(10) { r.advance(400L); r.beat() }   // 150 BPM
        val bpm = r.tempo.bpm!!
        assertTrue("no siguio el cambio: quedo en $bpm", abs(bpm - 150f) < 5f)
    }

    @Test
    fun `ignora intervalos imposibles`() {
        val r = Rig()
        r.beat()
        repeat(8) { r.advance(gap120); r.beat() }
        val before = r.tempo.bpm!!

        r.advance(9000L)               // the music stopped and started again
        r.beat()
        assertEquals(before, r.tempo.bpm!!, 0.01f)
    }

    @Test
    fun `solo informa cuando el cambio vale la pena`() {
        val r = Rig()
        r.beat()
        repeat(10) { r.advance(gap120); r.beat() }
        // Steady tempo: further beats at the same gap have nothing new to say.
        var reports = 0
        repeat(10) { r.advance(gap120); if (r.beat() != null) reports++ }
        assertEquals("esta spameando el enlace con el mismo tempo", 0, reports)
    }

    @Test
    fun `el tempo queda dentro del rango que el robot acepta`() {
        val r = Rig()
        r.beat()
        repeat(10) { r.advance(260L); r.beat() }    // about 230 BPM
        assertTrue(r.tempo.bpm!! <= Tempo.BPM_MAX)

        val s = Rig()
        s.beat()
        repeat(10) { s.advance(1900L); s.beat() }   // about 32 BPM
        assertTrue(s.tempo.bpm!! >= Tempo.BPM_MIN)
    }
}
