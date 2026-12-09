// Встроенный обновлятор PWA на базе Service Worker от vite-plugin-pwa (prompt-режим).
// Регистрация выполняется здесь, потому что инжектируемый скрипт плагина сам вешает
// перезагрузку на событие controlling — вместе с ручным применением это давало бы
// двойной reload. Данные пользователя не затрагиваются: применение обновления — это
// только активация ждущего воркера и перезагрузка страницы (precache обновляется
// до активации, IndexedDB/OPFS/Cache API моделей не очищаются).

export type UpdateWatcher = {
  check: (force?: boolean) => Promise<boolean>;
  apply: (worker: ServiceWorker) => Promise<void>;
  dispose: () => void;
};

// Частые возвраты в приложение не должны штормить сеть: проверка не чаще раза в минуту,
// фоновая проверка во время работы — раз в полчаса. sw.js весит килобайты.
const MIN_CHECK_GAP = 60_000;
const PERIODIC_CHECK = 30 * 60_000;
const APPLY_TIMEOUT = 20_000;

export function watchWebUpdates(onWaiting: (worker: ServiceWorker | null, version: string | null) => void): UpdateWatcher {
  const sw = navigator.serviceWorker;
  let registration: ServiceWorkerRegistration | undefined;
  let disposed = false;
  let applying = false;
  let watched: ServiceWorker | null = null;
  let lastCheck = 0;
  let reloadTimer: ReturnType<typeof setTimeout> | undefined;
  let periodicTimer: ReturnType<typeof setInterval> | undefined;
  let versionWorker: ServiceWorker | null = null;
  let version: string | null = null;
  let applyWorker: ServiceWorker | null = null;
  let rejectApply: ((reason: Error) => void) | undefined;

  // Резервный путь применения: если контролёра сменился (clientsClaim), перезагрузку
  // делает changed(); если нет — ждём activated у применяемого воркера.
  function onApplyWorkerStateChange() {
    if (!applying || applyWorker?.state !== 'activated') return;
    if (reloadTimer) clearTimeout(reloadTimer);
    window.location.reload();
  }

  // Номер новой версии берём из поля version манифеста деплоя — оно обновляется тем же
  // релизом, что и sw.js. Cache-busting параметр выводит запрос из-под маршрута
  // PrecacheRoute в Service Worker'е (иначе SW вернёт из кэша манифест СТАРОЙ версии),
  // а no-store не даёт HTTP-кэшу отдать устаревший ответ. Нет достоверных метаданных
  // (ошибка сети, старый манифест) — null, выдуманный номер не показывается.
  async function pendingVersion(): Promise<string | null> {
    try {
      const url = new URL(`manifest.webmanifest?v=${Date.now()}`, document.baseURI);
      const response = await fetch(url, { cache: 'no-store' });
      if (!response.ok) return null;
      const manifest: unknown = await response.json();
      const value = (manifest as { version?: unknown }).version;
      return typeof value === 'string' && value ? value : null;
    } catch { return null; }
  }

  function publish() {
    if (disposed) return;
    const worker = sw?.controller ? registration?.waiting ?? null : null;
    // Без контролёра (первая установка PWA) уведомление не показывается вовсе.
    if (!worker) { versionWorker = null; version = null; onWaiting(null, null); return; }
    if (worker !== versionWorker) {
      versionWorker = worker;
      version = null;
      void pendingVersion().then((value) => {
        version = value;
        if (!disposed) onWaiting(worker, version);
      });
    } else {
      onWaiting(worker, version);
    }
  }

  function watchInstalling() {
    watched?.removeEventListener('statechange', publish);
    watched = registration?.installing ?? null;
    watched?.addEventListener('statechange', publish);
    publish();
  }

  function changed() {
    // controllerchange без нашей команды — контролёра сменили извне; просто обновляем
    // сведения о ждущем воркере, страницу не трогаем.
    if (!applying) { publish(); return; }
    if (reloadTimer) clearTimeout(reloadTimer);
    window.location.reload();
  }

  async function check(force = false): Promise<boolean> {
    if (!sw || disposed) return false;
    const now = Date.now();
    if (!force && now - lastCheck < MIN_CHECK_GAP) return !!registration?.installing;
    lastCheck = now;
    try {
      registration ??= await sw.getRegistration();
      if (!registration || disposed) return false;
      await registration.update();
    } catch { return false; }
    publish();
    return !!registration.installing;
  }

  function autoCheck() { void check().catch(() => {}); }
  function onVisibility() { if (document.visibilityState === 'visible') autoCheck(); }

  if (sw) {
    sw.addEventListener('controllerchange', changed);
    window.addEventListener('focus', autoCheck);
    document.addEventListener('visibilitychange', onVisibility);
    periodicTimer = setInterval(autoCheck, PERIODIC_CHECK);
    void sw
      .register(new URL('sw.js', document.baseURI))
      .then((registered) => {
        if (disposed) return;
        registration = registered;
        registered.addEventListener('updatefound', watchInstalling);
        watchInstalling();
      })
      .catch(() => { /* без SW приложение работает: офлайн-режим и обновления недоступны */ });
  }

  return {
    check(force?: boolean) { return check(force); },
    apply(worker: ServiceWorker): Promise<void> {
      if (!registration || registration.waiting !== worker || applying || !sw?.controller) {
        return Promise.reject(new Error('Нет ожидающего обновления'));
      }
      applying = true;
      applyWorker = worker;
      worker.addEventListener('statechange', onApplyWorkerStateChange);
      return new Promise<void>((_resolve, reject) => {
        rejectApply = reject;
        reloadTimer = setTimeout(() => {
          applying = false;
          applyWorker?.removeEventListener('statechange', onApplyWorkerStateChange);
          applyWorker = null;
          rejectApply = undefined;
          reject(new Error('Обновление не применилось за отведённое время'));
        }, APPLY_TIMEOUT);
        try { worker.postMessage({ type: 'SKIP_WAITING' }); }
        catch (error) {
          clearTimeout(reloadTimer);
          applying = false;
          applyWorker?.removeEventListener('statechange', onApplyWorkerStateChange);
          applyWorker = null;
          rejectApply = undefined;
          reject(error instanceof Error ? error : new Error(String(error)));
        }
      });
    },
    dispose() {
      disposed = true;
      registration?.removeEventListener('updatefound', watchInstalling);
      watched?.removeEventListener('statechange', publish);
      applyWorker?.removeEventListener('statechange', onApplyWorkerStateChange);
      applyWorker = null;
      sw?.removeEventListener('controllerchange', changed);
      window.removeEventListener('focus', autoCheck);
      document.removeEventListener('visibilitychange', onVisibility);
      if (periodicTimer) clearInterval(periodicTimer);
      if (reloadTimer) clearTimeout(reloadTimer);
      rejectApply?.(new Error('Слушатель обновлений остановлен'));
    },
  };
}
