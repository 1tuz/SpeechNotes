
// tinylid (spoken language ID) is part of the tinyasr module (tinylid.h in the same
// library): one wasm file for the ASR engine and this worker. {type:"init", wasm, model}
// -> {type:"ready", langs}; {type:"predict", id, x} -> {type:"probs", id, probs}
// (16 kHz mono, the clip's real length)
let ex, h, n;
onmessage = ev => {
  const m = ev.data;
  if (m.type === "init") {
    // The tinyasr module imports env.now; a single-threaded tinylid instance needs nothing else.
    ex = new WebAssembly.Instance(new WebAssembly.Module(m.wasm), { env: { now: () => performance.now() / 1000 } }).exports;
    const b = new Uint8Array(m.model), p = ex.tinylid_alloc(b.length);
    new Uint8Array(ex.memory.buffer, p, b.length).set(b);
    h = ex.tinylid_load(p, b.length); ex.tinylid_dealloc(p, b.length);
    n = ex.tinylid_num_languages(h);
    const langs = [];
    for (let i = 0; i < n; i++) { const s = new Uint8Array(ex.memory.buffer, ex.tinylid_language(h, i), 16); langs.push(new TextDecoder().decode(s.subarray(0, s.indexOf(0)))); }
    postMessage({ type: "ready", langs });
  } else if (m.type === "predict") {
    const a = ex.tinylid_alloc(m.x.length * 4), o = ex.tinylid_alloc(n * 4);
    new Float32Array(ex.memory.buffer, a, m.x.length).set(m.x);
    const rc = ex.tinylid_predict(h, a, m.x.length, 16000, 0, o);
    const probs = new Float32Array(ex.memory.buffer, o, n).slice();
    ex.tinylid_dealloc(a, m.x.length * 4); ex.tinylid_dealloc(o, n * 4);
    postMessage({ type: "probs", id: m.id, probs: rc === 0 ? probs : null });
  }
};
