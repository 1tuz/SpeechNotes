// Реестр локальных моделей веб-версии (статусы, размеры, скачивание, удаление).
// Весовое хранение: TinyASR/VAD/LID, OCR и диаризация — в db.models + attachments
// (OPFS), Gemma — в Cache API Transformers.js (одна копия, без дублей).
import { WrenClient } from '../translation/client';
import { installedBytes, downloadBytes, packageUrl } from '../translation/package';
import { db } from '../db';
import { attachments } from '../attachments';
import { models as asrModels, modelFile, resetFileRuntime } from '../transcription';
import { AI_MODEL_FLAG, aiRuntime } from '../ai/aiRuntime';
import { DIARIZATION_MODELS } from '../diarization/models';
import { diarizationModelFiles } from '../diarization/runtime';

export type ModelCard = {
  id: 'speech' | 'ai' | 'ocr' | 'diarization' | 'translation';
  title: string;
  category: string;
  icon: string;
  warning: string;
  installed: boolean;
  bytes: number | null;
  // Размер загрузки из метаданных артефактов, а не измерение. null — достоверных
  // метаданных нет, выдуманные значения в интерфейсе не показываются.
  downloadBytes: number | null;
  downloadApprox: boolean;
};

const ASR_IDS = asrModels.map((model) => model.name);
const OCR_IDS = ['PP-OCRv5_mobile_det.tar', 'cyrillic_PP-OCRv5_mobile_rec.tar'];
const DIARIZATION_IDS = DIARIZATION_MODELS.map((model) => model.id);
// Точный объём загрузки комплекта диаризации: pyannote-segmentation-3.0.onnx 5 992 913 +
// redimnet2-b3-vox2-lm.onnx 18 041 088 (SHA-256 закреплены в diarization/models.ts,
// размеры и хэши сверены с источниками 2026-12-10). Хранится без распаковки.
const DIARIZATION_DOWNLOAD_BYTES = 23_984_001;
// Приблизительные размеры весов по dtype, когда заголовки кэша недоступны.
const AI_MODEL_BYTES: Record<string, number> = { q4f16: 298_000_000, q4: 348_000_000 };

// Метаданные объёма загрузки. Для speech — сумма content-length закреплённых .gz-архивов
// (хэши в transcription.ts фиксируют ревизию, значения сверены 2026-12-24):
// en-ru-uk.tzf.gz 33 400 935 + silero_vad.onnx.gz 1 936 861 + tinylid.bin.gz 3 878 012.
// Размер установленной модели (~45 МБ) больше, потому что хранится распакованное.
// Для OCR — размеры локальных .tar из public/ocr (проверены тем же свершением).
// Для AI — размеры LFS-файлов onnx-community/gemma-3-270m-it-ONNX из HF API; точный
// объём зависит от dtype (q4f16 ≈ 298 МБ, q4 ≈ 348 МБ) и набора файлов токенизатора,
// поэтому показывается приближение.
const SPEECH_DOWNLOAD_BYTES = 39_215_808;
const OCR_DOWNLOAD_BYTES = 12_922_880;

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

export async function aiModelState(): Promise<{ installed: boolean; bytes: number | null; dtype: string | null }> {
  try {
    const dtype = localStorage.getItem(AI_MODEL_FLAG);
    if (!dtype) return { installed: false, bytes: null, dtype: null };
    // Размер известен из фактического скачивания (проверяем кэш Transformers.js).
    const cache = await caches?.open('transformers-cache').catch(() => undefined);
    // Без Cache API проверить фактическое наличие весов нельзя — модель не считается
    // установленной (раньше здесь ошибочно возвращалось installed: true).
    if (!cache) return { installed: false, bytes: null, dtype };
    const keys = await cache.keys();
    const gemma = keys.filter((request) => request.url.includes('gemma-3-270m'));
    if (!gemma.length) return { installed: false, bytes: null, dtype };
    let total = 0;
    for (const request of gemma) {
      const response = await cache.match(request);
      total += Number(response?.headers.get('content-length') || 0);
    }
    return { installed: true, bytes: total || AI_MODEL_BYTES[dtype] || null, dtype };
  } catch { return { installed: false, bytes: null, dtype: null }; }
}

async function withWren<T>(action: (client: WrenClient) => Promise<T>): Promise<T> {
  const client = new WrenClient();
  try { return await action(client); } finally { client.close(); }
}

export async function modelCards(): Promise<ModelCard[]> {
  const [speechBytes, ocrBytes, ai, diarizationBytes, translation] = await Promise.all([
    storedSize(ASR_IDS),
    storedSize(OCR_IDS),
    aiModelState(),
    storedSize(DIARIZATION_IDS),
    withWren(client => client.installed()).catch(() => false),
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
      downloadBytes: SPEECH_DOWNLOAD_BYTES,
      downloadApprox: false,
    },
    {
      id: 'translation',
      title: 'Перевод · дополнительно',
      category: 'SpeechNotes Translate · INT8 · ru, en, uk',
      icon: 'translate',
      warning: 'Перевод станет недоступен. Диктовка, расшифровка и сохранённые заметки останутся.',
      installed: translation,
      bytes: translation ? installedBytes : null,
      downloadBytes,
      downloadApprox: false,
    },
    {
      id: 'ai',
      title: 'Улучшение текста',
      category: 'Gemma 3 270M IT · ONNX q4f16/q4',
      icon: 'auto_awesome',
      warning: 'Действия «Улучшить»: исправление ошибок, структура, чек-листы и заголовки станут недоступны.',
      installed: ai.installed,
      bytes: ai.bytes,
      downloadBytes: AI_MODEL_BYTES[ai.dtype ?? 'q4f16'] ?? null,
      downloadApprox: true,
    },
    {
      id: 'ocr',
      title: 'Распознавание текста',
      category: 'PP-OCRv5 · ru, uk, en',
      icon: 'abc',
      warning: '«Из изображения» перестанет распознавать текст, пока комплект не будет загружен снова.',
      installed: ocrBytes !== null,
      bytes: ocrBytes,
      downloadBytes: OCR_DOWNLOAD_BYTES,
      downloadApprox: false,
    },
    {
      id: 'diarization',
      title: 'Разделение спикеров',
      category: 'Pyannote Segmentation 3.0 · ReDimNet2 B3',
      icon: 'group',
      warning: 'Переключатель «Спикеры» перестанет разделять реплики, пока комплект не будет загружен снова.',
      // Комплект считается установленным только целиком: обе модели нужны всегда.
      installed: diarizationBytes !== null,
      bytes: diarizationBytes,
      downloadBytes: DIARIZATION_DOWNLOAD_BYTES,
      downloadApprox: false,
    },
  ];
}

// Структурированный статус скачивания для менеджера моделей: имя этапа без имён
// внутренних файлов и агрегированный процент (null — метрики нет, показывается
// неопределённая шкала).
export type ModelDownloadStatus = { label: string; percent: number | null };

// Скачивание по требованию из менеджера моделей: те же функции, что использует первая операция.
export async function downloadModel(id: ModelCard['id'], onStatus: (status: ModelDownloadStatus) => void): Promise<void> {
  if (id === 'translation') {
    return withWren(async client => {
      return client.download(packageUrl, percent => onStatus({
        label: percent >= 99 ? 'Проверка файлов…' : 'Скачивание…', percent,
      }));
    });
  }
  if (id === 'speech') {
    // modelFile шлёт текстовые статусы с именами файлов; для карточки разбираем их
    // и сводим в байт-взвешенный процент по трём файлам пака.
    const weights: Record<string, number> = { 'en-ru-uk.tzf': 33_400_935, 'silero_vad.onnx': 1_936_861, 'tinylid.bin': 3_878_012 };
    const percents = new Map<string, number | null>(Object.keys(weights).map((name) => [name, null]));
    const weightSum = Object.values(weights).reduce((a, b) => a + b, 0);
    const emitDownload = () => {
      let known = 0, anyUnknown = false;
      for (const [name, percent] of percents) {
        if (percent === null) anyUnknown = true;
        else known += (weights[name] ?? 0) * percent;
      }
      onStatus({ label: 'Скачивание…', percent: anyUnknown ? null : Math.min(100, Math.round(known / weightSum)) });
    };
    for (const model of asrModels) {
      await modelFile(model, (text) => {
        const percent = text.match(/^Загрузка (.+?): (\d+)%$/);
        const start = text.match(/^Загрузка модели (.+?)…$/);
        const check = text.startsWith('Проверка модели ');
        if (percent) {
          if (weights[percent[1]] !== undefined) percents.set(percent[1], Number(percent[2]));
          emitDownload();
        } else if (start && weights[start[1]] !== undefined) {
          percents.set(start[1], null);
          emitDownload();
        } else if (check) {
          onStatus({ label: 'Проверка файлов…', percent: null });
        }
        // «Загрузка X: N.N МБ» и прочие варианты — шкала уже ждёт процентов.
      });
    }
    onStatus({ label: 'Готово', percent: 100 });
  } else if (id === 'diarization') {
    // Проценты двух файлов взвешиваются по их размерам (байты в diarization/models.ts).
    const weights = new Map<string, number>(DIARIZATION_MODELS.map((model) => [model.id, model.bytes]));
    const percents = new Map<string, number | null>([...weights.keys()].map((key) => [key, null]));
    const weightSum = [...weights.values()].reduce((a, b) => a + b, 0);
    const emit = () => {
      let known = 0, anyUnknown = false;
      for (const [key, percent] of percents) {
        if (percent === null) anyUnknown = true;
        else known += (weights.get(key) ?? 0) * percent;
      }
      onStatus({ label: 'Скачивание…', percent: anyUnknown ? null : Math.min(100, Math.round(known / weightSum)) });
    };
    await diarizationModelFiles(
      (text) => {
        const start = text.match(/^Загрузка модели (.+?)…$/);
        if (start && percents.has(start[1])) { percents.set(start[1], null); emit(); }
        else onStatus({ label: 'Проверка файлов…', percent: null });
      },
      undefined,
      (fileId, percent) => { percents.set(fileId, percent); emit(); },
    );
    onStatus({ label: 'Готово', percent: 100 });
  } else if (id === 'ocr') {
    const { preloadOcr } = await import('../ocr');
    await preloadOcr(() => onStatus({ label: 'Скачивание…', percent: null }));
    onStatus({ label: 'Готово', percent: 100 });
  } else {
    const { preloadGemini } = await import('../ai/aiRuntime');
    await preloadGemini((update) => onStatus(
      update.percent === null
        ? { label: 'Подготовка…', percent: null }
        : { label: update.percent >= 100 ? 'Готово' : 'Скачивание…', percent: update.percent },
    ));
  }
}

export async function deleteModel(id: ModelCard['id']): Promise<void> {
  if (id === 'translation') return withWren(client => client.remove());
  const ids = id === 'speech' ? ASR_IDS : id === 'ocr' ? OCR_IDS : id === 'diarization' ? DIARIZATION_IDS : [];
  // Инвалидация прогретых рантаймов: удалённая модель не должна оставаться
  // резидентной в воркерах после удаления из хранилища.
  if (id === 'speech') resetFileRuntime();
  if (id === 'ai') aiRuntime.dispose();
  // У диаризации резидентного рантайма нет: воркер создаётся и завершается
  // на каждую операцию, сбрасывать нечего.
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
