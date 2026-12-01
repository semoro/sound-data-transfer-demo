package modem

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Turns symbols into sound. Every carrier lives on an integer bin of the
 * symbol rate, so it completes exactly its bin number of cycles per symbol:
 * each symbol starts at phase zero and
 * ends at phase zero — symbols concatenate without phase jumps, and each
 * symbol can be synthesized independently.
 */
object Signal {

    fun symbolLength(sampleRate: Int): Int =
        (Carriers.SYMBOL_SECONDS * sampleRate).roundToInt()

    /** One symbol as samples in [-1..1]. */
    fun synthesizeSymbol(mask: Int, sampleRate: Int): DoubleArray {
        val n = symbolLength(sampleRate)
        val ramp = (Carriers.RAMP_SECONDS * sampleRate).roundToInt().coerceAtMost(n / 4)
        val omegas = DoubleArray(Carriers.COUNT)
        for (k in 1..Carriers.COUNT) {
            omegas[k - 1] = Carriers.angularFreq(k, sampleRate)
        }
        val out = DoubleArray(n)
        for (j in 0 until n) {
            var v = 0.0
            for (k in 1..Carriers.COUNT) {
                if (mask and (1 shl (k - 1)) != 0) {
                    v += sin(omegas[k - 1] * j)
                }
            }
            val envelope = when {
                j < ramp -> 0.5 * (1.0 - cos(PI * j / ramp))
                j >= n - ramp -> 0.5 * (1.0 - cos(PI * (n - j) / ramp))
                else -> 1.0
            }
            out[j] = v * Carriers.CARRIER_AMPLITUDE * envelope
        }
        return out
    }

    /** A whole frame as continuous samples in [-1..1]. */
    fun synthesizeFrame(symbols: List<Int>, sampleRate: Int): DoubleArray {
        val n = symbolLength(sampleRate)
        val out = DoubleArray(symbols.size * n)
        var at = 0
        for (sym in symbols) {
            val chunk = synthesizeSymbol(sym, sampleRate)
            chunk.copyInto(out, at)
            at += n
        }
        return out
    }
}
