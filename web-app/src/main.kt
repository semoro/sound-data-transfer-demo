import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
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
import modem.Harmonics
import modem.ReceiverPanel
import modem.SoundDecoder

/**
 * L7 demo, receiver side — the same shared [SoundDecoder] as the Android
 * app, compiled to WebAssembly and running in the browser tab.
 *
 * The browser owns the microphone (a user click must precede
 * getUserMedia anyway), so the page's JS requests it, then feeds samples
 * into the decoder through the two exported functions below:
 * [startReceiver] and [feedSample]. One wasm export call per sample —
 * 44 100 to 48 000 calls per second of audio, which is exactly the kind of
 * FFI overhead the receiver's separate clock has to be robust against.
 */

private var decoder: SoundDecoder? = null

private var magnitudes by mutableStateOf(DoubleArray(Harmonics.COUNT))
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
        magnitudes = d.latestMagnitudes
        status = d.state
    }
}

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    ComposeViewport(document.getElementById("panel")!!) {
        MaterialTheme {
            Column(
                modifier = Modifier.fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Sound modem — receiver", style = MaterialTheme.typography.headlineSmall)
                if (started) {
                    ReceiverPanel(magnitudes, status, framesOk, framesBad, received)
                } else {
                    Text(
                        "Click \"Enable microphone\" above. The browser then hands the " +
                            "mic samples to this wasm decoder.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
