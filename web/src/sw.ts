// Кастомный Service Worker вместо generateSW (injectManifest). Причины перехода:
// 1) SharedArrayBuffer для многопоточного TinyASR требует crossOriginIsolated —
//    заголовки COOP/COEP нельзя выставить на GitHub Pages, но их можно добавить
//    к ответу навигации из Service Worker (приём coi-serviceworker).
// 2) Полный контроль над циклом обновления: SKIP_WAITING + clientsClaim уже
//    обслуживаются src/web-updates.ts.
// Precache: globPatterns/globIgnores из vite.config применяются при сборке
// (injectManifest), манифест приходит в self.__WB_MANIFEST. Ревизии не ведём:
// установка перезакачивает список с cache:'reload' и перезаписывает записи.
// Типы локальные структурные: lib.webworker несовместима с DOM-lib всего проекта.
type ManifestEntry = { url: string; revision?: string };
type ExtendableEventLike = { waitUntil: (promise: Promise<unknown>) => void };
type FetchEventLike = { request: Request; respondWith: (response: Promise<Response> | Response) => void };
type SWGlobal = {
  location: { origin: string; href: string };
  skipWaiting: () => Promise<void>;
  clients: { claim: () => Promise<unknown> };
  addEventListener(type: 'install' | 'activate', handler: (event: ExtendableEventLike) => void): void;
  addEventListener(type: 'message', handler: (event: { data?: { type?: string } }) => void): void;
  addEventListener(type: 'fetch', handler: (event: FetchEventLike) => void): void;
};
const sw = self as unknown as SWGlobal;
// Литерал self.__WB_MANIFEST обязан остаться в собранном SW: workbox injectManifest
// ищет его в минифицированном файле (прямое обращение к глобалу не алиасируется).
declare global {
  interface Window { __WB_MANIFEST: ManifestEntry[] }
}
const manifest: ManifestEntry[] = self.__WB_MANIFEST;
export {};

const PRECACHE = 'speechnotes-precache-v1';
const OCR_RUNTIME = 'ocr-runtime-v2';
// Файлы /ocr/runtime/ (ORT для OCR) не должны попадать в precache и грузятся
// по сети с CacheFirst: перехваченный import() внутри воркера падает в Firefox.
const OCR_RUNTIME_PATTERN = /\/assets\/(worker-entry-|dist-|ort-wasm-)/;

sw.addEventListener('install', (event) => {
  event.waitUntil((async () => {
    const cache = await caches.open(PRECACHE);
    // Поштучный cache.add: cache.addAll в Firefox бросает InvalidStateError на
    // массиве Request-объектов с cache:'reload' (install падает молча, registration
    // отбрасывается). cache:'reload' не даёт HTTP-кэшу отдать устаревший файл.
    for (const entry of manifest) {
      await cache.add(new Request(entry.url, { cache: 'reload' }));
    }
    // Без skipWaiting здесь: prompt-режим требует СТАБИЛЬНОГО waiting-воркера,
    // пока пользователь не подтвердит применение в диалоге (web-updates.ts шлёт
    // SKIP_WAITING по клику «Обновить»). skipWaiting в install активировал новый
    // SW немедленно, waiting исчезал, и клик «Обновить» оставался без действия.
  })());
});

sw.addEventListener('activate', (event) => {
  event.waitUntil((async () => {
    const names = await caches.keys();
    await Promise.all(names
      .filter((name) => name !== PRECACHE && (name.startsWith('workbox-precache') || name.startsWith('ocr-runtime')))
      .map((name) => caches.delete(name)));
    await sw.clients.claim();
  })());
});

// COI-заголовки ставятся только на навигации: они изолируют страницу
// (SharedArrayBuffer), не касаясь подресурсов. credentialless, а не require-corp:
// кросс-доменные веса моделей (HF CDN, raw.githubusercontent) без CORP заголовков
// под require-corp не грузятся, а credentials они и не используют.
function withCoiHeaders(response: Response): Response {
  const headers = new Headers(response.headers);
  headers.set('Cross-Origin-Opener-Policy', 'same-origin');
  headers.set('Cross-Origin-Embedder-Policy', 'credentialless');
  return new Response(response.body, { status: response.status, statusText: response.statusText, headers });
}

async function navigationResponse(request: Request): Promise<Response> {
  const cache = await caches.open(PRECACHE);
  const indexUrl = new URL('index.html', sw.location.href).href;
  const cached = await cache.match(indexUrl, { ignoreSearch: true });
  if (cached) return withCoiHeaders(cached);
  const network = await fetch(request);
  return network.ok ? withCoiHeaders(network) : network;
}

async function cacheFirst(request: Request, cacheName: string): Promise<Response> {
  const cache = await caches.open(cacheName);
  const cached = await cache.match(request, { ignoreSearch: true });
  if (cached) return cached;
  const response = await fetch(request);
  // CacheFirst без проверки статуса отравил v1 кэш OCR ошибочным ответом — [200] только.
  if (response.ok) await cache.put(request, response.clone());
  return response;
}

// Скрипты воркеров (TinyASR/TinyLID/Gemma/Wren/OCR-entry) — network-first с fallback
// на кэш, и в обоих случаях ответ помечается COEP, унаследованным от страницы.
// На изолированной (COEP) странице Gecko отказывается запускать dedicated worker,
// чей скрипт пришёл без COEP-заголовка — «пустая» ошибка загрузки; тот же ассет
// из blob-URL или на неизолированной странице стартует нормально.
function withWorkerCoep(response: Response): Response {
  const headers = new Headers(response.headers);
  headers.set('Cross-Origin-Embedder-Policy', 'credentialless');
  headers.set('Content-Type', 'text/javascript');
  return new Response(response.body, { status: response.status, statusText: response.statusText, headers });
}

async function workerScriptResponse(request: Request, fallbackCache: string): Promise<Response> {
  try {
    const network = await fetch(request);
    if (network.ok) return withWorkerCoep(network);
  } catch { /* офлайн — ниже кэш */ }
  const cache = await caches.open(fallbackCache);
  const cached = await cache.match(request, { ignoreSearch: true });
  return cached ? withWorkerCoep(cached) : new Response('', { status: 504 });
}

// COEP без подмены Content-Type: для .wasm подмена ломает instantiate.
function withCoep(response: Response): Response {
  const headers = new Headers(response.headers);
  headers.set('Cross-Origin-Embedder-Policy', 'credentialless');
  return new Response(response.body, { status: response.status, statusText: response.statusText, headers });
}

async function ortAssetResponse(request: Request, cacheName: string): Promise<Response> {
  const cache = await caches.open(cacheName);
  const cached = await cache.match(request, { ignoreSearch: true });
  if (cached) return withCoep(cached);
  const response = await fetch(request);
  if (response.ok) await cache.put(request, response.clone());
  return response.ok ? withCoep(response) : response;
}

const WORKER_SCRIPT_PATTERN = /\/assets\/(tinyasr\.worker-|tinylid\.worker-|gemma\.worker-|diarization\.worker-|wren\.worker-|worker-entry-)/;
// Артефакты ONNX Runtime Web (emitted-ассеты бандлера). Файл jsep-модуля служит
// и обычным import(), и скриптом pthread-воркера: на COI-странице Gecko запускает
// воркер только с COEP на ответе, поэтому ко всем ответам маршрута добавляется
// COEP, а сам маршрут — CacheFirst (network-first для import() внутри воркера
// ненадёжен в Firefox, см. историю /ocr/runtime/).
const ORT_ASSETS_PATTERN = /\/(assets\/ort-wasm-simd-threaded|ort\/runtime\/)/;

sw.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url);
  if (url.origin !== sw.location.origin || event.request.method !== 'GET') return;
  if (event.request.mode === 'navigate') {
    event.respondWith(navigationResponse(event.request));
    return;
  }
  // Манифест всегда из сети: обновлятор читает по нему номер новой версии,
  // кэшированная копия показывала бы версию текущего деплоя.
  if (url.pathname.endsWith('/manifest.webmanifest')) return;
  if (WORKER_SCRIPT_PATTERN.test(url.pathname)) {
    event.respondWith(workerScriptResponse(event.request, url.pathname.includes('/worker-entry-') ? OCR_RUNTIME : PRECACHE));
    return;
  }
  if (ORT_ASSETS_PATTERN.test(url.pathname)) {
    event.respondWith(ortAssetResponse(event.request, OCR_RUNTIME));
    return;
  }
  if (OCR_RUNTIME_PATTERN.test(url.pathname)) {
    event.respondWith(cacheFirst(event.request, OCR_RUNTIME));
    return;
  }
  // Precache-ресурс: пути манифеста относительные (с base='/SpeechNotes/' — под префиксом).
  const precached = manifest.some((entry) => url.pathname === '/' + entry.url || url.pathname.endsWith('/' + entry.url));
  if (precached) event.respondWith(cacheFirst(event.request, PRECACHE));
});

sw.addEventListener('message', (event) => {
  if (event.data && event.data.type === 'SKIP_WAITING') void sw.skipWaiting();
});
