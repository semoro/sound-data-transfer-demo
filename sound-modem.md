# A modem is a clock agreement

Lecture demo for *How computers communicate* (L7), the modem part of the
lecture.

The idea, in one sentence: two computers that share **no wire, no clock, and
no time base at all** can still pass bytes — if the sender packs data into
**distinct carriers** and ships its own clock inside the
signal, the receiver can synchronize on it, align to a start marker, and read
one byte per symbol using nothing but its local clock.

That is what a modem is: not modulation for its own sake, but a **clock
agreement smuggled through the channel**. Everything else in this lecture —
UART start bits, I²C, Ethernet preamble — is a variation of the same problem
solved here with a speaker and a microphone.

## The demo

Every end of the demo runs the same shared protocol; only the audio plumbing
is per platform:

- **Desktop transmitter** (`./kotlin run --module desktop`): type a message,
  press *Send to speaker* — the laptop plays it. The histogram shows the
  packing live: one bar per carrier, clock amber, start blue, data green.
  *Listen on mic* turns the same laptop into its own receiver (a real
  loopback: the mic hears the speaker), and every receiver can stream the
  decoder's live reasoning (ticks, margins, abort reasons).
- **Android receiver** (APK from `./kotlin build`, in
  `build/tasks/_android-app_buildAndroidDebug/`): grant the microphone
  permission, hold the phone near the laptop. Status line walks through the
  receiver's state machine, the histogram shows what actually arrived,
  received frames accumulate in the log.
- **Browser app** (`web-app/`, compiled to WebAssembly):
  `web-app/build-web.sh --serve` assembles `web-app/dist/` and serves it at
  http://127.0.0.1:8097 — two tabs: **Send** packs a message into carriers
  and plays it through Web Audio (the live histogram follows each symbol on
  air), **Receive** is the same Kotlin decoder as the phone, fed by the
  page's mic capture. With the microphone enabled, the tab can hear itself —
  the whole modem inside one browser window. Needs a browser with Wasm GC
  (Chrome 130+, Safari 18.2+, Firefox 134+).

Protocol tests run without any hardware: `./kotlin test -p jvm` — the same
waveform the speaker plays is fed straight into the decoder, including noisy,
silence-prefixed, odd-chunked, and clock-drifted cases. Making the shared code
compile for the browser also forced the protocol to be self-contained: the
web has no `Charsets.UTF_8`, so the decoder carries its own minimal UTF-8
codec (`Utf8.kt`) — like it carries its own clock.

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

- `shared/src/` — the whole protocol, pure Kotlin, shared by every app:
  `Carriers.kt` (roles and the Sidon-set placement), `Frames.kt` (byte ↔
  carrier mask, framing, checksum), `Signal.kt` (synthesis), `Goertzel.kt`
  (per-carrier filter),
  `SoundDecoder.kt` (the tick-synced state machine), `Utf8.kt` (the codec
  the web target forced into existence), `CarrierHistogram.kt` +
  `ReceiverPanel.kt` (the live histogram and receiver UI, shared).
- `desktop/src/` — transmitter UI, `Speaker.kt`/`Mic.kt` (JVM audio),
  `Wav.kt` + `Analyzer.kt` (WAV I/O and the recording analysis tools:
  timeline, per-carrier levels, tick quality, auto-diagnosis).
- `android-app/src/` — receiver UI, `AudioRecord` loop.
- `web-app/` — the demo as WebAssembly, with Send and Receive tabs:
  `index.html` (mic capture, Web Audio playback, the JS↔wasm sample pump),
  `build-web.sh` (assembles `dist/`: the wasm, its loaders, the skiko
  renderer from the local maven cache, vendored `@js-joda`), `serve.py`
  (correct MIME for `.wasm`/`.mjs`, no caching).
- `shared/test@jvm/` — end-to-end protocol tests, no hardware needed.

## Running it

```bash
./kotlin run --module desktop     # transmitter (or ./kotlin.bat on Windows)
./kotlin test -p jvm              # protocol tests
./kotlin build                    # everything, incl. the Android APK
cd web-app && ./build-web.sh --serve   # browser app at 127.0.0.1:8097
```

Practical notes:

- First use of *Listen on mic* makes macOS ask for the microphone — that's
  the OS, not the app. On Android the app asks for `RECORD_AUDIO` itself.
- Moderate volume. A quiet laptop speaker keeps the carriers clean; a
  clipping one distorts them into each other. The carrier placement keeps
  low-order distortion products off the data bins (that's what the Sidon set
  is for), but a clipping speaker is a limit, not a linear channel — keep it
  moderate.
- Short messages (~10 bytes) fit in ~2 s; keep them under 255 bytes.
