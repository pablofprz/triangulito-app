package com.pablofp.triangulito

import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Turns however the microphone hands over audio into analysis frames at a FIXED rate.
 *
 * This is the piece that was missing, and it is the reason the tempo could never be right. The
 * old code analysed whatever `AudioRecord.read` returned, whenever it returned it, and then
 * converted periods to beats per minute using a frame duration it had assumed rather than
 * measured. Every answer depended on that assumption, and the robot's own log caught the
 * consequence: it reported 69 beats a minute while the music was near 140.
 *
 * Here the audio goes into a ring and frames are taken out every [hop] samples, so the frame
 * rate is exactly `sampleRate / hop` - 86.1 a second at 44.1 kHz - no matter how the operating
 * system chooses to deliver the samples. That is what any beat tracker does.
 *
 * Each frame produces two numbers:
 *
 * - **The bass level**, as before, from a one-pole lowpass in the time domain. Deliberately
 *   unchanged: it is what the music-or-silence decision uses and what the threshold on screen
 *   is calibrated against, and changing how it is measured would silently invalidate a number
 *   the user had set by hand.
 * - **The spectral flux**, the sum of how much each frequency bin GREW since the last frame.
 *   This is the onset signal, and it is what the previous version did not have. A kick landing
 *   under a bass line barely changes the band's energy, but it changes the shape of the
 *   spectrum a great deal.
 */
class Spectral(
    val sampleRate: Int,
    private val frame: Int = 1024,
    private val hop: Int = 512,
) {

    companion object {
        /**
         * Flux is summed only up to here. Servo whine lives mostly above two kilohertz, and
         * the robot is a metre away from the microphone - so including the top of the spectrum
         * would feed the tracker the robot's own noise, which is the mistake this whole project
         * started with. Kick, snare body and bass all sit below this, and they carry the beat.
         */
        const val FLUX_MAX_HZ = 2000f

        /** The band the music-or-silence decision looks at. */
        const val BASS_MAX_HZ = 220f
    }

    /** Exactly how long one frame step lasts. Measured from the real sample rate. */
    val frameMs: Float = hop.toFloat() / sampleRate * 1000f

    private val fft = Fft(frame)
    private val window = FloatArray(frame) { 0.5f - 0.5f * cos(2.0 * Math.PI * it / frame).toFloat() }

    private val ring = FloatArray(frame)
    private var writePos = 0
    private var sinceHop = 0
    private var everWrapped = false

    private val re = FloatArray(frame)
    private val im = FloatArray(frame)
    private val previousMag = FloatArray(frame / 2)
    private var havePrevious = false

    private val fluxBins = (FLUX_MAX_HZ / (sampleRate.toFloat() / frame)).toInt().coerceIn(2, frame / 2 - 1)

    // The bass level stays in the time domain, one pole, exactly as it was.
    private var lp = 0f
    private var bassSum = 0f
    private var bassCount = 0

    /**
     * Feed raw samples. Calls [onFrame] once per hop, with the mean-square bass level over
     * that hop and the spectral flux of the frame ending there.
     */
    inline fun feed(samples: ShortArray, count: Int, onFrame: (bass: Float, flux: Float) -> Unit) {
        for (i in 0 until count) {
            if (pushSample(samples[i])) onFrame(takeBass(), computeFlux())
        }
    }

    /** @return true when a frame is due. */
    fun pushSample(s: Short): Boolean {
        val v = s / 32768f
        ring[writePos] = v
        writePos++
        if (writePos == frame) { writePos = 0; everWrapped = true }

        lp += 0.05f * (v - lp)
        bassSum += lp * lp
        bassCount++

        sinceHop++
        if (sinceHop < hop) return false
        sinceHop = 0
        // Until the ring has been filled once, a frame would be half zeros and its flux a
        // fiction. Wait for it.
        return everWrapped
    }

    fun takeBass(): Float {
        val mean = if (bassCount > 0) bassSum / bassCount else 0f
        bassSum = 0f
        bassCount = 0
        return mean
    }

    fun computeFlux(): Float {
        for (k in 0 until frame) {
            re[k] = ring[(writePos + k) % frame] * window[k]
            im[k] = 0f
        }
        fft.transform(re, im)

        var flux = 0f
        for (k in 1..fluxBins) {
            val mag = sqrt(re[k] * re[k] + im[k] * im[k])
            if (havePrevious) {
                val grew = mag - previousMag[k]
                if (grew > 0f) flux += grew
            }
            previousMag[k] = mag
        }
        havePrevious = true
        return flux
    }

    fun reset() {
        ring.fill(0f)
        previousMag.fill(0f)
        writePos = 0
        sinceHop = 0
        everWrapped = false
        havePrevious = false
        lp = 0f
        bassSum = 0f
        bassCount = 0
    }
}
