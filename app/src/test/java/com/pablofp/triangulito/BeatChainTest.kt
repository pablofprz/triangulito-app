package com.pablofp.triangulito

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * The whole chain, on synthesised audio: samples in, tempo out.
 *
 * Every earlier test in this project fed the detector numbers that I had decided looked like
 * music. That is how a detector gets tuned to a signal nobody plays: the energy-and-average
 * version passed its own tests happily while failing on anything with a bass line in it. Here
 * the input is actual PCM - a bass note that never lets go, a kick, a hat on the eighths, a
 * snare on two and four - and the only thing asserted is the tempo that comes out the far end.
 */
class BeatChainTest {

    private val sampleRate = 44100

    /**
     * A bar of ordinary four-on-the-floor, rendered as samples.
     *
     * @param bpm the tempo to render at
     * @param seconds how long to play for
     */
    private fun music(bpm: Float, seconds: Float, seed: Int = 1): ShortArray {
        val total = (sampleRate * seconds).toInt()
        val out = ShortArray(total)
        val beat = (60f / bpm * sampleRate).toInt()
        val eighth = beat / 2
        val rnd = Random(seed)

        for (i in 0 until total) {
            val t = i.toFloat() / sampleRate
            // A bass line that holds through the whole thing: this is what defeated measuring
            // level instead of flux.
            var v = 0.25f * sin(2.0 * Math.PI * 80.0 * t).toFloat()

            val intoBeat = i % beat
            val beatIndex = i / beat

            // Kick: low, with a fast decay.
            if (intoBeat < sampleRate / 8) {
                val env = exp(-intoBeat / (sampleRate * 0.03f))
                v += 0.6f * env * sin(2.0 * Math.PI * 58.0 * intoBeat / sampleRate).toFloat()
            }
            // Snare on two and four: noise with some body.
            if (beatIndex % 2 == 1 && intoBeat < sampleRate / 16) {
                val env = exp(-intoBeat / (sampleRate * 0.02f))
                v += 0.3f * env * (rnd.nextFloat() * 2f - 1f)
            }
            // Hat on every eighth: short and bright.
            val intoEighth = i % eighth
            if (intoEighth < sampleRate / 100) {
                val env = exp(-intoEighth / (sampleRate * 0.004f))
                v += 0.15f * env * (rnd.nextFloat() * 2f - 1f)
            }

            out[i] = (v.coerceIn(-1f, 1f) * 32000).toInt().toShort()
        }
        return out
    }

    /** Runs audio through the real chain, in chunks of the given size. */
    private fun run(audio: ShortArray, chunk: Int, jitter: Boolean = false): Detector {
        val spectral = Spectral(sampleRate)
        val det = Detector(thresholdDb = -55f)
        det.frameMs = spectral.frameMs

        var frames = 0
        var i = 0
        val rnd = Random(99)
        while (i < audio.size) {
            val size = if (jitter) (chunk / 2 + rnd.nextInt(chunk)) else chunk
            val n = minOf(size, audio.size - i)
            for (k in 0 until n) {
                if (spectral.pushSample(audio[i + k])) {
                    frames++
                    val nowMs = (frames * spectral.frameMs).toLong()
                    det.push(spectral.takeBass(), spectral.computeFlux(), nowMs)
                }
            }
            i += n
        }
        return det
    }

    @Test
    fun `saca el tempo de musica con bajo sostenido`() {
        val det = run(music(bpm = 120f, seconds = 14f), chunk = 1024)
        val bpm = det.tempoBpm
        assertTrue("no estimo nada: confianza ${det.tempoConfidence}", bpm != null)
        assertTrue(
            "dijo $bpm en vez de 120 (confianza ${det.tempoConfidence})",
            abs(bpm!! - 120f) < 5f
        )
    }

    @Test
    fun `saca el tempo a 100 y a 150`() {
        for (target in floatArrayOf(100f, 150f)) {
            val det = run(music(bpm = target, seconds = 14f), chunk = 1024)
            val bpm = det.tempoBpm
            assertTrue("a $target no estimo nada", bpm != null)
            assertTrue(
                "a $target dijo $bpm (confianza ${det.tempoConfidence})",
                abs(bpm!! - target) < 6f
            )
        }
    }

    /**
     * The frame rate must not depend on how the operating system chooses to hand over audio.
     * Assuming it did is what had the tracker converting periods to tempos with the wrong
     * number, and the robot's log caught it saying 69 while the music was near 140.
     */
    @Test
    fun `el tempo no depende del tamaño de los trozos de audio`() {
        val audio = music(bpm = 128f, seconds = 14f)
        val small = run(audio, chunk = 160)
        val big = run(audio, chunk = 4096)
        val uneven = run(audio, chunk = 700, jitter = true)

        for ((name, det) in listOf("chicos" to small, "grandes" to big, "irregulares" to uneven)) {
            val bpm = det.tempoBpm
            assertTrue("con trozos $name no estimo nada", bpm != null)
            assertTrue("con trozos $name dijo $bpm en vez de 128", abs(bpm!! - 128f) < 6f)
        }
        assertEquals(small.tempoBpm!!, big.tempoBpm!!, 0.01f)
    }

    /**
     * How long until it knows, and how long until it changes its mind.
     *
     * "Tarda mucho en reconocer el bpm, lo hace pero tarda unos segundos" is a latency
     * complaint, and latency was never measured here - it was the sum of several waits each of
     * which looked harmless on its own. This prints both numbers so tuning them stops being a
     * matter of opinion.
     */
    private fun latencyTo(audio: ShortArray, target: Float, tolerance: Float): Float? {
        val spectral = Spectral(sampleRate)
        val det = Detector(thresholdDb = -55f)
        det.frameMs = spectral.frameMs
        var frames = 0
        for (sample in audio) {
            if (!spectral.pushSample(sample)) continue
            frames++
            val nowMs = (frames * spectral.frameMs).toLong()
            det.push(spectral.takeBass(), spectral.computeFlux(), nowMs)
            val bpm = det.tempoBpm
            if (bpm != null && abs(bpm - target) <= tolerance) return nowMs / 1000f
        }
        return null
    }

    @Test
    fun `reconoce el tempo en pocos segundos`() {
        val t = latencyTo(music(bpm = 120f, seconds = 20f), target = 120f, tolerance = 5f)
        println("LATENCIA  primer reconocimiento a 120 BPM: %s s".format(t))
        assertTrue("nunca lo reconocio", t != null)
        assertTrue("tardo %.1f s en reconocer el tempo".format(t), t!! < 3.0f)
    }

    @Test
    fun `sigue un cambio de tempo en pocos segundos`() {
        val first = music(bpm = 120f, seconds = 12f, seed = 2)
        val second = music(bpm = 150f, seconds = 14f, seed = 3)
        val audio = ShortArray(first.size + second.size)
        first.copyInto(audio)
        second.copyInto(audio, first.size)

        val spectral = Spectral(sampleRate)
        val det = Detector(thresholdDb = -55f)
        det.frameMs = spectral.frameMs
        var frames = 0
        var changeAt = -1f
        var followedAt: Float? = null
        for ((index, sample) in audio.withIndex()) {
            if (!spectral.pushSample(sample)) continue
            frames++
            val nowMs = (frames * spectral.frameMs).toLong()
            det.push(spectral.takeBass(), spectral.computeFlux(), nowMs)
            if (index >= first.size && changeAt < 0f) changeAt = nowMs / 1000f
            val bpm = det.tempoBpm
            if (changeAt >= 0f && followedAt == null && bpm != null && abs(bpm - 150f) <= 6f) {
                followedAt = nowMs / 1000f
            }
        }
        println("LATENCIA  seguir un cambio 120 -> 150: %s s".format(followedAt?.minus(changeAt)))
        assertTrue("nunca siguio el cambio", followedAt != null)
        assertTrue(
            "tardo %.1f s en seguir el cambio".format(followedAt!! - changeAt),
            followedAt - changeAt < 5.0f
        )
    }

    @Test
    fun `no estima tempo en silencio`() {
        val silence = ShortArray(sampleRate * 10) { (Random(it).nextInt(-12, 12)).toShort() }
        val det = run(silence, chunk = 1024)
        assertTrue(
            "afirmo ${det.tempoBpm} con confianza ${det.tempoConfidence} sobre silencio",
            det.tempoBpm == null || det.tempoConfidence < TempoTracker.MIN_CONFIDENCE
        )
    }
}
