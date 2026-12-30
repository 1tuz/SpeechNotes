import { db } from '../db';
import { modelFile, models, detectLanguage, transcriptWords, selectLanguage, loadAsrEngine, releaseIdleFileRuntime, type Word } from '../transcription';
import workletUrl from './pcm-worklet.js?url';

// Потоковая диктовка: аудио → AudioWorklet (моно 16 кГц, окна 20 мс) → tinyasr-воркер
// на лету; параллельно MediaRecorder пишет webm, чанки сразу дописываются в OPFS,
// чтобы незавершённую запись можно было восстановить после закрытия вкладки.
export type AudioSource = 'microphone' | 'system' | 'both';

export type DictationCallbacks = {
  captureEnded: () => void;
  level: (rms: number) => void;
  speech: (seconds: number) => void;
  commit: (words: Word[]) => void;
  partial: (text: string) => void;
  language: (code: string | null) => void;
  error: (message: string) => void;
};

const LANG_NAMES: Record<string, string> = { ru: 'Русский', en: 'English', uk: 'Українська' };
export const languageName = (code: string | null): string => (code && LANG_NAMES[code] ? LANG_NAMES[code] : 'Автоопределение');

function pickRecorderMime(): string {
  for (const mime of ['audio/webm;codecs=opus', 'audio/webm', 'audio/mp4']) {
    if (typeof MediaRecorder !== 'undefined' && MediaRecorder.isTypeSupported?.(mime)) return mime;
  }
  return '';
}

const DETECT_AFTER_SAMPLES = 16000 * 3;

// Промежуточный текст события "partial": слова из open и tail, склеенные как
// у commit (join=true прижимает токен к предыдущему слову).
function partialWords(open: unknown, tail: unknown): string {
  let text = '';
  for (const words of [open, tail]) {
    if (!Array.isArray(words)) continue;
    for (const word of words) {
      const token = typeof word === 'object' && word !== null && typeof (word as { text?: unknown }).text === 'string'
        ? ((word as { text: string }).text).trim()
        : '';
      if (!token) continue;
      if (text && !(word as { join?: unknown }).join) text += ' ';
      text += token;
    }
  }
  return text;
}

export class DictationController {
  private stream: MediaStream | undefined;
  private inputs: MediaStream[] = [];
  private context: AudioContext | undefined;
  private recorder: MediaRecorder | undefined;
  private asr: Worker | undefined;
  private asrBuffer: ArrayBuffer | undefined;
  private writer: FileSystemWritableFileStream | undefined;
  private fallbackChunks: Blob[] | undefined;
  private draftId = '';
  private pending: Float32Array[] = [];
  private pendingSamples = 0;
  private speechSamples = 0;
  private asrReady = false;
  private modelsLoaded = false;
  private sessionStarted = false;
  private detectDone = false;
  private detecting = false;
  private detected: string | null = null;
  private words: Word[] = [];
  private cb: DictationCallbacks | undefined;
  private stopped = false;

  get isRecording() { return Boolean(this.stream); }

  async start(cb: DictationCallbacks, source: AudioSource = 'microphone'): Promise<void> {
    if (this.stream) throw new Error('Запись уже идёт.');
    this.cb = cb;
    this.stopped = false;
    this.words = [];
    this.pending = [];
    this.pendingSamples = 0;
    this.speechSamples = 0;
    this.asrReady = false;
    this.modelsLoaded = false;
    this.sessionStarted = false;
    this.detectDone = false;
    this.detecting = false;
    this.detected = null;
    try {
      if (typeof MediaRecorder === 'undefined' || !navigator.mediaDevices) throw new Error('Браузер не поддерживает запись звука.');
      let display: MediaStream | undefined;
      if (source !== 'microphone') {
        if (!navigator.mediaDevices.getDisplayMedia) throw new Error('Браузер не поддерживает захват звука вкладки или системы.');
        try {
          display = await navigator.mediaDevices.getDisplayMedia({ video: true, audio: true, systemAudio: 'include' } as DisplayMediaStreamOptions);
        } catch { throw new Error('Доступ к экрану отменён или запрещён.'); }
        this.inputs.push(display);
        if (!display.getAudioTracks().length) throw new Error('Звук не передан. Выберите вкладку или экран и включите передачу звука в диалоге браузера.');
      }
      if (source !== 'system') {
        if (!navigator.mediaDevices.getUserMedia) throw new Error('Нет доступа к микрофону');
        try { this.inputs.push(await navigator.mediaDevices.getUserMedia({ audio: { channelCount: 1, echoCancellation: true } })); }
        catch { throw new Error('Нет доступа к микрофону'); }
      }
      if (display && [...display.getVideoTracks(), ...display.getAudioTracks()].some(track => track.readyState === 'ended')) {
        throw new Error('Передача звука завершена до начала записи.');
      }
      this.draftId = crypto.randomUUID();
      await db.drafts.put({ id: this.draftId, startedAt: Date.now() });
      await this.openDraftFile();
      this.context = new AudioContext({ sampleRate: 16000 });
      try { await this.context.audioWorklet.addModule(workletUrl); }
      catch { throw new Error('Браузер не поддерживает потоковую обработку звука (AudioWorklet).'); }
      const mix = this.context.createMediaStreamDestination();
      for (const input of this.inputs) {
        const gain = this.context.createGain();
        gain.gain.value = this.inputs.length > 1 ? 0.5 : 1;
        this.context.createMediaStreamSource(new MediaStream(input.getAudioTracks())).connect(gain);
        gain.connect(mix);
      }
      this.stream = mix.stream;
      const node = new AudioWorkletNode(this.context, 'pcm-collector');
      node.port.onmessage = ({ data }) => this.onPcm(data.rms, data.slice);
      this.context.createMediaStreamSource(this.stream).connect(node);
      const mime = pickRecorderMime();
      this.recorder = new MediaRecorder(this.stream, mime ? { mimeType: mime } : undefined);
      this.recorder.ondataavailable = (event) => { if (event.data.size) void this.appendChunk(event.data); };
      this.recorder.start(1000);
      if (display) {
        const ended = () => { if (!this.stopped) { this.stopped = true; cb.captureEnded(); } };
        for (const track of [...display.getVideoTracks(), ...display.getAudioTracks()]) track.addEventListener('ended', ended, { once: true });
        if ([...display.getVideoTracks(), ...display.getAudioTracks()].some(track => track.readyState === 'ended')) ended();
      }
    } catch (reason) {
      await this.cancel();
      throw reason;
    }
    void this.prepareAsr();
  }

  private async openDraftFile() {
    try {
      const root = await navigator.storage.getDirectory();
      const dir = await root.getDirectoryHandle('dictations', { create: true });
      const file = await dir.getFileHandle(`${this.draftId}.webm`, { create: true });
      this.writer = await file.createWritable();
    } catch {
      this.writer = undefined;
      this.fallbackChunks = [];
    }
  }
  private async appendChunk(chunk: Blob) {
    if (this.writer) {
      try { await this.writer.write(chunk); return; } catch { this.writer = undefined; }
    }
    if (this.fallbackChunks) this.fallbackChunks.push(chunk);
  }
  private async draftBlob(): Promise<Blob> {
    if (this.writer) {
      try { await this.writer.close(); } catch { /* already closed */ }
      this.writer = undefined;
      try {
        const root = await navigator.storage.getDirectory();
        const dir = await root.getDirectoryHandle('dictations');
        const file = await (await dir.getFileHandle(`${this.draftId}.webm`)).getFile();
        if (file.size > 0) return file;
      } catch { /* читаем из fallback */ }
    }
    return new Blob(this.fallbackChunks || [], { type: this.recorder?.mimeType || 'audio/webm' });
  }

  private async prepareAsr() {
    try {
      // Диктовка поднимает собственный экземпляр движка: простой файловый рантайм
      // перед этим выгружаем (releaseIdleFileRuntime бережёт активную транскрипцию и прогрев).
      releaseIdleFileRuntime();
      const [engine, asr, vad, lid] = await Promise.all([
        loadAsrEngine(),
        modelFile(models[0], () => {}),
        modelFile(models[1], () => {}),
        modelFile(models[2], () => {}),
      ]);
      if (this.stopped) return;
      this.asrBuffer = asr;
      this.lidReady(lid);
      const worker = new Worker(new URL('./tinyasr.worker.js', import.meta.url), { type: 'module' });
      this.asr = worker;
      worker.onerror = (event) => { if (!this.stopped) this.cb?.error(event.message || 'Ошибка распознавания.'); };
      worker.onmessage = ({ data }) => {
        if (this.stopped) return;
        if (data.type === 'ready') {
          this.asrReady = true;
          const buf = this.asrBuffer as ArrayBuffer;
          worker.postMessage({ type: 'model', file: models[0].name, buf }, [buf]);
        } else if (data.type === 'loaded') {
          this.modelsLoaded = true;
          this.tryStartSession();
        } else if (data.type === 'events') {
          this.onEvents(data.ev);
        } else if (data.type === 'error') {
          this.cb?.error(String(data.text || 'Ошибка распознавания.'));
        }
      };
      worker.postMessage(
        { type: 'init', wasm: engine.wasm, vad, mt: engine.mt, threads: engine.threads, helper: engine.helper },
        [engine.wasm, vad].concat(engine.mt ? [engine.mt] : []),
      );
    } catch {
      if (!this.stopped) this.cb?.error('Не удалось загрузить модели распознавания. Проверьте подключение и повторите.');
    }
  }

  private lidReady(lid: ArrayBuffer) {
    // Детект языка запускается, когда накопится 3 с речи; до него сессию не стартуем.
    if (this.pendingSamples < DETECT_AFTER_SAMPLES) { this.lidBuffer = lid; return; }
    void this.detect(lid);
  }
  private lidBuffer: ArrayBuffer | undefined;

  private async detect(lid: ArrayBuffer) {
    if (this.detecting || this.detectDone) return;
    this.detecting = true;
    try {
      const sample = new Float32Array(Math.min(this.pendingSamples, 16000 * 10));
      let offset = 0;
      for (const chunk of this.pending) {
        if (offset >= sample.length) break;
        sample.set(chunk.subarray(0, Math.min(chunk.length, sample.length - offset)), offset);
        offset += chunk.length;
      }
      this.detected = await detectLanguage(sample, lid);
      this.cb?.language(this.detected);
    } catch {
      this.cb?.language(null);
    } finally {
      this.detecting = false;
      this.detectDone = true;
    }
    this.tryStartSession();
  }

  private tryStartSession() {
    if (!this.asr || !this.asrReady || !this.modelsLoaded || this.sessionStarted) return;
    // Стартуем только после попытки детекта (или когда речи ещё меньше порога —
    // тогда движок определит язык сам среди ru,en,uk).
    if (!this.detectDone && !this.detecting && this.pendingSamples < DETECT_AFTER_SAMPLES) {
      this.sessionStarted = true;
      this.asr.postMessage({ type: 'start', file: models[0].name, langs: 'ru,en,uk' });
      this.flushPending();
    } else if (this.detectDone) {
      this.sessionStarted = true;
      this.asr.postMessage({ type: 'start', file: models[0].name, langs: 'ru,en,uk', start: this.detected || undefined });
      this.flushPending();
    }
  }

  private onPcm(rms: number, slice: Float32Array) {
    if (this.stopped) return;
    this.cb?.level(rms);
    this.speechSamples += slice.length;
    this.cb?.speech(this.speechSamples / 16000);
    if (this.sessionStarted) {
      const copy = new Float32Array(slice);
      this.asr?.postMessage({ type: 'audio', x: copy }, [copy.buffer]);
    } else {
      this.pending.push(new Float32Array(slice));
      this.pendingSamples += slice.length;
    }
    if (!this.detectDone && !this.detecting && this.pendingSamples >= DETECT_AFTER_SAMPLES) {
      const lid = this.lidBuffer;
      if (lid) void this.detect(lid);
    }
  }

  private flushPending() {
    if (!this.asr) return;
    for (const chunk of this.pending) this.asr.postMessage({ type: 'audio', x: chunk }, [chunk.buffer]);
    this.pending = [];
    this.pendingSamples = 0;
  }

  private onEvents(ev: Array<{ type?: string; open?: unknown; tail?: unknown; words?: Word[] }>) {
    // Последнее событие в пачке решает: commit гасит промежуточный текст (слова
    // перешли в финальные), свежий partial — показывает новый хвост.
    let partial: string | null = null;
    for (const e of ev) {
      if (e.type === 'commit') { this.onCommit(e.words ?? []); partial = ''; }
      else if (e.type === 'partial') partial = partialWords(e.open, e.tail);
    }
    if (partial !== null) this.cb?.partial(partial);
  }

  private onCommit(newWords: Word[]) {
    if (!newWords.length) return;
    this.words.push(...newWords);
    this.cb?.commit(newWords);
  }

  transcript(): string {
    return transcriptWords(this.words);
  }

  pause() {
    if (this.recorder?.state === 'recording') this.recorder.pause();
    void this.context?.suspend();
  }
  resume() {
    void this.context?.resume();
    if (this.recorder?.state === 'paused') this.recorder.resume();
  }

  private async cleanupMedia() {
    this.inputs.forEach((input) => input.getTracks().forEach((track) => track.stop()));
    this.inputs = [];
    this.stream?.getTracks().forEach((track) => track.stop());
    this.stream = undefined;
    if (this.context) { try { await this.context.close(); } catch { /* already closed */ } this.context = undefined; }
    this.recorder = undefined;
  }

  private async removeDraftFile() {
    try {
      const root = await navigator.storage.getDirectory();
      const dir = await root.getDirectoryHandle('dictations');
      await dir.removeEntry(`${this.draftId}.webm`).catch(() => {});
    } catch { /* OPFS недоступен */ }
  }

  async cancel(): Promise<void> {
    this.stopped = true;
    try { this.recorder?.stop(); } catch { /* not started */ }
    this.asr?.terminate();
    this.asr = undefined;
    await this.cleanupMedia();
    if (this.writer) { try { await this.writer.close(); } catch { /* noop */ } this.writer = undefined; }
    if (this.draftId) {
      await this.removeDraftFile();
      await db.drafts.delete(this.draftId).catch(() => {});
    }
  }

  async stop(): Promise<{ blob: Blob; seconds: number; transcript: string; words: Word[] }> {
    this.stopped = true;
    const recorder = this.recorder;
    await new Promise<void>((resolve) => {
      if (!recorder || recorder.state === 'inactive') { resolve(); return; }
      recorder.onstop = () => resolve();
      try { recorder.stop(); } catch { resolve(); }
    });
    await this.cleanupMedia();
    if (!this.sessionStarted && this.asr && this.asrReady && this.modelsLoaded) {
      // Короткая запись: детект мог не успеть — стартуем авто и отдаём весь буфер.
      this.sessionStarted = true;
      this.asr.postMessage({ type: 'start', file: models[0].name, langs: 'ru,en,uk' });
      this.flushPending();
    }
    await new Promise<void>((resolve) => {
      const worker = this.asr;
      if (!worker) { resolve(); return; }
      const timer = setTimeout(resolve, 120000);
      worker.onerror = () => { clearTimeout(timer); resolve(); };
      worker.onmessage = ({ data }) => {
        if (data.type === 'events') { for (const e of data.ev) if (e.type === 'commit') this.onCommit(e.words); return; }
        if (data.type === 'stopped' || data.type === 'error') { clearTimeout(timer); resolve(); }
      };
      worker.postMessage({ type: 'stop' });
    });
    this.asr?.terminate();
    this.asr = undefined;
    // OPFS-backed File теряет данные после removeEntry черновика, поэтому байты
    // забираем в память до удаления (разовый снимок на момент остановки записи).
    // Тип берём из рекордера: Chrome выводит File.type из расширения (.webm → video/webm).
    const raw = await this.draftBlob();
    const bytes = await raw.arrayBuffer();
    const blob = new Blob([bytes], { type: recorder?.mimeType || raw.type || 'audio/webm' });
    await this.removeDraftFile();
    await db.drafts.delete(this.draftId).catch(() => {});
    return { blob, seconds: this.speechSamples / 16000, transcript: this.transcript(), words: this.words.slice() };
  }

  static async restoreDrafts(): Promise<Array<{ id: string; startedAt: number; blob: Blob }>> {
    const rows = await db.drafts.toArray();
    const restored: Array<{ id: string; startedAt: number; blob: Blob }> = [];
    try {
      const root = await navigator.storage.getDirectory();
      const dir = await root.getDirectoryHandle('dictations');
      for (const row of rows) {
        try {
          const file = await (await dir.getFileHandle(`${row.id}.webm`)).getFile();
          if (file.size > 0) restored.push({ id: row.id, startedAt: row.startedAt, blob: new Blob([file], { type: 'audio/webm' }) });
          else await db.drafts.delete(row.id);
        } catch { await db.drafts.delete(row.id); }
      }
    } catch { /* OPFS недоступен */ }
    return restored;
  }

  static async discardDraft(id: string): Promise<void> {
    try {
      const root = await navigator.storage.getDirectory();
      const dir = await root.getDirectoryHandle('dictations');
      await dir.removeEntry(`${id}.webm`).catch(() => {});
    } catch { /* OPFS недоступен */ }
    await db.drafts.delete(id).catch(() => {});
  }
}

// selectLanguage используется контроллером через detectLanguage; экспорт держим единым для тестов.
export { selectLanguage };
