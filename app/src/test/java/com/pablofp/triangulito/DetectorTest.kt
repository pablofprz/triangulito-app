package com.pablofp.triangulito

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * The detection state machine, fed made-up signals.
 *
 * Every detection bug in this project was found by a person standing next to a robot with a
 * speaker, trying to be in sync with a log capture. These are the same scenarios, run in a
 * fraction of a second, with time under the test's control.
 */
class DetectorTest {

    /** Blocks of 1024 samples at 44.1 kHz. */
    private val blockMs = 23L

    private fun energyFor(db: Float): Float = 10f.pow(db / 10f)

    private class Rig {
        val det = Detector(thresholdDb = -55f)
        var now = 0L
        val events = mutableListOf<Detector.Event>()
    }

    private fun Rig.feed(db: Float, blocks: Int) {
        repeat(blocks) {
            events += det.push(energyFor(db), now)
            now += blockMs
        }
    }

    private fun Rig.count(e: Detector.Event) = events.count { it == e }

    private val quiet = -70f     // a quiet room
    private val music = -35f     // music through a speaker
    private val peak = -28f      // a kick inside that music

    @Test
    fun `una habitacion en silencio no arranca musica`() {
        val r = Rig()
        r.feed(quiet, 200)
        assertEquals(0, r.count(Detector.Event.MusicStarted))
        assertEquals(0, r.count(Detector.Event.Beat))
    }

    @Test
    fun `un golpe aislado no arranca el baile`() {
        val r = Rig()
        r.feed(quiet, 50)
        r.feed(music, 1)          // a door, a chair, a hand on the phone
        r.feed(quiet, 50)
        assertEquals(0, r.count(Detector.Event.MusicStarted))
    }

    @Test
    fun `tres bloques seguidos arrancan la musica una sola vez`() {
        val r = Rig()
        r.feed(quiet, 20)
        r.feed(music, 40)
        assertEquals(1, r.count(Detector.Event.MusicStarted))
        assertTrue(r.det.musicOn)
    }

    @Test
    fun `la musica se corta despues de la ventana de silencio`() {
        val r = Rig()
        r.feed(music, 60)
        r.feed(quiet, 60)         // 60 blocks is about 1.4 s, over MUSIC_OFF_MS
        assertEquals(1, r.count(Detector.Event.MusicStopped))
        assertTrue(!r.det.musicOn)
    }

    /** The complaint: "sigue sin retomar el baile cuando vuelve la música". */
    @Test
    fun `la musica vuelve despues de una pausa y se declara de nuevo`() {
        val r = Rig()
        r.feed(music, 60)
        r.feed(quiet, 60)
        r.feed(music, 60)
        assertEquals(2, r.count(Detector.Event.MusicStarted))
        assertEquals(1, r.count(Detector.Event.MusicStopped))
        assertTrue(r.det.musicOn)
    }

    @Test
    fun `manda golpes en los picos una vez que hay musica`() {
        val r = Rig()
        r.feed(music, 60)                     // warm up the window
        repeat(4) {
            r.feed(peak, 1)
            r.feed(music, 20)                 // about 460 ms, over BEAT_GAP_MS
        }
        assertEquals(4, r.count(Detector.Event.Beat))
    }

    /**
     * The one that mattered. A pause shorter than HIST_CLEAR_MS must not throw away the beat
     * window: if it does, the half second of warm-up has to be served again, and in the
     * meantime no beat is sent at all - so the robot's own timeout stops it while the phone
     * still believes the music is playing.
     */
    @Test
    fun `los golpes vuelven enseguida tras una pausa corta`() {
        val r = Rig()
        r.feed(music, 60)
        r.feed(peak, 1)
        r.feed(music, 20)
        val beatsBefore = r.count(Detector.Event.Beat)
        assertTrue("tendria que haber detectado golpes antes de la pausa", beatsBefore > 0)

        r.feed(quiet, 45)                     // about 1 s: music stops, window must survive
        assertEquals(1, r.count(Detector.Event.MusicStopped))

        r.feed(music, 10)                     // far less than the 0.5 s of warm-up
        r.feed(peak, 1)
        assertTrue(
            "no mando ningun golpe despues de la pausa: la ventana se habia borrado",
            r.count(Detector.Event.Beat) > beatsBefore
        )
    }

    @Test
    fun `una pausa larga si borra la ventana`() {
        val r = Rig()
        r.feed(music, 60)
        r.feed(quiet, 200)                    // about 4.6 s, over HIST_CLEAR_MS
        r.feed(music, 10)
        r.feed(peak, 1)
        // Nothing to compare against yet, so no beat is invented out of a cold window.
        assertEquals(0, r.count(Detector.Event.Beat))
    }

    @Test
    fun `el umbral manda y es absoluto`() {
        val r = Rig()
        r.det.thresholdDb = -30f              // stricter than the music we feed it
        r.feed(music, 100)
        assertEquals(0, r.count(Detector.Event.MusicStarted))

        r.det.thresholdDb = -55f
        r.feed(music, 10)
        assertEquals(1, r.count(Detector.Event.MusicStarted))
    }
}
