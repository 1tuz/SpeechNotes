import { mount } from 'svelte';
import App from './App.svelte';
import './style.css';
import '@material/web/iconbutton/icon-button.js';
import '@material/web/button/filled-tonal-button.js';

// Миграция кэшей OCR: v1 могли отравиться ошибочным ответом (CacheFirst без
// проверки статуса) — из-за этого OCR worker не запускался вовсе. Новая схема
// использует ocr-runtime-v2; старые кэши удаляем при каждом запуске.
try {
  if (typeof caches !== 'undefined') {
    for (const name of ['ocr-runtime-v1', 'ocr-onnx-v1']) void caches.delete(name);
  }
} catch { /* отсутствие Cache Storage не мешает работе приложения */ }

mount(App, { target: document.getElementById('app')! });
