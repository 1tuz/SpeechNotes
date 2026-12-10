import { db } from '../db';
import { attachments } from '../attachments';
import { DIARIZATION_MODELS } from './models';
import type { Turn } from './core';

// Use the existing model store; one disk copy. Explicit caller/UI consent is
// required before the first download, and the disabled path never calls this.
// onPercent — необязательный прогресс скачивания файла комплекта (0..100 или null,
// если длины нет); карточка менеджера моделей взвешивает значения по размерам файлов.
export async function diarizationModelFiles(status: (text: string) => void, signal?: AbortSignal, onPercent?: (fileId: string, percent: number | null) => void): Promise<ArrayBuffer[]> {
  const result: ArrayBuffer[] = [];
  for (const spec of DIARIZATION_MODELS) {
    signal?.throwIfAborted();
    const valid = async (data: ArrayBuffer) => Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', data)), b => b.toString(16).padStart(2,'0')).join('') === spec.sha256;
    const existing = await db.models.get(spec.id);
    if (existing) {
      try {
        const bytes = await (await attachments.get(existing.ref)).arrayBuffer();
        if (await valid(bytes)) { result.push(bytes); onPercent?.(spec.id, 100); continue; }
      } catch { /* missing/corrupt cache: verified replacement below */ }
    }
    status(`Загрузка модели ${spec.id}…`);
    const response = await fetch(spec.url, {signal});
    if (!response.ok) throw new Error(`Модель диаризации: HTTP ${response.status}`);
    const total = Number(response.headers.get('content-length')) || 0;
    let bytes: ArrayBuffer;
    if (response.body && total) {
      const reader = response.body.getReader();
      const chunks: Uint8Array[] = [];
      let received = 0, lastEmit = 0;
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        chunks.push(value); received += value.byteLength;
        const now = performance.now();
        if (now - lastEmit > 120) { lastEmit = now; onPercent?.(spec.id, Math.min(99, Math.round(received / total * 100))); }
      }
      const merged = new Uint8Array(received);
      let offset = 0; for (const chunk of chunks) { merged.set(chunk, offset); offset += chunk.byteLength; }
      bytes = merged.buffer;
    } else bytes = await response.arrayBuffer();
    onPercent?.(spec.id, null);
    signal?.throwIfAborted();
    if (!await valid(bytes)) throw new Error('Контрольная сумма модели диаризации не совпадает.');
    signal?.throwIfAborted();
    const ref = await attachments.put(new Blob([bytes]), spec.id);
    try { await db.models.put({id:spec.id, ref}); }
    catch (error) { await attachments.remove(ref).catch(() => {}); throw error; }
    if (existing) await attachments.remove(existing.ref).catch(() => {});
    result.push(bytes);
  }
  return result;
}

// Ownership transfer both ways: no second complete JS PCM copy. The existing
// file queue owns this operation; ASR starts only after this worker has exited.
export async function diarizeFilePcm(pcm: Float32Array<ArrayBuffer>, status: (text: string) => void, signal?: AbortSignal): Promise<{pcm: Float32Array<ArrayBuffer>; turns: Turn[]; warning?: string}> {
  const models = await diarizationModelFiles(status, signal);
  signal?.throwIfAborted();
  return new Promise((resolve, reject) => {
    const worker = new Worker(new URL('./diarization.worker.ts', import.meta.url), {type:'module'});
    let done = false;
    const finish = (error?: unknown, value?: {pcm: Float32Array<ArrayBuffer>; turns: Turn[]; warning?: string}) => {
      if (done) return; done = true;
      clearTimeout(timer); signal?.removeEventListener('abort', abort); worker.terminate();
      if (error) reject(error); else resolve(value!);
    };
    const abort = () => finish(new DOMException('Aborted','AbortError'));
    // Reset on actual progress: large/slow recordings do not hit a fixed total deadline.
    let timer = setTimeout(() => finish(new Error('Диаризация: движок не отвечает.')), 120000);
    signal?.addEventListener('abort', abort, {once:true});
    worker.onerror = e => finish(new Error(e.message || 'Ошибка диаризации.'));
    worker.onmessageerror = () => finish(new Error('Ошибка сообщения диаризации.'));
    worker.onmessage = ({data}) => {
      if (data.type === 'progress') {
        clearTimeout(timer); timer = setTimeout(() => finish(new Error('Диаризация: движок не отвечает.')), 120000);
        status(`Разделение спикеров: ${Math.round(data.fraction*100)}%`);
      } else if (data.type === 'done') finish(undefined, {pcm:data.pcm, turns:data.turns, warning:data.warning});
    };
    if (signal?.aborted) { abort(); return; }
    try { worker.postMessage({pcm, models}, [pcm.buffer, ...models]); } catch (e) { finish(e); }
  });
}
