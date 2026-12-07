package com.pablofp.triangulito

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The ear. Reads the microphone, decides when music is playing, and calls back on each beat.
 *
 * Two things here were learned the hard way and should not be undone:
 *
 * 1. The threshold is ABSOLUTE, in dBFS, and the user sets it while watching the number on
 *    screen. Every earlier version computed a noise floor and put the threshold a margin
 *    above it, and every one of those failed differently: it calibrated with the music
 *    already playing and took the music for silence; it chased itself upward until it was
 *    permanently locked out; the real silence of the room ended up above the exit gate, so
 *    silence became unreachable; and the floor collapsed to the microphone's own minimum,
 *    about -85 dB, where thirty decibels above it is still a whisper. A reference the
 *    program computes for itself is a hypothesis wearing the costume of a measurement.
 *
 * 2. The decision is made on the BASS BAND ALONE, not the whole spectrum. A servo is small
 *    and stiff and cannot radiate low frequencies - it does not move enough air. A
 *    loudspeaker is built to do precisely that. Measured on the robot: across the whole
 *    spectrum, dancing in a silent room is indistinguishable from music, but in the bass the
 *    two separate. Judging on the full spectrum is how the robot used to hear itself and
 *    never stop.
 *
 * Automatic gain control and noise suppression are both avoided on purpose: they flatten
 * exactly the peaks that a beat is made of.
 */
class Ear(
    private val onBeat: () -> Unit,
    private val onMusic: (Boolean) -> Unit,
    private val onLevel: (bassDb: Float, wideDb: Float) -> Unit,
) {

    companion object {
        private const val SAMPLE_RATE = 44100
        private const val BLOCK = 1024          // about 23 ms, same cadence the panel used

        // A beat is a block whose bass energy stands well above the last second of it.
        private const val HIST_BLOCKS = 44      // roughly one second
        private const val BEAT_FACTOR = 1.30f
        private const val BEAT_GAP_MS = 260L    // 230 BPM ceiling; also debounces one kick
        private const val HYSTERESIS_DB = 6f    // easier to stay than to start, so it settles

        // A door slamming, a chair, a hand brushing the phone: one loud block is not music.
        // Asking for a few in a row is what stops the dance from starting on its own, and it
        // costs about 70 ms of reaction time, which nobody can see.
        private const val MUSIC_ON_BLOCKS = 3

        // How long the bass has to stay under the gate before the music counts as over. This
        // is the whole of the stopping delay on this side, so it is kept short: a bar of
        // silence inside a song is longer than this, but the robot drifting for a beat is
        // much less annoying than it carrying on for a second and a half after the music.
        private const val MUSIC_OFF_MS = 600L

        /** How long a silence has to last before the beat window is thrown away. */
        private const val HIST_CLEAR_MS = 3000L
    }

    @Volatile var thresholdDb: Float = -55f

    /**
     * Keep measuring but stop acting. Used while the robot's own noise is being measured: it
     * has to be dancing for that, and beats sent during the measurement would be beats
     * triggered by the thing we are trying to measure.
     */
    @Volatile var muted: Boolean = false
    @Volatile var peakDb: Float = -120f
        private set

    private var thread: Thread? = null
    @Volatile private var running = false

    /** Last error, in Spanish, for the screen. Null when the microphone opened fine. */
    @Volatile var failure: String? = null
        private set

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        failure = null
        peakDb = -120f
        thread = Thread({ loop() }, "ear").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun openRecorder(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            failure = "el micrófono no acepta 44100 Hz"
            return null
        }
        // UNPROCESSED is the source with no gain control or noise suppression applied. Not
        // every phone offers it, so VOICE_RECOGNITION is the fallback: it is the next least
        // processed of the standard sources.
        for (source in intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )) {
            val rec = runCatching {
                AudioRecord(
                    source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, BLOCK * 4)
                )
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) return rec
            rec?.release()
        }
        failure = "no se pudo abrir el micrófono"
        return null
    }

    private fun loop() {
        val rec = openRecorder() ?: run { running = false; return }
        rec.startRecording()

        val buf = ShortArray(BLOCK)
        val hist = FloatArray(HIST_BLOCKS)
        var histN = 0
        var histAt = 0

        var lp = 0f                      // one-pole lowpass state: the kick, not the voice
        var musicOn = false
        var loudRun = 0                  // consecutive blocks over the gate
        var lastMusicMs = 0L
        var lastBeatMs = 0L
        var lastReportMs = 0L

        while (running) {
            val n = rec.read(buf, 0, BLOCK)
            if (n <= 0) continue

            var sum = 0f
            var bassSum = 0f
            for (i in 0 until n) {
                val s = buf[i] / 32768f
                sum += s * s
                lp += 0.05f * (s - lp)
                bassSum += lp * lp
            }
            val bass = bassSum / n
            val bassDb = 20f * log10(sqrt(bass) + 1e-9f)
            val wideDb = 20f * log10(sqrt(sum / n) + 1e-9f)

            val now = System.currentTimeMillis()
            if (bassDb > peakDb) peakDb = bassDb

            if (muted) {
                if (now - lastReportMs >= 100) { lastReportMs = now; onLevel(bassDb, wideDb) }
                continue
            }

            val thr = thresholdDb
            val gate = if (musicOn) thr - HYSTERESIS_DB else thr
            val loud = bassDb > gate

            if (loud) {
                lastMusicMs = now
                loudRun++
                if (!musicOn && loudRun >= MUSIC_ON_BLOCKS) { musicOn = true; onMusic(true) }
            } else {
                loudRun = 0
                if (musicOn && now - lastMusicMs > MUSIC_OFF_MS) {
                    musicOn = false
                    onMusic(false)
                }
            }

            // The running average only counts while there is music. Feeding it silence is how
            // an earlier version poisoned its own reference and then triggered on anything.
            if (musicOn) {
                var avg = 0f
                if (histN > 0) {
                    for (k in 0 until histN) avg += hist[k]
                    avg /= histN
                }
                if (histN >= HIST_BLOCKS / 2 && avg > 0f &&
                    bass > avg * BEAT_FACTOR && now - lastBeatMs > BEAT_GAP_MS
                ) {
                    lastBeatMs = now
                    onBeat()
                }
                hist[histAt] = bass
                histAt = (histAt + 1) % HIST_BLOCKS
                if (histN < HIST_BLOCKS) histN++
            } else if (now - lastMusicMs > HIST_CLEAR_MS) {
                // The window is only forgotten after a real silence. Clearing it on every
                // brief dip under the gate meant the half second of warm-up never completed
                // while the level sat near the threshold, so no beat was ever sent: the robot
                // then stood still on its timeout even though the app said there was music.
                // Measured on the bench, thr=-55 with peaks at -51.9: beats=0 throughout.
                histN = 0
                histAt = 0
            }

            // Ten times a second is plenty for a number a human reads, and it keeps the BLE
            // queue free for beats, which are the only thing here that is time-critical.
            if (now - lastReportMs >= 100) {
                lastReportMs = now
                onLevel(bassDb, wideDb)
            }
        }

        runCatching { rec.stop() }
        rec.release()
    }
}
