// The browser side of the sound modem: TypeScript + HTML talking to the
// Kotlin/Wasm protocol module through a thin exported bridge. Everything
// visual lives here; everything DSP lives in the wasm.

/** The `@JsExport`ed surface of the Kotlin module (see web-app/src/main.kt). */
interface WasmBridge {
  startReceiver(sampleRate: number): void;
  feedSample(sample: number): void;
  sendFrame(message: string): number;
  pendingFrame(): number;
  sampleAt(index: number): number;
  setPlaybackProgress(sampleIndex: number): void;
  playbackEnded(): void;
  snapshot(): string;
  pollFrame(): string;
}

interface Snapshot {
  state: number;
  ok: number;
  bad: number;
  rx: number[];
  tx: number[];
}

interface FrameEvent {
  ok: boolean;
  text?: string;
  bytes: number;
}

// @ts-ignore — generated Kotlin/Wasm bridge module, no .d.ts for it
import * as wasm from "./web-app.mjs";
const app = wasm as unknown as WasmBridge;

// must match Carriers.BINS / Carriers.label in the shared Kotlin module
const FREQS = [1433, 1683, 1867, 1917, 1967, 2033, 2083, 2117, 2175, 2225,
  2325, 2392, 2450, 2492, 2542, 2583, 2650, 2708, 2775];
const ROLES = ["clk", "clk", "start",
  "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "A", "B", "C", "D", "E", "F"];
const COLORS = ["#FFB300", "#FFB300", "#2979FF",
  "#43A047", "#43A047", "#43A047", "#43A047", "#43A047", "#43A047", "#43A047",
  "#43A047", "#43A047", "#43A047", "#43A047", "#43A047", "#43A047", "#43A047",
  "#43A047", "#43A047"];
const CAPTION = "16-tone FSK, the tone is the nibble · ticking clock ×2 · start · 1 nibble / 120 ms · ~4 bytes/s";
const STATE_TEXT = [
  "own clock running — waiting for the ticking clock channel…",
  "clock ticks heard — waiting for the start symbol…",
  "frame locked — every slot re-aligned by its tick, loudest tone wins",
];

const SEND_RATE = 44100;

// ---- tiny DOM helpers -------------------------------------------------------

function el<T extends HTMLElement>(id: string): T {
  const e = document.getElementById(id);
  if (!e) throw new Error(`missing #${id}`);
  return e as T;
}

// ---- the histogram (one per direction) --------------------------------------

type Updater = (mags: number[]) => void;

function makeHistogram(container: HTMLElement): Updater {
  container.innerHTML = "";
  const bars: HTMLDivElement[] = [];
  ROLES.forEach((role, i) => {
    const col = document.createElement("div");
    col.className = "col";
    const barArea = document.createElement("div");
    barArea.className = "bars";
    const bar = document.createElement("div");
    bar.className = "bar";
    bar.style.background = COLORS[i];
    barArea.appendChild(bar);
    const roleLabel = document.createElement("div");
    roleLabel.className = "label role";
    roleLabel.style.color = COLORS[i];
    roleLabel.textContent = role;
    const freqLabel = document.createElement("div");
    freqLabel.className = "label freq";
    freqLabel.textContent = String(FREQS[i]);
    col.appendChild(barArea);
    col.appendChild(roleLabel);
    col.appendChild(freqLabel);
    container.appendChild(col);
    bars.push(bar);
  });
  return (mags: number[]) => {
    let max = 1e-9;
    for (const m of mags) if (m > max) max = m;
    mags.forEach((m, i) => {
      const frac = Math.pow(Math.max(m / max, 0), 0.6); // gamma: small stays visible
      bars[i].style.height = `${(frac * 100).toFixed(1)}%`;
    });
  };
}

// ---- state ------------------------------------------------------------------

const rxUpdate = makeHistogram(el("rx-histogram"));
const txUpdate = makeHistogram(el("tx-histogram"));
el("rx-caption").textContent = CAPTION;
el("tx-caption").textContent = CAPTION;

let tab: "receive" | "send" = "receive";

function showTab(which: "receive" | "send") {
  tab = which;
  el("tab-receive").classList.toggle("active", which === "receive");
  el("tab-send").classList.toggle("active", which === "send");
  el("receive-panel").classList.toggle("active", which === "receive");
  el("send-panel").classList.toggle("active", which === "send");
}
el("tab-receive").addEventListener("click", () => showTab("receive"));
el("tab-send").addEventListener("click", () => showTab("send"));

function addReceived(frame: FrameEvent) {
  const li = document.createElement("li");
  li.textContent = frame.ok
    ? `OK "${frame.text}"`
    : `ERR checksum mismatch (${frame.bytes} garbled bytes)`;
  const list = el("received-list");
  list.insertBefore(li, list.firstChild);
  while (list.children.length > 50) list.removeChild(list.lastChild!);
}

// ---- the render loop: poll the wasm, paint what it saw ---------------------

let lastState = -1;
function tick() {
  requestAnimationFrame(tick);
  const snap: Snapshot = JSON.parse(app.snapshot());
  for (;;) {
    const ev = app.pollFrame();
    if (!ev) break;
    addReceived(JSON.parse(ev) as FrameEvent);
  }
  if (snap.state !== lastState) {
    el("rx-state").textContent = STATE_TEXT[snap.state];
    lastState = snap.state;
  }
  el("rx-counters").textContent = `frames ok: ${snap.ok} · bad: ${snap.bad}`;
  (tab === "receive" ? rxUpdate : txUpdate)(tab === "receive" ? snap.rx : snap.tx);
}
requestAnimationFrame(tick);

// ---- audio: one graph for both directions -----------------------------------

let audioCtx: AudioContext | null = null;
const ac = (): AudioContext => (audioCtx ??= new AudioContext());

// ---- receive: the mic -------------------------------------------------------

let recording = false;
const recChunks: Float32Array[] = [];

el("mic-btn").addEventListener("click", async () => {
  const button = el<HTMLButtonElement>("mic-btn");
  button.disabled = true;
  try {
    // the browser's own processing (echo cancel, AGC) would smear the
    // harmonics — turn all of it off
    const stream = await navigator.mediaDevices.getUserMedia({
      audio: { echoCancellation: false, noiseSuppression: false, autoGainControl: false },
    });
    const ctx = ac();
    if (ctx.state === "suspended") await ctx.resume();
    app.startReceiver(ctx.sampleRate);

    const source = ctx.createMediaStreamSource(stream);
    // ScriptProcessorNode is deprecated but exactly right here: it hands us
    // every sample exactly once, on the main thread.
    const processor = ctx.createScriptProcessor(4096, 1, 1);
    processor.onaudioprocess = (e) => {
      const data = e.inputBuffer.getChannelData(0);
      for (let i = 0; i < data.length; i++) app.feedSample(data[i]);
      if (recording && recChunks.reduce((a, c) => a + c.length, 0) < 30 * ctx.sampleRate) {
        recChunks.push(new Float32Array(data));
      }
    };
    source.connect(processor);
    // a ScriptProcessor only runs while connected to a destination — sink it
    // into a muted gain node so the mic is never played back.
    const sink = ctx.createGain();
    sink.gain.value = 0;
    processor.connect(sink);
    sink.connect(ctx.destination);

    el("mic-status").textContent = `listening — receiver clock: ${ctx.sampleRate} Hz`;
    el<HTMLButtonElement>("rec-btn").disabled = false;
  } catch (err) {
    el("mic-status").textContent = `microphone failed: ${err}`;
    button.disabled = false;
  }
});

// ---- record what the mic hears, for offline analysis in the desktop tools --

el("rec-btn").addEventListener("click", () => {
  recording = !recording;
  el("rec-btn").textContent = recording ? "stop" : "record";
  if (!recording && recChunks.length) el<HTMLButtonElement>("save-btn").disabled = false;
});

el("save-btn").addEventListener("click", () => {
  if (!recChunks.length) return;
  const rate = ac().sampleRate;
  const len = recChunks.reduce((a, c) => a + c.length, 0);
  const buf = new ArrayBuffer(44 + len * 2);
  const v = new DataView(buf);
  const str = (o: number, s: string) => { for (let i = 0; i < s.length; i++) v.setUint8(o + i, s.charCodeAt(i)); };
  str(0, "RIFF"); v.setUint32(4, 36 + len * 2, true); str(8, "WAVE"); str(12, "fmt ");
  v.setUint32(16, 16, true); v.setUint16(20, 1, true); v.setUint16(22, 1, true);
  v.setUint32(24, rate, true); v.setUint32(28, rate * 2, true);
  v.setUint16(32, 2, true); v.setUint16(34, 16, true);
  str(36, "data"); v.setUint32(40, len * 2, true);
  let off = 44;
  for (const c of recChunks) for (let i = 0; i < c.length; i++) {
    const s = Math.max(-1, Math.min(1, c[i]));
    v.setInt16(off, s < 0 ? s * 0x8000 : s * 0x7fff, true);
    off += 2;
  }
  const a = document.createElement("a");
  a.href = URL.createObjectURL(new Blob([buf], { type: "audio/wav" }));
  a.download = "mic-recording.wav";
  a.click();
});

// ---- send: pull the waveform out of the wasm and play it --------------------

let sending = false;

el("send-btn").addEventListener("click", () => {
  const message = el<HTMLInputElement>("message").value.trim();
  if (!message || sending) return;
  const n = app.sendFrame(message);
  if (!n) return;
  sending = true;
  el<HTMLButtonElement>("send-btn").textContent = "on air…";
  pumpFrame(n);
});

async function pumpFrame(n: number) {
  try {
    const ctx = ac();
    if (ctx.state === "suspended") await ctx.resume();
    const raw = new Float32Array(n);
    for (let i = 0; i < n; i++) raw[i] = app.sampleAt(i);
    const buffer = ctx.createBuffer(1, n, SEND_RATE); // Web Audio resamples to ctx.rate
    buffer.copyToChannel(raw, 0);
    const node = ctx.createBufferSource();
    node.buffer = buffer;
    node.connect(ctx.destination);
    node.start();
    const t0 = ctx.currentTime;
    const step = () => {
      const i = Math.round((ctx.currentTime - t0) * SEND_RATE);
      if (i >= n) {
        app.playbackEnded();
        sending = false;
        el<HTMLButtonElement>("send-btn").textContent = "Send to speaker";
        return;
      }
      app.setPlaybackProgress(i);
      requestAnimationFrame(step);
    };
    requestAnimationFrame(step);
  } catch (err) {
    app.playbackEnded();
    sending = false;
    el<HTMLButtonElement>("send-btn").textContent = "Send to speaker";
    el("mic-status").textContent = `playback failed: ${err}`;
  }
}
