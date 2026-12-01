import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread

/**
 * Optional loopback: the desktop can also be its own receiver via its mic.
 * Useful to demo (or smoke-test) the full loop without a phone, and fun to
 * watch the laptop hear its own speaker.
 */
object Mic {
    private const val SAMPLE_RATE = 44100

    @Volatile
    private var running = false

    private var line: TargetDataLine? = null

    /** Throws if the mic cannot be opened (denied, no hardware, ...). */
    fun start(onChunk: (DoubleArray) -> Unit) {
        stop()
        running = true
        val format = AudioFormat(SAMPLE_RATE.toFloat(), 16, 1, true, true)
        val inLine = AudioSystem.getTargetDataLine(format)
        inLine.open(format, 8192)
        inLine.start()
        line = inLine
        thread(isDaemon = true, name = "mic-reader") {
            try {
                val bytes = ByteArray(4096)
                while (running) {
                    val n = inLine.read(bytes, 0, bytes.size)
                    if (n <= 0) break
                    val chunk = DoubleArray(n / 2) { i ->
                        val hi = bytes[2 * i].toInt()
                        val lo = bytes[2 * i + 1].toInt()
                        (((hi shl 8) or (lo and 0xFF)).toShort()) / 32768.0
                    }
                    onChunk(chunk)
                }
            } finally {
                inLine.stop()
                inLine.close()
                line = null
            }
        }
    }

    fun stop() {
        running = false
        line?.let { if (it.isOpen) it.stop() }
    }
}
