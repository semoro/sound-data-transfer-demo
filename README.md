# Sound data transfer demo

Two computers that share **no wire, no clock, and no time base at all** can
still pass bytes — if the sender packs data into **distinct harmonics of one
fundamental** and ships its own clock inside the signal, the receiver can
synchronize on it, align to a start marker, and read one byte per symbol
using nothing but its local clock.

That is what a modem is: not modulation for its own sake, but a **clock
agreement smuggled through the channel**. A laptop speaker is the transmitter;
a phone, another laptop's mic, or a browser tab — each on its own clock —
decodes it live, with a histogram showing the harmonics as they arrive.

Built with the [Kotlin toolchain (Amper)](https://kotlin-toolchain.org):
one `shared` module holds the entire protocol (pure Kotlin), compiled to
JVM, Android, and WebAssembly.

## What's here

| module | role |
|---|---|
| `desktop` | transmitter: packs a message into harmonics, plays it, shows the packing live as a histogram. *Listen on mic* also makes it a receiver, so the loop closes on one machine |
| `android-app` | receiver on the phone: live histogram, receiver state machine, decoded frames |
| `web-app` | the whole demo in a browser tab, as WebAssembly: a **Send** tab (pack + play, with the live packing histogram) and a **Receive** tab (the same shared decoder, fed by the page's microphone capture) — [live on GitHub Pages](https://semoro.github.io/sound-data-transfer-demo/) |
| `shared` | the whole protocol: harmonic layout, framing, checksum, synthesis, Goertzel filtering, the separate-clock decoder, and the UI panel shared by all receivers |

## The packing: one harmonic, one role

Every carrier is a harmonic k·500 Hz of a single fundamental, and each
harmonic has a fixed role, so **the spectrum is the protocol**:

| k | frequency | role | on when |
|---|-----------|------|---------|
| 1 | 500 Hz | clock | whole frame — the receiver's only timing source |
| 2 | 1000 Hz | start | one symbol: "frame begins here" (like a UART start bit) |
| 3–10 | 1500–5000 Hz | data b7…b0 | one byte per symbol, on = 1, off = 0 |

A symbol is 120 ms, so f0·T = 60: **every harmonic completes an integer number
of cycles inside every symbol.** Two consequences:

1. Any two harmonics are orthogonal over *any* window of exactly one symbol
   — bit 3 doesn't leak into bit 5 even though the receiver's window isn't
   aligned to anything.
2. Symbols concatenate phase-continuously with zero bookkeeping: each symbol
   starts at phase 0 and ends at phase 0.

The frame is pilot-only lead-in ×2, start, length, payload bytes, additive
checksum, pilot-only tail — roughly 8 bytes/s over the air:

```text
clk    ────────┐┌──────┬────────────────────────┬────────┐┌────────
start  ────────┘│      │                        │        │└────────
data   ─────────┘      └ len │ b0 │ b1 │ … │ bN ┘ checksum└────────
```

## The separate clock

The receiver never knows when a frame starts. It slides a one-symbol analysis
window over the microphone stream, one sixteenth of a symbol at a time, and
runs a Goertzel filter per harmonic — ten single-frequency measurements, no
FFT, no knowledge of the future:

1. **Searching** — nothing but noise floor (which each harmonic tracks for
   itself). The moment the 500 Hz clock harmonic stands out, a frame is on
   the air.
2. **Syncing** — the start harmonic rises as the window slides into the start
   symbol. The receiver watches it peak and *stop peaking*; the window where
   it peaked defines symbol zero. Alignment error: under 1/16 of a symbol.
   This is the clock agreement being made, out of sound alone.
3. **Receiving** — from here the receiver just counts its own samples: one
   window per symbol, thresholds are relative (a data harmonic counts as "1"
   at ~22% of the clock harmonic, and above its own noise floor), so
   distance and volume stop mattering. The clock harmonic disappearing ends
   the frame. Length, payload, checksum — then the additive checksum decides
   whether what arrived is a message or garbage.

The honest limitation is worth pointing at too: a clock error ε shifts the
k-th harmonic by k·f0·T·ε cycles per window, so **the high harmonics fail
first** — 0.2% of clock error is fatal to b0 at 5 kHz while the clock itself
barely notices. Real modems track the pilot continuously for exactly this
reason; this demo gets away without it because phones and laptops agree on
the second to within ~100 ppm. The tests pin that boundary
(`separateClockRunsSlow`).

Making the shared code compile for the browser also forced the protocol to be
self-contained: the web has no `Charsets.UTF_8`, so the decoder carries its
own minimal UTF-8 codec (`Utf8.kt`) — like it carries its own clock.

## Running it

```bash
./kotlin test -p jvm                    # protocol tests, no hardware needed
./kotlin run --module desktop           # transmitter (or ./kotlin.bat on Windows)
./kotlin build                          # everything, incl. the Android APK
cd web-app && ./build-web.sh --serve    # browser receiver at 127.0.0.1:8097
```

Or just open the deployed copy:
<https://semoro.github.io/sound-data-transfer-demo/>

- **Browser app**: needs a browser with Wasm GC (Chrome 130+,
  Safari 18.2+, Firefox 134+). The **Receive** tab needs the microphone —
  click *Enable microphone* (`getUserMedia` demands a user gesture). The
  **Send** tab plays the frame through Web Audio; with the mic enabled, the
  same tab can hear itself, closing the loop inside one browser window. The
  page's JS is only plumbing: every JS↔wasm crossing is an exported function
  with primitive parameters — samples go in and out one `Double` at a time.
- **Desktop transmitter**: type a message, press *Send to speaker*. Moderate
  volume — a clipping speaker distorts the carriers into each other (the
  harmonics are related, so nonlinearity leaks bit 3 into bit 6, visible in
  the histogram as bars that shouldn't be there).
- **Android receiver**: the APK from `./kotlin build` lives in
  `build/tasks/_android-app_buildAndroidDebug/`; grant the microphone
  permission when asked.

## Files

- `shared/src/` — `Harmonics.kt` (roles), `Frames.kt` (byte ↔ harmonic mask,
  framing, checksum), `Signal.kt` (synthesis), `Goertzel.kt`
  (per-harmonic filter), `SoundDecoder.kt` (the separate-clock state
  machine), `Utf8.kt`, `HarmonicHistogram.kt` + `ReceiverPanel.kt`
  (the live histogram and receiver UI, shared).
- `desktop/src/` — transmitter UI, `Speaker.kt`/`Mic.kt` (JVM audio).
- `android-app/src/` — receiver UI, `AudioRecord` loop.
- `web-app/` — the demo as WebAssembly, with Send and Receive tabs:
  `index.html` (mic capture, Web Audio playback, the JS↔wasm sample pump),
  `build-web.sh` (assembles `dist/`: the wasm, its loaders, the skiko
  renderer from the local toolchain cache, vendored `@js-joda`),
  `serve.py` (correct MIME for `.wasm`/`.mjs`, no caching).
- `shared/test@jvm/` — end-to-end protocol tests.

---

*Originally built as a lecture demo for a course on how computers
communicate — the modem session. The full lecture write-up is in
[`sound-modem.md`](sound-modem.md).*
