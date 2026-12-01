import modem.Frames
import modem.Goertzel
import modem.Harmonics
import modem.Signal
import java.io.ByteArrayOutputStream
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.math.roundToInt

/**
 * The transmitter: packs the message into harmonics and plays it on the
 * default speaker. After each symbol it reports the magnitudes the
 * receiver's Goertzel bank will see, so the histogram shows the real signal.
 */
object Speaker {
    private const val SAMPLE_RATE = 44100

    @Volatile
    var stopRequested = false
        private set

    private var line: SourceDataLine? = null

    fun stop() {
        stopRequested = true
        line?.stop()
    }

    /** Blocking — call from a worker thread. */
    fun play(message: String, onSymbol: (magnitudes: DoubleArray) -> Unit, onDone: () -> Unit) {
        stopRequested = false
        val format = AudioFormat(SAMPLE_RATE.toFloat(), 16, 1, true, true)
        val out = try {
            AudioSystem.getSourceDataLine(format).also { it.open(format, 8192) }
        } catch (e: Exception) {
            onDone()
            throw e
        }
        out.start()
        line = out
        try {
            for (symbol in Frames.encode(message)) {
                if (stopRequested) break
                val samples = Signal.synthesizeSymbol(symbol, SAMPLE_RATE)

                // 16-bit big-endian PCM
                val bytes = ByteArrayOutputStream(samples.size * 2)
                for (s in samples) {
                    val v = (s * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort()
                    bytes.write(v.toInt() shr 8 and 0xFF)
                    bytes.write(v.toInt() and 0xFF)
                }
                out.write(bytes.toByteArray(), 0, samples.size * 2)

                // what the receiver's ten Goertzel filters see for this symbol
                val magnitudes = DoubleArray(Harmonics.COUNT)
                for (k in 1..Harmonics.COUNT) {
                    magnitudes[k - 1] = Goertzel.magnitude(samples, Harmonics.freq(k), SAMPLE_RATE)
                }
                onSymbol(magnitudes)
            }
            out.drain()
        } finally {
            line = null
            out.stop()
            out.close()
            onDone()
        }
    }
}
