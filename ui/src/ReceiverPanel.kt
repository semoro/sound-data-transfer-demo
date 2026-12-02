package modem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The receiver's face, shared by the Android app and the browser (wasm)
 * app. Only the audio plumbing differs per platform — this panel just shows
 * the decoder's live state.
 */
@Composable
fun ReceiverPanel(
    magnitudes: DoubleArray,
    state: SoundDecoder.State,
    framesOk: Int,
    framesBad: Int,
    received: List<String>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            when (state) {
                SoundDecoder.State.SEARCHING -> "own clock running — waiting for the ticking clock channel..."
                SoundDecoder.State.SYNCING -> "clock ticks heard — waiting for the start symbol..."
                SoundDecoder.State.RECEIVING -> "frame locked — every slot re-aligned by its tick, loudest tone wins"
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        CarrierHistogram(magnitudes, Modifier.fillMaxWidth())
        ProtocolCaption()
        Text("frames ok: $framesOk · bad: $framesBad", style = MaterialTheme.typography.labelMedium)
        Text("received", style = MaterialTheme.typography.labelMedium)
        LazyColumn(modifier = Modifier.fillMaxWidth()) {
            items(received) { entry ->
                Text(
                    entry,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                    ),
                )
            }
        }
    }
}
