package com.pablofp.triangulito

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * The sensitivity knob: that it means something, and that the middle of it is what the code
 * did before the knob existed.
 *
 * The second half matters more than it looks. A dial added to working code has to leave the
 * working code reachable, or the first complaint about it is that everything got worse.
 */
class SensitivityTest {

    private val sampleRate = 44100

    /**
     * Music that is genuinely hard, as opposed to music I have decided is hard: quiet, dense,
     * with onsets between the beats and a kick no louder than what surrounds it. This is the
     * shape that scores a correct tempo at low confidence and gets thrown away for it - which
     * from the outside is indistinguishable from not knowing the tempo.
     */
    private fun murkyMusic(bpm: Float, seconds: Float, seed: Int = 7): ShortArray {
        val total = (sampleRate * seconds).toInt()
        val out = ShortArray(total)
        val beat = (60f / bpm * sampleRate).toInt()
        val sixteenth = beat / 4
        val rnd = Random(seed)

        for (i in 0 until total) {
            val t = i.toFloat() / sampleRate
            // Pads and a bass line, both sustained: plenty of level, almost no attack.
            var v = 0.30f * sin(2.0 * Math.PI * 92.0 * t).toFloat()
            v += 0.22f * sin(2.0 * Math.PI * 185.0 * t + 0.7).toFloat()
            v += 0.10f * (rnd.nextFloat() * 2f - 1f)      // tape-ish hiss

            // The beat is in there, but barely louder than the sixteenths around it.
            val intoBeat = i % beat
            if (intoBeat < sampleRate / 20) {
                val env = exp(-intoBeat / (sampleRate * 0.02f))
                v += 0.20f * env * sin(2.0 * Math.PI * 62.0 * intoBeat / sampleRate).toFloat()
            }
            val intoSixteenth = i % sixteenth
            if (intoSixteenth < sampleRate / 120) {
                val env = exp(-intoSixteenth / (sampleRate * 0.003f))
                v += 0.14f * env * (rnd.nextFloat() * 2f - 1f)
            }

            out[i] = (v.coerceIn(-1f, 1f) * 20000).toInt().toShort()
        }
        return out
    }

    /** What actually matters from the outside: how fast, how often, and what it said. */
    private data class Run(
        val firstMs: Long?,     // when the first tempo arrived; null if none ever did
        val reports: Int,       // how many times it had something new to say
        val bpm: Float?,        // the last thing it said
        val beats: Int,
    )

    /** Pushes audio through the real chain and returns what came out. */
    private fun run(audio: ShortArray, sensitivity: Float): Run {
        val spectral = Spectral(sampleRate)
        val det = Detector(thresholdDb = -55f)
        det.frameMs = spectral.frameMs
        det.sensitivity = sensitivity

        var frames = 0
        var beats = 0
        var reports = 0
        var firstMs: Long? = null
        var last: Float? = null
        for (s in audio) {
            if (!spectral.pushSample(s)) continue
            frames++
            val nowMs = (frames * spectral.frameMs).toLong()
            for (e in det.push(spectral.takeBass(), spectral.computeFlux(), nowMs)) {
                when (e) {
                    is Detector.Event.Tempo -> {
                        if (firstMs == null) firstMs = nowMs
                        reports++
                        last = e.bpm
                    }
                    Detector.Event.Beat -> beats++
                    else -> {}
                }
            }
        }
        return Run(firstMs, reports, last, beats)
    }

    @Test
    fun `el medio del dial es exactamente lo que hacia antes`() {
        val d = Detector()
        assertEquals(Detector.SENSITIVITY_DEFAULT, d.sensitivity, 1e-6f)
        assertEquals("flux factor", Detector.FLUX_FACTOR, d.fluxFactor, 0.06f)
        assertEquals("confidence", TempoTracker.MIN_CONFIDENCE, d.minConfidence, 0.02f)
    }

    @Test
    fun `subir el dial baja los dos umbrales, y nunca al reves`() {
        val d = Detector()
        var lastFlux = Float.MAX_VALUE
        var lastConf = Float.MAX_VALUE
        for (step in 0..10) {
            d.sensitivity = step / 10f
            assertTrue("flux en $step: ${d.fluxFactor} >= $lastFlux", d.fluxFactor < lastFlux)
            assertTrue("conf en $step: ${d.minConfidence} >= $lastConf", d.minConfidence < lastConf)
            lastFlux = d.fluxFactor
            lastConf = d.minConfidence
        }
        // The permissive end still has to ask for something, or every frame is a beat and
        // every patch of noise has a tempo.
        assertTrue(d.fluxFactor > 1f)
        assertTrue(d.minConfidence > 0f)
    }

    @Test
    fun `el dial se queda dentro de cero y uno`() {
        val d = Detector()
        d.sensitivity = 5f
        assertEquals(1f, d.sensitivity, 1e-6f)
        d.sensitivity = -3f
        assertEquals(0f, d.sensitivity, 1e-6f)
    }

    /**
     * Music played by people rather than by a grid: the beat breathes a few percent either
     * way and not every beat is struck. A machine-exact pulse train correlates near 1.00
     * whatever else is going on, so it can never show what the confidence floor is for; this
     * can. Rubato is the single biggest reason a correct estimate scores badly.
     */
    private fun loosePlaying(bpm: Float, seconds: Float, seed: Int = 11): ShortArray {
        val total = (sampleRate * seconds).toInt()
        val out = FloatArray(total)
        val rnd = Random(seed)
        val nominal = 60f / bpm

        // Lay the beats down one at a time, each a little early or late, some missing.
        var at = 0.1f
        var index = 0
        while (at < seconds) {
            val struck = rnd.nextFloat() > 0.18f
            if (struck) {
                val start = (at * sampleRate).toInt()
                val hard = index % 2 == 0
                val len = sampleRate / 12
                for (k in 0 until len) {
                    val i = start + k
                    if (i >= total) break
                    val env = exp(-k / (sampleRate * if (hard) 0.025f else 0.012f))
                    out[i] += if (hard)
                        0.55f * env * sin(2.0 * Math.PI * 60.0 * k / sampleRate).toFloat()
                    else
                        0.30f * env * (rnd.nextFloat() * 2f - 1f)
                }
            }
            at += nominal * (1f + (rnd.nextFloat() - 0.5f) * 0.09f)
            index++
        }

        // Sustained bass and hiss underneath, so the bass gate opens and stays open.
        for (i in 0 until total) {
            val t = i.toFloat() / sampleRate
            out[i] += 0.28f * sin(2.0 * Math.PI * 88.0 * t).toFloat()
            out[i] += 0.06f * (rnd.nextFloat() * 2f - 1f)
        }
        return ShortArray(total) { (out[it].coerceIn(-1f, 1f) * 20000).toInt().toShort() }
    }

    /**
     * A song with a quiet bridge in the middle: the bass gate shuts for two seconds and
     * opens again.
     *
     * This is what exposed the real reason the tempo felt insensitive. The tracker used to be
     * fed only while the gate was open, and its buffer counts frames rather than
     * milliseconds, so the shut period was spliced out instead of leaving a hole: on the far
     * side of it every lag meant a different length of time than it had on the near side, and
     * the correlation had nothing to find. Now the quiet frames go in like any others and the
     * tempo survives the bridge.
     */
    private fun withQuietBridge(bpm: Float, seed: Int = 3): ShortArray {
        val loud = murkyMusic(bpm, 6f, seed)
        val quiet = ShortArray((sampleRate * 2f).toInt()) { 0 }
        val again = murkyMusic(bpm, 6f, seed + 1)
        return loud + quiet + again
    }

    @Test
    fun `el tempo sobrevive un pasaje en silencio`() {
        val bpm = 126f
        val audio = withQuietBridge(bpm)
        val backMs = 8000L          // six seconds of song, two of nothing

        // Both strategies on one identical signal: everything goes in, versus only the
        // frames where the bass gate is open - which is what this code used to do.
        val spectral = Spectral(sampleRate)
        val gate = Detector(thresholdDb = -55f)
        gate.frameMs = spectral.frameMs

        val everyFrame = TempoTracker().apply { blockMs = spectral.frameMs }
        val gatedOnly = TempoTracker().apply { blockMs = spectral.frameMs }

        var frames = 0
        var firstAll: Long? = null
        var firstGated: Long? = null
        var bpmAll: Float? = null
        var bpmGated: Float? = null

        for (v in audio) {
            if (!spectral.pushSample(v)) continue
            frames++
            val nowMs = (frames * spectral.frameMs).toLong()
            val bass = spectral.takeBass()
            val flux = spectral.computeFlux()
            gate.push(bass, flux, nowMs)            // only to find out whether it is open

            everyFrame.push(flux, nowMs)?.let {
                if (nowMs > backMs) { if (firstAll == null) firstAll = nowMs; bpmAll = it }
            }
            if (gate.musicOn) {
                gatedOnly.push(flux, nowMs)?.let {
                    if (nowMs > backMs) {
                        if (firstGated == null) firstGated = nowMs
                        bpmGated = it
                    }
                }
            }
        }

        fun show(t: Long?, b: Float?) =
            if (t == null) "nunca" else "%.2f s (%.0f BPM)".format((t - backMs) / 1000f, b)
        println("al volver la música: todo ${show(firstAll, bpmAll)}, " +
            "solo con la compuerta abierta ${show(firstGated, bpmGated)}")

        assertNotNull("no volvió a dar tempo después del silencio", firstAll)
        assertEquals(bpm, bpmAll!!, 10f)

        // The point of the change: splicing the silence out is worse than letting it through,
        // either because it takes longer to recover or because what it recovers is wrong.
        val allDelay = firstAll!! - backMs
        val gatedWorse = firstGated == null ||
            (firstGated!! - backMs) > allDelay ||
            abs(bpmGated!! - bpm) > 10f
        assertTrue("alimentar solo con la compuerta abierta no salió peor", gatedWorse)
    }

    @Test
    fun `mide que hace el dial`() {
        for ((name, audio) in listOf(
            "densa  " to murkyMusic(bpm = 112f, seconds = 14f),
            "humana " to loosePlaying(bpm = 104f, seconds = 16f),
        )) {
            for (sens in floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                val r = run(audio, sens)
                println(
                    "%s sens %.2f -> primer tempo %s   avisos %d   bpm %s   golpes %d".format(
                        name, sens,
                        r.firstMs?.let { "%.2f s".format(it / 1000f) } ?: "nunca",
                        r.reports, r.bpm?.toInt()?.toString() ?: "-", r.beats
                    )
                )
            }
        }
    }
}
