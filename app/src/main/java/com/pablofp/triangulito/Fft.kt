package com.pablofp.triangulito

/**
 * Iterative radix-2 FFT, in place.
 *
 * Here because the onset signal has to come from the spectrum. The previous version filtered
 * the samples with a single-pole lowpass and measured the energy that came out, which is why
 * real music never worked: one pole is 6 dB an octave, so the "bass" it produced still had
 * voice and guitar in it, and the hi-hat and snare - the clearest markers of the beat in most
 * music - were thrown away entirely. Band energy also barely moves when a kick lands under a
 * bass line, while the spectrum moves a lot.
 *
 * Tables are precomputed and the arrays are reused, so a frame costs nothing worth worrying
 * about on a phone: 1024 points is some ten thousand operations, eighty-six times a second.
 */
class Fft(private val n: Int) {

    private val levels: Int
    private val cosTable = FloatArray(n / 2)
    private val sinTable = FloatArray(n / 2)

    init {
        require(n > 1 && (n and (n - 1)) == 0) { "el tamaño tiene que ser potencia de 2" }
        levels = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n / 2) {
            val angle = 2.0 * Math.PI * i / n
            cosTable[i] = Math.cos(angle).toFloat()
            sinTable[i] = Math.sin(angle).toFloat()
        }
    }

    /** Transforms `re`/`im` in place. Both must be of length n. */
    fun transform(re: FloatArray, im: FloatArray) {
        for (i in 0 until n) {
            val j = Integer.reverse(i) ushr (32 - levels)
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }

        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var i = 0
            while (i < n) {
                var j = i
                var k = 0
                while (j < i + half) {
                    val l = j + half
                    val tre = re[l] * cosTable[k] + im[l] * sinTable[k]
                    val tim = -re[l] * sinTable[k] + im[l] * cosTable[k]
                    re[l] = re[j] - tre
                    im[l] = im[j] - tim
                    re[j] += tre
                    im[j] += tim
                    j++
                    k += step
                }
                i += size
            }
            if (size == n) break
            size *= 2
        }
    }
}
