package com.pablofp.triangulito

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Finds the tempo by looking for the periodicity of the whole onset signal, instead of
 * believing the gaps between consecutive onsets.
 *
 * Why the gaps are not enough. A median of consecutive gaps works beautifully on humming,
 * because a person humming produces one clean pulse per beat and nothing in between. Real
 * music does not: there are onsets on the eighths, on the bass notes, on the syncopation. The
 * median then locks onto whatever subdivision is most common and reports two or four times the
 * real tempo, wandering between them as the arrangement changes.
 *
 * What this does instead is autocorrelate the onset signal over every plausible beat period and
 * pick the strongest. Three details do the real work:
 *
 * - **Harmonic summing.** The autocorrelation of a signal with period P peaks at P, 2P, 3P…
 *   so picking the single highest peak lands on a multiple about as often as not. Scoring each
 *   candidate L as r(L) + r(2L) + r(3L) is maximised at the fundamental, which is the thing a
 *   person taps their foot to.
 * - **A mild preference for ordinary tempos.** Everything else equal, 120 beats a minute is a
 *   likelier answer than 61 or 179. The weight is gentle: it breaks ties, it does not overrule
 *   evidence.
 * - **The block duration is measured, never assumed.** It arrives in [blockMs] from whoever is
 *   reading the microphone. An earlier version hard-coded 1024 samples at 44.1 kHz, about
 *   23 ms; the phone actually delivered blocks about four times shorter, which put the real
 *   beat period outside the range of lags being searched altogether. The tracker then locked
 *   onto a sub-multiple and reported a tempo with no relation to the music - the robot's log
 *   caught it saying 69 while the music was near 140. Everything here is derived from that one
 *   number, so assuming it was the whole bug.
 */
class TempoTracker(
    blockMs: Float = 1024f / 44100f * 1000f,
    private val minBpm: Float = 60f,
    private val maxBpm: Float = 180f,
    private val bufferBlocks: Int = 1024,
) {

    companion object {
        /**
         * Below this, the signal has no periodicity worth reporting. This is a normalised
         * correlation, measured on real shapes (see TempoConfidenceTest): a clean pulse train
         * scores 1.00, music-like density 0.47 to 0.70, white noise 0.13, a constant level 0.
         */
        const val MIN_CONFIDENCE = 0.25f

        /** Only worth telling the robot about a change of at least this much. */
        const val REPORT_STEP_BPM = 2f

        /**
         * And no more often than this. The first version reported every estimate, which came
         * out as twenty tempo changes in four seconds on the robot's log - each one a BLE
         * write competing with the beats, and each one yanking the dance.
         */
        const val REPORT_EVERY_MS = 600L

        /** How hard a new estimate pulls the reported tempo. One bad estimate must not jerk it. */
        private const val SMOOTH = 0.5f

        /**
         * How much signal before any claim, and how much the correlation looks at.
         *
         * These were 4000 and 8000, and that was the whole of "tarda unos segundos en
         * reconocer el bpm": measured, four seconds to the first answer and five to follow a
         * change. Each wait looked harmless on its own and they added up.
         *
         * 1400 is the floor, not a preference. Candidate periods are capped at a third of the
         * window, so half a second of beat - 120 a minute - is not even searchable until about
         * 1.5 s of signal has arrived. Measured at 1200 the first answer came no sooner.
         *
         * The window stops at 3500 for the opposite reason: 60 beats a minute is a period of
         * one second, and a third of 3500 leaves just enough room to look for it.
         */
        private const val WARMUP_MS = 1400f
        private const val WINDOW_MS = 3500f
        private const val UPDATE_EVERY_MS = 250f

        private const val PREFERENCE_WIDTH = 0.7f
        private const val PREFERRED_BPM = 120f

        /**
         * How close to the best score an integer division has to come to win.
         *
         * Not guessed: swept against the suite. Above 0.88 the rule stops rescuing the real
         * tempo (150 came out as 75); below 0.70 it starts taking subdivisions instead (a
         * 70 BPM song with strong eighths came out as 143). This is the middle of the range
         * that passes, so there is room on both sides.
         */
        private const val OCTAVE_TOLERANCE = 0.79f

        /**
         * How close to double or half the current tempo a new estimate has to land to be
         * read as the same tempo seen an octave away, rather than as a new one.
         *
         * Six percent, so it only catches what really is an octave of what is already being
         * reported. A song that genuinely goes from 90 to 140 is not within six percent of
         * either 70 or 280, so it comes through as the change it is.
         */
        private const val OCTAVE_SNAP = 0.06f

        /**
         * How many estimates in a row have to insist on the other octave before it wins.
         *
         * At one estimate every 250 ms this is about a second and a half. A lock that cannot
         * be escaped would be worse than the wobble it prevents: the first octave happens to
         * be whichever one the opening bar suggested, and it is sometimes the wrong one.
         */
        private const val OCTAVE_PATIENCE = 6
    }

    /**
     * The correlation floor under which no tempo is reported at all.
     *
     * This is the number behind "tiene muy baja sensibilidad": when the music is dense, or
     * swung, or recorded quietly, a perfectly correct estimate can score 0.3 and be thrown
     * away for being unsure - and from the outside that is indistinguishable from not having
     * worked out the tempo. Driven from [Detector.sensitivity]; the const is just the default.
     */
    @Volatile
    var minConfidence: Float = MIN_CONFIDENCE

    /**
     * How long one block of audio actually lasts. Set it from the sample count the microphone
     * returned, not from what the buffer size suggests it should be.
     */
    var blockMs: Float = blockMs
        set(value) {
            if (value > 0.5f && abs(value - field) > 0.3f) {
                field = value
                reset()                 // every length in here was derived from the old value
            }
        }

    private val buf = FloatArray(bufferBlocks)
    private var written = 0
    private var sinceUpdate = 0

    var bpm: Float? = null
        private set

    /** Peak score of the correlation. Around zero means "no periodicity here". */
    var confidence: Float = 0f
        private set

    private var smoothed: Float? = null
    private var reported: Float? = null
    private var lastReportMs = 0L
    private var octaveInsistence = 0

    fun reset() {
        buf.fill(0f)
        written = 0
        sinceUpdate = 0
        bpm = null
        confidence = 0f
        smoothed = null
        reported = null
        lastReportMs = 0L
        octaveInsistence = 0
    }

    /**
     * Feed one block's onset strength.
     *
     * @param nowMs a clock, so the reporting interval is real time and not a block count
     * @return a tempo worth sending to the robot, or null when there is nothing new to say
     */
    fun push(onset: Float, nowMs: Long = 0L): Float? {
        buf[written % bufferBlocks] = onset
        written++
        sinceUpdate++

        val warmupBlocks = (WARMUP_MS / blockMs).toInt().coerceAtMost(bufferBlocks)
        if (written < warmupBlocks) return null

        val updateBlocks = (UPDATE_EVERY_MS / blockMs).toInt().coerceAtLeast(2)
        if (sinceUpdate < updateBlocks) return null
        sinceUpdate = 0

        return estimate(nowMs)
    }

    private fun estimate(nowMs: Long): Float? {
        val windowBlocks = (WINDOW_MS / blockMs).toInt().coerceAtMost(bufferBlocks)
        val m = minOf(written, windowBlocks)
        if (m < 8) return null

        // Oldest first, so lags mean what they look like, and smoothed across three frames on
        // the way in.
        //
        // The smoothing is not cosmetic. Lags are whole frames, but a beat period almost never
        // is: at 150 beats a minute and an 11.6 ms frame it is 34.45 frames, and no integer
        // comes close. Onsets are sharp - a hi-hat is gone in four milliseconds - so a
        // half-frame misalignment wipes the correlation out, and the tracker ends up preferring
        // whichever multiple of the period happens to land near a whole number. That is why it
        // reported exactly half the tempo at 150 and not at 120: two beats there are 68.9
        // frames, which almost is an integer. Widening each onset a little makes the
        // correlation tolerant of the fraction of a frame that integer lags cannot express.
        val x = FloatArray(m)
        val first = written - m
        for (i in 0 until m) {
            val c = buf[(first + i) % bufferBlocks]
            val p = if (i > 0) buf[(first + i - 1) % bufferBlocks] else c
            val n = if (i < m - 1) buf[(first + i + 1) % bufferBlocks] else c
            x[i] = 0.25f * p + 0.5f * c + 0.25f * n
        }

        var mean = 0f
        for (v in x) mean += v
        mean /= m
        if (mean <= 0f) return null
        for (i in 0 until m) x[i] -= mean

        val lagMin = (60000f / maxBpm / blockMs).roundToInt().coerceAtLeast(2)
        val lagMax = (60000f / minBpm / blockMs).roundToInt().coerceAtMost(m / 3)
        if (lagMax <= lagMin) return null

        val scores = FloatArray(lagMax - lagMin + 1)
        var best: Int = -1
        var bestScore = 0f

        for (lag in lagMin..lagMax) {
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

        // Harmonic summing stops the tracker picking HALF the period (a subdivision read as
        // the beat). It does nothing against picking a MULTIPLE, because every harmonic of 2P
        // is also a harmonic of P and scores just as well - and music gives it reasons to: a
        // snare on two and four makes the pattern genuinely repeat every two beats, so the
        // strongest periodicity really is half the tempo a person taps. Among candidates that
        // are all but tied, then, take the shortest period. That is the beat; the longer ones
        // are the bar.
        // Only integer divisions are considered. An earlier version took the shortest period
        // of any lag that came close, and picked 102 for a 128 signal - a lag with no musical
        // relation to the beat that merely scored well. Half and a third of the winner are the
        // two mistakes that actually happen.
        var chosen = best
        for (divisor in intArrayOf(3, 2)) {
            val lag = best / divisor
            if (lag < lagMin) continue
            if (scores[lag - lagMin] >= bestScore * OCTAVE_TOLERANCE) { chosen = lag; break }
        }
        best = chosen

        // The correlation is normalised, so the peak height IS the confidence: near 1 for a
        // real pulse train, near 0.1 for noise.
        confidence = bestScore
        if (confidence < minConfidence) return null

        // One lag step is several BPM at these periods, so the nearest whole block is not good
        // enough; the robot would be told a tempo it can audibly drift against.
        val i = best - lagMin
        var lagF = best.toFloat()
        if (i > 0 && i < scores.size - 1) {
            val s0 = scores[i - 1]
            val s1 = scores[i]
            val s2 = scores[i + 1]
            val denom = s0 - 2f * s1 + s2
            if (denom != 0f) lagF += (0.5f * (s0 - s2) / denom).coerceIn(-0.5f, 0.5f)
        }

        val raw = (60000f / (lagF * blockMs)).coerceIn(minBpm, maxBpm)
        settle(raw)
        bpm = smoothed

        val value = smoothed!!
        val last = reported
        val dueByTime = lastReportMs == 0L || nowMs == 0L || nowMs - lastReportMs >= REPORT_EVERY_MS
        if ((last == null || abs(value - last) >= REPORT_STEP_BPM) && dueByTime) {
            reported = value
            lastReportMs = nowMs
            return value
        }
        return null
    }

    /**
     * Fold a new estimate into the tempo being reported, and smooth it in.
     *
     * The averaging alone was a trap. When the estimate flips between an octave pair - 140
     * one moment, 70 the next, which real music invites because a snare on two and four
     * makes the pattern genuinely repeat every two beats - smoothing walks the reported value
     * through the middle. The robot is then told 105, which is not the tempo of anything, and
     * what you see is a tempo that keeps changing and is never right. That is the shape of
     * "lo reconoce pero no anda bien".
     *
     * So an estimate that lands within [OCTAVE_SNAP] of double or half what is already being
     * reported is treated as the same tempo seen from the other octave, and folded back
     * instead of averaged. If it keeps insisting for [OCTAVE_PATIENCE] estimates running, it
     * wins outright and the reported tempo jumps there in one step - no walk through the
     * middle in that case either.
     *
     * Internal rather than private so a test can drive it without having to synthesise audio
     * that happens to be octave-ambiguous. It updates [smoothed] itself and returns it: the
     * first version left that to the caller, and the test caught the obvious consequence -
     * a caller that forgets is a tracker with no memory, where every estimate looks like the
     * first one and none of this logic ever runs.
     */
    internal fun settle(raw: Float): Float {
        val now = smoothed
        if (now == null) {
            octaveInsistence = 0
            smoothed = raw
            return raw
        }

        var folded: Float? = null
        for (factor in floatArrayOf(2f, 0.5f)) {
            val candidate = raw * factor
            if (candidate < minBpm || candidate > maxBpm) continue
            if (abs(candidate - now) / now <= OCTAVE_SNAP) { folded = candidate; break }
        }

        if (folded == null) {
            octaveInsistence = 0
            smoothed = now + SMOOTH * (raw - now)
            return smoothed!!
        }

        octaveInsistence++
        if (octaveInsistence >= OCTAVE_PATIENCE) {
            octaveInsistence = 0
            smoothed = raw                // the evidence won; one step, not a walk
            return raw
        }
        smoothed = now + SMOOTH * (folded - now)
        return smoothed!!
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
