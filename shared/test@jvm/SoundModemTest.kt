package modem

import kotlin.math.min
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * End-to-end protocol tests: text -> symbols -> waveform -> SoundDecoder ->
 * text. No audio hardware involved — the same [Signal] the desktop speaker
 * plays is what the decoder hears.
 */
class SoundModemTest {

    private val sr = 44100

    private fun transmit(
        text: String,
        sampleRate: Int = sr,
        noise: Double = 0.0,
        seed: Long = 1,
    ): DoubleArray {
        val clean = Signal.synthesizeFrame(Frames.encode(text), sampleRate)
        if (noise == 0.0) return clean
        val rnd = Random(seed)
        return DoubleArray(clean.size) { clean[it] + rnd.nextDouble(-1.0, 1.0) * noise }
    }

    private fun decode(samples: DoubleArray, sampleRate: Int = sr): List<SoundDecoder.FrameResult> {
        val decoder = SoundDecoder(sampleRate)
        val frames = mutableListOf<SoundDecoder.FrameResult>()
        decoder.feed(samples) { frames.add(it) }
        return frames
    }

    @Test
    fun roundTripClean() {
        val frames = decode(transmit("Hello L7!"))
        assertEquals(1, frames.size)
        assertTrue(frames[0].checksumOk)
        assertEquals("Hello L7!", frames[0].text)
    }

    @Test
    fun roundTripNoisy() {
        val frames = decode(transmit("noisy but alive", noise = 0.05))
        assertEquals(1, frames.size)
        assertEquals("noisy but alive", frames[0].text)
    }

    @Test
    fun roundTripAfterSilence() {
        // a receiver that has been listening to a quiet room for a while
        val silence = DoubleArray(sr) // 1 s
        val frames = decode(silence + transmit("late arrival"))
        assertEquals(1, frames.size)
        assertEquals("late arrival", frames[0].text)
    }

    @Test
    fun separateClockRunsSlow() {
        // Receiver clock 300 ppm fast: it believes its hardware captures at
        // 44100*(1.0003) Hz while the samples actually arrive at 44100 Hz.
        // Clock error shifts a carrier by (its bin) * eps cycles per window,
        // so the high-frequency carriers are the fragile ones — 300 ppm is
        // the realistic worst case for phone/laptop audio (crystals are ~20
        // ppm, resampling chains a few hundred).
        val frames = decode(transmit("drifting clocks"), sampleRate = (sr * 1.0003).toInt())
        assertEquals(1, frames.size)
        assertEquals("drifting clocks", frames[0].text)
    }

    @Test
    fun separateClockRunsFast() {
        val frames = decode(transmit("drifting clocks"), sampleRate = (sr * 0.9997).toInt())
        assertEquals(1, frames.size)
        assertEquals("drifting clocks", frames[0].text)
    }

    @Test
    fun checksumCatchesCorruption() {
        val symbols = Frames.encode("corrupt me").toMutableList()
        // symbols: [lead, lead, start, length, payload..., checksum, tail]
        // flip one data bit inside the first payload symbol (bit k-1 = 3 is b7)
        symbols[4] = symbols[4] xor (1 shl 3)
        val frames = decode(Signal.synthesizeFrame(symbols, sr))
        assertEquals(1, frames.size)
        assertFalse(frames[0].checksumOk)
        assertNull(frames[0].text)
    }

    @Test
    fun streamingInOddChunks() {
        // the mic delivers whatever it feels like, whenever it feels like it
        val samples = DoubleArray(sr / 2) + transmit("chunky feed")
        val decoder = SoundDecoder(sr)
        val frames = mutableListOf<SoundDecoder.FrameResult>()
        val sizes = intArrayOf(1, 17, 441, 2048, 3)
        var i = 0
        var k = 0
        while (i < samples.size) {
            val n = min(sizes[k++ % sizes.size], samples.size - i)
            decoder.feed(samples.copyOfRange(i, i + n)) { frames.add(it) }
            i += n
        }
        assertEquals(1, frames.size)
        assertEquals("chunky feed", frames[0].text)
    }

    @Test
    fun twoFramesWithAGap() {
        val gap = DoubleArray(sr) // 1 s of silence between frames
        val frames = decode(transmit("first") + gap + transmit("second"))
        assertEquals(2, frames.size)
        assertEquals("first", frames[0].text)
        assertEquals("second", frames[1].text)
    }

    @Test
    fun speakerNonlinearityDoesNotCorrupt() {
        // Real audio paths are not linear: model a memoryless speaker + mic
        // with heavy 2nd- and 3rd-order distortion (the loud end of laptop
        // speaker DSP). This is the "harmonic echo" failure the demo had when
        // its carriers were a harmonic ladder: there, every pairwise sum and
        // difference of carriers is another carrier, so the distortion lands
        // straight on data bits. With the off-harmonic Sidon-set carriers,
        // every product lands between carriers, where the analysis window
        // crushes it.
        val clean = transmit("loud but clean")
        val distorted = DoubleArray(clean.size) {
            val x = clean[it]
            x + 0.25 * x * x + 0.15 * x * x * x
        }
        val frames = decode(distorted)
        assertEquals(1, frames.size)
        assertEquals("loud but clean", frames[0].text)
    }

    @Test
    fun clockTicksResyncAfterSplice() {
        // 30 ms of silence spliced in at a symbol boundary mid-frame: the
        // payload is intact but everything after shifts by a quarter symbol.
        // A free-running receiver stays misaligned for the rest of the frame;
        // the ticking clock re-aims the very next symbol window.
        val clean = transmit("tick tock tick")
        val n = Signal.symbolLength(sr)
        val spliceAt = 11 * n                 // a boundary between payload symbols
        val gap = DoubleArray(sr * 3 / 100)   // 30 ms of silence
        val frames = decode(clean.copyOfRange(0, spliceAt) + gap + clean.copyOfRange(spliceAt, clean.size))
        assertEquals(1, frames.size)
        assertEquals("tick tock tick", frames[0].text)
    }

    @Test
    fun droppedAudioIsNeverPretendedAway() {
        // ...but 30 ms of audio that goes missing mid-symbol is lost
        // content, not a timing problem. Whether that particular byte
        // garbles depends on what its neighbors carried (ISI can agree);
        // what the protocol guarantees is honesty: a single corrupted byte
        // can never pass an additive checksum (its delta is non-zero mod
        // 256), so the frame either still checks out or fails loudly —
        // a wrong message is never passed off as right.
        val clean = transmit("tick tock tick")
        val cutAt = clean.size / 2
        val dropped = clean.copyOfRange(0, cutAt) +
            clean.copyOfRange(cutAt + sr * 3 / 100, clean.size)
        val frames = decode(dropped)
        assertEquals(1, frames.size)
        val text = frames[0].text
        assertTrue(text == "tick tock tick" || text == null,
            "expected a clean decode or a checksum failure, got a silent corruption")
    }

    @Test
    fun byteMaskRoundTrip() {
        for (b in 0..255) {
            assertEquals(b, Frames.maskToByte(Frames.byteToMask(b)))
        }
    }
}
