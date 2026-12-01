package modem

import kotlin.concurrent.Volatile
import kotlin.math.roundToInt

/**
 * The receiver, running on its own clock.
 *
 * There is no shared clock wire between speaker and microphone — but the
 * transmitter ships one *inside the signal*: two clock carriers alternate
 * every half-symbol (Manchester-style), so every symbol boundary carries a
 * guaranteed transition. The receiver watches that transition and re-derives
 * the boundary of *each* symbol from it:
 *
 *  - the ticking clock channel says "a frame is on the air" and, every
 *    120 ms, "a symbol starts *here*" — the A/B sign flip locates the
 *    boundary to within one sixteenth of a symbol,
 *  - the start carrier says "this particular symbol is symbol zero",
 *  - integer-cycle carriers keep neighbors orthogonal even though the two
 *    clocks never agree exactly.
 *
 * Because alignment is re-established per symbol, it cannot drift, and it
 * recovers from glitches: if a chunk of audio vanishes mid-frame, the very
 * next tick puts the windows back on the symbol grid (`clockTicksResync`).
 *
 * Every hop (1/16 of a symbol) the decoder measures all carriers over one
 * full symbol window, and the two clock carriers over a half-symbol window
 * for the tick's sign.
 */
class SoundDecoder(
    val sampleRate: Int,
    /** Optional debug stream: clock transitions, ticks, per-symbol decode margins, abort reasons. */
    val onDebug: ((String) -> Unit)? = null,
    /** Optional: every symbol boundary observed on the ticking clock, as a stream position. */
    val onTick: ((Long) -> Unit)? = null,
) {
    private fun dbg(line: String) {
        onDebug?.invoke(line)
    }




    class FrameResult(val bytes: ByteArray, val checksumOk: Boolean) {
        val text: String? = if (checksumOk) Utf8.decode(bytes) else null
    }

    enum class State { SEARCHING, SYNCING, RECEIVING }

    // ---- observable state, updated from the audio thread -------------------

    /** Latest per-carrier magnitudes, index k-1 (0,1 = clock A,B; 2 = start; 3..10 = data b7..b0). */
    @Volatile
    var latestMagnitudes: DoubleArray = DoubleArray(Carriers.COUNT)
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
    private val halfLen = winLen / 2
    private val hop = (winLen / 16).coerceAtLeast(1)

    /** Retains the last `ring.size` samples; must be >= winLen + max feed chunk. */
    private val ring = DoubleArray(1 shl 14)
    private val ringMask = ring.size - 1

    private var total = 0L              // absolute count of samples fed
    private var nextHopAt = winLen.toLong()

    private var phase: State = State.SEARCHING     // internal: SEARCHING or RECEIVING
    private var clockWasTicking = false

    // tick tracking: the sign of (magA - magB) over the last half-symbol
    // window; a false -> true flip means a symbol boundary just crossed the
    // half-window's center
    private var lastSignPositive = true
    private var latestTickBoundary = -1L

    // SEARCHING: the tick whose symbol might be the start symbol
    private var pendingTickBoundary = -1L
    private var pendingCheckEnd = -1L

    // RECEIVING: boundary of the symbol whose window is being decoded
    private var decodeBoundary = -1L
    private var byteIndex = 0          // 0 = length byte, then payload, then checksum
    private var length = 0
    private val payload = ArrayList<Int>(Frames.MAX_PAYLOAD)

    private val mags = DoubleArray(Carriers.COUNT + 1)    // indexed by k, 1..11
    private val floor = DoubleArray(Carriers.COUNT + 1) { 1e-6 } // noise floor per carrier
    private val window = DoubleArray(winLen)
    private val halfWindow = DoubleArray(halfLen)

    /** Feed recorded samples ([-1..1]); decoded frames go to [onFrame]. */
    fun feed(samples: DoubleArray, onFrame: (FrameResult) -> Unit) {
        for (s in samples) {
            ring[(total and ringMask.toLong()).toInt()] = s
            total++

            if (total >= nextHopAt) {
                analyzeHop(nextHopAt)
                nextHopAt += hop
            }
            // decode a symbol a quarter-symbol *after* its window completes:
            // that is when the next symbol's tick has been measured, and the
            // tick is what re-aims the next window
            if (phase == State.RECEIVING &&
                total >= decodeBoundary + winLen + winLen / 4 + 2 * hop
            ) {
                decodeSymbol(onFrame)
            }
            if (phase == State.SEARCHING && pendingCheckEnd >= 0 && total >= pendingCheckEnd) {
                checkStartSymbol()
            }
        }
    }

    private fun copyWindow(endExclusive: Long, target: DoubleArray, length: Int) {
        var idx = 0
        var i = endExclusive - length
        while (idx < length) {
            target[idx++] = ring[(i and ringMask.toLong()).toInt()]
            i++
        }
    }

    private fun measureAll(endExclusive: Long) {
        copyWindow(endExclusive, window, winLen)
        for (k in 1..Carriers.COUNT) {
            mags[k] = Goertzel.magnitude(window, Carriers.freq(k), sampleRate)
        }
    }

    private fun analyzeHop(endExclusive: Long) {
        measureAll(endExclusive)
        for (k in 1..Carriers.COUNT) {
            // noise floor: drop instantly to anything quieter, creep up 0.03% per hop
            floor[k] = if (mags[k] < floor[k]) mags[k] else floor[k] * 1.0003
        }
        publishMagnitudes()

        val clockTicking =
            mags[Carriers.CLOCK_A_K] > MIN_CLOCK_MAG && mags[Carriers.CLOCK_A_K] > floor[Carriers.CLOCK_A_K] * CLOCK_FLOOR_FACTOR &&
                mags[Carriers.CLOCK_B_K] > MIN_CLOCK_MAG && mags[Carriers.CLOCK_B_K] > floor[Carriers.CLOCK_B_K] * CLOCK_FLOOR_FACTOR

        state = when {
            phase == State.RECEIVING -> State.RECEIVING
            clockTicking -> State.SYNCING
            else -> State.SEARCHING
        }

        if (clockTicking != clockWasTicking) {
            dbg(if (clockTicking) "clock: ticking from $endExclusive" else "clock: silent at $endExclusive")
        }

        if (clockTicking) {
            if (!clockWasTicking) lastSignPositive = true // fresh frame: re-arm the tick
            copyWindow(endExclusive, halfWindow, halfLen)
            val magA = Goertzel.magnitude(halfWindow, Carriers.freq(Carriers.CLOCK_A_K), sampleRate)
            val magB = Goertzel.magnitude(halfWindow, Carriers.freq(Carriers.CLOCK_B_K), sampleRate)
            // a tick only counts when one clock half is clearly real signal:
            // silence spliced mid-frame (a hiccup, a dropout) must not
            // register noise-flips as ticks
            val halfFloor = minOf(floor[Carriers.CLOCK_A_K], floor[Carriers.CLOCK_B_K])
            if (magA > halfFloor * CLOCK_FLOOR_FACTOR || magB > halfFloor * CLOCK_FLOOR_FACTOR) {
                val signPositive = magA >= magB
                if (signPositive && !lastSignPositive) {
                    onTick(endExclusive - halfLen / 2)
                }
                lastSignPositive = signPositive
            }
        } else if (clockWasTicking) {
            // the clock went silent: whatever we were doing is over
            if (phase == State.RECEIVING) abort("clock went silent mid-frame")
        }
        clockWasTicking = clockTicking
    }

    /** A symbol boundary was just observed at `boundary`. */
    private fun onTick(boundary: Long) {
        onTick?.invoke(boundary)
        when (phase) {
            State.SEARCHING -> {
                // check whether the symbol starting here is the start symbol
                dbg("tick at $boundary — hunting the start symbol")
                pendingTickBoundary = boundary
                pendingCheckEnd = boundary + winLen
            }
            State.RECEIVING -> {
                val grid = decodeBoundary + winLen
                dbg("tick at $boundary — grid $grid, off by ${boundary - grid}")
                latestTickBoundary = boundary
            }
            State.SYNCING -> Unit
        }
    }

    private fun checkStartSymbol() {
        val tick = pendingTickBoundary
        pendingTickBoundary = -1
        pendingCheckEnd = -1
        measureAll(tick + winLen)

        val clockRef = mags[Carriers.CLOCK_A_K] + mags[Carriers.CLOCK_B_K]
        if (clockRef < MIN_CLOCK_TOTAL) return
        val startMag = mags[Carriers.START_K]
        if (startMag > maxOf(floor[Carriers.START_K] * CLOCK_FLOOR_FACTOR, clockRef * START_RATIO)) {
            dbg("start symbol found at $tick — frame locked, length symbol follows")
            phase = State.RECEIVING
            state = State.RECEIVING
            byteIndex = 0
            length = 0
            payload.clear()
            latestTickBoundary = -1
            decodeBoundary = tick + winLen // the length byte starts right after the start symbol
        }
    }

    private fun decodeSymbol(onFrame: (FrameResult) -> Unit) {
        measureAll(decodeBoundary + winLen)
        val clockRef = mags[Carriers.CLOCK_A_K] + mags[Carriers.CLOCK_B_K]
        if (clockRef < MIN_CLOCK_TOTAL) {
            abort("clock too weak in the decode window ending ${decodeBoundary + winLen}")
            return
        }

        var mask = 0
        var onMargin = Double.MAX_VALUE  // weakest "1" bit: how far above its threshold
        var offPeak = 0.0                 // strongest "0" bit: how close to firing
        for (k in Carriers.DATA_KS) {
            val threshold = maxOf(
                floor[k] * DATA_FLOOR_FACTOR,
                clockRef * DATA_CLOCK_RATIO,
            )
            if (mags[k] > threshold) {
                mask = mask or (1 shl (k - 1))
                onMargin = minOf(onMargin, mags[k] / threshold)
            } else {
                offPeak = maxOf(offPeak, mags[k] / threshold)
            }
        }

        // advance to the next symbol: the freshest tick if it is where the
        // next symbol should be, else one extrapolated symbol (a missed tick
        // costs at most one symbol; the next tick re-aligns us)
        decodeBoundary = when {
            latestTickBoundary - decodeBoundary in (3 * winLen / 4)..(5 * winLen / 4) ->
                latestTickBoundary
            else -> decodeBoundary + winLen
        }

        val byte = Frames.maskToByte(mask)
        dbg(
            "sym $byteIndex byte=$byte clockRef=${clockRef.roundToInt()} " +
                "onMargin=${((onMargin * 100).roundToInt()) / 100.0} offPeak=${((offPeak * 100).roundToInt()) / 100.0}"
        )
        when (byteIndex) {
            0 -> {
                length = byte
                if (length < 1 || length > Frames.MAX_PAYLOAD) {
                    abort("bad length byte: $length (lost sync?)")
                } else {
                    byteIndex = 1
                }
            }
            in 1..length -> {
                payload.add(byte)
                byteIndex++
            }
            else -> {
                val bytes = ByteArray(payload.size) { payload[it].toByte() }
                val ok = byte == Frames.checksum(length, bytes)
                if (ok) framesOk++ else framesBad++
                onFrame(FrameResult(bytes, ok))
                phase = State.SEARCHING
                state = State.SEARCHING
            }
        }
    }

    private fun abort(reason: String) {
        dbg("abort: $reason")
        phase = State.SEARCHING
        state = State.SEARCHING
        pendingTickBoundary = -1
        pendingCheckEnd = -1
        latestTickBoundary = -1
    }

    private fun publishMagnitudes() {
        val copy = DoubleArray(Carriers.COUNT)
        for (k in 1..Carriers.COUNT) copy[k - 1] = mags[k]
        latestMagnitudes = copy
    }

    companion object {
        /** Magnitude ([-1..1] samples) below which one clock half-carrier is "silent". */
        const val MIN_CLOCK_MAG = 0.3

        /** Both clock carriers must stand out of their own noise floors this much. */
        const val CLOCK_FLOOR_FACTOR = 4.0

        /** The clock pair summed over a full window, below which there is no frame. */
        const val MIN_CLOCK_TOTAL = 1.0

        /** The start carrier counts at this fraction of the summed clock. */
        const val START_RATIO = 0.35

        /** A data carrier counts as "on" at this fraction of the summed clock. */
        const val DATA_CLOCK_RATIO = 0.22

        /** ...and this multiple of its own noise floor. */
        const val DATA_FLOOR_FACTOR = 2.5
    }
}
