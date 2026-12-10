// AI-воркер: Gemma 3 270M IT через Transformers.js. Жадное декодирование (do_sample: false),
// фиксированный chat template модели, никаких случайных семплов и истории диалога.
// Веса — одна копия в Cache API браузера; WebGPU → q4f16, иначе WASM → q4.
import { pipeline, env } from '@huggingface/transformers';

env.allowLocalModels = false;

const MODEL_ID = 'onnx-community/gemma-3-270m-it-ONNX';
const MODEL_REVISION = '2dbbfdb1b59bd034eb959428c6a7da9dd7ea27f0';

let generator: Awaited<ReturnType<typeof pipeline>> | undefined;
let loadingPromise: Promise<{ device: string; dtype: string }> | undefined;

async function detectWebGpu(): Promise<boolean> {
  if (!('gpu' in navigator)) return false;
  try {
    const adapter = await (navigator as any).gpu.requestAdapter();
    return Boolean(adapter);
  } catch { return false; }
}

async function load(onProgress: (stage: string, percent: number | null) => void): Promise<{ device: string; dtype: string }> {
  if (generator) return { device: 'cached', dtype: lastDtype };
  if (!loadingPromise) {
    loadingPromise = (async () => {
      const device = await detectWebGpu() ? 'webgpu' : 'wasm';
      const dtype = device === 'webgpu' ? 'q4f16' : 'q4';
      onProgress('Подготовка…', null);
      // transformers.js качает несколько файлов параллельно: прогресс агрегируется
      // по байтам всех файлов и передаётся наружу без имён файлов, с троттлингом,
      // иначе строка статуса дёргается несколько раз в секунду.
      const files = new Map<string, { loaded: number; total: number }>();
      let lastEmit = 0;
      const emit = () => {
        let loaded = 0, total = 0;
        for (const file of files.values()) { loaded += file.loaded; total += file.total; }
        const percent = total > 0 ? Math.min(100, Math.round((loaded / total) * 100)) : null;
        const now = performance.now();
        if (percent === null || percent >= 100 || now - lastEmit > 120) {
          lastEmit = now;
          onProgress('Скачивание', percent);
        }
      };
      generator = await pipeline('text-generation', MODEL_ID, {
        dtype,
        device,
        revision: MODEL_REVISION,
        progress_callback: (info: { status: string; file?: string; progress?: number; loaded?: number; total?: number }) => {
          if (info.status === 'progress' && info.total && info.file) {
            files.set(info.file, { loaded: info.loaded || 0, total: info.total });
            emit();
          } else if (info.status === 'done' && info.file) {
            const file = files.get(info.file);
            if (file) file.loaded = file.total;
            emit();
          } else if (info.status === 'ready') {
            onProgress('Модель в памяти', 100);
          }
        },
      });
      lastDtype = dtype;
      return { device, dtype };
    })();
    try { return await loadingPromise; }
    catch (error) { loadingPromise = undefined; generator = undefined; throw error; }
  }
  return loadingPromise;
}
let lastDtype = 'q4';
let warmed = false;
let requests: Promise<void> = Promise.resolve();

type RunRequest = {
  id: number;
  messages: Array<{ role: 'system' | 'user'; content: string }>;
  maxNewTokens: number;
};

onmessage = async ({ data }: { data: RunRequest & { type: 'load' | 'run' | 'unload' } }) => {
  // Запросы сериализуются: load/run/unload не пересекаются и не выгружают модель
  // между активными операциями.
  requests = requests.then(async () => {
    try {
      if (data.type === 'load') {
        const { device, dtype } = await load((stage, percent) => postMessage({ type: 'progress', stage, percent }));
        if (!warmed) {
          postMessage({ type: 'progress', stage: 'Прогрев модели', percent: null });
          // Реальный однотокенный прогрев компиляции графа — без пользовательских данных.
          await (generator as any)([{ role: 'user', content: 'OK' }], { do_sample: false, max_new_tokens: 1, return_full_text: false });
          warmed = true;
        }
        postMessage({ type: 'loaded', id: data.id, device, dtype });
      } else if (data.type === 'run') {
        const request = data as RunRequest;
        const { device, dtype } = await load((stage, percent) => postMessage({ type: 'progress', stage, percent }));
        postMessage({ type: 'ready', device, dtype });
        const output = await (generator as any)(request.messages, {
          do_sample: false,
          max_new_tokens: request.maxNewTokens,
          return_full_text: false,
        });
        // В v4 pipeline возвращает chat-формат: [{role, content}, …] — берём ответ ассистента.
        const generated = output?.[0]?.generated_text;
        let text = '';
        if (typeof generated === 'string') text = generated;
        else if (Array.isArray(generated)) {
          const last = generated[generated.length - 1];
          text = typeof last === 'string' ? last : String(last?.content ?? '');
        } else text = String(generated?.content ?? generated ?? '');
        postMessage({ type: 'result', id: request.id, text });
      } else if (data.type === 'unload') {
        await generator?.dispose();
        generator = undefined;
        loadingPromise = undefined;
        warmed = false;
        postMessage({ type: 'unloaded', id: data.id });
      }
    } catch (error) {
      postMessage({ type: 'error', id: data.id, message: String((error as Error)?.message || error) });
    }
  });
};
