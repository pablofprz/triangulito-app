package com.pablofp.triangulito

import java.io.File
import java.io.FileOutputStream

/**
 * Writes mono 16-bit PCM as a .wav file.
 *
 * Why this exists at all: every tuning decision in this project so far has been made against
 * music I synthesised, which is to say against my own idea of what music looks like. That is
 * how a detector ends up tuned to a signal nobody plays - the energy-and-average version
 * passed its own tests happily and failed on anything with a bass line. Thirty seconds of
 * what the phone actually hears, replayed through the real chain on a computer, replaces the
 * whole guessing loop: the signal stops being a hypothesis.
 */
object Wav {

    /** @return the file, so the caller can hand it to a share sheet. */
    fun write(file: File, samples: ShortArray, count: Int, sampleRate: Int): File {
        val dataBytes = count * 2
        FileOutputStream(file).use { out ->
            fun le32(v: Int) = byteArrayOf(
                (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
                ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte()
            )
            fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

            out.write("RIFF".toByteArray())
            out.write(le32(36 + dataBytes))
            out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray())
            out.write(le32(16))
            out.write(le16(1))                      // PCM, uncompressed
            out.write(le16(1))                      // one channel
            out.write(le32(sampleRate))
            out.write(le32(sampleRate * 2))         // bytes per second
            out.write(le16(2))                      // bytes per frame
            out.write(le16(16))                     // bits per sample
            out.write("data".toByteArray())
            out.write(le32(dataBytes))

            // Written in chunks: a single 2.6 MB array of bytes is avoidable.
            val chunk = ByteArray(8192)
            var i = 0
            while (i < count) {
                var at = 0
                while (at < chunk.size - 1 && i < count) {
                    val s = samples[i].toInt()
                    chunk[at] = (s and 0xFF).toByte()
                    chunk[at + 1] = ((s shr 8) and 0xFF).toByte()
                    at += 2
                    i++
                }
                out.write(chunk, 0, at)
            }
        }
        return file
    }
}
