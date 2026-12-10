// Главнопоточная обёртка AI-воркера: очереди запросов, чанкинг, ретраи и валидация
// выполняются здесь; генерация — в воркере, чтобы не блокировать редактор.
import { AI_OPERATIONS, RETRY_REMINDER, splitIntoChunks, type AiOperationId } from './operations';
import { cleanOutput, cleanTitle, rejectionReason } from './validator';
import { releaseIdleFileRuntime } from '../transcription';

// Признак установленной AI-модели для менеджера моделей (веса в Cache API).
export const AI_MODEL_FLAG = 'speechnotes-ai-model';

export type AiProgress = { stage: string; percent: number | null; chunksDone?: number; chunksTotal?: number };

type Pending = { resolve: (value: unknown) => void; reject: (reason: Error) => void };

class AiRuntime {
  private worker: Worker | undefined;
  private seq = 0;
  private pending = new Map<number, Pending>();
  private progress: ((update: AiProgress) => void) | undefined;
  private idleTimer: ReturnType<typeof setTimeout> | undefined;
  private cancelled = false;
  // «Быстрый запуск моделей»: пока активна, модель не выгружается по тайм-ауту.
  private keepWarm = false;

  private ensureWorker(): Worker {
    if (this.worker) return this.worker;
    const worker = new Worker(new URL('./gemma.worker.ts', import.meta.url), { type: 'module' });
    worker.onmessage = ({ data }) => {
      if (data.type === 'progress') { this.progress?.({ stage: data.stage, percent: data.percent }); return; }
      if (data.type === 'ready') {
        try { if (data.dtype) localStorage.setItem(AI_MODEL_FLAG, data.dtype); } catch { /* признак необязателен */ }
        return;
      }
      if (data.type === 'unloaded') return;
      const pending = this.pending.get(data.id);
      if (!pending) return;
      this.pending.delete(data.id);
      if (data.type === 'loaded') pending.resolve({ device: data.device, dtype: data.dtype });
      else if (data.type === 'result') pending.resolve(data.text);
      else pending.reject(new Error(data.message || 'Ошибка генерации.'));
    };
    worker.onerror = (event) => {
      const message = event.message || 'AI-воркер недоступен.';
      for (const pending of this.pending.values()) pending.reject(new Error(message));
      this.pending.clear();
      this.dispose();
    };
    this.worker = worker;
    return worker;
  }

  private post<T>(message: Record<string, unknown>): Promise<T> {
    this.cancelIdle();
    const worker = this.ensureWorker();
    const id = ++this.seq;
    return new Promise<T>((resolve, reject) => {
      this.pending.set(id, { resolve: value => resolve(value as T), reject });
      try { worker.postMessage({ ...message, id }); }
      catch (error) { this.pending.delete(id); reject(error); }
    });
  }

  private scheduleIdleUnload() {
    this.cancelIdle();
    if (this.keepWarm || this.pending.size || !this.worker) return;
    // Модель выгружается из памяти после минуты простоя: веса остаются в Cache API.
    this.idleTimer = setTimeout(() => this.dispose(), 60_000);
  }

  // Переключатель «Быстрый запуск моделей»: включение отменяет выгрузку по
  // тайм-ауту, выключение возвращает её для уже прогретого воркера.
  setKeepWarm(on: boolean) {
    this.keepWarm = on;
    if (!on && this.worker) this.scheduleIdleUnload();
    else if (on) this.cancelIdle();
  }

  private cancelIdle() {
    if (this.idleTimer) clearTimeout(this.idleTimer);
    this.idleTimer = undefined;
  }

  async preload(onProgress?: (update: AiProgress) => void): Promise<void> {
    // Загрузка весов Gemma — тяжёлая операция: простой файловый ASR-воркер
    // выгружаем (releaseIdleFileRuntime бережёт активную транскрипцию и прогрев).
    releaseIdleFileRuntime();
    this.progress = onProgress;
    try {
      const device = await this.post<{ device: string; dtype: string }>({ type: 'load' });
      try { localStorage.setItem(AI_MODEL_FLAG, device.dtype || 'q4'); } catch { /* веса остаются в Cache API */ }
    } finally { this.scheduleIdleUnload(); }
  }

  async process(
    operationId: AiOperationId,
    source: string,
    onProgress?: (update: AiProgress) => void,
  ): Promise<{ result: string; unchangedChunks: number }> {
    this.cancelled = false;
    this.progress = onProgress;
    this.cancelIdle();
    const operation = AI_OPERATIONS[operationId];
    const chunks = operationId === 'TITLE' ? [source.slice(0, operation.sourceLimit || 1200)] : splitIntoChunks(source);
    const outputs: string[] = [];
    let unchanged = 0;
    for (let index = 0; index < chunks.length; index++) {
      if (this.cancelled) throw new Error('cancelled');
      const chunk = chunks[index];
      const report = (stage: string, percent: number | null) =>
        onProgress?.({ stage, percent, chunksDone: index, chunksTotal: chunks.length });
      report(operation.running, null);
      let output = await this.generate(operation.instruction, chunk, operation.maxNewTokens);
      output = cleanOutput(output);
      let reason = rejectionReason(operation, chunk, output);
      if (reason) {
        // Один ретрай на фрагмент: напоминание в user-сообщении (как RETRY_REMINDER в Android).
        output = await this.generate(operation.instruction, chunk + RETRY_REMINDER, operation.maxNewTokens);
        output = cleanOutput(output);
        reason = rejectionReason(operation, chunk, output);
        if (reason) throw new Error(`${reason} Запустите улучшение ещё раз.`);
      }
      if (operationId === 'TITLE') { this.scheduleIdleUnload(); return { result: cleanTitle(output), unchangedChunks: 0 }; }
      if (operationId === 'CHECKLIST') output = normalizeChecklist(output);
      if (output.trim() === chunk.trim()) unchanged += 1;
      outputs.push(output);
    }
    this.scheduleIdleUnload();
    let result = outputs.join('\n\n');
    if (operationId === 'CHECKLIST') result = dedupeChecklistLines(result);
    return { result, unchangedChunks: unchanged };
  }

  private async generate(instruction: string, userContent: string, maxNewTokens: number): Promise<string> {
    return this.post<string>({
      type: 'run',
      messages: [
        { role: 'system', content: instruction },
        { role: 'user', content: userContent },
      ],
      maxNewTokens,
    });
  }

  cancel() {
    this.cancelled = true;
    for (const pending of this.pending.values()) pending.reject(new Error('cancelled'));
    this.pending.clear();
    this.dispose();
  }

  dispose() {
    this.cancelIdle();
    for (const pending of this.pending.values()) pending.reject(new Error('AI runtime stopped'));
    this.pending.clear();
    this.worker?.terminate();
    this.worker = undefined;
  }
}

// Нормализация чек-листа: маркеры списков → «- [ ]», состояние «[x]» сохраняется.
export function normalizeChecklist(text: string): string {
  return text
    .split('\n')
    .map((line) => {
      const bare = line.replace(/^\s*(?:[-*+]|\d+[.)])\s+\[([ xX])\]\s*/, (_, mark) => (mark === ' ' ? '- [ ] ' : '- [x] '));
      if (bare !== line) return bare;
      const plain = line.replace(/^\s*[-*+]\s+/, '').replace(/^\s*\d+[.)]\s+/, '');
      if (plain !== line && plain.trim()) return `- [ ] ${plain.trim()}`;
      return line;
    })
    .join('\n');
}

// Дедупликация одинаковых задач между чанками (программная, без модели).
export function dedupeChecklistLines(text: string): string {
  const seen = new Set<string>();
  return text
    .split('\n')
    .filter((line) => {
      const match = line.match(/^\s*-\s+\[([ xX])\]\s*(.+)$/);
      if (!match) return true;
      const key = match[2].toLocaleLowerCase().replace(/[.,!?;:]+$/, '').trim();
      if (seen.has(key)) return false;
      seen.add(key);
      return true;
    })
    .join('\n');
}

export const aiRuntime = new AiRuntime();

export function preloadGemini(onProgress?: (update: AiProgress) => void): Promise<void> {
  return aiRuntime.preload(onProgress);
}
