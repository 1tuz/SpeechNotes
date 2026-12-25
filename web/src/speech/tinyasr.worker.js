
// Recognition worker: tinyasr (WebAssembly), one Models per downloaded model, one Session per recording. All the
// session logic (streaming pass, re-decodes, Silero VAD, end of turn) is in the library; this only moves bytes and JSON.
let x = null;
const models = {};  // file -> tinyasr_models pointer
// Beam width of the full-context passes (0: the library's default, 4; 1: greedy, fastest).
// Live sessions run beam 4 with low_cpu: mid-sentence refreshes stay greedy (streaming
// text), sentence-end and finish passes decode with beam 4. Files transcribe at beam 4.
const LIVE_BEAM = 4, LIVE_LOW_CPU = 1, FILE_BEAM = 4;
let S = 0, M = 0;
// threads (tinyasr-mt.wasm, the page cross-origin isolated): the memory is shared with H helper workers that run the
// library's steps (its host parallel-for); else one thread and the module's own memory
let MEM = null, H = 0;
const ctl = new Int32Array(typeof SharedArrayBuffer === "function" ? new SharedArrayBuffer(64) : new ArrayBuffer(64));  // 0 step, 1 n, 2 next task, 3 helpers done, 4 task, 5 ctx
const SPIN = 2000;  // checks before sleeping (the next step usually comes within microseconds)
function parallel_for(n, task, ctx) {
  ctl[1] = n; ctl[4] = task; ctl[5] = ctx; Atomics.store(ctl, 2, 0); Atomics.store(ctl, 3, 0);
  Atomics.add(ctl, 0, 1); Atomics.notify(ctl, 0);
  for (;;) { const i = Atomics.add(ctl, 2, 1); if (i >= n) break; x.tinyasr_web_task(task, ctx, i); }
  // every helper reports once per step (all of them started before the first): ctx is not used after this returns
  for (let k = 0; Atomics.load(ctl, 3) < H; k++) if (k > SPIN) Atomics.wait(ctl, 3, Atomics.load(ctl, 3), 1);
}
const mem = () => new Uint8Array(MEM.buffer);
function put(b) { const p = x.tinyasr_alloc(b.length); mem().set(b, p); return [p, b.length]; }
function cstr(s) { return put(new TextEncoder().encode(s + "\0")); }
function str(p) { if (!p) return null; const m = mem(); let e = p; while (m[e]) e++; return new TextDecoder().decode(m.slice(p, e)); }
function free([p, n]) { x.tinyasr_dealloc(p, n); }
function withPcm(a, f) {
  const p = x.tinyasr_alloc(a.length * 4);
  new Float32Array(MEM.buffer, p, a.length).set(a);
  try { return f(p); } finally { x.tinyasr_dealloc(p, a.length * 4); }
}
let vad = null, para = null;

function load(file, buf) {
  if (models[file]) return;
  const a = put(new Uint8Array(buf)), v = put(vad), err = x.tinyasr_alloc(256);
  const m = x.tinyasr_load(a[0], a[1], v[0], v[1], err, 256);
  free(a); free(v);
  const e = str(err); x.tinyasr_dealloc(err, 256);
  if (!m) throw new Error(e || "could not load " + file);
  if (para) {
    const pb = put(para), pe = x.tinyasr_alloc(256);
    x.tinyasr_set_para(m, pb[0], pb[1], pe, 256);
    free(pb); x.tinyasr_dealloc(pe, 256);
  }
  if (H) x.tinyasr_set_parallel_for(m, x.tinyasr_web_parallel_for(), 0, H + 1);
  models[file] = m;
}
function stop() {
  if (!S) return;
  postMessage({ type: "events", ev: JSON.parse(str(x.tinyasr_session_finish(S))) });
  x.tinyasr_session_free(S); S = 0;
}

onmessage = ev => {
  const m = ev.data;
  try {
    if (m.type === "init") {
      const now = () => performance.now() / 1000;
      vad = new Uint8Array(m.vad);
      para = m.para ? new Uint8Array(m.para) : null;
      const single = () => {
        x = new WebAssembly.Instance(new WebAssembly.Module(m.wasm), { env: { now } }).exports;
        MEM = x.memory;
        postMessage({ type: "ready", threads: 1 });
      };
      if (m.mt && m.threads > 1 && self.crossOriginIsolated) {
        MEM = new WebAssembly.Memory({ initial: 1024, maximum: 16384, shared: true });  // the limits of build.sh
        const mod = new WebAssembly.Module(m.mt);
        x = new WebAssembly.Instance(mod, { env: { memory: MEM, now, parallel_for } }).exports;
        // each helper: its own 1 MiB stack (the main thread's size; tasks are shallow) and thread-local storage; ready
        // once all have started (they take steps only then)
        const STACK = 1 << 20, want = m.threads - 1, src = URL.createObjectURL(new Blob([m.helper], { type: "text/javascript" }));
        let up = 0, settled = false;
        const helpers = [];
        // watchdog: если helper-воркеры не поднялись за отведённое время, откат
        // на один поток вместо бесконечного ожидания «ready» от помощников
        const watchdog = setTimeout(() => {
          if (settled) return;
          settled = true;
          for (const w of helpers) w.terminate();
          URL.revokeObjectURL(src);
          single();
        }, 10_000);
        for (let k = 0; k < want; k++) {
          const w = new Worker(src), sp = x.tinyasr_alloc(STACK), tls = x.tinyasr_alloc(x.__tls_size.value);
          helpers.push(w);
          w.onmessage = () => {
            if (settled) return;
            if (++up === want) {
              settled = true; clearTimeout(watchdog); URL.revokeObjectURL(src);
              H = want; postMessage({ type: "ready", threads: H + 1 });
            }
          };
          w.postMessage({ mod, name: "tinyasr", memory: MEM, ctl, top: sp + STACK, tls, spin: SPIN });
        }
      } else single();
    } else if (m.type === "model") {
      const t = performance.now();
      load(m.file, m.buf);
      postMessage({ type: "loaded", file: m.file, ms: performance.now() - t });
    } else if (m.type === "start") {
      stop();
      M = models[m.file];
      const l = cstr(m.langs), s0 = m.start ? cstr(m.start) : null;
      S = x.tinyasr_session_new(M, l[0], s0 ? s0[0] : 0, x.tinyasr_clock(), LIVE_BEAM, LIVE_LOW_CPU);
      free(l); if (s0) free(s0);
    } else if (m.type === "replay") {
      // auto-detect switched the language: the old session is dropped (no events), a new one hears the recording so far
      if (S) { x.tinyasr_session_free(S); S = 0; }
      M = models[m.file];
      const l = cstr(m.langs), s0 = cstr(m.langs.split(",")[0]);  // start in the first language (the library orders by the model)
      S = x.tinyasr_session_new(M, l[0], s0[0], x.tinyasr_clock(), LIVE_BEAM, LIVE_LOW_CPU);
      free(l); free(s0);
      const ev = [];
      for (const c of m.chunks) ev.push(...JSON.parse(str(withPcm(c, p => x.tinyasr_session_push(S, p, c.length)))));
      postMessage({ type: "events", reset: true, ev });
      if (m.finish) stop();
    } else if (m.type === "audio") {
      if (S) postMessage({ type: "events", ev: JSON.parse(str(withPcm(m.x, p => x.tinyasr_session_push(S, p, m.x.length)))) });
    } else if (m.type === "stop") {
      stop(); postMessage({ type: "stopped" });
    } else if (m.type === "file") {
      stop();
      // Файловый API потоковый: чанки по 5 с уходят в движок, готовые куски
      // дренятся после каждого пуша; окно в памяти WASM ограничено (~2-3 МиБ)
      // даже для часовых записей. file handle и строка языка освобождаются
      // в finally: сбой посреди сегментов не должен течь в линейной памяти WASM.
      const t = performance.now();
      const totalSec = m.x.length / 16000;
      let l = null, f = 0;
      try {
        if (!models[m.file]) throw new Error("model is not loaded: " + m.file);
        l = cstr(m.langs);
        f = x.tinyasr_file_new(models[m.file], l[0], FILE_BEAM);
        if (!f) throw new Error("could not start file recognition");
        const drain = () => {
          for (let r; (r = x.tinyasr_file_next(f));) {
            postMessage({ type: "events", ev: [{ type: "commit", words: JSON.parse(str(r)) }] });
            postMessage({ type: "progress", done: totalSec > 0 ? Math.min(1, x.tinyasr_file_position(f) / totalSec) : 1, lang: str(x.tinyasr_file_lang(f)) });
          }
        };
        for (let off = 0; off < m.x.length; off += 80000) {
          const ch = m.x.subarray(off, Math.min(off + 80000, m.x.length));
          withPcm(ch, p => x.tinyasr_file_push(f, p, ch.length));
          drain();
          postMessage({ type: "progress", done: totalSec > 0 ? Math.min(1, x.tinyasr_file_position(f) / totalSec) : 1, lang: str(x.tinyasr_file_lang(f)) });
        }
        x.tinyasr_file_finish(f);
        drain();
        const lang = str(x.tinyasr_file_lang(f));
        const result = { type: "filedone", rtf: (performance.now() - t) / 1000 / totalSec, lang };
        if (m.returnPcm) postMessage({ ...result, pcm: m.x }, [m.x.buffer]);
        else postMessage(result);
      } finally {
        if (f) x.tinyasr_file_free(f);
        if (l) free(l);
      }
    }
  } catch (err) { postMessage({ type: "error", text: String(err && err.stack || err) }); }
};
