import { gunzipSync, gzipSync } from 'fflate';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { models } from './transcription';

// Хранилища и LID не участвуют: проверяется только жизненный цикл файлового воркера.
vi.mock('./db', () => ({ db: { models: { get: async () => undefined, put: async () => {} } } }));
vi.mock('./attachments', () => ({ attachments: { put: async () => 'ref', remove: async () => {} } }));
vi.mock('./speech/fileLidRuntime', () => ({ fileLidVotes: async () => null, warmFileLid: async () => {}, setFileLidKeepWarm: () => {}, resetFileLid: () => {}, releaseIdleFileLid: () => {} }));

// Фиктивный движок: отвечает на init/model, а «file» — синхронный цикл без ответа, пока воркер не остановят.
class FakeWorker {
  static current: FakeWorker | undefined;
  onmessage: ((event: { data: unknown }) => void) | null = null;
  onerror: (() => void) | null = null;
  onmessageerror: (() => void) | null = null;
  posted: string[] = [];
  terminated = false;
  constructor() { FakeWorker.current = this; }
  emit(data: unknown) { Promise.resolve().then(() => this.onmessage?.({ data })); }
  postMessage(message: { type: string }) {
    this.posted.push(message.type);
    if (message.type === 'init') this.emit({ type: 'ready' });
    else if (message.type === 'model') this.emit({ type: 'loaded' });
  }
  terminate() { this.terminated = true; }
}
// Минута одноканального PCM 16 кГц — как декодировал бы браузер.
class FakeOfflineContext {
  decodeAudioData = async () => ({ duration: 60, sampleRate: 16000, numberOfChannels: 1, getChannelData: () => new Float32Array(960_000) });
}

// Реальные макрозадачи (setImmediate не подменён): инициализация идёт на промисах.
const until = async (condition: () => unknown) => {
  for (let turns = 0; !condition() && turns < 2000; turns++) await new Promise(resolve => setImmediate(resolve));
  expect(condition()).toBe(true);
};

beforeEach(() => {
  vi.resetModules();
  FakeWorker.current = undefined;
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
  vi.spyOn(console, 'debug').mockImplementation(() => {});
  vi.stubGlobal('Worker', FakeWorker);
  vi.stubGlobal('self', globalThis);
  vi.stubGlobal('OfflineAudioContext', FakeOfflineContext);
  // Контрольные суммы сходятся с описанием модели: архив — gzip её имени, модель — само имя.
  vi.stubGlobal('crypto', { subtle: { digest: async (_algorithm: string, buffer: ArrayBuffer) => {
    const data = new Uint8Array(buffer), archived = data[0] === 0x1f;
    const spec = models.find(model => model.name === new TextDecoder().decode(archived ? gunzipSync(data) : data))!;
    return Uint8Array.from((archived ? spec.archive : spec.hash).match(/../g)!, byte => parseInt(byte, 16));
  } } });
  vi.stubGlobal('fetch', async (url: string) => {
    const spec = models.find(model => url.endsWith(`${model.name}.gz`));
    // Иначе — пустой валидный wasm-модуль.
    const body = spec ? gzipSync(new TextEncoder().encode(spec.name)) : new Uint8Array([0, 0x61, 0x73, 0x6d, 1, 0, 0, 0]);
    return { ok: true, headers: { get: () => null }, body: null, arrayBuffer: async () => body.buffer as ArrayBuffer };
  });
});
afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe('file recognition worker lifecycle', () => {
  it('is not stopped by the idle timeout while recognizing and is released a minute after it', async () => {
    const { transcribeFile, releaseIdleFileRuntime } = await import('./transcription');
    const job = transcribeFile(new Blob([]), () => {});
    await until(() => FakeWorker.current?.posted.includes('file'));
    const worker = FakeWorker.current!;
    // Холодный старт: воркер готов, минута прошла — а распознавание ещё идёт.
    await vi.advanceTimersByTimeAsync(61_000);
    expect(worker.terminated).toBe(false);
    releaseIdleFileRuntime();
    expect(worker.terminated).toBe(false);
    worker.emit({ type: 'filedone', rtf: 0.1, lang: 'ru' });
    await expect(job).resolves.toBe('');
    // Теперь воркер простаивает: через минуту выгружается.
    await vi.advanceTimersByTimeAsync(59_000);
    expect(worker.terminated).toBe(false);
    await vi.advanceTimersByTimeAsync(2_000);
    expect(worker.terminated).toBe(true);
  });

  it('rejects the running recognition when the runtime is reset, and the queue goes on', async () => {
    const { transcribeFile, resetFileRuntime } = await import('./transcription');
    const job = transcribeFile(new Blob([]), () => {});
    await until(() => FakeWorker.current?.posted.includes('file'));
    const stalled = FakeWorker.current!;
    resetFileRuntime();
    await expect(job).rejects.toThrow('Движок распознавания остановлен');
    expect(stalled.terminated).toBe(true);
    const next = transcribeFile(new Blob([]), () => {});
    await until(() => FakeWorker.current !== stalled && FakeWorker.current?.posted.includes('file'));
    FakeWorker.current!.emit({ type: 'filedone', rtf: 0.1, lang: 'ru' });
    await expect(next).resolves.toBe('');
  });
});
