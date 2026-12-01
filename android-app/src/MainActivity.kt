package modem.android

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Switch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.ComponentActivity
import modem.Carriers
import modem.ReceiverPanel
import modem.SoundDecoder

/**
 * L7 demo, receiver side. The phone listens with its own clock — there is no
 * shared time base with the transmitter. It discovers the 500 Hz clock
 * carrier, aligns on the start carrier, and reads one byte per symbol off
 * the eight data carriers, showing the received spectrum as a histogram.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Receiver()
            }
        }
    }
}

private const val SAMPLE_RATE = 44100

@Composable
fun Receiver() {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
    }

    var showReasoning by remember { mutableStateOf(false) }
    val reasoning = remember { mutableStateListOf<String>() }
    var magnitudes by remember { mutableStateOf(DoubleArray(Carriers.COUNT)) }
    var state by remember { mutableStateOf(SoundDecoder.State.SEARCHING) }
    var framesOk by remember { mutableIntStateOf(0) }
    var framesBad by remember { mutableIntStateOf(0) }
    val received = remember { mutableStateListOf<String>() }

    LaunchedEffect(granted) {
        if (!granted) return@LaunchedEffect

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, 8192),
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            received.add("microphone unavailable")
            return@LaunchedEffect
        }
        val decoder = SoundDecoder(SAMPLE_RATE, onDebug = {
            reasoning.add(0, it)
            while (reasoning.size > 300) reasoning.removeAt(reasoning.size - 1)
        })
        record.startRecording()
        try {
            while (true) {
                val buf = ShortArray(2048)
                val n = record.read(buf, 0, buf.size)
                if (n <= 0) break
                val chunk = DoubleArray(n) { buf[it] / 32768.0 }
                decoder.feed(chunk) { frame ->
                    framesOk = decoder.framesOk
                    framesBad = decoder.framesBad
                    val text = frame.text
                    received.add(
                        0,
                        if (text != null) "OK \"$text\""
                        else "ERR checksum mismatch (${frame.bytes.size} garbled bytes)",
                    )
                }
                magnitudes = decoder.latestMagnitudes
                state = decoder.state
            }
        } finally {
            record.stop()
            record.release()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Sound modem — receiver", style = MaterialTheme.typography.headlineSmall)

        if (!granted) {
            Text(
                "The receiver needs the microphone to hear the transmitter's clock carrier.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = { launcher.launch(Manifest.permission.RECORD_AUDIO) }) {
                Text("Allow microphone")
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("decoder reasoning", style = MaterialTheme.typography.labelSmall)
                Switch(checked = showReasoning, onCheckedChange = { showReasoning = it })
            }
            if (showReasoning) {
                LazyColumn(modifier = Modifier.fillMaxWidth().height(120.dp)) {
                    items(reasoning) { entry ->
                        Text(entry, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 10.sp))
                    }
                }
            }
            ReceiverPanel(magnitudes, state, framesOk, framesBad, received)
        }
    }
}
