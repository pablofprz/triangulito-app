package com.pablofp.triangulito

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Decides when there is music and where the beats are, from a stream of bass-energy blocks.
 *
 * This is deliberately a plain class with no Android in it, so it can be fed a made-up signal
 * and checked by a test on a laptop. Every bug in this project's detection has been a bug in
 * this state machine, and every one of them was found by a person standing next to a robot
 * with a speaker, which is a terrible way to find anything. See DetectorTest.
 *
 * Two rules here were paid for and should not be undone:
 *
 * 1. The threshold is ABSOLUTE, in dBFS, set by a person looking at the level. Every version
 *    that derived it from a noise floor it computed itself failed differently: it calibrated
 *    with the music already playing and took the music for silence; it chased itself upward
 *    until it was locked out; the room's real silence ended up above the exit gate, so
 *    silence became unreachable. A reference the program computes for itself is a hypothesis
 *    wearing the costume of a measurement.
 *
 * 2. The decision is made on the BASS BAND ALONE. A servo is small and stiff and cannot move
 *    enough air to radiate low frequencies; a loudspeaker is built to do exactly that.
 */
class Detector(
    @Volatile var thresholdDb: Float = -55f,
) {

    companion object {
        /** About one second of blocks at 44.1 kHz in chunks of 1024 samples. */
        const val HIST_BLOCKS = 44

        /**
         * A block whose bass stands this far over the last second counts as a beat. Lowered
         * from 1.30: missing beats is now much cheaper than it was, because Tempo folds and
         * medians them instead of believing the last gap it saw.
         */
        const val BEAT_FACTOR = 1.22f

        /** 230 BPM ceiling; also keeps one kick from registering twice. */
        const val BEAT_GAP_MS = 260L

        /**
         * Easier to stay than to start, so the decision does not chatter at the edge.
         *
         * This is why "está por encima de las barras e igual no para" happened: the exit gate
         * sits this far BELOW the threshold, so the level could be under the line on screen
         * and still over the gate that actually decides. Showing one number and deciding with
         * another is the oldest mistake in this project. The gate is now drawn too, and this
         * is 3 dB instead of 6 so the gap between them is small enough to read.
         */
        const val HYSTERESIS_DB = 3f

        /**
         * A door, a chair, a hand brushing the phone: one loud block is not music. Asking for
         * a few in a row is what stops the dance starting on its own, and it costs about 70 ms
         * of reaction, which nobody can see.
         */
        const val MUSIC_ON_BLOCKS = 3

        /** How long the bass stays under the gate before the music counts as over. */
        const val MUSIC_OFF_MS = 600L

        /**
         * How long a silence lasts before the beat window is thrown away. Clearing it on every
         * brief dip under the gate meant the half second of warm-up never completed while the
         * level sat near the threshold, and no beat was ever sent.
         */
        const val HIST_CLEAR_MS = 3000L

        fun toDb(energy: Float): Float = 20f * log10(sqrt(energy) + 1e-9f)
    }

    sealed interface Event {
        data object MusicStarted : Event
        data object MusicStopped : Event
        data object Beat : Event
    }

    var musicOn: Boolean = false
        private set

    var lastDb: Float = -120f
        private set

    /**
     * The level that actually decides, right now. Equal to the threshold while there is no
     * music, and one hysteresis step below it once there is. The screen draws this, because
     * the number on screen has to be the number that decides.
     */
    val gateDb: Float
        get() = if (musicOn) thresholdDb - HYSTERESIS_DB else thresholdDb

    private val hist = FloatArray(HIST_BLOCKS)
    private var histN = 0
    private var histAt = 0

    private var loudRun = 0
    private var lastMusicMs = 0L
    private var lastBeatMs = 0L

    /** Forget everything, as when the microphone is opened again. */
    fun reset() {
        musicOn = false
        histN = 0
        histAt = 0
        loudRun = 0
        lastMusicMs = 0L
        lastBeatMs = 0L
        lastDb = -120f
    }

    /**
     * Feed one block of bass energy. Returns what happened, usually nothing.
     *
     * @param energy mean square of the low-passed samples in the block
     * @param nowMs a clock in milliseconds; the caller owns it so tests can drive time
     */
    fun push(energy: Float, nowMs: Long): List<Event> {
        val db = toDb(energy)
        lastDb = db

        val gate = if (musicOn) thresholdDb - HYSTERESIS_DB else thresholdDb
        val loud = db > gate

        val events = mutableListOf<Event>()

        if (loud) {
            lastMusicMs = nowMs
            loudRun++
            if (!musicOn && loudRun >= MUSIC_ON_BLOCKS) {
                musicOn = true
                events += Event.MusicStarted
            }
        } else {
            loudRun = 0
            if (musicOn && nowMs - lastMusicMs > MUSIC_OFF_MS) {
                musicOn = false
                events += Event.MusicStopped
            }
        }

        if (musicOn) {
            var avg = 0f
            if (histN > 0) {
                for (k in 0 until histN) avg += hist[k]
                avg /= histN
            }
            // The running average only counts while there is music. Feeding it silence is how
            // an earlier version poisoned its own reference and then triggered on anything.
            if (histN >= HIST_BLOCKS / 2 && avg > 0f &&
                energy > avg * BEAT_FACTOR && nowMs - lastBeatMs > BEAT_GAP_MS
            ) {
                lastBeatMs = nowMs
                events += Event.Beat
            }
            hist[histAt] = energy
            histAt = (histAt + 1) % HIST_BLOCKS
            if (histN < HIST_BLOCKS) histN++
        } else if (nowMs - lastMusicMs > HIST_CLEAR_MS) {
            histN = 0
            histAt = 0
        }

        return events
    }
}
