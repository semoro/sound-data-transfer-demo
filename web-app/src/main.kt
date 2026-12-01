import modem.Carriers
import modem.Frames
import modem.Goertzel
import modem.Signal
import modem.SoundDecoder
import kotlin.math.roundToInt

/**
 * The web boundary: the shared Kotlin protocol compiled to WebAssembly, with
 * a thin primitive-typed bridge for a TypeScript + HTML frontend.
 *
 * The page owns everything visual — DOM, layout, the mic, Web Audio — and
 * talks to this module through `@JsExport`ed functions only:
 *
 *  - **Receive**: [startReceiver] (with the AudioContext's real rate) +
 *    [feedSample] (one mic sample per call), then poll [snapshot] for live
 *    carrier magnitudes and [pollFrame] for decoded frames.
 *  - **Send**: [sendFrame] packs the message into carriers and returns the
 *    sample count; the page pulls the waveform through [sampleAt], plays it,
 *    and reports progress with [setPlaybackProgress], ending with
 *    [playbackEnded].
 *
 * No UI toolkit, no renderer: the whole wasm module is just the protocol.
 */

private const val SEND_SAMPLE_RATE = 44100

// ---- receive state ---------------------------------------------------------

private var decoder: SoundDecoder? = null
private val sampleBuffer = DoubleArray(2048)
private var buffered = 0
private val frameEvents = ArrayDeque<String>()
private val rxMagnitudes = DoubleArray(Carriers.COUNT)

/** The page calls this with the AudioContext's real sample rate. */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun startReceiver(sampleRate: Int) {
    if (decoder == null) {
        decoder = SoundDecoder(sampleRate)
    }
}

/** The page feeds one microphone sample at a time. */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun feedSample(sample: Double) {
    val d = decoder ?: return
    sampleBuffer[buffered++] = sample
    if (buffered == sampleBuffer.size) {
        buffered = 0
        d.feed(sampleBuffer) { frame ->
            frameEvents.addLast(
                if (frame.checksumOk) {
                    """{"ok":true,"text":${json(frame.text ?: "")},"bytes":${frame.bytes.size}}"""
                } else {
                    """{"ok":false,"bytes":${frame.bytes.size}}"""
                },
            )
            while (frameEvents.size > 64) frameEvents.removeFirst()
        }
        val latest = d.latestMagnitudes
        for (k in latest.indices) rxMagnitudes[k] = latest[k]
    }
}

/** One decoded frame event as JSON, or "" if none is waiting. */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun pollFrame(): String = frameEvents.removeFirstOrNull() ?: ""

/**
 * Everything the UI paints, as one JSON object:
 * `{"state":0..2,"ok":n,"bad":n,"rx":[11 magnitudes],"tx":[11 magnitudes]}`
 */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun snapshot(): String {
    val d = decoder
    val sb = StringBuilder(160)
    sb.append("{\"state\":").append(d?.state?.ordinal ?: 0)
    sb.append(",\"ok\":").append(d?.framesOk ?: 0)
    sb.append(",\"bad\":").append(d?.framesBad ?: 0)
    sb.append(",\"rx\":").append(arrayJson(rxMagnitudes))
    sb.append(",\"tx\":").append(arrayJson(txMagnitudes))
    sb.append("}")
    return sb.toString()
}

// ---- send state ------------------------------------------------------------

private var pendingSamples: DoubleArray? = null
private var pendingSymbolMags: Array<DoubleArray>? = null
private var pendingSymbolLen = Signal.symbolLength(SEND_SAMPLE_RATE)
private var lastShownSymbol = -1
private val txMagnitudes = DoubleArray(Carriers.COUNT)

/** Pack `message` into carriers; returns the waveform length in samples. */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun sendFrame(message: String): Int {
    if (pendingSamples != null) return 0
    val symbols = Frames.encode(message)
    val samples = Signal.synthesizeFrame(symbols, SEND_SAMPLE_RATE)
    val mags = Array(symbols.size) { i ->
        DoubleArray(Carriers.COUNT).also { m ->
            for (k in 1..Carriers.COUNT) {
                m[k - 1] = Goertzel.magnitude(
                    samples, i * pendingSymbolLen, pendingSymbolLen,
                    Carriers.freq(k), SEND_SAMPLE_RATE,
                )
            }
        }
    }
    lastShownSymbol = -1
    pendingSamples = samples
    pendingSymbolMags = mags
    for (k in txMagnitudes.indices) txMagnitudes[k] = 0.0
    return samples.size
}

/** Non-zero while a frame waits for the page's audio pump to pick it up. */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun pendingFrame(): Int = pendingSamples?.size ?: 0

/** The page pulls the synthesized waveform one sample at a time. */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun sampleAt(index: Int): Double = pendingSamples?.getOrNull(index) ?: 0.0

/** The page reports where playback is, so the histogram follows the air. */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun setPlaybackProgress(sampleIndex: Int) {
    val mags = pendingSymbolMags ?: return
    val idx = (sampleIndex / pendingSymbolLen).coerceIn(0, mags.size - 1)
    if (idx != lastShownSymbol) {
        lastShownSymbol = idx
        for (k in 0 until Carriers.COUNT) txMagnitudes[k] = mags[idx][k]
    }
}

/** The page calls this when the frame finished playing. */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun playbackEnded() {
    pendingSamples = null
    pendingSymbolMags = null
}

fun main() {
    // nothing to run: this module is a library; the page drives it
}

// ---- tiny JSON helpers (common Kotlin has no JSON) --------------------------

private fun arrayJson(values: DoubleArray): String {
    val sb = StringBuilder(values.size * 8 + 2)
    sb.append('[')
    for ((i, v) in values.withIndex()) {
        if (i > 0) sb.append(',')
        sb.append(((v * 1000).roundToInt()) / 1000.0)
    }
    sb.append(']')
    return sb.toString()
}

private fun json(text: String): String {
    val sb = StringBuilder(text.length + 2)
    sb.append('"')
    for (c in text) {
        when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c.code < 0x20 -> sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> sb.append(c)
        }
    }
    sb.append('"')
    return sb.toString()
}
