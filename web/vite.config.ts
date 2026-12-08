import { defineConfig } from 'vite';
import { svelte } from '@sveltejs/vite-plugin-svelte';
import { VitePWA } from 'vite-plugin-pwa';
export default defineConfig({
  base: process.env.GITHUB_ACTIONS ? '/SpeechNotes/' : './',
  plugins: [svelte(), VitePWA({
    registerType: 'prompt',
    manifest: { lang: 'ru', name: 'Speech Notes', short_name: 'Speech Notes', start_url: './', display: 'standalone', background_color: '#f7f9fa', theme_color: '#f7f9fa', icons: [{src:'icon-192.png', sizes:'192x192', type:'image/png'}] },
    workbox: { globPatterns: ['**/*.{js,css,html,png,svg,woff2,wasm}'], globIgnores: ['**/worker-entry-*.js', '**/dist-*.js', '**/ort-wasm-*.wasm'], cleanupOutdatedCaches: true, runtimeCaching: [{ urlPattern: ({url}) => url.origin === self.location.origin && /\/assets\/(worker-entry-|dist-|ort-wasm-)/.test(url.pathname), handler: 'CacheFirst', options: { cacheName: 'ocr-runtime-v1' } }, { urlPattern: /^https:\/\/cdn\.jsdelivr\.net\/npm\/onnxruntime-web@1\.24\.3\/dist\//, handler: 'CacheFirst', options: { cacheName: 'ocr-onnx-v1' } }] },
  })],
});
