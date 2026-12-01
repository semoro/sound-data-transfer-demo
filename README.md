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
| `desktop` | transmitter: packs a message into carriers, plays it, shows the packing live as a histogram. *Listen on mic* also makes it a receiver, so the loop closes on one machine |
| `android-app` | receiver on the phone: live histogram, receiver state machine, decoded frames |
| `web-app` | the whole demo in a browser tab, as WebAssembly: a **Send** tab (pack + play, with the live packing histogram) and a **Receive** tab (the same shared decoder, fed by the page's microphone capture) — [live on GitHub Pages](https://semoro.github.io/sound-data-transfer-demo/) |
| `shared` | the whole protocol: off-harmonic carrier layout, framing, checksum, synthesis, Goertzel filtering, the separate-clock decoder, and the UI panel shared by all receivers |

## The packing: one carrier, one role

Every carrier is a distinct frequency, and each has a fixed role, so **the
spectrum is the protocol**:

| k | frequency | role | on when |
|---|-----------|------|---------|
| 1 | 1550 Hz | clock | whole frame — the receiver's only timing source |
| 2 | 1933 Hz | start | one symbol: "frame begins here" (like a UART start bit) |
| 3–10 | 2308–4508 Hz | data b7…b0 | one byte per symbol, on = 1, off = 0 |

Two rules place the carriers, and both come from the same number: the symbol
T = 120 ms.

1. **Every carrier sits on an integer bin of the symbol rate** (f = m/T for
   an integer m). Each carrier then completes exactly m cycles inside every
   symbol, which makes all ten carriers mutually orthogonal over *any*
   window of exactly one symbol — no shared clock needed — and lets symbols
   concatenate phase-continuously with zero bookkeeping.
2. **The carriers are deliberately not harmonics of each other.** Real audio
   paths are not linear — laptop speaker DSP, mic preamps — and a nonlinear
   channel multiplies tones together. On a harmonic ladder (500, 1000,
   1500 …) every pairwise sum and difference is another rung of the same
   ladder: intermodulation lands *exactly on* data bits, and the receiver
   reads ghosts as ones. The demo learned this the fun way — its first
   version was a harmonic ladder and real speakers kept feeding it echoes.
   The bins here form a **Sidon set** (all pairwise sums distinct, no three
   in arithmetic progression): no low-order product of the audio path —
   m_i+m_j, m_i−m_j, 2m_i, 2m_i−m_j, m_i+m_j−m_k, 3m_i — can land on a
   carrier. Products that land *between* carriers don't matter: the receiver
   only measures the ten bins the protocol lives on, and a tone one bin away
   reads as zero. The `speakerNonlinearityDoesNotCorrupt` test pins this by
   distorting the whole frame with 2nd- and 3rd-order nonlinearity before
   decoding.

The frame is clock-only lead-in ×2, start, length, payload bytes, additive
checksum, clock-only tail — roughly 8 bytes/s over the air:

```text
clk    ────────┐┌──────┬────────────────────────┬────────┐┌────────
start  ────────┘│      │                        │        │└────────
data   ─────────┘      └ len │ b0 │ b1 │ … │ bN ┘ checksum└────────
```

## The separate clock

The receiver never knows when a frame starts. It slides a one-symbol analysis
window over the microphone stream, one sixteenth of a symbol at a time, and
runs a Goertzel filter per carrier — ten single-frequency measurements, no
FFT, no knowledge of the future:

1. **Searching** — nothing but noise floor (which each carrier tracks for
   itself). The moment the 1550 Hz clock carrier stands out, a frame is on
   the air.
2. **Syncing** — the start carrier rises as the window slides into the start
   symbol. The receiver watches it peak and *stop peaking*; the window where
   it peaked defines symbol zero. Alignment error: under 1/16 of a symbol.
   This is the clock agreement being made, out of sound alone.
3. **Receiving** — from here the receiver just counts its own samples: one
   window per symbol, thresholds are relative (a data carrier counts as "1"
   at ~22% of the clock carrier, and above its own noise floor), so
   distance and volume stop mattering. The clock carrier disappearing ends
   the frame. Length, payload, checksum — then the additive checksum decides
   whether what arrived is a message or garbage.

The honest limitation is worth pointing at too: a clock error ε shifts a
carrier by (its bin) · ε cycles per window, so **the high-frequency carriers
fail first** — 0.2% of clock error is fatal to b0 at 4.5 kHz while the clock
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
  volume — the carrier placement keeps low-order distortion products off
  the data bins (that's the Sidon set doing its job), but a clipping speaker
  is a limit, not a linear channel.
- **Android receiver**: the APK from `./kotlin build` lives in
  `build/tasks/_android-app_buildAndroidDebug/`; grant the microphone
  permission when asked.

## Files

- `shared/src/` — `Carriers.kt` (roles and the Sidon-set placement),
  `Frames.kt` (byte ↔ carrier mask, framing, checksum), `Signal.kt`
  (synthesis), `Goertzel.kt` (per-carrier filter), `SoundDecoder.kt` (the
  separate-clock state machine), `Utf8.kt`, `CarrierHistogram.kt` +
  `ReceiverPanel.kt` (the live histogram and receiver UI, shared).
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
