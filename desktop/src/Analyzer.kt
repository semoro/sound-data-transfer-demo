import modem.Carriers
import modem.Goertzel
import modem.Signal
import modem.SoundDecoder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Offline analysis of a recording: decodes it with the real decoder (debug
 * stream on), sweeps the carrier timeline hop by hop like the decoder does,
 * and turns the numbers into named diagnoses — clipping, response tilt,
 * ghosts, weak ticks — so "it doesn't work" becomes "the 4.6 kHz carrier
 * rides at 0.2x the clock".
 */
object Analyzer {

    class Hop(val endSample: Long, val magnitudes: DoubleArray) // index k-1, k = 1..COUNT

    class Result(
        val sampleRate: Int,
        val samples: Int,
        val peak: Double,
        val rms: Double,
        val hops: List<Hop>,
        val ticks: List<Long>,
        val frames: List<SoundDecoder.FrameResult>,
        val events: List<String>,
        val report: String,
    )

    fun analyze(samplesIn: DoubleArray, sampleRate: Int): Result {
        if (samplesIn.isEmpty()) {
            return Result(
                sampleRate, 0, 0.0, 0.0, emptyList(), emptyList(), emptyList(), emptyList(),
                "DIAGNOSIS: EMPTY RECORDING — the header says ${sampleRate} Hz but there is " +
                    "not a single sample. The recording pipeline captured nothing.",
            )
        }
        val winLen = Signal.symbolLength(sampleRate)
        val hop = (winLen / 16).coerceAtLeast(1)

        var peak = 0.0
        var energy = 0.0
        for (s in samplesIn) {
            val a = abs(s)
            if (a > peak) peak = a
            energy += s * s
        }
        val rms = sqrt(energy / samplesIn.size.coerceAtLeast(1))

        // carrier timeline, hop by hop — exactly what the receiver measures
        val hops = ArrayList<Hop>()
        val window = DoubleArray(winLen)
        var end = winLen.toLong()
        while (end <= samplesIn.size) {
            samplesIn.copyInto(window, 0, (end - winLen).toInt(), end.toInt())
            val mags = DoubleArray(Carriers.COUNT)
            for (k in 1..Carriers.COUNT) {
                mags[k - 1] = Goertzel.magnitude(window, Carriers.freq(k), sampleRate)
            }
            hops.add(Hop(end, mags))
            end += hop
        }

        // decode with the real decoder, capturing its reasoning
        val events = ArrayList<String>()
        val ticks = ArrayList<Long>()
        val frames = ArrayList<SoundDecoder.FrameResult>()
        val decoder = SoundDecoder(
            sampleRate,
            onDebug = { events.add(it) },
            onTick = { ticks.add(it) },
        )
        decoder.feed(samplesIn) { frames.add(it) }

        val report = buildReport(sampleRate, samplesIn, peak, rms, hops, ticks, frames)
        return Result(sampleRate, samplesIn.size, peak, rms, hops, ticks, frames, events, report)
    }

    private fun buildReport(
        sampleRate: Int,
        samples: DoubleArray,
        peak: Double,
        rms: Double,
        hops: List<Hop>,
        ticks: List<Long>,
        frames: List<SoundDecoder.FrameResult>,
    ): String {
        val winLen = Signal.symbolLength(sampleRate)
        val lines = ArrayList<String>()
        lines += "recording: ${"%.2f".fmt(samples.size.toDouble() / sampleRate)} s @ ${sampleRate} Hz, " +
            "peak ${"%.2f".fmt(peak)}, rms ${"%.3f".fmt(rms)}"
        if (peak > 0.99) lines += "DIAGNOSIS: CLIPPING — the recording hits full scale; " +
            "lower the volume and try again"
        if (peak in 0.0..0.3) lines += "DIAGNOSIS: QUIET CAPTURE (peak ${"%.2f".fmt(peak)}) — " +
            "raise the volume or move the mic closer; every decision margin narrows with it"
        lines += "ticks: ${ticks.size}" + tickQuality(ticks, winLen)

        // per-carrier on/off levels: split hop magnitudes per carrier into
        // "on" (top third) and "off" (bottom third) populations
        val onLevels = DoubleArray(Carriers.COUNT)
        val offLevels = DoubleArray(Carriers.COUNT)
        for (k in 1..Carriers.COUNT) {
            val mags = hops.map { it.magnitudes[k - 1] }.sorted()
            if (mags.isEmpty()) continue
            val third = (mags.size / 3).coerceAtLeast(1)
            onLevels[k - 1] = mags.takeLast(third).average()
            offLevels[k - 1] = mags.take(third).average()
        }
        val clockLevel = onLevels[Carriers.CLOCK_A_K - 1].coerceAtLeast(1e-9) +
            onLevels[Carriers.CLOCK_B_K - 1]
        if (clockLevel < 5.0 && ticks.isEmpty()) {
            lines += "DIAGNOSIS: NO CLOCK HEARD — neither 1500/1867 Hz pair stands out; " +
                "check that the transmitter actually played, mic input, and volume"
        }
        lines += "carrier levels (on, as multiples of the summed clock):"
        for (k in 1..Carriers.COUNT) {
            val ratio = onLevels[k - 1] / clockLevel
            val ghost = offLevels[k - 1] / clockLevel
            val name = "${Carriers.freqLabel(k)} ${Carriers.label(k)}"
            val flags = buildString {
                if (k in Carriers.DATA_KS && ratio in 0.0..0.35) append("  <- WEAK: response tilt, " +
                    "below the 0.22 decision ratio; raise volume or move the mic")
                if (k in Carriers.DATA_KS && ghost > 0.25) append("  <- GHOSTS: 'off' level $ghost x clock — " +
                    "distortion or interference on this carrier")
            }
            lines += "  ${name.padEnd(12)} ${"%.2f".fmt(ratio)}  (off: ${"%.2f".fmt(ghost)})$flags"
        }

        lines += "decoded frames: ${frames.size}" +
            if (frames.isEmpty()) " — none; the decoder never got through the start symbol" else ""
        for (fr in frames) {
            lines += if (fr.checksumOk) "  OK: \"${fr.text}\"" else "  CORRUPT: checksum mismatch (${fr.bytes.size} bytes)"
        }
        if (frames.any { !it.checksumOk }) {
            lines += "DIAGNOSIS: PARTIAL CORRUPTION — symbols arrived but bits were marginal. " +
                "Check: macOS mic mode (Voice Isolation warps the spectrum — use Standard), " +
                "system volume (this capture peaked at ${"%.2f".fmt(peak)}), and distance."
        }
        return lines.joinToString("\n")
    }

    private fun tickQuality(ticks: List<Long>, winLen: Int): String {
        if (ticks.size < 3) return " — too few to judge"
        val intervals = ticks.zipWithNext { a, b -> (b - a).toDouble() / winLen }
            .filter { it in 0.5..2.0 } // sub-half-symbol flips are rejected doubles; >2 = silence gaps
        val sorted = intervals.sorted()
        val med = sorted[sorted.size / 2]
        val worst = maxOf(
            abs(sorted.first() - med),
            abs(sorted.last() - med),
        )
        return " (intervals ${"%.2f".fmt(sorted.first())}..${"%.2f".fmt(sorted.last())} symbols, " +
            "median ${"%.2f".fmt(med)}, worst deviation ${"%.2f".fmt(worst)})" +
            if (worst > 0.15) "  <- TICK JITTER: symbol timing unstable (recording dropouts?)" else ""
    }

    private fun String.fmt(v: Double): String {
        // two decimals without String.format, common-style
        val neg = v < 0
        val r = (abs(v) * 100).roundToInt()
        val s = if (r % 100 == 0) "${r / 100}" else if (r % 10 == 0) "${r / 100.0}" else "${r / 100.0}"
        return if (neg) "-$s" else s
    }
}
