package modem

/**
 * A frame, as a sequence of *symbols*. A symbol is a bitmask over carriers:
 * bit `k-1` set means "carrier k is on during this symbol".
 *
 * ```
 * clock-only ×2   lead-in: the receiver hears the ticking clock before anything else
 * clock+start    start marker
 * clock+len      payload length, one byte
 * clock+byte ×N  the payload itself, one byte per symbol
 * clock+sum      additive checksum of length + payload (mod 256)
 * clock-only ×1  tail
 * ```
 *
 * The clock channel ticks for the whole frame — carrier A in the first
 * half of every symbol, carrier B in the second — and the moment it
 * disappears, the frame is over. Everything else — start, data, checksum —
 * rides on its own distinct carrier.
 */
object Frames {
    /** Both clock bits: a symbol mask carrying the clock ticks through both halves. */
    const val CLOCK = (1 shl (Carriers.CLOCK_A_K - 1)) or (1 shl (Carriers.CLOCK_B_K - 1))
    const val START = 1 shl (Carriers.START_K - 1)

    const val LEAD_IN_SYMBOLS = 2
    const val TAIL_SYMBOLS = 1
    const val MAX_PAYLOAD = 255

    /**
     * Carrier mask carrying the 8 data bits of `byte` (no clock).
     *
     * Bit 0 lands on the *lowest* data carrier, bit 7 on the highest:
     * real channels arrive weaker toward the top of the band, and in text
     * bit 0 is by far the most frequently set — so the strongest carrier
     * carries the busiest bit, and the nearly-unused bit 7 (always 0 in
     * ASCII) rides the weakest carrier.
     */
    fun byteToMask(byte: Int): Int {
        var mask = 0
        for (i in 0..7) {
            val bit = byte ushr (7 - i) and 1
            if (bit == 1) mask = mask or (1 shl (Carriers.DATA_KS.last - i - 1))
        }
        return mask
    }

    /** Inverse of [byteToMask]. */
    fun maskToByte(mask: Int): Int {
        var byte = 0
        for (i in 0..7) {
            val bit = mask ushr (Carriers.DATA_KS.last - i - 1) and 1
            byte = byte or (bit shl (7 - i))
        }
        return byte
    }

    fun checksum(length: Int, payload: ByteArray): Int {
        var sum = length
        for (b in payload) sum += b.toInt() and 0xFF
        return sum and 0xFF
    }

    /** Whole frame as symbols: ticking clock lead-in, start, length, payload, checksum, tail. */
    fun encode(message: ByteArray): List<Int> {
        val payload = if (message.size > MAX_PAYLOAD) message.copyOf(MAX_PAYLOAD) else message
        val symbols = ArrayList<Int>(LEAD_IN_SYMBOLS + 3 + payload.size + TAIL_SYMBOLS)
        repeat(LEAD_IN_SYMBOLS) { symbols.add(CLOCK) }
        symbols.add(CLOCK or START)
        symbols.add(CLOCK or byteToMask(payload.size))
        for (b in payload) symbols.add(CLOCK or byteToMask(b.toInt() and 0xFF))
        symbols.add(CLOCK or byteToMask(checksum(payload.size, payload)))
        repeat(TAIL_SYMBOLS) { symbols.add(CLOCK) }
        return symbols
    }

    fun encode(text: String): List<Int> = encode(Utf8.encode(text))
}
