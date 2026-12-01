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
  loopback: the mic hears the speaker), so the demo works without a phone —
  handy for rehearsal.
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
   at ~22% of the clock carrier, and above its own noise floor), so distance
   and volume stop mattering. The clock carrier disappearing ends the frame.
   Length, payload, checksum — then the additive checksum decides whether
   what arrived is a message or garbage (real corruption, e.g. a truck
   driving by, lands on the *screen* as `ERR checksum mismatch`, which is
   half the fun).

The honest limitation is worth showing too: a clock error ε shifts a
carrier by (its bin) · ε cycles per window, so **the high-frequency carriers
fail first** — 0.2% of clock error is fatal to b0 at 4.5 kHz while the clock barely
notices. Real modems track the pilot continuously for exactly this reason;
this demo gets away without it because phones and laptops agree on the second
to within ~100 ppm. The tests pin that boundary (`separateClockRunsSlow`).

## Files

- `shared/src/` — the whole protocol, pure Kotlin, shared by every app:
  `Carriers.kt` (roles and the Sidon-set placement), `Frames.kt` (byte ↔
  carrier mask, framing, checksum), `Signal.kt` (synthesis), `Goertzel.kt`
  (per-carrier filter),
  `SoundDecoder.kt` (the separate-clock state machine), `Utf8.kt` (the codec
  the web target forced into existence), `CarrierHistogram.kt` +
  `ReceiverPanel.kt` (the live histogram and receiver UI, shared).
- `desktop/src/` — transmitter UI, `Speaker.kt`/`Mic.kt` (JVM audio).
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
