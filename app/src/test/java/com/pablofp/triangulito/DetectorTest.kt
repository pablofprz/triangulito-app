package com.pablofp.triangulito

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * The music-or-silence state machine and the beat gate, fed made-up frames.
 *
 * The level and the flux are given separately because that is what the detector now receives:
 * the level decides whether there is music at all, the flux decides where the beats are. Audio
 * end to end is covered by BeatChainTest; this file is about the logic around it.
 */
class DetectorTest {

    /** The frame step at a 512-sample hop and 44.1 kHz. */
    private val frameMs = 11.61f

    private fun energyFor(db: Float): Float = 10f.pow(db / 10f)

    private class Rig {
        val det = Detector(thresholdDb = -55f)
        var now = 0L
        val events = mutableListOf<Detector.Event>()
    }

    private fun Rig.feed(db: Float, frames: Int, flux: Float = 0f) {
        repeat(frames) {
            events += det.push(energyFor(db), flux, now)
            now += frameMs.toLong()
        }
    }

    private fun Rig.count(e: Detector.Event) = events.count { it == e }

    private val quiet = -70f
    private val music = -35f

    @Test
    fun `una habitacion en silencio no arranca musica`() {
        val r = Rig()
        r.feed(quiet, 400)
        assertEquals(0, r.count(Detector.Event.MusicStarted))
        assertEquals(0, r.count(Detector.Event.Beat))
    }

    @Test
    fun `un golpe aislado no arranca el baile`() {
        val r = Rig()
        r.feed(quiet, 100)
        r.feed(music, 2)              // a door, a chair, a hand on the phone
        r.feed(quiet, 100)
        assertEquals(0, r.count(Detector.Event.MusicStarted))
    }

    @Test
    fun `unos cuantos frames seguidos arrancan la musica una sola vez`() {
        val r = Rig()
        r.feed(quiet, 40)
        r.feed(music, 120)
        assertEquals(1, r.count(Detector.Event.MusicStarted))
        assertTrue(r.det.musicOn)
    }

    @Test
    fun `la musica se corta despues de la ventana de silencio`() {
        val r = Rig()
        r.feed(music, 120)
        r.feed(quiet, 120)
        assertEquals(1, r.count(Detector.Event.MusicStopped))
        assertTrue(!r.det.musicOn)
    }

    /** "Sigue sin retomar el baile cuando vuelve la música." */
    @Test
    fun `la musica vuelve despues de una pausa y se declara de nuevo`() {
        val r = Rig()
        r.feed(music, 120)
        r.feed(quiet, 120)
        r.feed(music, 120)
        assertEquals(2, r.count(Detector.Event.MusicStarted))
        assertEquals(1, r.count(Detector.Event.MusicStopped))
        assertTrue(r.det.musicOn)
    }

    @Test
    fun `manda un golpe cuando el flujo se dispara sobre su promedio`() {
        val r = Rig()
        r.feed(music, 120, flux = 0.1f)          // warm up the flux window
        repeat(4) {
            r.feed(music, 1, flux = 1.0f)        // an attack
            r.feed(music, 40, flux = 0.1f)       // about 460 ms, over BEAT_GAP_MS
        }
        assertEquals(4, r.count(Detector.Event.Beat))
    }

    @Test
    fun `no inventa golpes con flujo parejo`() {
        val r = Rig()
        r.feed(music, 400, flux = 0.1f)
        assertEquals(0, r.count(Detector.Event.Beat))
    }

    @Test
    fun `un flujo sostenido alto no es una rafaga de golpes`() {
        val r = Rig()
        r.feed(music, 120, flux = 0.1f)
        r.feed(music, 60, flux = 1.0f)           // one long attack, not sixty beats
        assertTrue("mando ${r.count(Detector.Event.Beat)} golpes en un solo ataque",
            r.count(Detector.Event.Beat) <= 2)
    }

    @Test
    fun `el umbral manda y es absoluto`() {
        val r = Rig()
        r.det.thresholdDb = -30f                 // stricter than the music we feed it
        r.feed(music, 200)
        assertEquals(0, r.count(Detector.Event.MusicStarted))

        r.det.thresholdDb = -55f
        r.feed(music, 20)
        assertEquals(1, r.count(Detector.Event.MusicStarted))
    }

    @Test
    fun `el corte que decide baja una histeresis cuando hay musica`() {
        val r = Rig()
        assertEquals(-55f, r.det.gateDb, 0.01f)
        r.feed(music, 120)
        assertEquals(-55f - Detector.HYSTERESIS_DB, r.det.gateDb, 0.01f)
    }
}
