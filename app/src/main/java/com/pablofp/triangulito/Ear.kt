package com.pablofp.triangulito

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The microphone, and nothing else.
 *
 * All the deciding lives in [Detector], which has no Android in it and is covered by
 * DetectorTest. What is left here is opening the right audio source and handing blocks over -
 * the part that genuinely needs a phone, kept as small as possible so that almost nothing has
 * to be debugged by standing next to a robot with a speaker.
 *
 * Automatic gain control and noise suppression are avoided on purpose: both flatten exactly
 * the peaks a beat is made of.
 */
class Ear(
    private val onBeat: () -> Unit,
    private val onTempo: (Float) -> Unit,
    private val onMusic: (Boolean) -> Unit,
    private val onLevel: (bassDb: Float, wideDb: Float) -> Unit,
) {

    companion object {
        private const val SAMPLE_RATE = 44100
        private const val BLOCK = 1024          // about 23 ms
    }

    val detector = Detector()

    var thresholdDb: Float
        get() = detector.thresholdDb
        set(v) { detector.thresholdDb = v }

    @Volatile
    var peakDb: Float = -120f
        private set

    /** The analysis frame step actually in use, for whoever wants to check it. */
    @Volatile
    var blockMs: Float = 0f
        private set

    /**
     * Keep measuring but stop acting. Used while the robot's own noise is being measured: it
     * has to be dancing for that, and a beat sent during the measurement would be a beat
     * triggered by the very thing being measured.
     */
    @Volatile
    var muted: Boolean = false

    /** Last error, in Spanish, for the screen. Null when the microphone opened fine. */
    @Volatile
    var failure: String? = null
        private set

    private var thread: Thread? = null

    @Volatile
    private var running = false

    fun start() {
        if (running) return
        running = true
        failure = null
        peakDb = -120f
        detector.reset()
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
        // UNPROCESSED applies no gain control and no noise suppression. Not every phone offers
        // it, so VOICE_RECOGNITION is the fallback: the next least processed standard source.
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
        val rate = rec.sampleRate.let { if (it > 0) it else SAMPLE_RATE }
        val spectral = Spectral(rate)
        detector.frameMs = spectral.frameMs
        blockMs = spectral.frameMs
        rec.startRecording()

        val buf = ShortArray(BLOCK)
        var lastReportMs = 0L
        var lastWideDb = -120f

        while (running) {
            val n = rec.read(buf, 0, BLOCK)
            if (n <= 0) continue

            // The whole-spectrum level, only for the number on screen.
            var sum = 0f
            for (i in 0 until n) { val v = buf[i] / 32768f; sum += v * v }
            lastWideDb = 20f * log10(sqrt(sum / n) + 1e-9f)

            // Frames come out every hop samples, at a rate this code controls - not whenever
            // read() happens to return. Assuming otherwise is what made every tempo wrong.
            for (i in 0 until n) {
                if (!spectral.pushSample(buf[i])) continue

                val bass = spectral.takeBass()
                val flux = spectral.computeFlux()
                val now = System.currentTimeMillis()

                val bassDb = Detector.toDb(bass)
                if (bassDb > peakDb) peakDb = bassDb

                if (!muted) {
                    for (event in detector.push(bass, flux, now)) when (event) {
                        Detector.Event.Beat -> onBeat()
                        Detector.Event.MusicStarted -> onMusic(true)
                        Detector.Event.MusicStopped -> onMusic(false)
                        is Detector.Event.Tempo -> onTempo(event.bpm)
                    }
                }

                // Ten times a second is plenty for a number a person reads, and it leaves the
                // BLE queue free for beats, the only thing here that is time-critical.
                if (now - lastReportMs >= 100) {
                    lastReportMs = now
                    onLevel(bassDb, lastWideDb)
                }
            }
        }

        runCatching { rec.stop() }
        rec.release()
    }
}
