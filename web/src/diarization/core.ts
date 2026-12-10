// Pure, deterministic diarization primitives. Time is in seconds at API boundaries.
export const RATE = 16000, WINDOW = 160000, HOP = 40000, FRAME = 270, CENTER = 495, FRAMES = 589;
const MASKS = [0, 1, 2, 4, 3, 5, 6];
export type Turn = { start: number; end: number; speakerId: number };
export type TimedWord = { text: string; join?: boolean; start?: number; end?: number };
export type SpeakerWord = TimedWord & { speakerId: number | null };
export type SpeakerVector = { window: number; vector: Float32Array };
export type LocalWindow = { offset: number; masks: Uint8Array; observations: number[] };
export function powerset(scores: ArrayLike<number>): Uint8Array {
  if (scores.length !== FRAMES * 7) throw new Error('Unexpected pyannote output shape');
  const masks = new Uint8Array(FRAMES);
  for (let i = 0; i < FRAMES; i++) {
    let best = 0;
    for (let j = 0; j < 7; j++) {
      if (!Number.isFinite(scores[i * 7 + j])) throw new Error('Invalid segmentation output');
      if (scores[i * 7 + j] > scores[i * 7 + best]) best = j;
    }
    masks[i] = MASKS[best];
  }
  return masks;
}
export function unit(v: ArrayLike<number>): Float32Array {
  if (v.length !== 192) throw new Error('Unexpected ReDimNet embedding shape');
  let sum = 0; for (let i = 0; i < v.length; i++) sum += v[i] * v[i];
  if (!Number.isFinite(sum) || sum < 1e-12) throw new Error('Invalid speaker embedding');
  return Float32Array.from(v, x => x / Math.sqrt(sum));
}
// Only exclusive speech is fed to ReDimNet; never embed an overlap or padding.
export function soloAudio(pcm: Float32Array, offset: number, masks: Uint8Array, local: number): Float32Array {
  const bit = 1 << local, ranges: [number, number][] = [];
  let total = 0;
  for (let i = 0; i < masks.length; i++) {
    if (masks[i] !== bit) continue;
    const a = Math.min(pcm.length, offset + CENTER + i * FRAME - FRAME / 2);
    const b = Math.min(pcm.length, a + FRAME);
    if (b <= a) continue;
    const last = ranges[ranges.length - 1];
    if (last && last[1] === a) last[1] = b; else ranges.push([a, b]);
    total += b - a;
  }
  if (total < RATE / 2) return new Float32Array(0);
  const out = new Float32Array(total); let at = 0;
  for (const [a, b] of ranges) { out.set(pcm.subarray(a, b), at); at += b - a; }
  return out;
}
// Average-linkage cosine clustering, cached nearest rows. Different local
// speakers from the same window cannot merge. The matrix is bounded by the
// existing 30-min import limit (~2160 observations, <19 MiB).
export function cluster(items: SpeakerVector[], threshold = 0.6): number[] {
  const n = items.length;
  if (n > 2200) throw new Error('Diarization observation limit exceeded');
  const d = new Float32Array(n * n), size = new Int32Array(n).fill(1);
  const parent = Int32Array.from({ length: n }, (_, i) => i);
  const active = new Uint8Array(n).fill(1);
  const vectors = items.map(x => unit(x.vector));
  for (let i = 0; i < n; i++) for (let j = i + 1; j < n; j++) {
    let dot = 0; for (let k = 0; k < 192; k++) dot += vectors[i][k] * vectors[j][k];
    d[i * n + j] = d[j * n + i] = items[i].window === items[j].window ? Infinity : Math.max(0, 1 - dot);
  }
  // Recompute nearest rows only if their previous candidate disappears or its
  // distance increases. Always select the globally closest active pair.
  const near = new Int32Array(n).fill(-1), best = new Float32Array(n).fill(Infinity);
  function refresh(i: number) {
    near[i] = -1; best[i] = Infinity;
    for (let j = 0; j < n; j++) if (i !== j && active[j] && d[i * n + j] < best[i]) {
      near[i] = j; best[i] = d[i * n + j];
    }
  }
  for (let i = 0; i < n; i++) refresh(i);
  for (;;) {
    let a = -1, distance = Infinity;
    for (let i = 0; i < n; i++) if (active[i] && best[i] < distance) { a = i; distance = best[i]; }
    if (a < 0 || distance > threshold) break;
    const b = near[a], keep = Math.min(a, b), drop = Math.max(a, b);
    for (let i = 0; i < n; i++) if (active[i] && i !== keep && i !== drop) {
      const x = d[keep * n + i], y = d[drop * n + i];
      const merged = (x * size[keep] + y * size[drop]) / (size[keep] + size[drop]);
      d[keep * n + i] = d[i * n + keep] = merged;
    }
    size[keep] += size[drop]; parent[drop] = keep; active[drop] = 0;
    for (let i = 0; i < n; i++) if (active[i]) {
      if (i === keep || near[i] === keep || near[i] === drop) refresh(i);
      else if (d[i * n + keep] < best[i]) { best[i] = d[i * n + keep]; near[i] = keep; }
    }
  }
  const ids = new Map<number, number>();
  return Array.from(parent, (_, i) => {
    let root = i; while (parent[root] !== root) root = parent[root];
    if (!ids.has(root)) ids.set(root, ids.size + 1);
    return ids.get(root)!;
  });
}
// Fuse overlapping windows only AFTER mapping their local labels to global IDs.
// A speaker with no valid embedding is unknown; never invent an ID for silence.
export function stitch(windows: LocalWindow[], ids: number[], samples: number): Turn[] {
  const turns: Turn[] = [], open = new Map<number, number>();
  let left = 0, right = 0;
  const weights = new Map<number, number>();
  for (let pos = 0; pos < samples; pos += FRAME) {
    const center = Math.min(samples - 0.5, pos + FRAME / 2);
    while (right < windows.length && windows[right].offset <= center) right++;
    while (left < right && windows[left].offset + WINDOW <= center) left++;
    weights.clear(); let total = 0, count = 0;
    for (let i = left; i < right; i++) {
      const w = windows[i], rel = center - w.offset;
      const frame = Math.max(0, Math.min(FRAMES - 1, Math.round((rel - CENTER) / FRAME)));
      const weight = Math.max(0.05, 1 - Math.abs(rel - WINDOW / 2) / (WINDOW / 2));
      const mask = w.masks[frame]; total += weight;
      const seen = new Set<number>();
      for (let k = 0; k < 3; k++) if (mask & (1 << k)) {
        count += weight;
        const id = ids[w.observations[k]];
        if (id !== undefined && !seen.has(id)) { seen.add(id); weights.set(id, (weights.get(id) || 0) + weight); }
      }
    }
    const wanted = total > 0 ? Math.min(2, Math.round(count / total)) : 0;
    const chosen = new Set([...weights].sort((a,b) => b[1] - a[1] || a[0] - b[0]).filter(x => x[1] >= total * 0.25).slice(0, wanted).map(x => x[0]));
    for (const [id, start] of open) if (!chosen.has(id)) { turns.push({start: start / RATE, end: pos / RATE, speakerId: id}); open.delete(id); }
    for (const id of chosen) if (!open.has(id)) open.set(id, pos);
  }
  for (const [id, start] of open) turns.push({start: start / RATE, end: samples / RATE, speakerId: id});
  turns.sort((a,b) => a.start-b.start || a.speakerId-b.speakerId);
  const order = new Map<number, number>();
  return turns.map(t => { if (!order.has(t.speakerId)) order.set(t.speakerId, order.size + 1); return {...t, speakerId: order.get(t.speakerId)!}; });
}
// Preserve all words and punctuation; unresolved/ambiguous words stay neutral.
export function assignWords(words: TimedWord[], turns: Turn[]): SpeakerWord[] {
  let previous: number | null = null, cursor = 0;
  return words.map(w => {
    if (w.join && (!Number.isFinite(w.start) || w.start === w.end)) return {...w, speakerId: previous};
    const a = w.start, b = w.end;
    if (a === undefined || b === undefined || !Number.isFinite(a) || !Number.isFinite(b) || b <= a) return {...w, speakerId: null};
    while (cursor < turns.length && turns[cursor].end <= a) cursor++;
    const durations = new Map<number, number>();
    for (let i = cursor; i < turns.length && turns[i].start < b; i++) {
      const t = turns[i], overlap = Math.max(0, Math.min(b, t.end) - Math.max(a, t.start));
      if (overlap) durations.set(t.speakerId, (durations.get(t.speakerId) || 0) + overlap);
    }
    const ranked = [...durations].sort((x,y) => y[1]-x[1] || x[0]-y[0]);
    previous = ranked.length && ranked[0][1] >= (b-a)*0.4 && (!ranked[1] || ranked[0][1] > ranked[1][1] + (b-a)*0.1) ? ranked[0][0] : null;
    return {...w, speakerId: previous};
  });
}
export async function diarize(pcm: Float32Array, segment: (x: Float32Array) => Promise<ArrayLike<number>>, embed: (x: Float32Array) => Promise<ArrayLike<number>>, progress: (fraction: number) => void = () => {}): Promise<Turn[]> {
  if (pcm.length > 1800 * RATE) throw new Error('Diarization supports up to 30 minutes');
  if (!pcm.length) return [];
  const windows: LocalWindow[] = [], vectors: SpeakerVector[] = [];
  const count = Math.max(1, Math.ceil((pcm.length - WINDOW) / HOP) + 1);
  for (let i = 0; i < count; i++) {
    const offset = i * HOP, chunk = new Float32Array(WINDOW);
    chunk.set(pcm.subarray(offset, offset + WINDOW));
    const masks = powerset(await segment(chunk)), observations = [-1,-1,-1];
    for (let local = 0; local < 3; local++) {
      const solo = soloAudio(pcm, offset, masks, local);
      if (solo.length) { observations[local] = vectors.length; vectors.push({window:i, vector: unit(await embed(solo))}); }
    }
    windows.push({offset, masks, observations}); progress((i + 1) / count * 0.95);
  }
  const result = stitch(windows, cluster(vectors), pcm.length); progress(1); return result;
}
