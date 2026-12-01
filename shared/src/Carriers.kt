package modem

import kotlin.math.PI

/**
 * The idea: every carrier sits on an integer multiple of the *symbol rate*
 * (a "bin": f = m/T), so each one completes whole cycles inside a symbol —
 * that is what keeps carriers mutually orthogonal over any one-symbol
 * window, with no shared clock.
 *
 * The clock channel *ticks*. Two carriers alternate every half-symbol:
 * carrier 1 during the first half, carrier 2 during the second — a
 * Manchester-style pilot with a guaranteed transition at every symbol
 * boundary. The receiver re-derives the symbol boundary from each tick, so
 * alignment never drifts and even survives dropped audio mid-frame. Both
 * clock bins are even, so each clock tone starts and ends its half at a
 * phase-zero crossing: the switch itself is click-free.
 *
 * The carriers are deliberately **not harmonics of each other**. Real audio
 * paths are not linear — laptop speaker DSP, mic preamps — and a nonlinear
 * channel multiplies tones together. On a harmonic ladder (500, 1000,
 * 1500 …) every pairwise sum and difference is another rung: the carriers
 * feed each other's ghosts, and the ghosts land *on* data bits. So these
 * bins form a [Sidon set] (all pairwise sums distinct, no three in
 * arithmetic progression): no low-order intermod product — m_i+m_j,
 * m_i−m_j, 2m_i, 2m_i−m_j, m_i+m_j−m_k, 3m_i — ever lands on a carrier.
 * Products that land *between* carriers don't matter: the receiver only
 * measures the bins the protocol lives on, and a tone one bin away reads
 * as zero.
 *
 * ```
 * k    frequency   role
 * 1    1500 Hz     clock A — first half of every symbol
 * 2    1867 Hz     clock B — second half of every symbol
 * 3    2133 Hz     start — on for exactly one symbol: "a frame begins here"
 * 4    2383 Hz     data bit 7 ┐
 * ...                           │ one byte per symbol, one bit per carrier,
 * 11   4592 Hz     data bit 0 ┘ on = 1, off = 0
 * ```
 *
 * [Sidon set]: https://en.wikipedia.org/wiki/Sidon_sequence
 */
object Carriers {
    const val SYMBOL_SECONDS = 0.12

    /** One bin is 1/T wide — the symbol rate in Hz, and the grid that keeps carriers orthogonal. */
    val BIN_HZ = 1.0 / SYMBOL_SECONDS

    const val CLOCK_A_K = 1
    const val CLOCK_B_K = 2
    const val START_K = 3
    val DATA_KS = 4..11           // bit 7 .. bit 0
    const val COUNT = 11           // k = 1 .. 11

    /** Sidon-set bins, index k-1 (clock A, clock B, start, then data b7..b0). */
    val BINS = intArrayOf(180, 224, 256, 286, 314, 377, 412, 441, 478, 509, 551)

    const val CARRIER_AMPLITUDE = 0.07   // per-carrier peak, [-1..1] scale
    const val RAMP_SECONDS = 0.004       // cosine edge per symbol, against clicks

    fun freq(k: Int): Double = BINS[k - 1] * BIN_HZ
    fun angularFreq(k: Int, sampleRate: Int): Double = 2.0 * PI * freq(k) / sampleRate

    /** Role label shown under the histogram bar for carrier `k`. */
    fun label(k: Int): String = when (k) {
        CLOCK_A_K, CLOCK_B_K -> "clk"
        START_K -> "start"
        else -> "b" + (COUNT - k)
    }

    /** Frequency label shown under the histogram bar for carrier `k`. */
    fun freqLabel(k: Int): String = freq(k).toInt().toString()
}
