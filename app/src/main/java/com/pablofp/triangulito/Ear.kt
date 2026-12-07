package com.pablofp.triangulito

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.os.Build
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Where the audio comes from, and nothing else.
 *
 * All the deciding lives in [Detector], which has no Android in it and is covered by
 * DetectorTest. What is left here is opening the right audio source and handing blocks over -
 * the part that genuinely needs a phone, kept as small as possible so that almost nothing has
 * to be debugged by standing next to a robot with a speaker.
 *
 * Two sources, same chain downstream:
 *
 * - **The microphone.** Automatic gain control and noise suppression are avoided on purpose:
 *   both flatten exactly the peaks a beat is made of.
 * - **Whatever the phone is playing**, via playback capture. This is a different kind of
 *   signal, not just a cleaner one: no room, no distance, no servos, and no ego noise at all,
 *   because the robot never gets into it. Android 10 and up, and the app being listened to
 *   has to permit capture - see [openPlaybackCapture].
 */
class Ear(
    private val onBeat: () -> Unit,
    private val onTempo: (Float) -> Unit,
    private val onMusic: (Boolean) -> Unit,
    private val onLevel: (bassDb: Float, wideDb: Float) -> Unit,
    /** Non-null to listen to the phone's own playback instead of the microphone. */
    private val projection: MediaProjection? = null,
) {

    companion object {
        private const val SAMPLE_RATE = 44100
        private const val BLOCK = 1024          // about 23 ms

        /**
         * How long a run of mathematically perfect zeros has to last before it is reported as
         * a blocked app rather than as silence.
         *
         * A microphone cannot produce this: even a soundproof room gives dither and thermal
         * noise in the bottom bit. Playback capture of an app that forbids being captured
         * gives exactly zero, forever, with no error anywhere - the AudioRecord opens, reads
         * succeed, and every sample is 0. Without this check that is indistinguishable from a
         * quiet room, which is the exact shape of bug this project has lost whole sessions to.
         */
        private const val DEAD_SILENCE_MS = 5000
    }

    val detector = Detector()

    var thresholdDb: Float
        get() = detector.thresholdDb
        set(v) { detector.thresholdDb = v }

    /** 0 strict, 1 permissive. See [Detector.sensitivity]. */
    var sensitivity: Float
        get() = detector.sensitivity
        set(v) { detector.sensitivity = v }

    /** True when this ear is listening to the phone's playback rather than to the room. */
    val internal: Boolean get() = projection != null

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

    /** Seconds still to be captured, 0 when not recording. For the screen. */
    @Volatile
    var recordingLeft: Int = 0
        private set

    // Written by whoever calls record(), read by the ear thread: volatile, and recordAt is
    // set before the buffer is published so the ear sees a consistent pair.
    @Volatile
    private var recordBuf: ShortArray? = null
    private var recordAt = 0

    @Volatile
    private var onRecorded: ((ShortArray, Int, Int) -> Unit)? = null

    /**
     * Capture the next [seconds] of raw audio and hand it over.
     *
     * Deliberately the untouched samples, not the frames the detector sees: if the problem
     * turns out to be in the front end - the window, the hop, which band the flux is summed
     * over - a recording of the detector's input could not show it. From the audio, every
     * other signal in the chain can be regenerated exactly.
     */
    fun record(seconds: Int, onDone: (ShortArray, Int, Int) -> Unit) {
        if (recordBuf != null) return
        val rate = if (sampleRate > 0) sampleRate else 44100
        onRecorded = onDone
        recordAt = 0
        recordingLeft = seconds
        recordBuf = ShortArray(rate * seconds)
    }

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

    /**
     * Open a tap on the phone's own audio output.
     *
     * The limit worth knowing before blaming the code: an app chooses whether it may be
     * captured. Anything targeting Android 10 or later is capturable by default, but a player
     * can set its policy to forbid it, and several of the big music apps do; anything
     * DRM-protected always forbids it. A forbidden app is not an error - the capture simply
     * delivers silence, which is why [DEAD_SILENCE_MS] exists.
     *
     * Only media and game audio is matched. Notifications and the call stream are left out:
     * a WhatsApp ping is not a beat.
     */
    @SuppressLint("MissingPermission")
    private fun openPlaybackCapture(p: MediaProjection, minBuf: Int): AudioRecord? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            failure = "capturar el audio del celular necesita Android 10 o más nuevo"
            return null
        }
        val rec = runCatching {
            val config = AudioPlaybackCaptureConfiguration.Builder(p)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            AudioRecord.Builder()
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, BLOCK * 4))
                .setAudioPlaybackCaptureConfig(config)
                .build()
        }.getOrNull()
        if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) return rec
        rec?.release()
        failure = "el celular no dejó capturar su audio"
        return null
    }

    private fun loop() {
        val minBuf = minBuffer()
        if (minBuf <= 0) {
            failure = "el audio no acepta 44100 Hz"
            running = false
            return
        }
        // No falling back from one source to the other. If playback capture was asked for
        // and did not open, saying so beats quietly listening to the room instead and
        // leaving someone to wonder why the robot hears the people talking.
        if (projection != null) sourceName = "celular"
        val rec = (if (projection != null) openPlaybackCapture(projection, minBuf)
                   else openMicrophone(minBuf))
            ?: run { running = false; return }

        val rate = rec.sampleRate.let { if (it > 0) it else SAMPLE_RATE }
        sampleRate = rate
        val spectral = Spectral(rate)
        detector.frameMs = spectral.frameMs
        blockMs = spectral.frameMs
        rec.startRecording()

        val buf = ShortArray(BLOCK)
        var lastReportMs = 0L
        var lastWideDb = -120f
        var deadSamples = 0
        val deadLimit = DEAD_SILENCE_MS * rate / 1000

        while (running) {
            val n = rec.read(buf, 0, BLOCK)
            if (n <= 0) continue

            // Hand the raw samples to the recorder, if one is running.
            recordBuf?.let { dest ->
                val room = minOf(n, dest.size - recordAt)
                if (room > 0) {
                    System.arraycopy(buf, 0, dest, recordAt, room)
                    recordAt += room
                }
                recordingLeft = ((dest.size - recordAt) / rate.toFloat()).toInt() + 1
                if (recordAt >= dest.size) {
                    recordBuf = null
                    recordingLeft = 0
                    val done = onRecorded
                    onRecorded = null
                    // On the ear thread, which is fine: writing a few megabytes takes much
                    // less than the buffer AudioRecord is holding behind us.
                    runCatching { done?.invoke(dest, recordAt, rate) }
                }
            }

            // The whole-spectrum level, only for the number on screen.
            var sum = 0f
            var nonZero = false
            for (i in 0 until n) {
                val v = buf[i] / 32768f
                sum += v * v
                if (buf[i].toInt() != 0) nonZero = true
            }
            lastWideDb = 20f * log10(sqrt(sum / n) + 1e-9f)

            // Only meaningful for playback capture; a microphone never stays at exact zero.
            if (internal) {
                if (nonZero) {
                    deadSamples = 0
                    if (failure != null) failure = null
                } else {
                    deadSamples += n
                    if (deadSamples > deadLimit) {
                        failure = "no llega audio: o no hay nada sonando, o la app que suena " +
                            "no permite que se la capture"
                    }
                }
            }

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
