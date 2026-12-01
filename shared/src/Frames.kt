package modem

/**
 * A frame, as a sequence of *symbols*. A symbol is a bitmask over harmonics:
 * bit `k-1` set means "harmonic k is on during this symbol".
 *
 * ```
 * pilot-only ×2   lead-in: the receiver hears the clock before anything else
 * pilot+start    start marker
 * pilot+len      payload length, one byte
 * pilot+byte ×N  the payload itself, one byte per symbol
 * pilot+sum      additive checksum of length + payload (mod 256)
 * pilot-only ×1  tail
 * ```
 *
 * The clock harmonic is on for the whole frame; the moment it disappears,
 * the frame is over. Everything else — start, data, checksum — rides on its
 * own distinct harmonic.
 */
object Frames {
    const val PILOT = 1 shl (Harmonics.PILOT_K - 1)
    const val START = 1 shl (Harmonics.START_K - 1)

    const val LEAD_IN_SYMBOLS = 2
    const val TAIL_SYMBOLS = 1
    const val MAX_PAYLOAD = 255

    /** Harmonic mask carrying the 8 data bits of `byte` (no pilot). */
    fun byteToMask(byte: Int): Int {
        var mask = 0
        for (i in 0..7) {
            val bit = byte ushr (7 - i) and 1
            if (bit == 1) mask = mask or (1 shl (Harmonics.DATA_KS.first + i - 1))
        }
        return mask
    }

    /** Inverse of [byteToMask]. */
    fun maskToByte(mask: Int): Int {
        var byte = 0
        for (i in 0..7) {
            val bit = mask ushr (Harmonics.DATA_KS.first + i - 1) and 1
            byte = byte or (bit shl (7 - i))
        }
        return byte
    }

    fun checksum(length: Int, payload: ByteArray): Int {
        var sum = length
        for (b in payload) sum += b.toInt() and 0xFF
        return sum and 0xFF
    }

    /** Whole frame as symbols: pilot lead-in, start, length, payload, checksum, tail. */
    fun encode(message: ByteArray): List<Int> {
        val payload = if (message.size > MAX_PAYLOAD) message.copyOf(MAX_PAYLOAD) else message
        val symbols = ArrayList<Int>(LEAD_IN_SYMBOLS + 3 + payload.size + TAIL_SYMBOLS)
        repeat(LEAD_IN_SYMBOLS) { symbols.add(PILOT) }
        symbols.add(PILOT or START)
        symbols.add(PILOT or byteToMask(payload.size))
        for (b in payload) symbols.add(PILOT or byteToMask(b.toInt() and 0xFF))
        symbols.add(PILOT or byteToMask(checksum(payload.size, payload)))
        repeat(TAIL_SYMBOLS) { symbols.add(PILOT) }
        return symbols
    }

    fun encode(text: String): List<Int> = encode(Utf8.encode(text))
}
