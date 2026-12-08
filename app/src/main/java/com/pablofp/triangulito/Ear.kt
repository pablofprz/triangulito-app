package com.pablofp.triangulito

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The microphone, and nothing else.
 *
 * All the deciding lives in [Detector], which has no Android in it and is covered by
 * DetectorTest. What is left here is opening the microphone and handing blocks over - the
 * part that genuinely needs a phone, kept as small as possible so that almost nothing has to
 * be debugged by standing next to a robot with a speaker.
 *
 * Automatic gain control, noise suppression and echo cancellation are all switched off on
 * purpose: the first two flatten exactly the peaks a beat is made of, and the third removes
 * the phone's own loudspeaker from its own microphone - which is right for a phone call and
 * wrong here, where that loudspeaker may be the music.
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

    /** 0 strict, 1 permissive. See [Detector.sensitivity]. */
    var sensitivity: Float
        get() = detector.sensitivity
        set(v) { detector.sensitivity = v }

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

    /**
     * Which input actually opened, in Spanish, for the screen.
     *
     * On screen because of a concrete failure: music from the phone's own loudspeaker,
     * picked up by the same phone's microphone, came through as nothing. The likeliest
     * reason is the echo canceller - a phone is built to remove its own output from its own
     * input, which is exactly right for a call and exactly wrong here - and that depends on
     * which source opened. Guessing which one it was is not debugging.
     */
    @Volatile
    var sourceName: String = "-"
        private set

    /** Which of the three processing effects were found attached, and turned off. */
    @Volatile
    var effectsOff: String = ""
        private set

    /** The sample rate the source actually gave, once the loop has started. */
    @Volatile
    var sampleRate: Int = 0
        private set

    /** Last error, in Spanish, for the screen. Null when the source opened fine. */
    @Volatile
    var failure: String? = null
        private set

    private var thread: Thread? = null

    @Volatile
    private var running = false

    // Held so they are not finalised: a finalised effect reverts to enabled.
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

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

    private fun minBuffer(): Int = AudioRecord.getMinBufferSize(
        SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
    )

    @SuppressLint("MissingPermission")
    private fun openMicrophone(minBuf: Int): AudioRecord? {
        // UNPROCESSED applies no gain control and no noise suppression. Not every phone offers
        // it, so VOICE_RECOGNITION is the fallback: the next least processed standard source.
        for ((source, name) in listOf(
            MediaRecorder.AudioSource.UNPROCESSED to "sin procesar",
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "voz",
            MediaRecorder.AudioSource.MIC to "común",
        )) {
            val rec = runCatching {
                AudioRecord(
                    source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, BLOCK * 4)
                )
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                sourceName = name
                disableProcessing(rec.audioSessionId)
                return rec
            }
            rec?.release()
        }
        failure = "no se pudo abrir el micrófono"
        return null
    }

    /**
     * Turn off the echo canceller, the noise suppressor and the gain control on this
     * recording session.
     *
     * Asking for the UNPROCESSED source is supposed to make this unnecessary, and on many
     * phones it does. But the effects are attached per session and a device is free to bring
     * them along anyway - and the acoustic echo canceller is the one that matters here, since
     * its entire job is to remove the phone's own loudspeaker from the phone's own
     * microphone. That is correct behaviour for a phone call and the exact opposite of what
     * this needs: here the phone's loudspeaker IS the music.
     *
     * The three objects have to be kept alive, not garbage collected, or the effect comes
     * back on when they are finalised.
     */
    private fun disableProcessing(sessionId: Int) {
        val off = mutableListOf<String>()
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                aec = AcousticEchoCanceler.create(sessionId)?.also {
                    if (it.enabled) off += "eco"
                    it.enabled = false
                }
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                ns = NoiseSuppressor.create(sessionId)?.also {
                    if (it.enabled) off += "ruido"
                    it.enabled = false
                }
            }
        }
        runCatching {
            if (AutomaticGainControl.isAvailable()) {
                agc = AutomaticGainControl.create(sessionId)?.also {
                    if (it.enabled) off += "ganancia"
                    it.enabled = false
                }
            }
        }
        effectsOff = off.joinToString("+")
    }

    private fun releaseProcessing() {
        runCatching { aec?.release() }; aec = null
        runCatching { ns?.release() }; ns = null
        runCatching { agc?.release() }; agc = null
    }

    private fun loop() {
        val minBuf = minBuffer()
        if (minBuf <= 0) {
            failure = "el audio no acepta 44100 Hz"
            running = false
            return
        }
        val rec = openMicrophone(minBuf) ?: run { running = false; return }

        val rate = rec.sampleRate.let { if (it > 0) it else SAMPLE_RATE }
        sampleRate = rate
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
        releaseProcessing()
    }
}
