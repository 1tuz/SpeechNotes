// «Быстрый запуск моделей»: при включении асинхронно прогреваются установленные
// модели (ASR-рантайм, комплект PP-OCR, Gemma) и готовые рантаймы удерживаются
// в памяти — выгрузка по тайм-ауту отключается, пока настройка активна. Все
// механизмы загрузки — существующие (modelFile/preloadOcr/preloadGemini), новых
// способов хранения и воркеров здесь не появляется.
import { modelCards } from './models/registry';
import { setFileRuntimeKeepWarm, warmFileRuntime } from './transcription';
import { preloadOcr } from './ocr';
import { aiRuntime, preloadGemini } from './ai/aiRuntime';

let warming: Promise<void> | undefined;

export async function applyFastStart(on: boolean): Promise<void> {
  setFileRuntimeKeepWarm(on);
  aiRuntime.setKeepWarm(on);
  if (!on) { warming = undefined; return; }
  // Прогрев идёт последовательно: параллельный дал бы пики RAM (Gemma ≈300 МБ
  // поверх распакованного ASR). Сбой прогрева не критичен: операция при
  // использовании сама загрузит то, чего не хватает.
  warming ??= (async () => {
    try {
      const cards = await modelCards();
      const installed = (id: 'speech' | 'ai' | 'ocr') => cards.find((card) => card.id === id)?.installed ?? false;
      const attempt = async (fn: () => Promise<unknown>) => { try { await fn(); } catch (error) { console.debug('[fast-start]', error); } };
      if (installed('speech')) await attempt(warmFileRuntime);
      if (installed('ocr')) await attempt(() => preloadOcr(() => {}));
      if (installed('ai')) await attempt(() => preloadGemini());
    } catch (error) { console.debug('[fast-start]', error); }
  })();
  await warming;
}
