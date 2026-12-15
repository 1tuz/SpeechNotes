import { gunzipSync } from 'fflate';
import { db } from './db';
import { attachments, type AttachmentRef } from './attachments';
import { fileLidVotes, warmFileLid, setFileLidKeepWarm, resetFileLid, releaseIdleFileLid } from './speech/fileLidRuntime';
import type { SpeakerWord } from './diarization/core';

export type Word = { text: string; join?: boolean; start?: number; end?: number };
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

// Движок распознавания: relaxed-SIMD сборка (int8 dot product для int4-слоёв,
// те же результаты) там, где браузер её поддерживает, иначе plain SIMD128; при
// crossOriginIsolated — многопоточная сборка (SharedArrayBuffer + helper-воркеры,
// их источник в asr/tinyasr-helper.js), иначе один поток. До 4 потоков на всех
// совместимых устройствах, без разделения мобильных и десктопных.
export type AsrEngine = { wasm: ArrayBuffer; mt: ArrayBuffer | null; helper: string | null; threads: number };

export async function loadAsrEngine(): Promise<AsrEngine> {
  const base = `${import.meta.env.BASE_URL}asr/`;
  const pick = async (name: string): Promise<ArrayBuffer | null> => {
    const response = await fetch(`${base}${name}`).catch(() => null);
    if (!response?.ok) return null;
    const bytes = await response.arrayBuffer();
    return WebAssembly.validate(bytes) ? bytes : null;
  };
  const threads = self.crossOriginIsolated ? Math.min(4, navigator.hardwareConcurrency || 1) : 1;
  let mt: ArrayBuffer | null = null;
  let helper: string | null = null;
  if (threads > 1) {
    const mtWasm = (await pick('tinyasr-mt-relaxed.wasm')) ?? (await pick('tinyasr-mt.wasm'));
    if (mtWasm) {
      const response = await fetch(`${base}tinyasr-helper.js`).catch(() => null);
      if (response?.ok) { helper = await response.text(); mt = mtWasm; }
    }
  }
  const wasm = (await pick('tinyasr-relaxed.wasm')) ?? (await pick('tinyasr.wasm'));
  if (!wasm) throw new Error('Не удалось загрузить движок распознавания.');
  return { wasm, mt, helper, threads };
}

// Файловый рантайм распознавания. Диктовка продолжает жить своим циклом; здесь —
// переиспользуемый воркер с очередью задач: повторный файл не загружает и не
// хеширует ASR/VAD заново, пока рантайм жив.
const FILE_IDLE_MS = 60_000;
const FILE_LANGS = 'ru,en,uk';
let fileWorker: Worker | undefined;
let fileWorkerInit: Promise<Worker> | undefined;
let fileIdle: ReturnType<typeof setTimeout> | undefined;
let fileQueue: Promise<void> = Promise.resolve();
let fileJobActive = false;
let fileKeepWarm = false;
// Отказ текущего прогона: воркер могут остановить извне (удаление моделей
// посреди импорта) — terminate() не порождает событий, и обещание прогона
// иначе не завершилось бы никогда, заклинив очередь до перезагрузки.
let fileRunFail: ((error: Error) => void) | undefined;

export function abortError(): Error {
  const error = new Error('Распознавание отменено.');
  error.name = 'AbortError';
  return error;
}

function engineStoppedError(): Error {
  return new Error('Движок распознавания остановлен. Повторите попытку.');
}

function dropFileWorker(worker = fileWorker) {
  if (!worker) return;
  worker.terminate();
  if (fileWorker !== worker) return;
  fileWorker = undefined;
  fileWorkerInit = undefined;
  if (fileIdle !== undefined) clearTimeout(fileIdle);
  fileIdle = undefined;
  const fail = fileRunFail;
  fileRunFail = undefined;
  fail?.(engineStoppedError());
}

// «Быстрый запуск моделей»: пока настройка активна, прогретый рантайм не
// выгружается по тайм-ауту. При выключении тайм-аут возвращается.
export function setFileRuntimeKeepWarm(on: boolean): void {
  fileKeepWarm = on;
  setFileLidKeepWarm(on);
  if (fileJobActive) return;
  if (on) {
    if (fileIdle !== undefined) { clearTimeout(fileIdle); fileIdle = undefined; }
  } else if (fileWorker && fileIdle === undefined) {
    fileIdle = setTimeout(() => dropFileWorker(fileWorker), FILE_IDLE_MS);
  }
}

// Выгрузка простаивающего файлового воркера перед другими тяжёлыми задачами
// (диктовка, OCR, Gemma). Активную транскрипцию и прогрев («Быстрый запуск»)
// не трогаем: убитый посреди работы воркер ломал бы текущую операцию.
export function releaseIdleFileRuntime(): void {
  if (fileKeepWarm || fileJobActive) return;
  releaseIdleFileLid();
  dropFileWorker();
}

// Полный сброс файлового рантайма: удаление моделей в настройках делает
// прогретую копию устаревшей.
export function resetFileRuntime(): void { dropFileWorker(); resetFileLid(); }

// Прогрев файлового ASR/VAD и переиспользуемого TinyLID.
export async function warmFileRuntime(): Promise<void> {
  await getFileWorker(() => {});
  await warmFileLid(() => modelFile(models[2], () => {}));
}

async function getFileWorker(status: (text: string) => void): Promise<Worker> {
  if (fileIdle !== undefined) { clearTimeout(fileIdle); fileIdle = undefined; }
  if (fileWorker) return fileWorker;
  // Инициализация дедуплицируется: прогрев fast start и импорт файла не создают
  // два воркера. dropFileWorker сбрасывает promise вместе с воркером.
  if (!fileWorkerInit) {
    fileWorkerInit = initFileWorker(status).catch((error) => { fileWorkerInit = undefined; throw error; });
  }
  return fileWorkerInit;
}

async function initFileWorker(status: (text: string) => void): Promise<Worker> {
  const [engine, asr, vad] = await Promise.all([
    loadAsrEngine(),
    modelFile(models[0], status),
    modelFile(models[1], status),
  ]);
  const worker = new Worker(new URL('./speech/tinyasr.worker.js', import.meta.url), { type: 'module' });
  await new Promise<void>((resolve, reject) => {
    const fail = (message: string) => {
      clearTimeout(timer); dropFileWorker(worker); reject(new Error(message));
    };
    const timer = setTimeout(() => fail('Движок не ответил при загрузке.'), 60_000);
    worker.onerror = e => fail(e.message || 'Ошибка движка распознавания.');
    worker.onmessageerror = () => fail('Ошибка сообщения движка.');
    worker.onmessage = ({ data }) => {
      try {
        if (data.type === 'error') fail(data.text);
        else if (data.type === 'ready') worker.postMessage({type:'model', file:models[0].name, buf:asr}, [asr]);
        else if (data.type === 'loaded') { clearTimeout(timer); resolve(); }
      } catch (e) { fail(String(e)); }
    };
    try { worker.postMessage({type:'init', wasm: engine.wasm, vad, mt: engine.mt, threads: engine.threads, helper: engine.helper}, [engine.wasm, vad].concat(engine.mt ? [engine.mt] : [])); }
    catch (e) { fail(String(e)); }
  });
  fileWorker = worker;
  worker.onmessage = null;
  worker.onerror = () => dropFileWorker(worker);
  worker.onmessageerror = () => dropFileWorker(worker);
  // Под работающей задачей таймаут простоя не взводится: его ставит сама задача
  // (в finally). Взведённый здесь, на холодном старте он через минуту убил бы
  // воркер посреди синхронного WASM-цикла.
  if (!fileKeepWarm && !fileJobActive) fileIdle = setTimeout(() => dropFileWorker(worker), FILE_IDLE_MS);
  return worker;
}

export async function decodeFilePcm(blob: Blob): Promise<Float32Array<ArrayBuffer>> {
  // decodeAudioData приводит звук к частоте контекста: сначала пробуем 16 кГц
  // OfflineAudioContext, чтобы не держать буфер с частотой устройства в памяти.
  let decoded: AudioBuffer;
  try {
    const context = new OfflineAudioContext(1, 1, 16000);
    decoded = await context.decodeAudioData(await blob.arrayBuffer());
  } catch {
    const context = new AudioContext();
    try { decoded = await context.decodeAudioData(await blob.arrayBuffer()); }
    catch { throw new Error('Браузер не поддерживает аудиокодек этого файла. Попробуйте WAV, MP3 или M4A.'); }
    finally { await context.close(); }
  }
  if (decoded.duration > 1800) throw new Error('Для этой версии выберите запись короче 30 минут.');
  if (decoded.sampleRate === 16000 && decoded.numberOfChannels === 1) return decoded.getChannelData(0).slice();
  const offline = new OfflineAudioContext(1, Math.max(1, Math.ceil(decoded.duration * 16000)), 16000);
  const source = offline.createBufferSource();
  source.buffer = decoded; source.connect(offline.destination); source.start();
  // Одна необходимая JS-копия на границе владения AudioBuffer; буфер уходит в ASR через transfer.
  return (await offline.startRendering()).getChannelData(0).slice();
}

// Согласие окон LID: все непустые голоса равны первому. Согласие нескольких
// выборок — оптимизация (один языковой проход), а не гарантия отсутствия
// переключений языка внутри записи.
export function lidAgrees(votes: (string | null)[]): boolean {
  return votes.length > 0 && votes[0] !== null && votes.every(v => v === votes[0]);
}

// Переиспользуемый LID: модель читается только при холодном запуске,
// воркер переживает повторные импорты (см. speech/fileLidRuntime).
function detectFileLanguages(pcm: Float32Array, signal?: AbortSignal): Promise<string | null> {
  return fileLidVotes(pcm, () => modelFile(models[2], () => {}), selectLanguage, signal);
}

// Минимум событий прогресса, после которого прогресс считается устойчивым и
// оценку оставшегося времени можно показывать.
const PROGRESS_STEADY_COUNT = 3;

// Процент и оценка остатка по средней скорости. Чистая функция — для тестов.
export function fileProgressStatus(done: number, elapsedMs: number, steady: boolean): string {
  const percent = Math.min(100, Math.round(done * 100));
  if (!steady || done <= 0 || done >= 1) return `Распознавание аудио: ${percent}%`;
  const remaining = Math.max(0, Math.round(elapsedMs / done * (1 - done) / 1000));
  return `Распознавание аудио: ${percent}% · осталось ≈${remaining >= 60 ? `${Math.floor(remaining / 60)}:${String(remaining % 60).padStart(2, '0')}` : `${remaining} с`}`;
}

function runFile(worker: Worker, pcm: Float32Array<ArrayBuffer>, langs: string, status: (text: string) => void, signal?: AbortSignal, returnPcm = false): Promise<{ text: string; words: Word[]; pcm?: Float32Array<ArrayBuffer>; rtf: number; lang: string | null }> {
  if (fileWorker !== worker) return Promise.reject(engineStoppedError());
  return new Promise((resolve, reject) => {
    const words: Word[] = [];
    const started = performance.now();
    let events = 0;
    const cleanup = () => signal?.removeEventListener('abort', onAbort);
    const fail = (error: string | Error) => {
      cleanup(); fileRunFail = undefined;
      dropFileWorker(worker);
      reject(error instanceof Error ? error : new Error(error));
    };
    // Отмена синхронного WASM-цикла = terminate() и сброс рантайма: занятый
    // воркер не читает сообщений, ждать его ответа бессмысленно.
    const onAbort = () => fail(abortError());
    signal?.addEventListener('abort', onAbort, { once: true });
    fileRunFail = fail;
    worker.onerror = e => fail(e.message || 'Ошибка движка распознавания.');
    worker.onmessageerror = () => fail('Ошибка сообщения движка.');
    worker.onmessage = ({data}) => {
      try {
        if (data.type === 'error') fail(data.text);
        else if (data.type === 'events') { for (const e of data.ev) if (e.type === 'commit') words.push(...e.words); }
        else if (data.type === 'progress') {
          events += 1;
          status(fileProgressStatus(data.done, performance.now() - started, events >= PROGRESS_STEADY_COUNT));
        }
        else if (data.type === 'filedone') {
          cleanup();
          fileRunFail = undefined;
          worker.onmessage = null;
          worker.onerror = () => dropFileWorker(worker);
          worker.onmessageerror = () => dropFileWorker(worker);
          resolve({text:transcriptWords(words), words, pcm:data.pcm, rtf:data.rtf, lang:data.lang ?? null});
        }
      } catch (e) { fail(String(e)); }
    };
    try { worker.postMessage({type:'file', file:models[0].name, langs, x:pcm, returnPcm}, [pcm.buffer]); }
    catch (e) { fail(String(e)); }
  });
}

export type FileTranscriptionOptions = {
  languageMode?: 'auto' | 'multilingual';
  signal?: AbortSignal;
  // Диаризация выполняется после ASR на том же PCM (воркер возвращает владение
  // PCM только при включённой опции); ошибка диаризации не уничтожает текст.
  diarization?: boolean;
  onSpeakers?: (words: SpeakerWord[]) => void;
  onDiarizationWarning?: (message: string) => void;
};

// Политика языка: при уверенном определении одного языка («Авто») мультиязычный
// проход сжимается до одного прохода; «Несколько языков» всегда ru,en,uk — как
// раньше. Режим languageMode: 'multilingual' не ограничивает язык.
export function fileLangsFor(detected: string | null, mode: FileTranscriptionOptions['languageMode']): string {
  return detected && mode !== 'multilingual' ? detected : FILE_LANGS;
}

export function transcribeFile(blob: Blob, status: (text: string) => void, options: FileTranscriptionOptions = {}): Promise<string> {
  // Один файл за раз: не копим полные PCM-буферы и не смешиваем события воркеров.
  const signal = options.signal;
  const throwIfAborted = () => { if (signal?.aborted) throw abortError(); };
  const job = fileQueue.then(async () => {
    const started = performance.now();
    const warm = !!fileWorker;
    fileJobActive = true;
    if (fileIdle !== undefined) { clearTimeout(fileIdle); fileIdle = undefined; }
    let seconds = 0;
    try {
      throwIfAborted();
      status('Декодирование аудио…');
      const pcm = await decodeFilePcm(blob);
      seconds = pcm.length / 16000;
      throwIfAborted();
      const decodedAt = performance.now();
      status('Подготовка моделей и определение языка…');
      // Декодирование и подготовка моделей не пересекаются: ниже пик памяти на
      // телефоне. LID и инициализация ASR после декодирования перекрываются.
      const [asrResult, lidResult] = await Promise.allSettled([
        getFileWorker(status),
        pcm.length >= 32000 ? detectFileLanguages(pcm, signal) : Promise.resolve(null),
      ]);
      throwIfAborted();
      if (asrResult.status === 'rejected') throw asrResult.reason;
      const detected = lidResult.status === 'fulfilled' ? lidResult.value : null;
      const langs = fileLangsFor(detected, options.languageMode);
      const preparedAt = performance.now();
      status(detected ? `Язык: ${{ru:'Русский',en:'English',uk:'Українська'}[detected as 'ru'|'en'|'uk']} · распознавание…` : 'Язык не определён · распознавание…');
      const result = await runFile(asrResult.value, pcm, langs, status, signal, options.diarization === true);
      const recognizedAt = performance.now();
      if (options.diarization && result.pcm && result.words.length) {
        // ASR завершён: перед ORT на длинных файлах освобождаем раздутую WASM-память.
        if (seconds >= 600) dropFileWorker();
        try {
          const { diarizeFilePcm } = await import('./diarization/runtime');
          const { assignWords } = await import('./diarization/core');
          const diarized = await diarizeFilePcm(result.pcm, status, signal);
          throwIfAborted();
          if (diarized.warning) options.onDiarizationWarning?.(diarized.warning);
          else options.onSpeakers?.(assignWords(result.words, diarized.turns));
        } catch (error) {
          if (signal?.aborted) throw abortError();
          options.onDiarizationWarning?.(error instanceof Error ? error.message : String(error));
        }
      }
      // В диагностике нет аудио и текста заметки. RTF — без декодирования и подготовки моделей.
      console.debug('[file-asr]', { warm, seconds, languages: langs, detected, resultLanguage: result.lang,
        decodeMs: Math.round(decodedAt - started), prepareMs: Math.round(preparedAt - decodedAt), totalMs: Math.round(performance.now() - started), diarizationMs: Math.round(performance.now() - recognizedAt), rtf: result.rtf });
      return result.text;
    } catch (error) {
      dropFileWorker();
      throw error;
    } finally {
      fileJobActive = false;
      // Линейная память WASM не уменьшается: после файлов от 10 минут не
      // удерживаем раздутый рантайм резидентным даже при активном прогреве.
      if (seconds >= 600) dropFileWorker();
      else if (fileWorker && !fileKeepWarm) {
        const worker = fileWorker;
        if (fileIdle !== undefined) clearTimeout(fileIdle);
        fileIdle = setTimeout(() => dropFileWorker(worker), FILE_IDLE_MS);
      }
    }
  });
  fileQueue = job.then(() => {}, () => {});
  return job;
}
