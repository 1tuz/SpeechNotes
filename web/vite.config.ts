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
    // Кастомный SW (src/sw.ts) вместо generateSW: генератор не умеет добавлять к
    // ответу навигации заголовки COOP/COEP, а без crossOriginIsolated недоступен
    // SharedArrayBuffer и многопоточный TinyASR. Обработчики маршрутов, cleanup
    // старых кэшей и SKIP_WAITING/clientsClaim — в самом src/sw.ts; src/web-updates.ts
    // (цикл обновления) не меняется.
    strategies: 'injectManifest',
    srcDir: 'src',
    filename: 'sw.ts',
    injectManifest: {
      globPatterns: ['**/*.{js,css,html,png,svg,woff2,wasm}'],
      // Файлы /ocr/runtime/ (ORT glue+binary для OCR) и /ort/runtime/ (ORT Web
      // для диаризации) не попадают в precache: в Firefox перехваченный
      // динамический import() внутри worker'а падает («unexpected error») —
      // их кэширует runtime-маршрут в src/sw.ts (v2).
      globIgnores: ['**/worker-entry-*.js', '**/dist-*.js', '**/ort-wasm-*.wasm', '**/ocr/runtime/*.wasm', '**/ort/runtime/*'],
    },
  })],
});
