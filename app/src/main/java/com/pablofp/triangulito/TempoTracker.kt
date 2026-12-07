package com.pablofp.triangulito

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Finds the tempo by looking for the periodicity of the whole onset signal, instead of
 * believing the gaps between consecutive onsets.
 *
 * Why the gaps are not enough. Taking a median of consecutive gaps works beautifully on
 * humming, because a person humming produces one clean pulse per beat and nothing in between.
 * Real music does not: there are onsets on the eighths, on the bass notes, on the syncopation.
 * The median then locks onto whatever subdivision is most common and reports two or four times
 * the real tempo, and wanders between them as the arrangement changes. "Con tarareo va bien
 * pero con música más o menos" is that, exactly.
 *
 * What this does instead is autocorrelate the onset signal over every plausible beat period
 * and pick the strongest. Two details do the real work:
 *
 * - **Harmonic summing.** The autocorrelation of a signal with period P peaks at P, 2P, 3P…
 *   so picking the single highest peak lands on a multiple about as often as not. Scoring each
 *   candidate L as r(L) + r(2L) + r(3L) is maximised at the fundamental, which is the thing a
 *   person taps their foot to.
 * - **A mild preference for ordinary tempos.** Everything else equal, 120 beats a minute is a
 *   likelier answer than 61 or 179. The weight is gentle: it breaks ties, it does not overrule
 *   evidence.
 */
class TempoTracker(
    private val blockMs: Float = 1024f / 44100f * 1000f,   // about 23.2 ms
    private val minBpm: Float = 60f,
    private val maxBpm: Float = 180f,
    private val bufferBlocks: Int = 256,                   // about 6 seconds
    private val updateEvery: Int = 16,                     // recompute ~3 times a second
) {

    companion object {
        /**
         * Below this, the signal has no periodicity worth reporting. This is a normalised
         * correlation: a clean pulse train scores above 0.6, white noise scores about 0.05.
         */
        const val MIN_CONFIDENCE = 0.25f

        /** Only worth telling the robot about a change of at least this much. */
        const val REPORT_STEP_BPM = 1.5f

        /** Width of the preference for ordinary tempos, in natural log units. */
        private const val PREFERENCE_WIDTH = 0.7f
        private const val PREFERRED_BPM = 120f
    }

    private val buf = FloatArray(bufferBlocks)
    private var written = 0
    private var sinceUpdate = 0

    private val lagMin = (60000f / maxBpm / blockMs).roundToInt().coerceAtLeast(2)
    private val lagMax = (60000f / minBpm / blockMs).roundToInt().coerceAtMost(bufferBlocks / 3)

    var bpm: Float? = null
        private set

    /** Peak score over the mean score. Around 1 means "no periodicity here". */
    var confidence: Float = 0f
        private set

    private var reported: Float? = null

    fun reset() {
        buf.fill(0f)
        written = 0
        sinceUpdate = 0
        bpm = null
        confidence = 0f
        reported = null
    }

    /**
     * Feed one block's onset strength.
     *
     * @return a tempo worth sending to the robot, or null when there is nothing new to say.
     */
    fun push(onset: Float): Float? {
        buf[written % bufferBlocks] = onset
        written++
        sinceUpdate++

        // Half the buffer is about three seconds: enough for three or four beats at any tempo
        // in range, which is the least that can establish a period at all.
        if (written < bufferBlocks / 2) return null
        if (sinceUpdate < updateEvery) return null
        sinceUpdate = 0

        return estimate()
    }

    private fun estimate(): Float? {
        val m = minOf(written, bufferBlocks)

        // Oldest first, so lags mean what they look like.
        val x = FloatArray(m)
        val start = if (written < bufferBlocks) 0 else written % bufferBlocks
        for (i in 0 until m) x[i] = buf[(start + i) % bufferBlocks]

        var mean = 0f
        for (v in x) mean += v
        mean /= m
        if (mean <= 0f) return null
        for (i in 0 until m) x[i] -= mean

        val scores = FloatArray(lagMax - lagMin + 1)
        var best = -1
        var bestScore = 0f

        for (lag in lagMin..lagMax) {
            // Harmonic sum: the fundamental is the lag whose multiples all line up too.
            var score = 0f
            var weightSum = 0f
            for ((h, weight) in listOf(1 to 1f, 2 to 0.5f, 3 to 0.25f)) {
                val l = lag * h
                if (l >= m) break
                score += weight * correlation(x, l)
                weightSum += weight
            }
            if (weightSum <= 0f) continue
            score /= weightSum

            val candidateBpm = 60000f / (lag * blockMs)
            val d = ln(candidateBpm / PREFERRED_BPM) / PREFERENCE_WIDTH
            score *= exp(-0.5f * d * d)

            scores[lag - lagMin] = score
            if (score > bestScore) { bestScore = score; best = lag }
        }

        if (best < 0) return null

        // The correlation is already normalised, so the peak height IS the confidence: near 1
        // for a real pulse train, near 0 for noise. An earlier version used peak over mean
        // score, which on white noise divides by something near zero and reports a confidence
        // of thirty over nothing at all.
        confidence = bestScore
        if (confidence < MIN_CONFIDENCE) return null

        // One lag step is several BPM at these periods - between 123 and 129 around 120 - so
        // the nearest whole block is not good enough; the robot would be told a tempo it can
        // audibly drift against. Fit a parabola through the peak and its neighbours.
        val i = best - lagMin
        var lagF = best.toFloat()
        if (i > 0 && i < scores.size - 1) {
            val s0 = scores[i - 1]
            val s1 = scores[i]
            val s2 = scores[i + 1]
            val denom = s0 - 2f * s1 + s2
            if (denom != 0f) {
                lagF += (0.5f * (s0 - s2) / denom).coerceIn(-0.5f, 0.5f)
            }
        }

        val estimate = (60000f / (lagF * blockMs)).coerceIn(minBpm, maxBpm)
        bpm = estimate

        val last = reported
        if (last == null || kotlin.math.abs(estimate - last) >= REPORT_STEP_BPM) {
            reported = estimate
            return estimate
        }
        return null
    }

    /** Normalised autocorrelation of a mean-removed signal at one lag. */
    private fun correlation(x: FloatArray, lag: Int): Float {
        var sum = 0f
        var energy = 0f
        for (i in lag until x.size) {
            sum += x[i] * x[i - lag]
            energy += x[i] * x[i]
        }
        return if (energy > 0f) sum / energy else 0f
    }
}
