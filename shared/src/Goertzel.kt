package modem

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Goertzel's algorithm: the magnitude of a single frequency inside a window,
 * in one pass over the samples. One filter per harmonic — that is the whole
 * receiver: we never look at the full spectrum, only at the ten frequencies
 * the protocol lives on.
 */
object Goertzel {

    fun magnitude(
        samples: DoubleArray,
        offset: Int,
        length: Int,
        freq: Double,
        sampleRate: Int,
    ): Double {
        val bin = (length * freq / sampleRate).roundToInt().coerceAtLeast(1)
        val w = 2.0 * PI * bin / length
        val coeff = 2.0 * cos(w)
        var s1 = 0.0
        var s2 = 0.0
        for (i in offset until offset + length) {
            val s0 = samples[i] + coeff * s1 - s2
            s2 = s1
            s1 = s0
        }
        val real = s1 - s2 * cos(w)
        val imag = s2 * sin(w)
        return sqrt(real * real + imag * imag)
    }

    fun magnitude(samples: DoubleArray, freq: Double, sampleRate: Int): Double =
        magnitude(samples, 0, samples.size, freq, sampleRate)
}
