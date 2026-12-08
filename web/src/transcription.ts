import { gunzipSync } from 'fflate';
import { db } from './db';
import { attachments, type AttachmentRef } from './attachments';

export type Word = { text: string; join?: boolean };
export function transcriptWords(words: Word[]): string {
  let result = '';
  for (const word of words) {
    if (!word.text) continue;
    if (word.text.startsWith('\n')) result += word.text;
    else result += (result && !result.endsWith('\n') && !word.join ? ' ' : '') + word.text;
  }
  return result;
}
export function selectLanguage(languages: string[], scores: ArrayLike<number>): string | null {
  const i = Array.from(scores).reduce((best, value, index, values) => value > values[best] ? index : best, 0);
  return scores[i] >= 0.85 && ['ru', 'en', 'uk'].includes(languages[i]) ? languages[i] : null;
}
const base = 'https://raw.githubusercontent.com/dkaraush/tinyasr/70dc7786290e6481693242ab9f296b6e446576e1/models/';
export const models = [
  { name: 'en-ru-uk.tzf', archive: '5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53', hash: '78ab8bfdf294829dcc804ec9403283bb9ce4e69483ea59812c49ea5934b7ee69' },
  { name: 'silero_vad.onnx', archive: '4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13', hash: 'f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31' },
  { name: 'tinylid.bin', archive: 'bdbe2aa4284e50a3e925e9d691288dfc1a5e30ae17a4239683029a191ba773c5', hash: '866dcbc28e0c02df2ef06bed564d0b94ccb7c680baa835fcc3f06ab01e7c123b' },
] as const;
async function hash(data: Uint8Array): Promise<string> {
  const copy = new Uint8Array(data);
  return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', copy.buffer))).map(b => b.toString(16).padStart(2, '0')).join('');
}
export async function modelFile(spec: typeof models[number], status: (text: string) => void): Promise<ArrayBuffer> {
  const existing = await db.models.get(spec.name);
  if (existing) {
    try { const bytes = new Uint8Array(await (await attachments.get(existing.ref)).arrayBuffer()); if (await hash(bytes) === spec.hash) return bytes.buffer; } catch { /* Re-fetch an unavailable cached model. */ }
  }
  status(`Загрузка модели ${spec.name}…`);
  const response = await fetch(spec.name === 'tinylid.bin' ? 'https://raw.githubusercontent.com/dkaraush/tinylid/5fea3f090665ecec763589a5b1c5af43595e3e6d/tinylid.bin.gz' : base + spec.name + '.gz');
  if (!response.ok) throw new Error(`Не удалось загрузить модель: HTTP ${response.status}`);
  const total = Number(response.headers.get('content-length')) || 0;
  let compressed: Uint8Array;
  if (response.body) {
    const reader = response.body.getReader(), chunks: Uint8Array[] = [];
    let received = 0;
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      chunks.push(value); received += value.byteLength;
      status(total ? `Загрузка ${spec.name}: ${Math.round(received / total * 100)}%` : `Загрузка ${spec.name}: ${(received / 1048576).toFixed(1)} МБ`);
    }
    compressed = new Uint8Array(received);
    let offset = 0; for (const chunk of chunks) { compressed.set(chunk, offset); offset += chunk.byteLength; }
  } else compressed = new Uint8Array(await response.arrayBuffer());
  if (await hash(compressed) !== spec.archive) throw new Error('Контрольная сумма загруженной модели не совпадает.');
  status(`Проверка модели ${spec.name}…`);
  const bytes = gunzipSync(compressed);
  if (await hash(bytes) !== spec.hash) throw new Error('Контрольная сумма модели не совпадает.');
  const ref = await attachments.put(new Blob([new Uint8Array(bytes)]), spec.name);
  try { await db.models.put({ id: spec.name, ref }); }
  catch (error) { await attachments.remove(ref).catch(() => {}); throw error; }
  if (existing) await attachments.remove(existing.ref as AttachmentRef).catch(() => {});
  return new Uint8Array(bytes).buffer;
}
export async function detectLanguage(pcm: Float32Array, model: ArrayBuffer): Promise<string | null> {
  const response = await fetch(`${import.meta.env.BASE_URL}asr/tinylid.wasm`);
  if (!response.ok) throw new Error('Не удалось загрузить определение языка.');
  const wasm = await response.arrayBuffer();
  return new Promise((resolve, reject) => {
    const worker = new Worker(new URL('./speech/tinylid.worker.js', import.meta.url), {type:'module'});
    let languages: string[] = [];
    worker.onerror = event => { worker.terminate(); reject(new Error(event.message)); };
    worker.onmessage = ({data}) => {
      if (data.type === 'ready') { languages = data.langs; const sample = pcm.slice(0, Math.min(pcm.length, 16000 * 10)); worker.postMessage({type:'predict', id:1, x:sample}, [sample.buffer]); }
      else if (data.type === 'probs') { worker.terminate(); resolve(data.probs ? selectLanguage(languages, data.probs) : null); }
    };
    worker.postMessage({type:'init', wasm, model}, [wasm, model]);
  });
}
export async function transcribeFile(blob: Blob, status: (text: string) => void): Promise<string> {
  status('Подготовка моделей…');
  const wasmResponse = await fetch(`${import.meta.env.BASE_URL}asr/tinyasr.wasm`);
  if (!wasmResponse.ok) throw new Error('Не удалось загрузить движок распознавания.');
  const wasm = await wasmResponse.arrayBuffer();
  const asr = await modelFile(models[0], status);
  const vad = await modelFile(models[1], status);
  const lid = await modelFile(models[2], status);
  status('Декодирование аудио…');
  const context = new AudioContext();
  let decoded: AudioBuffer;
  try { decoded = await context.decodeAudioData(await blob.arrayBuffer()); }
  catch { throw new Error('Браузер не поддерживает аудиокодек этого файла. Попробуйте WAV, MP3 или M4A.'); }
  finally { await context.close(); }
  if (decoded.duration > 1800) throw new Error('Для этой версии выберите запись короче 30 минут.');
  const offline = new OfflineAudioContext(1, Math.max(1, Math.ceil(decoded.duration * 16000)), 16000);
  const source = offline.createBufferSource(); source.buffer = decoded; source.connect(offline.destination); source.start();
  const pcm = (await offline.startRendering()).getChannelData(0).slice();
  status('Определение языка…');
  const detected = pcm.length >= 32000 ? await detectLanguage(pcm, lid) : null;
  status(detected ? `Язык: ${{ru:'Русский',en:'English',uk:'Українська'}[detected as 'ru'|'en'|'uk']} · подготовка распознавания…` : 'Язык не определён · подготовка распознавания…');
  return new Promise((resolve, reject) => {
    const worker = new Worker(new URL('./speech/tinyasr.worker.js', import.meta.url), { type: 'module' });
    const words: Word[] = [];
    const fail = (message: string) => { worker.terminate(); reject(new Error(message)); };
    worker.onerror = event => fail(event.message || 'Ошибка движка распознавания.');
    worker.onmessage = ({ data }) => {
      if (data.type === 'error') { fail(data.text); return; }
      if (data.type === 'ready') worker.postMessage({type:'model', file:models[0].name, buf:asr}, [asr]);
      else if (data.type === 'loaded') { status('Распознавание аудио…'); worker.postMessage({type:'file', file:models[0].name, langs:'ru,en,uk', x:pcm}, [pcm.buffer]); }
      else if (data.type === 'events') { for (const e of data.ev) if (e.type === 'commit') words.push(...e.words); }
      else if (data.type === 'progress') status(`Распознавание аудио: ${Math.round(data.done * 100)}%`);
      else if (data.type === 'filedone') { worker.terminate(); resolve(transcriptWords(words)); }
    };
    worker.postMessage({type:'init', wasm, vad}, [wasm, vad]);
  });
}
