package modem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.pow

/**
 * The protocol made visible: one bar per carrier, tallest bar scaled to
 * full height. The roles stay fixed — clock amber, start blue, data green —
 * so you can watch bytes being packed into (or recovered from) sound.
 * With truly linear audio the bars are exactly the sent bits; the honest
 * value of this histogram on real hardware is watching the *ghosts* —
 * off-carrier energy smeared in by the nonlinear path — miss the bars that
 * matter, by design.
 */
@Composable
fun CarrierHistogram(
    magnitudes: DoubleArray,
    modifier: Modifier = Modifier,
) {
    val max = magnitudes.max().coerceAtLeast(1e-9)
    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().height(200.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (k in 1..Carriers.COUNT) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    val frac = (magnitudes[k - 1] / max).coerceIn(0.0, 1.0).pow(0.6).toFloat()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(if (frac.isNaN()) 0.02f else frac.coerceAtLeast(0.02f))
                            .background(
                                color = when (k) {
                                    Carriers.CLOCK_A_K, Carriers.CLOCK_B_K -> Color(0xFFFFB300)
                                    Carriers.START_K -> Color(0xFF2979FF)
                                    else -> Color(0xFF43A047)
                                },
                                shape = RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp),
                            ),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (k in 1..Carriers.COUNT) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        Carriers.label(k),
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        style = TextStyle(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = when (k) {
                                Carriers.CLOCK_A_K, Carriers.CLOCK_B_K -> Color(0xFFFFB300)
                                Carriers.START_K -> Color(0xFF2979FF)
                                else -> Color(0xFF43A047)
                            },
                        ),
                    )
                    Text(
                        Carriers.freqLabel(k),
                        modifier = Modifier.fillMaxWidth(),
                        style = TextStyle(fontSize = 8.sp, fontFamily = FontFamily.Monospace),
                    )
                }
            }
        }
    }
}

/** One-line protocol caption shown above the histogram. */
@Composable
fun ProtocolCaption(modifier: Modifier = Modifier) {
    Text(
        "ticking clock: two carriers alternate every half-symbol · start · b7..b0 · 1 byte / 120 ms",
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall,
    )
}
