package modem

/**
 * A frame, as a sequence of *slots*. A slot is one element of the FSK
 * alphabet:
 *
 * ```
 * [EMPTY, EMPTY,      clock-only lead-in: the receiver hears the ticking clock first
 *  START,             clock + the start carrier, one whole slot
 *  len hi, len lo,    the payload length, one nibble per slot
 *  b0 hi, b0 lo, ...  the payload, one nibble per slot
 *  sum hi, sum lo,    additive checksum of length + payload (mod 256)
 *  EMPTY]             clock-only tail
 * ```
 *
 * Data slot values are 0..15 — **the tone index is the nibble value**.
 * The clock channel ticks through the whole frame; the moment it goes
 * silent, the frame is over.
 */
object Frames {
    /** Clock only — the lead-in and tail slots. */
    const val EMPTY_SLOT = -1

    /** Clock + the start carrier, for exactly one slot. */
    const val START_SLOT = 16

    const val LEAD_IN_SLOTS = 2
    const val TAIL_SLOTS = 1
    const val MAX_PAYLOAD = 255

    fun checksum(length: Int, payload: ByteArray): Int {
        var sum = length
        for (b in payload) sum += b.toInt() and 0xFF
        return sum and 0xFF
    }

    fun nibbles(byte: Int): IntArray = intArrayOf(byte ushr 4 and 0xF, byte and 0xF)

    /** Whole frame as FSK slots. */
    fun encode(message: ByteArray): List<Int> {
        val payload = if (message.size > MAX_PAYLOAD) message.copyOf(MAX_PAYLOAD) else message
        val slots = ArrayList<Int>(LEAD_IN_SLOTS + 3 + payload.size * 2 + TAIL_SLOTS)
        repeat(LEAD_IN_SLOTS) { slots.add(EMPTY_SLOT) }
        slots.add(START_SLOT)
        for (n in nibbles(payload.size)) slots.add(n)
        for (b in payload) {
            for (n in nibbles(b.toInt() and 0xFF)) slots.add(n)
        }
        for (n in nibbles(checksum(payload.size, payload))) slots.add(n)
        repeat(TAIL_SLOTS) { slots.add(EMPTY_SLOT) }
        return slots
    }

    fun encode(text: String): List<Int> = encode(Utf8.encode(text))
}
