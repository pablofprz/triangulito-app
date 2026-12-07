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
         * How much the bass has to RISE within one block, as a fraction of the level it has
         * been sitting at, to count as a beat.
         *
         * The level used to be compared against its own average over the last second, and that
         * is what made real music hard while humming was easy. Humming leaves near silence
         * between pulses, so a pulse towers over the average. Music has a bass line that never
         * lets go: the average is already high and a kick barely clears it. A kick is an
         * ATTACK, though - a rise - and a sustained bass note is not, however loud it is.
         */
        const val RISE_FACTOR = 0.25f

        /**
         * One pole of the envelope follower, applied twice. About 90 ms of smoothing all
         * told: enough to kill the per-block ripple, short enough that a kick still arrives
         * as a rise rather than as a slow swell.
         */
        const val ENV_SMOOTH = 0.35f

        /**
         * The rise is measured against the envelope this many blocks ago, about 90 ms, not
         * against the previous block. Once the envelope is smoothed, a kick's attack is
         * spread over two or three blocks, so a block-to-block difference only ever sees a
         * slice of it and the whole thing reads as quieter than it is.
         */
        const val DIFF_BLOCKS = 4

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
        data class Tempo(val bpm: Float) : Event
    }

    /**
     * The tempo is found by the periodicity of the whole onset signal, not from the gaps
     * between the beats emitted above. The two are deliberately separate: beats are thresholded
     * and conservative, because each one yanks the robot's phase, while the tracker is happiest
     * with the raw continuous rise signal, thresholded by nobody. See TempoTracker.
     */
    private val tracker = TempoTracker()

    val tempoBpm: Float? get() = tracker.bpm

    /**
     * How long one block of audio really lasts, in milliseconds. Everything in the tempo
     * tracker is derived from this, so it is measured by whoever reads the microphone and
     * passed in - never assumed from the buffer size.
     */
    var blockMs: Float
        get() = tracker.blockMs
        set(value) { tracker.blockMs = value }
    val tempoConfidence: Float get() = tracker.confidence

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
    private var envelopeFast = 0f
    private var envelope = 0f
    private val envDelay = FloatArray(DIFF_BLOCKS)     // oldest first
    private var armed = true
    private var lastMusicMs = 0L
    private var lastBeatMs = 0L

    /** Forget everything, as when the microphone is opened again. */
    fun reset() {
        musicOn = false
        histN = 0
        histAt = 0
        loudRun = 0
        envelopeFast = 0f
        envelope = 0f
        envDelay.fill(0f)
        armed = true
        tracker.reset()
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

        // Smooth the level into an envelope BEFORE differencing it.
        //
        // This is not polish, it is the difference between working and not working on real
        // music. Energy is measured over 1024 samples, about 23 ms, and bass lives between 60
        // and 200 Hz - so the window holds between one and a half and five cycles, and the
        // energy it measures swings with wherever the waveform's phase happens to fall. That
        // ripple has nothing to do with rhythm, and differencing it raw produced an onset
        // signal made mostly of ripple: the tracker then reported 86 BPM for a 123 BPM signal
        // with a confidence of 0.57, which is worse than reporting nothing. Two cascaded
        // one-poles throw the ripple away and still let a kick's attack through in two or
        // three blocks.
        envelopeFast += ENV_SMOOTH * (energy - envelopeFast)
        envelope += ENV_SMOOTH * (envelopeFast - envelope)

        val past = envDelay[0]
        for (k in 0 until DIFF_BLOCKS - 1) envDelay[k] = envDelay[k + 1]
        envDelay[DIFF_BLOCKS - 1] = envelope
        val rise = maxOf(0f, envelope - past)

        if (musicOn) {
            // The tracker gets the rise signal raw. Autocorrelation wants the continuous
            // function, not a decision about it - thresholding first throws away exactly the
            // weak-but-regular evidence it is best at using.
            tracker.push(rise, nowMs)?.let { events += Event.Tempo(it) }

            var level = 0f
            if (histN > 0) {
                for (k in 0 until histN) level += hist[k]
                level /= histN
            }

            // The warm-up matters for more than averaging: without it, the single block where
            // silence becomes music is a huge rise against nothing, and gets reported as a
            // beat that the music never played.
            if (histN >= HIST_BLOCKS / 2 && level > 0f) {
                val relative = rise / level
                if (relative > RISE_FACTOR && armed && nowMs - lastBeatMs > BEAT_GAP_MS) {
                    lastBeatMs = nowMs
                    armed = false
                    events += Event.Beat
                }
                // Re-arm only once the rise has clearly fallen away, so one long attack is
                // one beat rather than a burst of them.
                if (relative < RISE_FACTOR * 0.5f) armed = true
            }

            hist[histAt] = energy
            histAt = (histAt + 1) % HIST_BLOCKS
            if (histN < HIST_BLOCKS) histN++
        } else if (nowMs - lastMusicMs > HIST_CLEAR_MS) {
            histN = 0
            histAt = 0
            tracker.reset()
        }

        return events
    }
}
