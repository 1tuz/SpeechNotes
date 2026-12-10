import { db } from './db';
import { attachments } from './attachments';
import { releaseIdleFileRuntime } from './transcription';

const assets = [
  { id: 'PP-OCRv5_mobile_det.tar', sha: '781056046c9ed77a15c94681605db6a0f62317c2e9cce6931c71da2478d4bc30' },
  { id: 'cyrillic_PP-OCRv5_mobile_rec.tar', sha: '3f5657de92e90edeb63483424aadcf19caee571b45d35af75a163a2ca576a260' },
] as const;
async function sha256(data: ArrayBuffer): Promise<string> { return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', data))).map(v => v.toString(16).padStart(2, '0')).join(''); }
async function getAsset(asset: typeof assets[number]): Promise<Blob> {
  const saved = await db.models.get(asset.id);
  if (saved) {
    try { const file = await attachments.get(saved.ref); if (await sha256(await file.arrayBuffer()) === asset.sha) return file; } catch { /* Re-fetch a missing cached archive. */ }
  }
  const response = await fetch(`${import.meta.env.BASE_URL}ocr/${asset.id}`);
  if (!response.ok) throw new Error('Не удалось загрузить модель распознавания изображения.');
  const data = await response.arrayBuffer();
  if (await sha256(data) !== asset.sha) throw new Error('Контрольная сумма модели изображения не совпадает.');
  const blob = new Blob([data]);
  const ref = await attachments.put(blob, asset.id);
  try { await db.models.put({ id: asset.id, ref }); }
  catch (error) { await attachments.remove(ref).catch(() => {}); throw error; }
  if (saved) await attachments.remove(saved.ref).catch(() => {});
  return blob;
}
// Предзагрузка комплекта PP-OCRv5 из менеджера моделей.
export async function preloadOcr(status: (text: string) => void): Promise<void> {
  status('Загрузка моделей распознавания текста…');
  await Promise.all(assets.map((asset) => getAsset(asset)));
  status('Готово');
}
export async function recognizeImage(image: Blob, status: (text: string) => void): Promise<string> {
  // ORT + PaddleOCR — тяжёлая инициализация: простой файловый ASR-воркер выгружаем.
  releaseIdleFileRuntime();
  status('Загрузка моделей распознавания текста…');
  const [det, rec] = await Promise.all(assets.map(getAsset));
  const urls = [URL.createObjectURL(det), URL.createObjectURL(rec)];
  let engine: Awaited<ReturnType<typeof import('@paddleocr/paddleocr-js').PaddleOCR.create>> | undefined;
  try {
    const { PaddleOCR } = await import('@paddleocr/paddleocr-js');
    status('Подготовка распознавания текста…');
    // ONNX Runtime загружается внутри OCR-worker'а, поэтому путь должен быть
    // абсолютным. Файлы лежат в public/ocr/runtime — тот же комплект 1.24.3,
    // что отдавал jsdelivr, но без стороннего CDN: расширения и сетевые сбои
    // браузера больше не могут сломать запуск worker'а.
    const wasmPaths = new URL(import.meta.env.BASE_URL + 'ocr/runtime/', document.baseURI).href;
    engine = await PaddleOCR.create({ worker: true, textDetectionModelName: 'PP-OCRv5_mobile_det', textDetectionModelAsset: {url: urls[0]}, textRecognitionModelName: 'cyrillic_PP-OCRv5_mobile_rec', textRecognitionModelAsset: {url: urls[1]}, ortOptions: {backend: 'wasm', numThreads: 1, wasmPaths} });
    status('Распознавание текста…');
    const [result] = await engine.predict(image);
    return result.items.map(item => item.text.trim()).filter(Boolean).join('\n');
  } finally { if (engine) await engine.dispose(); urls.forEach(URL.revokeObjectURL); }
}
