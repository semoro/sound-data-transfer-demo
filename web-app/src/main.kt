import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document
import modem.Frames
import modem.Goertzel
import modem.CarrierHistogram
import modem.Carriers
import modem.ProtocolCaption
import modem.ReceiverPanel
import modem.Signal
import modem.SoundDecoder

/**
 * The browser app: both ends of the demo, one per tab.
 *
 * **Receive** is the same shared [SoundDecoder] as the Android and desktop
 * apps, compiled to WebAssembly. The browser owns the microphone (a user
 * click must precede getUserMedia anyway), so the page's JS requests it and
 * feeds samples into the decoder through [feedSample] — one wasm export
 * call per sample, 44 100 to 48 000 per second of audio.
 *
 * **Send** packs a message into carriers with the shared [Signal]/[Frames]
 * and hands the waveform to the page's Web Audio player — sample by sample,
 * through [sampleAt]. The page reports playback position back, so the
 * histogram shows each symbol while it is on the air.
 *
 * All bridges are `@JsExport`ed primitives: the web boundary, like the audio
 * channel itself, carries only what the protocol needs.
 */

private const val SEND_SAMPLE_RATE = 44100

private enum class AppTab { RECEIVE, SEND }

// ---- receive state ---------------------------------------------------------

private var decoder: SoundDecoder? = null

private var recvMagnitudes by mutableStateOf(DoubleArray(Carriers.COUNT))
private var status by mutableStateOf(SoundDecoder.State.SEARCHING)
private var framesOk by mutableStateOf(0)
private var framesBad by mutableStateOf(0)
private var started by mutableStateOf(false)
private val received = mutableStateListOf<String>()

private val sampleBuffer = DoubleArray(2048)
private var buffered = 0

/** The page calls this with the AudioContext's real sample rate. */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun startReceiver(sampleRate: Int) {
    if (decoder == null) {
        decoder = SoundDecoder(sampleRate)
        started = true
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
            framesOk = d.framesOk
            framesBad = d.framesBad
            val text = frame.text
            received.add(
                0,
                if (text != null) "OK \"$text\""
                else "ERR checksum mismatch (${frame.bytes.size} garbled bytes)",
            )
        }
        recvMagnitudes = d.latestMagnitudes
        status = d.state
    }
}

// ---- send state ------------------------------------------------------------

private var tab by mutableStateOf(AppTab.RECEIVE)
private var message by mutableStateOf("Hello L7!")
private var sending by mutableStateOf(false)
private var sendMagnitudes by mutableStateOf(DoubleArray(Carriers.COUNT))

private var pendingSamples: DoubleArray? = null
private var pendingSymbolMags: Array<DoubleArray>? = null
private var pendingSymbolLen = Signal.symbolLength(SEND_SAMPLE_RATE)
private var lastShownSymbol = -1

private fun sendNow() {
    if (sending || message.isEmpty()) return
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
    sending = true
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
        sendMagnitudes = mags[idx]
    }
}

/** The page calls this when the frame finished playing. */
@OptIn(kotlin.js.ExperimentalJsExport::class)
@JsExport
fun playbackEnded() {
    sending = false
    pendingSamples = null
    pendingSymbolMags = null
}

// ---- UI --------------------------------------------------------------------

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    ComposeViewport(document.getElementById("panel")!!) {
        MaterialTheme {
            Column(
                modifier = Modifier.fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Sound modem", style = MaterialTheme.typography.headlineSmall)
                PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                    Tab(
                        selected = tab == AppTab.RECEIVE,
                        onClick = { tab = AppTab.RECEIVE },
                        text = { Text("Receive") },
                    )
                    Tab(
                        selected = tab == AppTab.SEND,
                        onClick = { tab = AppTab.SEND },
                        text = { Text("Send") },
                    )
                }
                when (tab) {
                    AppTab.RECEIVE -> ReceiveTab()
                    AppTab.SEND -> SendTab()
                }
            }
        }
    }
}

@Composable
private fun ReceiveTab() {
    if (started) {
        ReceiverPanel(recvMagnitudes, status, framesOk, framesBad, received)
    } else {
        Text(
            "Click \"Enable microphone\" above. The browser then hands the " +
                "mic samples to the wasm decoder.",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun SendTab() {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "Pack a message into distinct off-harmonic carriers and play it on the speaker. " +
                "The receiver can be another device — or this tab, on the Receive side.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = message,
            onValueChange = { if (it.length <= Frames.MAX_PAYLOAD) message = it },
            label = { Text("message to send") },
            enabled = !sending,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = { sendNow() },
            enabled = !sending && message.isNotEmpty(),
        ) { Text(if (sending) "on air..." else "Send to speaker") }
        CarrierHistogram(sendMagnitudes, Modifier.fillMaxWidth())
        ProtocolCaption()
    }
}
