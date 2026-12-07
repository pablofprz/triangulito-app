package com.pablofp.triangulito

/**
 * Turns a stream of beat times into a tempo that holds still.
 *
 * The first version let the robot work this out from the gap between the last two beats,
 * nudging its estimate by 30% each time. That cannot be stable: a single missed beat doubles
 * the gap and halves the estimate, a single spurious one does the reverse, and the tempo
 * wanders for the rest of the song. "El tempo no es estable, cambia todo el tiempo o no
 * cambia" is what that feels like.
 *
 * Two standard fixes, both of them cheap:
 *
 * - **A median, not a running mean.** The median of the last few gaps ignores an outlier
 *   completely instead of being dragged a third of the way towards it.
 * - **Octave folding.** A gap that is about twice the current estimate is a missed beat, so it
 *   is halved; one that is about half is a beat counted twice, so it is doubled. Those are the
 *   two mistakes a threshold detector actually makes, and both become harmless.
 *
 * The consequence is that it resists a genuine doubling of tempo, which real music almost
 * never does mid-song. Resisting octave errors is worth that.
 */
class Tempo(
    private val minIntervalMs: Long = 250,
    private val maxIntervalMs: Long = 2000,
    private val window: Int = 8,
    private val minSamples: Int = 4,
) {

    companion object {
        const val BPM_MIN = 50f
        const val BPM_MAX = 200f

        /** How close a gap has to be to double or half the estimate to count as that. */
        private const val FOLD_TOLERANCE = 0.22f

        /** Only worth telling the robot about a change of at least this much. */
        const val REPORT_STEP_BPM = 1.5f
    }

    private val intervals = ArrayDeque<Float>()
    private var lastBeatMs = 0L
    private var reported: Float? = null

    /** Current estimate, or null while there is not enough to say. */
    var bpm: Float? = null
        private set

    fun reset() {
        intervals.clear()
        lastBeatMs = 0L
        bpm = null
        reported = null
    }

    /**
     * Feed one beat.
     *
     * @return a tempo worth sending to the robot, or null when nothing changed enough.
     */
    fun onBeat(nowMs: Long): Float? {
        val previous = lastBeatMs
        lastBeatMs = nowMs
        if (previous == 0L) return null

        var gap = (nowMs - previous).toFloat()
        if (gap < minIntervalMs || gap > maxIntervalMs) return null

        val reference = median()
        if (reference != null) {
            val doubled = reference * 2f
            val halved = reference / 2f
            if (kotlin.math.abs(gap - doubled) < doubled * FOLD_TOLERANCE) gap /= 2f
            else if (kotlin.math.abs(gap - halved) < halved * FOLD_TOLERANCE) gap *= 2f
        }

        intervals.addLast(gap)
        while (intervals.size > window) intervals.removeFirst()
        if (intervals.size < minSamples) return null

        val m = median() ?: return null
        val estimate = (60000f / m).coerceIn(BPM_MIN, BPM_MAX)
        bpm = estimate

        val last = reported
        if (last == null || kotlin.math.abs(estimate - last) >= REPORT_STEP_BPM) {
            reported = estimate
            return estimate
        }
        return null
    }

    private fun median(): Float? {
        if (intervals.isEmpty()) return null
        val sorted = intervals.sorted()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2f
    }
}
