import wasmUrl from './wren.wasm?url';
import { installed, install, remove, readAsset } from './storage';
import { loadEngine } from './engine';
import { WrenTokenizer } from './tokenizer';
import type { Request } from './client';

let translate: Awaited<ReturnType<typeof loadEngine>> | undefined;

async function start() {
  const response = await fetch(wasmUrl);
  if (!response.ok) throw new Error('Не удалось загрузить модуль WebAssembly.');
  const vocab = JSON.parse(await (await readAsset('shared_vocabulary.json')).text());
  const merges = await (await readAsset('merges.bin')).arrayBuffer();
  return loadEngine(await response.arrayBuffer(), await readAsset('model.bin'), new WrenTokenizer(vocab, merges));
}

async function run(request: Request) {
  switch (request.action) {
    case 'installed': return installed();
    case 'download': {
      translate = undefined;
      const response = await fetch(request.url, { cache: 'no-store', credentials: 'omit' });
      if (!response.ok) throw new Error('Не удалось скачать пакет. Проверьте подключение и повторите попытку.');
      return install(response, progress => self.postMessage({ progress }));
    }
    case 'remove':
      translate = undefined;
      return remove();
    case 'translate':
      translate ??= await start();
      return translate(request.text, request.from, request.to);
  }
}

self.onmessage = async ({ data }: MessageEvent<Request>) => {
  try {
    self.postMessage({ result: await run(data) });
  } catch (reason) {
    const error = reason instanceof Error ? reason.message : String(reason);
    self.postMessage({ error: reason instanceof DOMException && reason.name === 'QuotaExceededError'
      ? 'В хранилище браузера не хватает места для Wren.'
      : error });
  }
};
