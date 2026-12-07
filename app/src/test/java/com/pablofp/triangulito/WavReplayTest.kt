package com.pablofp.triangulito

import org.junit.Test
import java.io.File

/**
 * Replays real recordings from the phone through the real chain.
 *
 * Not an assertion test: a bench. Drop a .wav from the app's "Grabar 25 s" button into
 * `grabaciones/` and this prints, second by second, what the detector was given and what it
 * concluded - level, whether it called it music, the tempo and the confidence behind it.
 *
 * It exists because of a pattern worth naming. Every constant in [Detector] and
 * [TempoTracker] has been tuned against audio I synthesised, which is to say against my own
 * idea of what music looks like, and the robot's command log can show what the detector
 * decided but never what it was handed. Between those two blind spots, several rounds of
 * tuning were hypotheses dressed as measurements. With the audio on disk the signal stops
 * being a hypothesis.
 *
 * With no recordings present it says so and passes, so it costs nothing in the normal suite.
 */
class WavReplayTest {

    /** Mono or stereo, 16-bit PCM: returns mono samples and the rate. */
    private fun readWav(file: File): Pair<ShortArray, Int> {
        val b = file.readBytes()
        fun le16(at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
        fun le32(at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

        // Walk the chunks rather than assuming the canonical 44-byte header: plenty of
        // writers slip a LIST or fact chunk in before the data.
        var at = 12
        var channels = 1
        var rate = 44100
        var bits = 16
        var dataAt = -1
        var dataLen = 0
        while (at + 8 <= b.size) {
            val id = String(b, at, 4, Charsets.US_ASCII)
            val size = le32(at + 4)
            when (id) {
                "fmt " -> {
                    channels = le16(at + 10)
                    rate = le32(at + 12)
                    bits = le16(at + 22)
                }
                "data" -> { dataAt = at + 8; dataLen = size }
            }
            at += 8 + size + (size and 1)
            if (dataAt >= 0) break
        }
        require(dataAt >= 0) { "${file.name}: no encontré el chunk data" }
        require(bits == 16) { "${file.name}: son $bits bits, esperaba 16" }

        val frames = minOf(dataLen, b.size - dataAt) / 2 / channels
        val out = ShortArray(frames)
        for (i in 0 until frames) {
            // Stereo collapses to the left channel; the phone records mono anyway.
            out[i] = le16(dataAt + (i * channels) * 2).toShort()
        }
        return out to rate
    }

    /**
     * Gradle runs unit tests with the MODULE directory as the working directory - `app/`,
     * not the root - so a bare relative path looks in the wrong place and finds nothing.
     * That is the failure this project has a rule about: a search that comes up empty has to
     * be distinguishable from a search that looked in the wrong place, because the two look
     * identical and the second one makes you conclude something does not exist.
     *
     * So: try both, and say out loud where it looked.
     */
    private fun recordingsDir(): File {
        val candidates = listOf(File("grabaciones"), File("../grabaciones"))
        for (d in candidates) if (d.isDirectory) return d
        return candidates.last()
    }

    private fun recordings(): List<File> {
        val dir = recordingsDir()
        return (dir.listFiles { f: File -> f.extension.lowercase() == "wav" } ?: emptyArray())
            .sortedBy { it.name }
    }

    @Test
    fun `replay de las grabaciones que haya`() {
        val files = recordings()
        if (files.isEmpty()) {
            println(
                "No hay .wav en ${recordingsDir().absolutePath} . " +
                    "Poné ahí uno del botón «Grabar 25 s» y volvé a correr esto."
            )
            return
        }
        println("Leyendo de ${recordingsDir().absolutePath}")

        for (file in files) {
            val (audio, rate) = readWav(file)
            println("\n=== ${file.name}  ${"%.1f".format(audio.size / rate.toFloat())} s " +
                "a $rate Hz ===")

            // The threshold the phone would have used is not in the file, so sweep the ones
            // that matter: a wrong threshold is itself one of the likely answers.
            for (threshold in floatArrayOf(-65f, -55f, -45f, -35f)) {
                val spectral = Spectral(rate)
                val det = Detector(thresholdDb = threshold)
                det.frameMs = spectral.frameMs

                var frames = 0
                var musicFrames = 0
                var beats = 0
                val tempos = mutableListOf<Pair<Long, Float>>()
                var peak = -200f
                var firstMusicMs: Long? = null

                for (s in audio) {
                    if (!spectral.pushSample(s)) continue
                    frames++
                    val nowMs = (frames * spectral.frameMs).toLong()
                    val bass = spectral.takeBass()
                    val flux = spectral.computeFlux()
                    for (e in det.push(bass, flux, nowMs)) when (e) {
                        is Detector.Event.Tempo -> tempos += nowMs to e.bpm
                        Detector.Event.Beat -> beats++
                        Detector.Event.MusicStarted ->
                            if (firstMusicMs == null) firstMusicMs = nowMs
                        else -> {}
                    }
                    if (det.musicOn) musicFrames++
                    if (det.lastDb > peak) peak = det.lastDb
                }

                val span = (frames * spectral.frameMs / 1000f).coerceAtLeast(0.001f)
                println(
                    "umbral %.0f dB | pico graves %.0f | música %.0f%% del tiempo | arranca %s | golpes %d"
                        .format(
                            threshold, peak, 100f * musicFrames / frames,
                            firstMusicMs?.let { "%.1f s".format(it / 1000f) } ?: "nunca",
                            beats
                        )
                )
                if (tempos.isEmpty()) {
                    println("    tempo: nunca reportó nada")
                } else {
                    val values = tempos.map { it.second }
                    println(
                        "    tempo: %d avisos, primero a los %.1f s, rango %.0f a %.0f, último %.0f"
                            .format(
                                tempos.size, tempos.first().first / 1000f,
                                values.min(), values.max(), values.last()
                            )
                    )
                    println("    " + tempos.joinToString(" ") {
                        "%.0fs:%.0f".format(it.first / 1000f, it.second)
                    })
                }
                // Keep the sweep readable: one blank line between thresholds.
                if (span > 0) println()
            }
        }
    }
}
