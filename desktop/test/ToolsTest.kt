import modem.Frames
import modem.Signal
import modem.SoundDecoder
import kotlin.io.path.createTempFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The analysis tools must be trustworthy: a WAV written by "Save message as
 * WAV" reads back bit-close and, fed through the analyzer, decodes exactly
 * like the in-memory signal does.
 */
class ToolsTest {

    @Test
    fun wavRoundTripAndAnalyze() {
        val samples = Signal.synthesizeFrame(Frames.encode("reference"), 44100)

        val file = createTempFile("frame", ".wav").toFile()
        Wav.write(file, samples, 44100)
        val read = Wav.read(file)

        assertEquals(44100, read.sampleRate)
        assertEquals(samples.size, read.samples.size)
        for (i in samples.indices) {
            assertEquals(samples[i], read.samples[i], 1.0 / 16000) // 16-bit quantization only
        }

        val result = Analyzer.analyze(read.samples, read.sampleRate)
        assertEquals(1, result.frames.size)
        assertEquals("reference", result.frames[0].text)
        assertTrue(result.ticks.size >= 4, "expected the ticking clock to be visible, got ${result.ticks.size} ticks")
        assertTrue(result.events.any { it.contains("start symbol found") })
    }
}
