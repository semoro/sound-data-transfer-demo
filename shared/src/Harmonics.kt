package modem

import kotlin.math.PI

/**
 * The idea: every carrier in this modem is a *harmonic* of one fundamental
 * frequency `f0`. Each harmonic has a fixed role, so the spectrum itself is
 * the protocol:
 *
 * ```
 * k  frequency  role
 * 1   500 Hz    clock     — always on during a frame; the receiver's only timing source
 * 2  1000 Hz    start     — on for exactly one symbol: "a frame begins here"
 * 3  1500 Hz   data bit 7 ┐
 * ...                     │ one byte per symbol, one bit per harmonic,
 * 10 5000 Hz   data bit 0 ┘ on = 1, off = 0
 * ```
 *
 * The symbol duration `T` is chosen so every harmonic completes an integer
 * number of cycles inside it (f0·T = 60), which makes the harmonics mutually
 * orthogonal over any T-length window — no shared clock needed for that.
 */
object Harmonics {
    const val F0_HZ = 500.0
    const val SYMBOL_SECONDS = 0.12      // f0·T = 60 full cycles per symbol
    const val CARRIER_AMPLITUDE = 0.07   // per-carrier peak, [-1..1] scale
    const val RAMP_SECONDS = 0.004       // cosine edge per symbol, against clicks

    const val PILOT_K = 1
    const val START_K = 2
    val DATA_KS = 3..10                  // bit 7 .. bit 0 (IntRange cannot be const)
    const val COUNT = 10                 // k = 1 .. 10

    fun freq(k: Int): Double = k * F0_HZ
    fun angularFreq(k: Int, sampleRate: Int): Double = 2.0 * PI * freq(k) / sampleRate

    /** Role label shown under the histogram bar for harmonic `k`. */
    fun label(k: Int): String = when (k) {
        PILOT_K -> "clk"
        START_K -> "start"
        else -> "b" + (Harmonics.COUNT - k)
    }

    /** Frequency label shown under the histogram bar for harmonic `k`. */
    fun freqLabel(k: Int): String = when (val f = freq(k).toInt()) {
        500 -> "500"
        1000 -> "1k"
        else -> (f / 1000.0).let { if (it == it.toInt().toDouble()) "${it.toInt()}k" else "${it}k" }
    }
}
