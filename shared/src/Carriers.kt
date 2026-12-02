package modem

import kotlin.math.PI

/**
 * The idea: 16-FSK. A *serial* alphabet of sixteen tones; each 120 ms slot
 * sounds exactly one of them — **the tone is the nibble** (the histogram bar
 * that lights up literally shows the 4-bit value being sent). Decisions are
 * argmax over the alphabet, not energy-vs-threshold: the receiver compares
 * the tones with *each other*, so noise, tilt and volume move all bars
 * together and the comparison survives them. Classic modem reasoning —
 * M-FSK trades speed for the sturdiest decision there is.
 *
 * The clock channel still ticks: two carriers alternate every half-slot
 * (Manchester-style), a guaranteed transition at every slot boundary, and
 * the receiver re-derives alignment from each tick. Both clock bins are
 * even, so each clock tone starts and ends its half at a phase-zero
 * crossing — the switch is click-free.
 *
 * Because only 2–3 tones ever sound at once (one clock + one data/start),
 * each can be loud: data tones at 0.35, clock at 0.20 — ~13 dB more energy
 * per decision than the old parallel scheme could afford. Intermodulation
 * only needs to be checked for clock×data pairs (the checker for this set
 * verifies a±b, 2a, 3a, 2a−b, 3a−b … stay off every bin), not the full Sidon
 * machinery the parallel version needed.
 *
 * Every carrier is an integer bin of the slot rate (f = m/T), so each
 * completes whole cycles per slot: mutual orthogonality over any one-slot
 * window without a shared clock, and slots concatenate phase-continuously.
 *
 * ```
 * k        frequency    role
 * 1        1433 Hz      clock A — first half of every slot
 * 2        1683 Hz      clock B — second half of every slot
 * 3        1867 Hz      start — one whole slot: "a frame begins here"
 * 4..19    1917..2775   FSK alphabet, tone index = nibble value 0..15
 * ```
 */
object Carriers {
    const val SLOT_SECONDS = 0.12

    /** One bin is 1/T wide — the slot rate in Hz, and the grid that keeps carriers orthogonal. */
    val BIN_HZ = 1.0 / SLOT_SECONDS

    const val CLOCK_A_K = 1
    const val CLOCK_B_K = 2
    const val START_K = 3
    val DATA_KS = 4..19           // FSK alphabet, tone index = k - 4 = nibble 0..15
    const val COUNT = 19           // k = 1 .. 19

    /** Bins, index k-1: clock A, clock B, start, then the 16 FSK tones. */
    val BINS = intArrayOf(
        172, 202, 224,
        230, 236, 244, 250, 254, 261, 267, 279, 287, 294, 299, 305, 310, 318, 325, 333,
    )

    /** Data/start tones — only 2-3 sound at once, so they can be loud. */
    const val DATA_AMPLITUDE = 0.35
    const val CLOCK_AMPLITUDE = 0.20
    const val RAMP_SECONDS = 0.004    // cosine edge per slot, against clicks

    fun freq(k: Int): Double = BINS[k - 1] * BIN_HZ
    fun angularFreq(k: Int, sampleRate: Int): Double = 2.0 * PI * freq(k) / sampleRate

    /** Role label shown under the histogram bar for carrier `k` — the nibble value for data tones. */
    fun label(k: Int): String = when (k) {
        CLOCK_A_K, CLOCK_B_K -> "clk"
        START_K -> "start"
        else -> ((k - DATA_KS.first).toString(16)).uppercase()
    }

    /** Frequency label shown under the histogram bar for carrier `k`. */
    fun freqLabel(k: Int): String = freq(k).toInt().toString()
}
