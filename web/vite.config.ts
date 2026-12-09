import { readFileSync } from 'node:fs';
import { defineConfig } from 'vite';
import { svelte } from '@sveltejs/vite-plugin-svelte';
import { VitePWA } from 'vite-plugin-pwa';

// Единственный источник версии приложения: package.json. Она попадает в define
// (интерфейс), в манифест (метаданные для диалога обновления) и в sw.js-релиз.
const pkg = JSON.parse(readFileSync(new URL('./package.json', import.meta.url), 'utf8')) as { version: string };

export default defineConfig({
  define: { __APP_VERSION__: JSON.stringify(pkg.version) },
  base: process.env.GITHUB_ACTIONS ? '/SpeechNotes/' : './',
  // Один экземпляр ядра Milkdown: dep-оптимизатор инлайнит @milkdown/ctx в каждый
  // чанк входа, ломая идентичность slice-типов. Исключаем весь воркспейс milkdown,
  // чтобы модули грузились как общий ESM-граф (в prod-сборке rollup дедуплицирует сам).
  optimizeDeps: {
    // micromark (через пресеты milkdown) тянет CJS-пакет debug — он должен остаться
    // предзаготовленным, иначе raw ESM импорт без default экспорта падает в браузере.
    include: ['debug', 'extend', 'ms'],
    exclude: ['@milkdown/kit', '@milkdown/core', '@milkdown/ctx', '@milkdown/exception', '@milkdown/prose', '@milkdown/transformer', '@milkdown/utils', '@milkdown/preset-commonmark', '@milkdown/preset-gfm', '@milkdown/plugin-history', '@milkdown/plugin-listener'],
  },
  plugins: [svelte(), VitePWA({
    registerType: 'prompt',
    // Регистрацию SW выполняет src/web-updates.ts: инжектируемый скрипт плагина в
    // prompt-режиме сам перезагружает страницу на controlling и конфликтовал бы с
    // ручным применением обновления (двойной reload).
    injectRegister: false,
    manifest: { lang: 'ru', name: 'Speech Notes', short_name: 'Speech Notes', start_url: './', display: 'standalone', background_color: '#f7f9fa', theme_color: '#f7f9fa', version: pkg.version, icons: [{src:'icon-192.png', sizes:'192x192', type:'image/png'}] },
    // Runtime-кэши OCR/ASR: имя v2 после отравления v1 у части браузеров —
    // CacheFirst без проверки статуса закэшировал ошибочный ответ, и worker
    // переставал запускаться (симптом «OCR worker failed»). cacheableResponse
    // [200] не даёт кэшировать сбои, смена имени отбрасывает старый кэш.
    // Файлы /ocr/runtime/ (ORT glue+binary для OCR) не должны перехватываться
    // SW никаким маршрутом: в Firefox перехваченный динамический import()
    // внутри worker'а падает («unexpected error») — они грузятся по сети с
    // обычным HTTP-кэшем, поэтому .mjs не включён в globPatterns, а .wasm
    // исключён из precache через globIgnores.
    workbox: { globPatterns: ['**/*.{js,css,html,png,svg,woff2,wasm}'], globIgnores: ['**/worker-entry-*.js', '**/dist-*.js', '**/ort-wasm-*.wasm', '**/ocr/runtime/*.wasm'], cleanupOutdatedCaches: true,
      // prompt-режим генерирует SW без clientsClaim: после SKIP_WAITING новый воркер
      // активируется, но не берёт под контроль живые страницы, и controllerchange
      // не срабатывает. claim даёт перезагрузку по controllerchange; резервный путь —
      // statechange→activated в src/web-updates.ts.
      clientsClaim: true,
      runtimeCaching: [{ urlPattern: ({url}) => url.origin === self.location.origin && /\/assets\/(worker-entry-|dist-|ort-wasm-)/.test(url.pathname), handler: 'CacheFirst', options: { cacheName: 'ocr-runtime-v2', cacheableResponse: { statuses: [200] } } }] },
  })],
});
