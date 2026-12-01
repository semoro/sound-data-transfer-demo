import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import modem.CarrierHistogram
import modem.Carriers
import modem.Frames
import modem.ProtocolCaption
import modem.Signal
import modem.SoundDecoder
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.io.File
import kotlin.concurrent.thread

/**
 * The desktop side of the demo, in three tabs: the transmitter (pack a
 * message into carriers, play it, watch the packing), the loopback receiver
 * (same laptop, mic), and the analysis tools — decode any WAV recording with
 * the real decoder, plot what it saw carrier by carrier, and get named
 * diagnoses (clipping, response tilt, ghosts, tick jitter) instead of
 * "it doesn't work".
 */
fun main() = application {
    val screen = Toolkit.getDefaultToolkit().screenSize
    Window(
        title = "L7 sound modem",
        onCloseRequest = ::exitApplication,
        state = rememberWindowState(width = (screen.width * 0.42).dp, height = (screen.height * 0.85).dp),
    ) {
        MaterialTheme {
            App()
        }
    }
}

private enum class AppTab { SEND, LISTEN, ANALYZE }

@Composable
fun App() {
    var tab by remember { mutableStateOf(AppTab.SEND) }
    val log = remember { mutableStateListOf<String>() }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Data over sound — off-harmonic carrier packing", style = MaterialTheme.typography.headlineSmall)
        PrimaryTabRow(selectedTabIndex = tab.ordinal) {
            Tab(selected = tab == AppTab.SEND, onClick = { tab = AppTab.SEND }, text = { Text("Send") })
            Tab(selected = tab == AppTab.LISTEN, onClick = { tab = AppTab.LISTEN }, text = { Text("Listen") })
            Tab(selected = tab == AppTab.ANALYZE, onClick = { tab = AppTab.ANALYZE }, text = { Text("Analyze") })
        }
        when (tab) {
            AppTab.SEND -> SendTab { line ->
                log.add(0, line)
                while (log.size > 200) log.removeAt(log.size - 1)
            }
            AppTab.LISTEN -> ListenTab()
            AppTab.ANALYZE -> AnalyzeTab { line ->
                log.add(0, line)
                while (log.size > 200) log.removeAt(log.size - 1)
            }
        }
    }
}

// ---- Send ------------------------------------------------------------------

@Composable
private fun SendTab(log: (String) -> Unit) {
    var message by remember { mutableStateOf("Hello L7!") }
    var transmitting by remember { mutableStateOf(false) }
    var magnitudes by remember { mutableStateOf(DoubleArray(Carriers.COUNT)) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "The message is packed into distinct off-harmonic carriers, each on an integer bin " +
                "of the symbol rate, with a ticking clock to keep receivers aligned.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = message,
                onValueChange = { if (it.length <= Frames.MAX_PAYLOAD) message = it },
                label = { Text("message to send") },
                modifier = Modifier.weight(1f),
                enabled = !transmitting,
            )
            Button(
                enabled = !transmitting && message.isNotEmpty(),
                onClick = {
                    transmitting = true
                    magnitudes = DoubleArray(Carriers.COUNT)
                    log("sending \"${message}\" (${message.toByteArray(Charsets.UTF_8).size} bytes)")
                    thread {
                        Speaker.play(
                            message,
                            onSymbol = { mags -> magnitudes = mags },
                            onDone = { transmitting = false },
                        )
                    }
                },
            ) { Text(if (transmitting) "on air..." else "Send to speaker") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                enabled = !transmitting && message.isNotEmpty(),
                onClick = {
                    val f = chooseFile(save = true, suggested = "frame.wav") ?: return@OutlinedButton
                    val samples = Signal.synthesizeFrame(Frames.encode(message), 44100)
                    Wav.write(f, samples, 44100)
                    log("wrote ${f.name} — the perfect reference; Analyze it, it must decode cleanly")
                },
            ) { Text("Save message as WAV…") }
            Text(
                "reference vs recording is how you see what the channel did",
                style = MaterialTheme.typography.labelSmall,
            )
        }
        CarrierHistogram(magnitudes, Modifier.fillMaxWidth())
        ProtocolCaption()
    }
}

// ---- Listen ----------------------------------------------------------------

@Composable
private fun ListenTab() {
    var listening by remember { mutableStateOf(false) }
    var micSeconds by remember { mutableStateOf(0.0) }
    var magnitudes by remember { mutableStateOf(DoubleArray(Carriers.COUNT)) }
    var showReasoning by remember { mutableStateOf(false) }
    val received = remember { mutableStateListOf<String>() }
    val reasoning = remember { mutableStateListOf<String>() }
    val micRing = remember { ArrayDeque<Double>() }
    val decoder = remember {
        SoundDecoder(
            44100,
            onDebug = {
                reasoning.add(0, it)
                while (reasoning.size > 300) reasoning.removeAt(reasoning.size - 1)
            },
        )
    }

    fun startListening() {
        Mic.start { chunk ->
            micRing.addAll(chunk.toList())
            while (micRing.size > 44100 * 20) micRing.removeFirst()
            micSeconds = micRing.size / 44100.0
            decoder.feed(chunk) { frame ->
                received.add(
                    0,
                    if (frame.text != null) "OK  \"${frame.text}\""
                    else "ERR checksum mismatch (${frame.bytes.size} garbled bytes)",
                )
            }
            magnitudes = decoder.latestMagnitudes
        }
        listening = true
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = {
                    if (listening) {
                        Mic.stop()
                        listening = false
                    } else {
                        try {
                            startListening()
                        } catch (e: Exception) {
                            // mic permission denied or no device
                        }
                    }
                },
            ) { Text(if (listening) "Stop listening" else "Listen on mic") }
            Text(
                if (listening) "${decoder.state} · frames ok: ${decoder.framesOk} · bad: ${decoder.framesBad}"
                else "not listening",
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                enabled = micSeconds > 0.0,
                onClick = {
                    val f = chooseFile(save = true, suggested = "mic.wav") ?: return@OutlinedButton
                    Wav.write(f, micRing.toDoubleArray(), 44100)
                },
            ) { Text("Save mic to WAV… (${"%.1f".format(micSeconds)} s)".replace(",", ".")) }
            Text(
                "show decoder reasoning",
                style = MaterialTheme.typography.labelSmall,
            )
            Switch(checked = showReasoning, onCheckedChange = { showReasoning = it })
        }
        CarrierHistogram(magnitudes, Modifier.fillMaxWidth())
        if (showReasoning) {
            Text("decoder reasoning (live)", style = MaterialTheme.typography.labelSmall)
            LazyColumn(modifier = Modifier.fillMaxWidth().height(120.dp)) {
                items(reasoning) { entry -> Mono(entry) }
            }
        }
        Text("received", style = MaterialTheme.typography.labelSmall)
        LazyColumn(modifier = Modifier.fillMaxWidth().height(100.dp)) {
            items(received) { entry -> Mono(entry) }
        }
    }
}

// ---- Analyze ---------------------------------------------------------------

@Composable
private fun AnalyzeTab(log: (String) -> Unit) {
    var result by remember { mutableStateOf<Analyzer.Result?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = {
                val f = chooseFile(save = false) ?: return@Button
                thread {
                    try {
                        val wav = Wav.read(f)
                        log("analyzing ${f.name}…")
                        result = Analyzer.analyze(wav.samples, wav.sampleRate)
                    } catch (e: Exception) {
                        log("analysis failed: ${e.message}")
                    }
                }
            }) { Text("Analyze a WAV recording…") }
            Text(
                "phone, QuickTime or browser recordings all work",
                style = MaterialTheme.typography.labelSmall,
            )
        }

        result?.let { r ->
            TimelineGraph(r, Modifier.fillMaxWidth())
            Text(
                "amber: clock A · orange: clock B · blue: start · green: strongest data carrier · grey: detected ticks",
                style = MaterialTheme.typography.labelSmall,
            )
            Column(Modifier.fillMaxWidth().height(150.dp).verticalScroll(rememberScrollState())) {
                Mono(r.report)
            }
            Text("decoder reasoning", style = MaterialTheme.typography.labelSmall)
            LazyColumn(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                items(r.events) { entry -> Mono(entry) }
            }
        } ?: Text(
            "Nothing loaded yet. Analyze the perfect \"Save message as WAV\" first — it must decode " +
                "cleanly. Then analyze a real recording: the differences are the channel.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

// ---- small helpers ----------------------------------------------------------

@Composable
private fun Mono(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
    )
}

@Composable
private fun TimelineGraph(r: Analyzer.Result, modifier: Modifier) {
    val maxMag = r.hops.maxOf { it.magnitudes.max() }.coerceAtLeast(1e-9)
    Canvas(modifier.height(180.dp).background(Color(0xFF14171C))) {
        val w = size.width
        val h = size.height
        fun x(sample: Long) = (sample.toFloat() / r.samples) * w
        fun y(mag: Double) = (1f - (mag / maxMag).toFloat()) * h * 0.95f

        for (t in r.ticks) {
            drawLine(
                Color(0xFF3A4149),
                Offset(x(t), 0f),
                Offset(x(t), h),
                strokeWidth = 1f,
            )
        }
        fun series(k: Int, color: Color) {
            val path = Path()
            r.hops.forEachIndexed { i, hop ->
                val px = x(hop.endSample)
                val py = y(hop.magnitudes[k - 1])
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, color, style = Stroke(width = 2f))
        }
        series(Carriers.CLOCK_A_K, Color(0xFFFFB300))
        series(Carriers.CLOCK_B_K, Color(0xFFFF6F00))
        series(Carriers.START_K, Color(0xFF2979FF))
        val dataPath = Path()
        r.hops.forEachIndexed { i, hop ->
            val px = x(hop.endSample)
            val py = y(hop.magnitudes.slice(Carriers.DATA_KS).max())
            if (i == 0) dataPath.moveTo(px, py) else dataPath.lineTo(px, py)
        }
        drawPath(dataPath, Color(0xFF43A047), style = Stroke(width = 2f))
    }
}

private fun chooseFile(save: Boolean, suggested: String? = null): File? {
    val dialog = FileDialog(Frame(), if (save) "Save WAV" else "Choose WAV", if (save) FileDialog.SAVE else FileDialog.LOAD)
    dialog.file = suggested
    dialog.isVisible = true
    val name = dialog.file ?: return null
    val dir = dialog.directory ?: return null
    return File(dir, name)
}
