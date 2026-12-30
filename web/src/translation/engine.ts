import { WrenTokenizer, languageTag } from './tokenizer';

interface Kernel {
  memory: WebAssembly.Memory;
  model(): number;
  input(): number;
  encode(length: number): number;
  step(slot: number, position: number, token: number): number;
  fork(dst: number, src: number, count: number): void;
}

type Beam = { slot: number; ids: number[]; score: number };
const BOS = 2, EOS = 1;

// Bound BPE work before tokenizing, then split on tokens only if necessary.
function* chunks(text: string, tok: WrenTokenizer): Generator<number[]> {
  let rest = text.trim();
  while (rest) {
    let end = Math.min(rest.length, 400);
    if (end < rest.length) {
      const prefix = rest.slice(0, end);
      const boundary = Math.max(...['.', '?', '!'].map(c => prefix.lastIndexOf(c)));
      const space = prefix.lastIndexOf(' ');
      if (boundary >= 100) end = boundary + 1;
      else if (space > 0) end = space + 1;
      else if (/[\uDC00-\uDFFF]/.test(rest[end])) end--;
    }
    const ids = tok.encode(rest.slice(0, end).trim());
    if (ids.length > 254) {
      // Prefer a complete word or Unicode scalar to splitting a byte fallback.
      let cut = Math.floor(end / 2);
      while (cut > 1 && rest[cut] !== ' ') cut--;
      if (cut < end / 4) cut = Math.floor(end / 2);
      if (/[\uDC00-\uDFFF]/.test(rest[cut])) cut--;
      yield* chunks(rest.slice(0, cut), tok);
      end = cut;
    } else if (ids.length) yield ids;
    rest = rest.slice(end).trimStart();
  }
}

export async function loadEngine(wasm: ArrayBuffer, weights: Blob, tok: WrenTokenizer) {
  const { instance } = await WebAssembly.instantiate(wasm, { math: {
    exp: Math.exp, pow: Math.pow, sin: Math.sin, cos: Math.cos, tanh: Math.tanh,
  } });
  const k = instance.exports as unknown as Kernel;
  const target = new Uint8Array(k.memory.buffer, k.model(), weights.size);
  const reader = weights.stream().getReader();
  let at = 0;
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      target.set(value, at);
      at += value.length;
    }
  } finally { reader.releaseLock(); }
  if (at !== target.length) throw new Error('Веса Wren прочитаны не полностью.');

  function infer(src: number[], to: number) {
    new Int32Array(k.memory.buffer, k.input(), 256).set(src);
    if (!k.encode(src.length)) throw new Error('Не удалось обработать входной текст.');
    k.step(0, 0, BOS);
    let active: Beam[] = [{ slot: 0, ids: [], score: 0 }];
    let finished: Beam | undefined;
    const limit = Math.min(511, Math.floor(src.length * 2.2) + 25);
    for (let pos = 1; pos <= limit; pos++) {
      const candidates: Beam[] = [];
      for (const { slot, ids, score } of active) {
        const ptr = k.step(slot, pos, ids.at(-1) ?? to);
        if (!ptr) throw new Error('Не удалось получить следующий токен Wren.');
        const values = new Float32Array(k.memory.buffer, ptr, 8);
        for (let i = 0; i < 8; i += 2) {
          const id = values[i], probability = values[i + 1];
          if (!probability || id === BOS || id === 0 || (id === EOS && !ids.length)) continue;
          candidates.push({ slot, ids: [...ids, id], score: score + Math.log(probability) });
        }
      }
      candidates.sort((a, b) => b.score - a.score);
      // Beam width 2. A completed hypothesis participates in length-normalized ranking.
      const next: Beam[] = [];
      for (const item of candidates.slice(0, 2)) {
        if (item.ids.at(-1) !== EOS) next.push(item);
        else if (!finished || item.score / pos > finished.score / finished.ids.length) finished = item;
      }
      if (!next.length || candidates[0].ids.at(-1) === EOS) break;
      if (next.length === 2 && next[0].slot === next[1].slot) {
        next[1].slot = 1 - next[0].slot;
        k.fork(next[1].slot, next[0].slot, pos + 1);
      }
      active = next;
    }
    if (!finished) throw new Error('Wren не завершила перевод. Попробуйте сократить фразу.');
    const text = tok.decode(finished.ids).trim();
    if (!text) throw new Error('Wren вернула пустой перевод.');
    return text;
  }

  return (input: string, from: string, to: string) => {
    const source = languageTag(from), target = languageTag(to);
    if (source === target) throw new Error('Выберите два разных языка.');
    return input.split(/\r?\n/).map(line => Array.from(chunks(line, tok),
      ids => infer([source, ...ids, EOS], target)).join(' ')).join('\n');
  };
}
