package com.pablofp.triangulito

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Decides when there is music and where the beats are, from the two numbers [Spectral] produces
 * per frame: the level of the bass band, and the spectral flux.
 *
 * No Android in here, so it can be fed a made-up signal and checked by a test on a laptop.
 * Every detection bug in this project has been a bug in this state machine, and every one was
 * originally found by a person standing next to a robot with a speaker, which is a terrible
 * way to find anything.
 *
 * Three rules were paid for and should not be undone:
 *
 * 1. **The music-or-silence threshold is absolute, in dBFS**, set by a person looking at the
 *    level. Every version that derived it from a noise floor it computed itself failed
 *    differently: it calibrated with the music already playing and took the music for silence;
 *    it chased itself upward until it was locked out; the room's real silence ended up above
 *    the exit gate, so silence became unreachable. A reference the program computes for itself
 *    is a hypothesis wearing the costume of a measurement.
 *
 * 2. **That decision is made on the bass band alone.** A servo is small and stiff and cannot
 *    move enough air to radiate low frequencies; a loudspeaker is built to do exactly that.
 *
 * 3. **Beats and tempo come from the flux, not from the level.** A kick is an attack: it
 *    changes the shape of the spectrum. A sustained bass note is not an attack however loud it
 *    is, and the band's total energy barely notices the difference. Measuring level instead of
 *    flux is why humming worked and real music did not.
 */
class Detector(
    thresholdDb: Float = -55f,
) {

    companion object {
        /** About one second of frames at a 512-sample hop and 44.1 kHz. */
        const val HIST_FRAMES = 86

        /**
         * How far over the recent average a frame's flux has to stand to be a beat - the
         * default, which is what [sensitivity] 0.5 reproduces. Adjustable at runtime because
         * how much a beat stands out of its own background is a property of the music, not of
         * the code: a kick-driven track towers over its average, a dense mix barely does.
         */
        const val FLUX_FACTOR = 2.0f

        /** The strictest and the most permissive ends of the sensitivity knob. */
        private const val FLUX_FACTOR_STRICT = 2.8f
        private const val FLUX_FACTOR_LOOSE = 1.25f
        private const val CONFIDENCE_STRICT = 0.45f
        private const val CONFIDENCE_LOOSE = 0.08f

        /** Where the knob sits when nobody has touched it: today's behaviour, unchanged. */
        const val SENSITIVITY_DEFAULT = 0.5f

        /** 230 BPM ceiling; also keeps one kick from registering twice. */
        const val BEAT_GAP_MS = 260L

        /** Easier to stay than to start, so the decision does not chatter at the edge. */
        const val HYSTERESIS_DB = 3f

        /**
         * A door, a chair, a hand brushing the phone: one loud frame is not music. Asking for
         * a few in a row is what stops the dance starting on its own.
         */
        const val MUSIC_ON_FRAMES = 6

        /** How long the bass stays under the gate before the music counts as over. */
        const val MUSIC_OFF_MS = 600L

        /**
         * How long a silence lasts before the beat window and the tempo are thrown away.
         *
         * Measured, not chosen: shortening it to 1200 made no difference to how fast the
         * tempo came back after a two-second gap (2.66 s either way, by two different
         * routes), and it costs recovery after a one-second one, where keeping the window
         * means the tempo survives instead of starting its warm-up again.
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
     * The tempo comes from the periodicity of the whole flux signal, not from the gaps between
     * the beats emitted below. The two are deliberately separate: beats are thresholded and
     * conservative, because each one yanks the robot's phase, while the tracker is happiest
     * with the raw continuous flux, thresholded by nobody.
     */
    private val tracker = TempoTracker()

    val tempoBpm: Float? get() = tracker.bpm
    val tempoConfidence: Float get() = tracker.confidence

    /**
     * How long one analysis frame lasts. Comes from [Spectral.frameMs], which derives it from
     * the real sample rate and hop - never assumed. Everything in the tracker depends on it.
     */
    var frameMs: Float
        get() = tracker.blockMs
        set(value) { tracker.blockMs = value }

    @Volatile
    var thresholdDb: Float = thresholdDb

    /**
     * How far over its own recent average a frame's flux has to stand to count as a beat.
     * Lower means more beats found, and more false ones.
     */
    @Volatile
    var fluxFactor: Float = FLUX_FACTOR

    /** The correlation floor under which the tracker says nothing at all. */
    var minConfidence: Float
        get() = tracker.minConfidence
        set(v) { tracker.minConfidence = v }

    /**
     * One knob for the two thresholds that decide whether anything gets reported: 0 strict,
     * 1 permissive, 0.5 exactly what this code did before the knob existed.
     *
     * They move together on purpose. They are not independent in practice - both are asking
     * the same question, "is this pattern strong enough to believe", one about a single frame
     * and one about three seconds of them - and a person adjusting a dial by watching a robot
     * cannot attribute an improvement to one of two sliders. The point of a dial is that
     * turning it one way is better and the other way is worse.
     */
    var sensitivity: Float = SENSITIVITY_DEFAULT
        set(value) {
            val v = value.coerceIn(0f, 1f)
            field = v
            fluxFactor = FLUX_FACTOR_STRICT + v * (FLUX_FACTOR_LOOSE - FLUX_FACTOR_STRICT)
            minConfidence = CONFIDENCE_STRICT + v * (CONFIDENCE_LOOSE - CONFIDENCE_STRICT)
        }

    var musicOn: Boolean = false
        private set

    var lastDb: Float = -120f
        private set

    /**
     * The level that actually decides, right now: the threshold while there is no music, one
     * hysteresis step below it once there is. The screen draws this, because the number on
     * screen has to be the number that decides.
     */
    val gateDb: Float
        get() = if (musicOn) thresholdDb - HYSTERESIS_DB else thresholdDb

    private val fluxHist = FloatArray(HIST_FRAMES)
    private var histN = 0
    private var histAt = 0

    private var loudRun = 0
    private var armed = true
    private var lastMusicMs = 0L
    private var lastBeatMs = 0L

    fun reset() {
        musicOn = false
        histN = 0
        histAt = 0
        loudRun = 0
        armed = true
        lastMusicMs = 0L
        lastBeatMs = 0L
        lastDb = -120f
        tracker.reset()
    }

    /**
     * Feed one analysis frame.
     *
     * @param bassEnergy mean square of the low-passed samples over this frame
     * @param flux how much the spectrum grew since the previous frame
     * @param nowMs a clock in milliseconds; the caller owns it so tests can drive time
     */
    fun push(bassEnergy: Float, flux: Float, nowMs: Long): List<Event> {
        val db = toDb(bassEnergy)
        lastDb = db

        val gate = if (musicOn) thresholdDb - HYSTERESIS_DB else thresholdDb
        val loud = db > gate

        val events = mutableListOf<Event>()

        if (loud) {
            lastMusicMs = nowMs
            loudRun++
            if (!musicOn && loudRun >= MUSIC_ON_FRAMES) {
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

        // The tracker is fed on EVERY frame, music or not, and this is not a detail.
        //
        // Its buffer is indexed by frames pushed, not by time, so skipping the frames where
        // the gate happens to be shut does not leave a gap - it splices the silence out and
        // makes the signal shorter than the time it covers. A two-second quiet passage then
        // arrives as a discontinuity with no duration, every lag either side of it means a
        // different number of milliseconds, and the correlation collapses. The symptom is a
        // tracker that will not commit to a tempo on exactly the music that has quiet bits
        // in it, which looks from the outside like having no sensitivity at all.
        //
        // Silence costs nothing here: frames of near-zero flux dilute the correlation a
        // little but cannot invent a periodicity, and time stays linear, which is the whole
        // point.
        val tempo = tracker.push(flux, nowMs)

        if (musicOn) {
            // Only told to the robot while there is music to dance to. It is still being
            // worked out the rest of the time, which is why it is ready the moment the music
            // comes back instead of starting its warm-up from scratch.
            tempo?.let { events += Event.Tempo(it) }

            var avg = 0f
            if (histN > 0) {
                for (k in 0 until histN) avg += fluxHist[k]
                avg /= histN
            }

            // The warm-up matters for more than averaging: without it, the single frame where
            // silence becomes music is a huge flux against nothing, and gets reported as a
            // beat the music never played.
            if (histN >= HIST_FRAMES / 2 && avg > 0f) {
                if (flux > avg * fluxFactor && armed && nowMs - lastBeatMs > BEAT_GAP_MS) {
                    lastBeatMs = nowMs
                    armed = false
                    events += Event.Beat
                }
                // Re-arm only once the flux has clearly fallen away, so one long attack is one
                // beat rather than a burst of them.
                if (flux < avg * fluxFactor * 0.5f) armed = true
            }

            fluxHist[histAt] = flux
            histAt = (histAt + 1) % HIST_FRAMES
            if (histN < HIST_FRAMES) histN++
        } else if (nowMs - lastMusicMs > HIST_CLEAR_MS) {
            // Long silence: the beat window goes, and so does the tempo. A minute of nothing
            // followed by a different song should not start from the old song's answer.
            histN = 0
            histAt = 0
            tracker.reset()
        }

        return events
    }
}
