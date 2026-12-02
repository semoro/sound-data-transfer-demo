# Sound data transfer demo

Two computers that share **no wire, no clock, and no time base at all** can
still pass bytes — if the sender packs data into **distinct carriers** and
ships its own clock inside the signal, the receiver can synchronize on it, align to a start marker, and read one byte per symbol
using nothing but its local clock.

That is what a modem is: not modulation for its own sake, but a **clock
agreement smuggled through the channel**. A laptop speaker is the transmitter;
a phone, another laptop's mic, or a browser tab — each on its own clock —
decodes it live, with a histogram showing the carriers as they arrive.

Built with the [Kotlin toolchain (Amper)](https://kotlin-toolchain.org):
one `shared` module holds the entire protocol (pure Kotlin), compiled to
JVM, Android, and WebAssembly.

## What's here

| module | role |
|---|---|
| `desktop` | transmitter: packs a message into carriers, plays it, shows the packing live as a histogram. *Listen on mic* makes it a receiver, and the *Analyze* tab decodes any WAV recording with the real decoder, plots the carrier timeline, and names the usual failures (clipping, response tilt, ghosts, tick jitter) |
| `android-app` | receiver on the phone: live histogram, receiver state machine, decoded frames |
| `web-app` | the demo as a **TypeScript + HTML** page (mobile-adaptive layout) over the Kotlin/Wasm protocol module — Send and Receive tabs, ~165 KB total, no UI framework, no skiko — [live on GitHub Pages](https://semoro.github.io/sound-data-transfer-demo/) |
| `shared` | the whole protocol: the FSK alphabet, framing, checksum, synthesis, Goertzel filtering, the tick-synced decoder |
| `ui` | the Compose histogram + receiver panel shared by the desktop and Android apps |

## The modulation: 16-tone FSK — the tone *is* the nibble

Sixteen tones form a serial alphabet; each 120 ms slot sounds exactly one of
them, and the sounding tone's index **is the 4-bit value** — on the
histogram, the bar that lights up literally shows the nibble being
transmitted. Data rate: one nibble per slot, ~4 bytes/s.

| k | frequency | role |
|---|-----------|------|
| 1 | 1433 Hz | clock A — first half of every slot |
| 2 | 1683 Hz | clock B — second half of every slot |
| 3 | 1867 Hz | start — one whole slot: "a frame begins here" |
| 4–19 | 1917–2775 Hz | FSK alphabet, tone index = nibble 0…15 |

Why FSK, after the earlier parallel (8 carriers, one byte per slot) design?
Measurements from real recordings: parallel on-off keying decides each bit
by *energy vs a threshold*, and speaker/mic response tilt put some carriers'
on-level right at the threshold — coin-flip decoding, checksum failures.
FSK decides by **argmax — the tones compete with each other**: noise and
tilt move all sixteen bars together and the comparison survives them.
Serial transmission also means only 2–3 tones sound at once, so each rides
at 0.35 amplitude (~13 dB more energy per decision than the parallel scheme
could afford), and intermodulation only needs checking for clock×data pairs,
not the full Sidon machinery of the parallel version.

Two rules from the earlier designs survive unchanged, and both come from
the same number — the slot T = 120 ms:

1. **Every carrier sits on an integer bin of the slot rate** (f = m/T), so
   each completes whole cycles per slot: mutual orthogonality over any
   one-slot window without a shared clock, and slots concatenate
   phase-continuously with zero bookkeeping.
2. **No intermodulation product of the tones that can sound together lands
   on another carrier.** Only clock×data pairs ever coexist, so only those
   products (a±b, 2a, 3a, 2a−b, 3a−b …) are verified off-bin — anything
   between carriers is invisible to the receiver, which measures only the
   nineteen bins the protocol lives on.

The frame is clock lead-in ×2, start, length (2 nibble slots), payload,
additive checksum, clock tail:

```text
clk A  ┌──────┐      ┌──────┐      ┌──────┐      ┌──────┐
clk B       └──────┘      └──────┘      └──────┘      └────
start  ──────┐  ┌────────────────────────────────────────────
FSK    ──────┘  └─ len │ payload nibbles… │ checksum ─────────
       every clock switch is a slot boundary
```

## The separate clock — with a tick inside it

The receiver never knows when a frame starts and shares no time base with
the transmitter. The signal carries everything it needs:

1. **Searching** — each carrier tracks its own noise floor; the moment the
   summed clock pair stands out of it, a frame is on the air.
2. **Hunting** — the clock channel alternates A, B, A, B every half-symbol,
   and the receiver measures both clock tones over half-symbol windows.
   Every sign flip means "a symbol boundary just crossed this window's
   center": a tick that locates the boundary to within 1/16 of a symbol.
   For each tick's symbol the receiver checks the start carrier; the symbol
   that answers is symbol zero. This is the clock agreement being made,
   out of sound alone.
3. **Receiving** — from then on, every symbol window is re-aimed by the
   freshest tick: alignment is re-established 8⅓ times per second and
   cannot drift. A missed tick costs one extrapolated symbol; the next
   tick re-aligns — 30 ms of silence spliced into the middle of a frame
   costs nothing (`clockTicksResyncAfterSplice`), while 30 ms of audio
   that goes *missing* mid-symbol is lost content, and the checksum says
   so (`droppedAudioFailsTheChecksum` — the protocol reports corruption,
   it never guesses). Thresholds stay relative — a data carrier counts
   as "1" at ~22% of the summed clock in the same window, and above its
   own noise floor — so distance and volume stop mattering. The clock
   going silent ends the frame.

The honest limitation is worth pointing at too: ticks fix alignment, not
frequency. A clock error ε shifts a carrier by (its bin) · ε cycles per
window, so **the high-frequency carriers fail first** — 0.2% of clock error
is fatal to b0 at 4.6 kHz while the clock barely notices. Real modems track
the pilot's frequency continuously for exactly this reason; this demo gets
away without it because phones and laptops agree on the second to within
~100 ppm. The tests pin that boundary (`separateClockRunsSlow`).

## Files

- `shared/src/` — `Carriers.kt` (roles and the Sidon-set placement),
  `Frames.kt` (byte ↔ carrier mask, framing, checksum), `Signal.kt`
  (synthesis), `Goertzel.kt` (per-carrier filter), `SoundDecoder.kt` (the
  tick-synced state machine), `Utf8.kt`, `CarrierHistogram.kt` +
  `ReceiverPanel.kt` (the live histogram and receiver UI, shared).
- `desktop/src/` — transmitter UI, `Speaker.kt`/`Mic.kt` (JVM audio),
  `Wav.kt` + `Analyzer.kt` (WAV I/O and the recording analysis tools:
  timeline, per-carrier levels, tick quality, auto-diagnosis).
- `android-app/src/` — receiver UI, `AudioRecord` loop.
- `web-app/` — TypeScript + HTML over the wasm protocol module:
  `src/app.ts` (tabs, histogram, mic capture, Web Audio playback, WAV
  recording), `index.html` (the mobile-adaptive layout), `web-app/src/main.kt`
  (the `@JsExport` bridge: nothing but the protocol), `build-web.sh`
  (assembles `dist/`: wasm + loaders + compiled TS — ~165 KB total),
  `serve.py` (correct MIME for `.wasm`/`.mjs`, no caching).
- `shared/test@jvm/` — end-to-end protocol tests.

---

*Originally built as a lecture demo for a course on how computers
communicate — the modem session. The full lecture write-up is in
[`sound-modem.md`](sound-modem.md).*
