package modem

import kotlin.concurrent.Volatile
import kotlin.math.roundToInt

/**
 * The receiver, running on its own clock.
 *
 * There is no shared clock wire between speaker and microphone — but the
 * transmitter ships one *inside the signal*: two clock carriers alternate
 * every half-slot (Manchester-style), so every slot boundary carries a
 * guaranteed transition. The receiver watches that transition and re-derives
 * the boundary of *each* slot from it:
 *
 *  - the ticking clock channel says "a frame is on the air" and, every
 *    120 ms, "a slot starts *here*" — the A/B sign flip locates the
 *    boundary to within one sixteenth of a slot,
 *  - the start carrier says "this particular slot is slot zero",
 *  - integer-cycle carriers keep neighbors orthogonal even though the two
 *    clocks never agree exactly.
 *
 * Data decisions are **argmax over the 16-tone FSK alphabet**: the loudest
 * tone in the slot window is the nibble. No absolute threshold anywhere —
 * noise and tilt move all sixteen bars together, and the comparison between
 * them survives. A slot buried in noise yields a wrong nibble; the additive
 * checksum turns that into a reported failure, never a silent corruption.
 *
 * Every hop (1/16 of a slot) the decoder measures all carriers over one
 * full slot window, and the two clock carriers over a half-slot window for
 * the tick's sign.
 */
class SoundDecoder(
    val sampleRate: Int,
    /** Optional debug stream: clock transitions, ticks, per-slot margins, abort reasons. */
    val onDebug: ((String) -> Unit)? = null,
    /** Optional: every slot boundary observed on the ticking clock, as a stream position. */
    val onTick: ((Long) -> Unit)? = null,
) {

    class FrameResult(val bytes: ByteArray, val checksumOk: Boolean) {
        val text: String? = if (checksumOk) Utf8.decode(bytes) else null
    }

    enum class State { SEARCHING, SYNCING, RECEIVING }

    // ---- observable state, updated from the audio thread -------------------

    /** Latest per-carrier magnitudes, index k-1 (0,1 = clock A,B; 2 = start; 3..18 = FSK tones 0..15). */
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

    private fun dbg(line: String) {
        onDebug?.invoke(line)
    }

    // ---- internals ---------------------------------------------------------

    private val winLen = Signal.slotLength(sampleRate)
    private val halfLen = winLen / 2
    private val hop = (winLen / 16).coerceAtLeast(1)

    /** Retains the last `ring.size` samples; must be >= winLen + max feed chunk. */
    private val ring = DoubleArray(1 shl 14)
    private val ringMask = ring.size - 1

    private var total = 0L              // absolute count of samples fed
    private var nextHopAt = winLen.toLong()

    private var phase: State = State.SEARCHING     // internal: SEARCHING or RECEIVING
    private var clockWasTicking = false

    // tick tracking: the sign of (magA - magB) over the last half-slot
    // window; a false -> true flip means a slot boundary just crossed the
    // half-window's center
    private var lastSignPositive = true
    private var latestTickBoundary = -1L

    // SEARCHING: the tick whose slot might be the start slot
    private var pendingTickBoundary = -1L
    private var pendingCheckEnd = -1L

    // RECEIVING: boundary of the slot whose window is being decoded
    private var decodeBoundary = -1L
    private var byteIndex = 0          // 0 = length byte, then payload, then checksum
    private var slotCount = 0          // decoded slots in this frame (2 per byte)
    private var nibbleHigh = -1        // high nibble of the byte being assembled
    private var length = 0
    private val payload = ArrayList<Int>(Frames.MAX_PAYLOAD)

    private val mags = DoubleArray(Carriers.COUNT + 1)    // indexed by k, 1..19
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
            // decode a slot a quarter-slot *after* its window completes:
            // that is when the next slot's tick has been measured, and the
            // tick is what re-aims the next window
            if (phase == State.RECEIVING &&
                total >= decodeBoundary + winLen + winLen / 4 + 2 * hop
            ) {
                decodeSlot(onFrame)
            }
            if (phase == State.SEARCHING && pendingCheckEnd >= 0 && total >= pendingCheckEnd) {
                checkStartSlot()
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

    /** A slot boundary was just observed at `boundary`. */
    private fun onTick(boundary: Long) {
        onTick?.invoke(boundary)
        when (phase) {
            State.SEARCHING -> {
                // check whether the slot starting here is the start slot
                dbg("tick at $boundary — hunting the start slot")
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

    private fun checkStartSlot() {
        val tick = pendingTickBoundary
        pendingTickBoundary = -1
        pendingCheckEnd = -1
        measureAll(tick + winLen)

        val clockRef = mags[Carriers.CLOCK_A_K] + mags[Carriers.CLOCK_B_K]
        if (clockRef < MIN_CLOCK_TOTAL) return
        val startMag = mags[Carriers.START_K]
        if (startMag > maxOf(floor[Carriers.START_K] * CLOCK_FLOOR_FACTOR, clockRef * START_RATIO)) {
            dbg("start slot found at $tick — frame locked, length byte follows")
            phase = State.RECEIVING
            state = State.RECEIVING
            byteIndex = 0
            slotCount = 0
            nibbleHigh = -1
            length = 0
            payload.clear()
            latestTickBoundary = -1
            decodeBoundary = tick + winLen // the length byte starts right after the start slot
        }
    }

    private fun decodeSlot(onFrame: (FrameResult) -> Unit) {
        measureAll(decodeBoundary + winLen)
        val clockRef = mags[Carriers.CLOCK_A_K] + mags[Carriers.CLOCK_B_K]
        if (clockRef < MIN_CLOCK_TOTAL) {
            abort("clock too weak in the decode window ending ${decodeBoundary + winLen}")
            return
        }

        // the FSK decision: the loudest alphabet tone in the window is the
        // nibble. No threshold — the tones compete with each other, so noise
        // and tilt that move all bars together change nothing.
        var bestK = Carriers.DATA_KS.first
        var bestMag = -1.0
        var runnerUp = -1.0
        for (k in Carriers.DATA_KS) {
            val m = mags[k]
            if (m > bestMag) {
                runnerUp = bestMag
                bestMag = m
                bestK = k
            } else if (m > runnerUp) {
                runnerUp = m
            }
        }
        val nibble = bestK - Carriers.DATA_KS.first
        val margin = if (runnerUp > 0) bestMag / runnerUp else 99.0

        // advance to the next slot: the freshest tick if it is where the
        // next slot should be, else one extrapolated slot (a missed tick
        // costs at most one slot; the next tick re-aligns us)
        decodeBoundary = when {
            latestTickBoundary - decodeBoundary in (3 * winLen / 4)..(5 * winLen / 4) ->
                latestTickBoundary
            else -> decodeBoundary + winLen
        }

        slotCount++
        if (nibbleHigh < 0) {
            nibbleHigh = nibble
            dbg(
                "slot $slotCount (byte $byteIndex hi) nibble=$nibble " +
                    "clockRef=${clockRef.roundToInt()} runnerUp=${((margin * 100).roundToInt()) / 100.0}x"
            )
            return
        }
        val byte = (nibbleHigh shl 4) or nibble
        nibbleHigh = -1
        dbg(
            "slot $slotCount (byte $byteIndex lo) nibble=$nibble byte=$byte " +
                "clockRef=${clockRef.roundToInt()} runnerUp=${((margin * 100).roundToInt()) / 100.0}x"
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
        const val START_RATIO = 0.8
    }
}
