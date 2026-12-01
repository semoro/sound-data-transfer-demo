import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import modem.Frames
import modem.CarrierHistogram
import modem.Carriers
import modem.ProtocolCaption
import modem.SoundDecoder
import java.awt.Toolkit
import kotlin.concurrent.thread

/**
 * L7 demo, transmitter side. Packs a message into distinct off-harmonic carriers — one
 * carrier per role, one byte per symbol —
 * and plays it on the speaker, with the packing shown live as a histogram.
 */
fun main() = application {
    val screen = Toolkit.getDefaultToolkit().screenSize
    Window(
        title = "L7 sound modem — transmitter",
        onCloseRequest = ::exitApplication,
        state = rememberWindowState(width = (screen.width * 0.45).dp, height = (screen.height * 0.75).dp),
    ) {
        MaterialTheme {
            Transmitter()
        }
    }
}

@Composable
fun Transmitter() {
    var message by remember { mutableStateOf("Hello L7!") }
    var transmitting by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var magnitudes by remember { mutableStateOf(DoubleArray(Carriers.COUNT)) }
    val log = remember { mutableStateListOf<String>() }
    val decoder = remember { SoundDecoder(44100) }

    fun startListening() {
        try {
            Mic.start { chunk ->
                decoder.feed(chunk) { frame ->
                    val text = frame.text
                    log.add(
                        if (text != null) "OK  \"$text\""
                        else "ERR checksum mismatch (${frame.bytes.size} garbled bytes)",
                    )
                }
                magnitudes = decoder.latestMagnitudes
            }
            listening = true
            log.add("listening on the mic (loopback: this laptop hears its own speaker)")
        } catch (e: Exception) {
            log.add("mic unavailable: ${e.message}")
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Data over sound — off-harmonic carrier packing", style = MaterialTheme.typography.headlineSmall)
        Text(
            "The message is packed into distinct carriers, each on an integer bin of the symbol rate: " +
                "k=1 is the clock the receiver synchronizes on, k=2 marks the frame start, " +
                "k=3..10 carry one byte per 120 ms symbol. The phone hears it with its own clock.",
            style = MaterialTheme.typography.bodySmall,
        )

        CarrierHistogram(magnitudes, Modifier.fillMaxWidth())
        ProtocolCaption()

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = message,
                onValueChange = { if (it.length <= Frames.MAX_PAYLOAD) message = it },
                label = { Text("message to send") },
                modifier = Modifier.weight(1f),
            )
            Button(
                enabled = !transmitting && message.isNotEmpty(),
                onClick = {
                    transmitting = true
                    magnitudes = DoubleArray(Carriers.COUNT)
                    log.add(0, "sending \"${message}\" (${message.toByteArray(Charsets.UTF_8).size} bytes)")
                    thread {
                        Speaker.play(
                            message,
                            onSymbol = { mags ->
                                if (!listening) magnitudes = mags
                            },
                            onDone = { transmitting = false },
                        )
                    }
                },
            ) { Text(if (transmitting) "on air..." else "Send to speaker") }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = {
                    if (listening) {
                        Mic.stop()
                        listening = false
                    } else {
                        startListening()
                    }
                },
            ) { Text(if (listening) "Stop listening" else "Listen on mic") }
            Text(
                if (listening) "mic: ${decoder.state} · frames ok: ${decoder.framesOk} · bad: ${decoder.framesBad}"
                else "receiver status: not listening",
                style = MaterialTheme.typography.labelSmall,
            )
        }

        Text("log", style = MaterialTheme.typography.labelSmall)
        LazyColumn(modifier = Modifier.fillMaxWidth().height(140.dp)) {
            items(log) { entry ->
                Text(entry, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp))
            }
        }
    }
}
