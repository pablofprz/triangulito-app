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

    private fun Rig.feedEnergy(energy: Float, blocks: Int) {
        repeat(blocks) {
            events += det.push(energy, now)
            now += blockMs
        }
    }

    /**
     * Real music, which is the case that was failing: a bass line that never lets go, with a
     * kick on top of it. "Con tarareo va bien pero con música más o menos" is this exactly -
     * humming leaves near silence between pulses, so a peak stands out against the average of
     * the last second, while under a sustained bass the average is already high and the kick
     * barely clears it. Beats get missed, and a tempo cannot be built out of gaps that are
     * sometimes one beat and sometimes three.
     */
    private fun Rig.feedMusicWithKick(baseDb: Float, kickGain: Float, kicks: Int, gapMs: Long) {
        val base = energyFor(baseDb)
        val blocksPerBeat = (gapMs / blockMs).toInt()
        repeat(kicks) {
            // A kick is an attack and a decay, not one loud block.
            for (i in 0 until blocksPerBeat) {
                val envelope = 1f + (kickGain - 1f) * kotlin.math.exp(-i / 3f)
                feedEnergy(base * envelope, 1)
            }
        }
    }

    @Test
    fun `caza el bombo debajo de un bajo sostenido`() {
        val r = Rig()
        // 500 ms between kicks is 120 BPM; the kick is 2.2x the energy of the bass under it,
        // which is about 3.4 dB - a realistic amount, not a dramatic one.
        r.feedMusicWithKick(baseDb = -35f, kickGain = 2.2f, kicks = 12, gapMs = 500L)

        val beats = r.count(Detector.Event.Beat)
        assertTrue(
            "con bajo sostenido solo cazo $beats golpes de 12: el tempo no se puede armar",
            beats >= 8
        )
    }

    @Test
    fun `no inventa golpes sobre un bajo parejo sin bombo`() {
        val r = Rig()
        r.feed(music, 160)        // dead steady: loud, but nothing happens in it
        assertTrue(
            "invento ${r.count(Detector.Event.Beat)} golpes donde no hay ninguno",
            r.count(Detector.Event.Beat) <= 1
        )
    }

    /**
     * The case that was silently killing the tempo on real music.
     *
     * Energy is measured over 1024 samples, about 23 ms. Bass lives between 60 and 200 Hz, so
     * that window holds between one and a half and five cycles of it - and the energy measured
     * in it therefore swings with where the waveform's phase happens to fall, by a lot, for
     * reasons that have nothing to do with rhythm. Differencing that raw gives an onset signal
     * mostly made of ripple, with no periodicity in it, so the tracker never reaches any
     * confidence and never reports a tempo at all. The robot's command log showed it: 311
     * commands received, not one of them a tempo.
     */
    @Test
    fun `encuentra el tempo aunque la energia por bloque tenga rizo`() {
        val r = Rig()
        val base = energyFor(-35f)
        val beatBlocks = 21
        val total = 520                      // about 12 seconds

        for (i in 0 until total) {
            val phase = i % beatBlocks
            val kick = 1f + 1.2f * kotlin.math.exp(-phase / 3f)
            // The ripple: ±45% of the level, cycling every few blocks, unrelated to the beat.
            val ripple = 1f + 0.45f * kotlin.math.sin(i * 2.3f)
            r.feedEnergy(base * kick * ripple, 1)
        }

        val bpm = r.det.tempoBpm
        assertTrue(
            "no estimo tempo: confianza ${r.det.tempoConfidence}",
            bpm != null
        )
        val expected = 60000f / (beatBlocks * 23.2f)
        assertTrue(
            "dijo $bpm en vez de ~$expected (confianza ${r.det.tempoConfidence})",
            kotlin.math.abs(bpm!! - expected) < 8f
        )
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
