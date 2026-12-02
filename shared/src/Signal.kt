package modem

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Turns FSK slots into sound. Every carrier lives on an integer bin of the
 * slot rate, so it completes exactly its bin number of cycles per slot:
 * each slot starts at phase zero and ends at phase zero — slots concatenate
 * without phase jumps, and each slot can be synthesized independently.
 *
 * A slot sounds the clock pair (carrier A for the first half, carrier B for
 * the second — both even bins, so the switch happens at a phase-zero
 * crossing, click-free, and marks the slot boundary for the receiver) plus
 * exactly one more tone: the FSK alphabet tone whose index is the nibble
 * being sent. [Frames.START_SLOT] sounds the start carrier instead,
 * [Frames.EMPTY_SLOT] sounds none.
 */
object Signal {

    fun slotLength(sampleRate: Int): Int =
        (Carriers.SLOT_SECONDS * sampleRate).roundToInt()

    /** One FSK slot as samples in [-1..1]. */
    fun synthesizeSlot(slot: Int, sampleRate: Int): DoubleArray {
        val n = slotLength(sampleRate)
        val half = n / 2
        val ramp = (Carriers.RAMP_SECONDS * sampleRate).roundToInt().coerceAtMost(n / 4)
        val omegas = DoubleArray(Carriers.COUNT)
        for (k in 1..Carriers.COUNT) {
            omegas[k - 1] = Carriers.angularFreq(k, sampleRate)
        }
        // the one steady tone this slot carries, if any
        val steadyK = when {
            slot in 0..15 -> Carriers.DATA_KS.first + slot
            slot == Frames.START_SLOT -> Carriers.START_K
            else -> 0 // clock-only lead-in / tail
        }
        val out = DoubleArray(n)
        for (j in 0 until n) {
            val steady = if (steadyK > 0) {
                Carriers.DATA_AMPLITUDE * sin(omegas[steadyK - 1] * j)
            } else {
                0.0
            }
            val clock = if (j < half) {
                Carriers.CLOCK_AMPLITUDE * sin(omegas[Carriers.CLOCK_A_K - 1] * j)
            } else {
                Carriers.CLOCK_AMPLITUDE * sin(omegas[Carriers.CLOCK_B_K - 1] * j)
            }
            val envelope = when {
                j < ramp -> 0.5 * (1.0 - cos(PI * j / ramp))
                j >= n - ramp -> 0.5 * (1.0 - cos(PI * (n - j) / ramp))
                else -> 1.0
            }
            out[j] = (steady + clock) * envelope
        }
        return out
    }

    /** A whole frame as continuous samples in [-1..1]. */
    fun synthesizeFrame(slots: List<Int>, sampleRate: Int): DoubleArray {
        val n = slotLength(sampleRate)
        val out = DoubleArray(slots.size * n)
        var at = 0
        for (slot in slots) {
            val chunk = synthesizeSlot(slot, sampleRate)
            chunk.copyInto(out, at)
            at += n
        }
        return out
    }
}
