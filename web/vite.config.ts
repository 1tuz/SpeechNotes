import { defineConfig } from 'vite';
import { svelte } from '@sveltejs/vite-plugin-svelte';
import { VitePWA } from 'vite-plugin-pwa';
export default defineConfig({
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
    manifest: { lang: 'ru', name: 'Speech Notes', short_name: 'Speech Notes', start_url: './', display: 'standalone', background_color: '#f7f9fa', theme_color: '#f7f9fa', icons: [{src:'icon-192.png', sizes:'192x192', type:'image/png'}] },
    // Runtime-кэши OCR/ASR: имя v2 после отравления v1 у части браузеров —
    // CacheFirst без проверки статуса закэшировал ошибочный ответ, и worker
    // переставал запускаться (симптом «OCR worker failed»). cacheableResponse
    // [200] не даёт кэшировать сбои, смена имени отбрасывает старый кэш.
    // Файлы /ocr/runtime/ (ORT glue+binary для OCR) не должны перехватываться
    // SW никаким маршрутом: в Firefox перехваченный динамический import()
    // внутри worker'а падает («unexpected error») — они грузятся по сети с
    // обычным HTTP-кэшем, поэтому .mjs не включён в globPatterns, а .wasm
    // исключён из precache через globIgnores.
    workbox: { globPatterns: ['**/*.{js,css,html,png,svg,woff2,wasm}'], globIgnores: ['**/worker-entry-*.js', '**/dist-*.js', '**/ort-wasm-*.wasm', '**/ocr/runtime/*.wasm'], cleanupOutdatedCaches: true, runtimeCaching: [{ urlPattern: ({url}) => url.origin === self.location.origin && /\/assets\/(worker-entry-|dist-|ort-wasm-)/.test(url.pathname), handler: 'CacheFirst', options: { cacheName: 'ocr-runtime-v2', cacheableResponse: { statuses: [200] } } }] },
  })],
});
