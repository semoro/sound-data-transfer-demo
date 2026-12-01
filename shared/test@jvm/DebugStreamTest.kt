package modem

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DebugStreamTest {

    @Test
    fun decoderReasoningSeesTicksSymbolsAndFrame() {
        val events = mutableListOf<String>()
        val ticks = mutableListOf<Long>()
        val frames = mutableListOf<SoundDecoder.FrameResult>()
        val decoder = SoundDecoder(44100, onDebug = { events.add(it) }, onTick = { ticks.add(it) })
        decoder.feed(Signal.synthesizeFrame(Frames.encode("debug me"), 44100)) { frames.add(it) }

        assertEquals(1, decoder.framesOk)
        assertEquals(1, frames.size)
        assertEquals("debug me", frames[0].text)
        assertTrue(ticks.size >= 4, "expected at least the lead-in and start ticks, got ${ticks.size}")
        assertTrue(events.any { it.contains("clock: ticking") })
        assertTrue(events.any { it.contains("tick at") })
        assertTrue(events.any { it.contains("start symbol found") })
        assertTrue(events.any { it.contains("sym 0") && it.contains("onMargin=") })
    }
}
