package modem

import kotlin.concurrent.Volatile
import kotlin.math.roundToInt

/**
 * The receiver, running on its own clock.
 *
 * There is no shared clock wire between speaker and microphone: the receiver
 * samples whenever its audio hardware feels like it, discovers the frame in
 * the stream, aligns to the start harmonic, and then steps symbol-by-symbol
 * using only its local time. Everything it needs to synchronize on is inside
 * the signal itself:
 *
 *  - the clock harmonic says "a frame is on the air" (energy detection),
 *  - the start harmonic says "this is symbol zero" (alignment),
 *  - integer-cycle harmonics keep neighbors orthogonal even though the two
 *    clocks never agree exactly.
 *
 * It slides an analysis window of exactly one symbol length over the stream,
 * one sixteenth of a symbol at a time, and runs a Goertzel filter per
 * harmonic on each position.
 */
class SoundDecoder(val sampleRate: Int) {

    class FrameResult(val bytes: ByteArray, val checksumOk: Boolean) {
        val text: String? = if (checksumOk) Utf8.decode(bytes) else null
    }

    enum class State { SEARCHING, SYNCING, RECEIVING }

    // ---- observable state, updated from the audio thread -------------------

    /** Latest per-harmonic magnitudes, index k-1 (0 = clock, 1 = start, 2..9 = data). */
    @Volatile
    var latestMagnitudes: DoubleArray = DoubleArray(Harmonics.COUNT)
        private set

    @Volatile
    var state: State = State.SEARCHING
        private set

    @Volatile
    var framesOk: Int = 0
        private set

    @Volatile
    var framesBad: Int = 0
        private set

    // ---- internals ---------------------------------------------------------

    private val winLen = Signal.symbolLength(sampleRate)
    private val hop = (winLen / 16).coerceAtLeast(1)

    /** Retains the last `ring.size` samples; must be >= winLen + max feed chunk. */
    private val ring = DoubleArray(1 shl 14)
    private val ringMask = ring.size - 1

    private var total = 0L          // absolute count of samples fed
    private var nextHopAt = winLen.toLong() // absolute index where the next analysis window ends

    private var phase: State = State.SEARCHING
    private var syncBestMag = 0.0
    private var syncBestEnd = 0L
    private var syncDeadline = 0L

    private var symbolEnd = 0L     // absolute index where the current byte window ends
    private var byteIndex = 0      // 0 = length byte, then payload, then checksum
    private var length = 0
    private val payload = ArrayList<Int>(Frames.MAX_PAYLOAD)

    private val mags = DoubleArray(Harmonics.COUNT + 1)   // indexed by k, 1..10
    private val floor = DoubleArray(Harmonics.COUNT + 1) { 1e-6 } // noise floor per harmonic
    private val window = DoubleArray(winLen)

    /** Feed recorded samples ([-1..1]); decoded frames go to [onFrame]. */
    fun feed(samples: DoubleArray, onFrame: (FrameResult) -> Unit) {
        for (s in samples) {
            ring[(total and ringMask.toLong()).toInt()] = s
            total++

            if (total >= nextHopAt) {
                analyzeWindow(nextHopAt)
                nextHopAt += hop
            }
            if (phase == State.RECEIVING && total >= symbolEnd) {
                decodeByte(onFrame)
            }
        }
    }

    private fun copyWindow(endExclusive: Long) {
        var idx = 0
        var i = endExclusive - winLen
        while (idx < winLen) {
            window[idx++] = ring[(i and ringMask.toLong()).toInt()]
            i++
        }
    }

    private fun analyzeWindow(endExclusive: Long) {
        copyWindow(endExclusive)
        for (k in 1..Harmonics.COUNT) {
            mags[k] = Goertzel.magnitude(window, Harmonics.freq(k), sampleRate)
            // noise floor: drop instantly to anything quieter, creep up 0.03% per hop
            floor[k] = if (mags[k] < floor[k]) mags[k] else floor[k] * 1.0003
        }
        publishMagnitudes()

        val pilotHeard = mags[Harmonics.PILOT_K] > MIN_PILOT_MAG &&
            mags[Harmonics.PILOT_K] > floor[Harmonics.PILOT_K] * PILOT_FLOOR_FACTOR

        when (phase) {
            State.SEARCHING -> {
                state = State.SEARCHING
                if (pilotHeard && startIsUp()) {
                    phase = State.SYNCING
                    syncBestMag = mags[Harmonics.START_K]
                    syncBestEnd = endExclusive
                    syncDeadline = endExclusive + 3L * winLen
                }
            }
            State.SYNCING -> {
                if (!pilotHeard || endExclusive > syncDeadline) {
                    phase = State.SEARCHING
                    return
                }
                if (startIsUp() && mags[Harmonics.START_K] > syncBestMag) {
                    syncBestMag = mags[Harmonics.START_K]
                    syncBestEnd = endExclusive
                } else if (mags[Harmonics.START_K] < syncBestMag * 0.6) {
                    // the start symbol has fully passed: its peak window [e-T, e]
                    // is symbol zero; the next symbol starts exactly at its end.
                    lock(endExclusive)
                }
            }
            State.RECEIVING -> {
                state = State.RECEIVING
                if (!pilotHeard) {
                    // the clock went silent: frame is over (or we lost it)
                    abort()
                }
            }
        }
    }

    /** A start harmonic is dominant in the current window (not just noise). */
    private fun startIsUp(): Boolean =
        mags[Harmonics.START_K] > mags[Harmonics.PILOT_K] * 0.4 &&
            mags[Harmonics.START_K] > floor[Harmonics.START_K] * 4.0

    private fun lock(now: Long) {
        phase = State.RECEIVING
        state = State.RECEIVING
        byteIndex = 0
        length = 0
        payload.clear()
        symbolEnd = syncBestEnd + winLen
        // safety: if we locked late (bestEnd window already behind by a full
        // symbol), bail out and let the next lead-in find us again.
        if (symbolEnd < now) {
            abort()
        }
    }

    private fun decodeByte(onFrame: (FrameResult) -> Unit) {
        val end = symbolEnd
        symbolEnd += winLen
        copyWindow(end)
        for (k in 1..Harmonics.COUNT) {
            mags[k] = Goertzel.magnitude(window, Harmonics.freq(k), sampleRate)
        }

        if (mags[Harmonics.PILOT_K] < MIN_PILOT_MAG) {
            abort()
            return
        }

        val dataMask = dataMaskFromWindow()
        val byte = Frames.maskToByte(dataMask)
        when (byteIndex) {
            0 -> {
                length = byte
                if (length < 1 || length > Frames.MAX_PAYLOAD) {
                    abort()
                } else {
                    byteIndex = 1
                }
            }
            in 1..length -> {
                payload.add(byte)
                byteIndex++
            }
            else -> {
                // checksum symbol
                val bytes = ByteArray(payload.size) { payload[it].toByte() }
                val ok = byte == Frames.checksum(length, bytes)
                if (ok) framesOk++ else framesBad++
                onFrame(FrameResult(bytes, ok))
                phase = State.SEARCHING
                state = State.SEARCHING
            }
        }
    }

    private fun dataMaskFromWindow(): Int {
        var mask = 0
        for (k in Harmonics.DATA_KS) {
            val threshold = maxOf(
                floor[k] * DATA_FLOOR_FACTOR,
                mags[Harmonics.PILOT_K] * DATA_PILOT_RATIO,
            )
            if (mags[k] > threshold) mask = mask or (1 shl (k - 1))
        }
        return mask
    }

    private fun abort() {
        phase = State.SEARCHING
        state = State.SEARCHING
        syncBestMag = 0.0
    }

    private fun publishMagnitudes() {
        val copy = DoubleArray(Harmonics.COUNT)
        for (k in 1..Harmonics.COUNT) copy[k - 1] = mags[k]
        latestMagnitudes = copy
    }

    companion object {
        /** Absolute magnitude ([-1..1] samples) below which the clock harmonic is "silent". */
        const val MIN_PILOT_MAG = 0.5

        /** Clock harmonic must stand out of its own noise floor this much. */
        const val PILOT_FLOOR_FACTOR = 4.0

        /** A data harmonic counts as "on" at this fraction of the clock harmonic. */
        const val DATA_PILOT_RATIO = 0.22

        /** ...and this multiple of its own noise floor. */
        const val DATA_FLOOR_FACTOR = 2.5
    }
}
