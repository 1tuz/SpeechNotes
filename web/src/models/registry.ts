// Реестр локальных моделей веб-версии (статусы, размеры, скачивание, удаление).
// Весовое хранение: TinyASR/VAD/LID и OCR — в db.models + attachments (OPFS),
// Gemma — в Cache API Transformers.js (одна копия, без дублей).
import { db } from '../db';
import { attachments } from '../attachments';
import { models as asrModels, modelFile } from '../transcription';
import { AI_MODEL_FLAG } from '../ai/aiRuntime';

export type ModelCard = {
  id: 'speech' | 'ai' | 'ocr';
  title: string;
  category: string;
  icon: string;
  warning: string;
  installed: boolean;
  bytes: number | null;
};

const ASR_IDS = asrModels.map((model) => model.name);
const OCR_IDS = ['PP-OCRv5_mobile_det.tar', 'cyrillic_PP-OCRv5_mobile_rec.tar'];
// Приблизительные размеры весов по dtype, когда заголовки кэша недоступны.
const AI_MODEL_BYTES: Record<string, number> = { q4f16: 288_000_000, q4: 338_000_000 };

async function storedSize(ids: string[]): Promise<number | null> {
  let total = 0;
  let found = 0;
  for (const id of ids) {
    const row = await db.models.get(id);
    if (!row) continue;
    try {
      const blob = await attachments.get(row.ref);
      total += blob.size;
      found += 1;
    } catch { /* файл пропал — переустановится при использовании */ }
  }
  return found === ids.length ? total : null;
}

export async function aiModelState(): Promise<{ installed: boolean; bytes: number | null }> {
  try {
    const dtype = localStorage.getItem(AI_MODEL_FLAG);
    if (!dtype) return { installed: false, bytes: null };
    // Размер известен из фактического скачивания (проверяем кэш Transformers.js).
    const cache = await caches?.open('transformers-cache').catch(() => undefined);
    if (!cache) return { installed: true, bytes: AI_MODEL_BYTES[dtype] || null };
    const keys = await cache.keys();
    const gemma = keys.filter((request) => request.url.includes('gemma-3-270m'));
    if (!gemma.length) return { installed: false, bytes: null };
    let total = 0;
    for (const request of gemma) {
      const response = await cache.match(request);
      total += Number(response?.headers.get('content-length') || 0);
    }
    return { installed: true, bytes: total || AI_MODEL_BYTES[dtype] || null };
  } catch { return { installed: false, bytes: null }; }
}

export async function modelCards(): Promise<ModelCard[]> {
  const [speechBytes, ocrBytes, ai] = await Promise.all([
    storedSize(ASR_IDS),
    storedSize(OCR_IDS),
    aiModelState(),
  ]);
  return [
    {
      id: 'speech',
      title: 'Распознавание речи',
      category: 'TinyASR · Silero VAD · TinyLID · ru, en, uk',
      icon: 'mic',
      warning: 'Диктовка и голосовой ввод в заметку перестанут работать, пока модели не будут загружены снова.',
      installed: speechBytes !== null,
      bytes: speechBytes,
    },
    {
      id: 'ai',
      title: 'Улучшение текста',
      category: 'Gemma 3 270M IT · ONNX q4f16/q4',
      icon: 'auto_awesome',
      warning: 'Действия «Улучшить»: исправление ошибок, структура, чек-листы и заголовки станут недоступны.',
      installed: ai.installed,
      bytes: ai.bytes,
    },
    {
      id: 'ocr',
      title: 'Распознавание текста',
      category: 'PP-OCRv5 · ru, uk, en',
      icon: 'abc',
      warning: '«Из изображения» перестанет распознавать текст, пока комплект не будет загружен снова.',
      installed: ocrBytes !== null,
      bytes: ocrBytes,
    },
  ];
}

// Скачивание по требованию из менеджера моделей: те же функции, что использует первая операция.
export async function downloadModel(id: ModelCard['id'], onStatus: (text: string) => void): Promise<void> {
  if (id === 'speech') {
    for (const model of asrModels) await modelFile(model, onStatus);
    onStatus('Готово');
  } else if (id === 'ocr') {
    const { preloadOcr } = await import('../ocr');
    await preloadOcr(onStatus);
  } else {
    const { preloadGemini } = await import('../ai/aiRuntime');
    // Прогресс загрузки весов приходит через onProgress колбэк preload.
    await preloadGemini((update) => onStatus(update.percent === null ? update.stage : `${update.stage} · ${update.percent}%`));
  }
}

export async function deleteModel(id: ModelCard['id']): Promise<void> {
  const ids = id === 'speech' ? ASR_IDS : id === 'ocr' ? OCR_IDS : [];
  for (const modelId of ids) {
    const row = await db.models.get(modelId);
    if (!row) continue;
    await attachments.remove(row.ref).catch(() => {});
    await db.models.delete(modelId).catch(() => {});
  }
  if (id === 'ai') {
    try {
      localStorage.removeItem(AI_MODEL_FLAG);
      const cache = await caches?.open('transformers-cache').catch(() => undefined);
      if (cache) {
        const keys = await cache.keys();
        for (const request of keys) {
          if (request.url.includes('gemma-3-270m')) await cache.delete(request);
        }
      }
    } catch { /* кэш недоступен */ }
  }
}

export function formatBytes(bytes: number | null): string {
  if (bytes === null) return '';
  return `${Math.round(bytes / 1_000_000)} MB`;
}
