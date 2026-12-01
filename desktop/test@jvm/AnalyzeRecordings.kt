import java.io.File
import kotlin.test.Test

/**
 * Not really a test — a headless runner for the analyzer so recordings can
 * be diagnosed from the terminal:
 *
 *   ANALYZE_WAV=~/Downloads/mic.wav,~/Downloads/mic2.wav \
 *     ./kotlin test --module desktop \
 *       --include-test=AnalyzeRecordings.analyzeWavFromEnv --include-module=desktop
 *
 * Without the env var it does nothing.
 */
class AnalyzeRecordings {

    @Test
    fun analyzeWavFromEnv() {
        val raw = System.getenv("ANALYZE_WAV") ?: return
        for (p in raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }) {
            val f = File(p.replaceFirst("^~", System.getProperty("user.home")))
            println("======== ${f.name} ========")
            val wav = Wav.read(f)
            val r = Analyzer.analyze(wav.samples, wav.sampleRate)
            println(r.report)
            println("---- decoder reasoning (last 80 lines) ----")
            r.events.takeLast(80).forEach { println(it) }
        }
    }
}
