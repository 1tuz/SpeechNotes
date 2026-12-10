// Верификация после включения mt-движка и переработки менеджера моделей:
// crossOriginIsolated через SW-заголовки, многопоточная транскрибация (rtf),
// параллельные загрузки моделей с M3-шкалой, OCR, цикл обновления.
// Запуск: node scripts/bench/final-verify.mjs
import puppeteer from 'puppeteer-core';
import { createServer } from 'node:http';
import { readFile, mkdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { extname, join } from 'node:path';

const root = new URL('../../', import.meta.url).pathname;
const distUpdate = new URL('../../dist-update', import.meta.url).pathname;
const shots = new URL('../ui-review', import.meta.url).pathname;
if (!existsSync(distUpdate)) { console.error('нет dist-update'); process.exit(1); }

const mime = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.png': 'image/png', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.tar': 'application/x-tar', '.wav': 'audio/wav' };
let serve = 'dist';
const server = createServer(async (req, res) => {
  try {
    const path = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    const file = join(root, serve, path === '/' ? 'index.html' : path.replace(/^\//, ''));
    if (/sw\.js$|manifest\.webmanifest$|index\.html$/.test(file)) res.setHeader('Cache-Control', 'no-cache');
    res.setHeader('Content-Type', mime[extname(file)] ?? 'application/octet-stream');
    res.end(await readFile(file));
  } catch { res.writeHead(404); res.end('nf'); }
});
await new Promise(r => server.listen(8794, '127.0.0.1', r));

const profile = `/tmp/zen-final-${Date.now()}`;
await mkdir(profile, { recursive: true });
const browser = await puppeteer.launch({
  browser: 'firefox', executablePath: '/Applications/Zen.app/Contents/MacOS/zen', protocol: 'webdriver',
  headless: true, args: ['-no-remote', '-profile', profile], dumpio: false, protocolTimeout: 600_000,
});
const page = await browser.newPage();
await page.setViewport({ width: 1440, height: 900 });
const errors = [];
page.on('pageerror', e => errors.push(e.message));
page.on('console', m => { if (m.type() === 'error') errors.push('[console] ' + m.text().slice(0, 200)); });

const url = 'http://127.0.0.1:8794/';
const ok = (name, pass, extra = '') => console.log(`${pass ? 'OK  ' : 'FAIL'} ${name}${extra ? ' · ' + extra : ''}`);

await page.goto(url, { waitUntil: 'networkidle2', timeout: 60000 });
await page.waitForSelector('.search', { timeout: 20000 });
await page.reload({ waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 20000 });
try { await page.waitForFunction(() => document.body.innerText.includes('Модели для Speech Notes'), { timeout: 4000 }); await page.evaluate(() => [...document.querySelectorAll('.dialog-actions button')].find(b => b.textContent === 'Позже')?.click()); } catch {}

const state1 = await page.evaluate(async () => ({
  isolated: self.crossOriginIsolated,
  controlled: Boolean(navigator.serviceWorker.controller),
}));
ok('Страница crossOriginIsolated (SW добавил COOP/COEP)', state1.isolated && state1.controlled, JSON.stringify(state1));

// Перехват сообщений движка.
await page.evaluate(() => {
  window.__wlog = [];
  const Orig = window.Worker;
  window.Worker = class extends Orig {
    #om = null;
    constructor(u, o) { super(u, o); }
    postMessage(m, tr) { window.__wlog.push({ t: Math.round(performance.now()), ev: 'in', type: m?.type, mt: m?.mt !== undefined, threads: m?.threads, bytes: m?.x?.length }); return super.postMessage(m, tr); }
    set onmessage(fn) { super.onmessage = (e) => { window.__wlog.push({ t: Math.round(performance.now()), ev: 'out', type: e.data?.type, ms: e.data?.ms, rtf: e.data?.rtf, threads: e.data?.threads }); fn(e); }; this.#om = fn; }
    get onmessage() { return this.#om; }
  };
});
async function waitModelsStored(count, timeout) {
  await page.waitForFunction((n) => new Promise((resolve) => {
    let db;
    const done = (ok) => { try { db?.close(); } catch { /* уже закрыт */ } resolve(ok); };
    const guard = setTimeout(() => done(false), 3000);
    const open = indexedDB.open('SpeechNotesWeb');
    open.onsuccess = () => {
      db = open.result;
      const rq = db.transaction('models').objectStore('models').count();
      rq.onsuccess = () => { clearTimeout(guard); done(rq.result >= n); };
      rq.onerror = () => { clearTimeout(guard); done(false); };
    };
    open.onerror = () => { clearTimeout(guard); done(false); };
  }), { timeout, polling: 1000 }, count);
}
async function transcribe(wav) {
  await page.evaluate(async (name) => {
    const buf = await (await fetch(`/scripts/bench/${name}`)).arrayBuffer();
    const dt = new DataTransfer(); dt.items.add(new File([buf], name, { type: 'audio/wav' }));
    const input = document.querySelector('input[type="file"]');
    input.files = dt.files;
    input.dispatchEvent(new Event('change', { bubbles: true }));
  }, wav);
  await page.waitForFunction(() => [...document.querySelectorAll('button')].some(b => b.textContent?.includes('Распознать речь')), { timeout: 30000 });
  await page.evaluate(() => [...document.querySelectorAll('button')].find(b => b.textContent?.includes('Распознать речь')).click());
  // Сеть до raw.githubusercontent медленная: сначала ждём фактической загрузки моделей.
  await waitModelsStored(3, 900000);
  await page.waitForFunction(() => [...document.querySelectorAll('[role="status"]')].some(s => s.textContent?.includes('Распознавание завершено')), { timeout: 600000, polling: 300 });
  const log = await page.evaluate(() => window.__wlog.splice(0));
  const asr = log.filter(r => r.type === 'filedone').pop();
  const init = log.find(r => r.ev === 'in' && r.type === 'init' && r.mt !== undefined);
  ok('Движок инициализирован в mt-режиме', Boolean(init?.mt) && init?.threads === 4, `threads=${init?.threads}`);
  ok('Транскрибация быстрее в ~2.5 раза (mt 4t)', asr && asr.rtf < 0.12, `rtf=${asr?.rtf?.toFixed(3)}`);
}

// Транскрибация: первая — со скачиванием моделей (~40 МБ).
console.log('   транскрибация 8.7s (первая, скачивает модели)…');
await transcribe('speech-8.7s.wav');

// OCR: изображение через canvas → «Распознать текст».
await page.evaluate(async () => {
  const canvas = document.createElement('canvas');
  canvas.width = 560; canvas.height = 160;
  const ctx = canvas.getContext('2d');
  ctx.fillStyle = '#ffffff'; ctx.fillRect(0, 0, 560, 160);
  ctx.fillStyle = '#111111'; ctx.font = 'bold 42px Arial';
  ctx.fillText('Сценарий 5678', 24, 96);
  const dt = new DataTransfer();
  dt.items.add(new File([await (await fetch(canvas.toDataURL('image/png'))).blob()], 'shot.png', { type: 'image/png' }));
  const input = document.querySelector('input[type="file"]');
  input.files = dt.files;
  input.dispatchEvent(new Event('change', { bubbles: true }));
});
await page.waitForFunction(() => [...document.querySelectorAll('button')].some(b => b.textContent?.includes('Распознать текст')), { timeout: 20000 });
await page.evaluate(() => [...document.querySelectorAll('button')].find(b => b.textContent?.includes('Распознать текст')).click());
let ocrOk = false;
try {
  await page.waitForFunction(() => [...document.querySelectorAll('[role="status"]')].some(s => /завершено|не удал/.test(s.textContent ?? '')), { timeout: 180000, polling: 500 });
  ocrOk = await page.evaluate(() => document.body.innerText.includes('Сценарий 5678'));
} catch { /* timeout */ }
ok('OCR работает под новым SW и COI', ocrOk);

// Параллельные загрузки моделей: speech и OCR одновременно.
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
await page.waitForFunction(() => document.body.innerText.includes('О приложении'), { timeout: 10000 });
await page.evaluate(() => [...document.querySelectorAll('.models-row')].find(b => b.textContent?.includes('Модели'))?.click());
await page.waitForFunction(() => document.body.innerText.includes('Локальные модели'), { timeout: 10000 });
await new Promise(r => setTimeout(r, 600));
// OCR уже установился при распознавании — для параллельности сначала удалим его.
await page.evaluate(() => {
  const card = [...document.querySelectorAll('.model-card')].find(c => c.querySelector('.model-title')?.textContent === 'Распознавание текста');
  card.querySelector('.model-delete')?.click();
});
await page.waitForFunction(() => [...document.querySelectorAll('.dialog-actions button')].some(b => b.textContent === 'Удалить'), { timeout: 10000 });
await page.evaluate(() => [...document.querySelectorAll('.dialog-actions button')].find(b => b.textContent === 'Удалить').click());
await page.waitForFunction(() => [...document.querySelectorAll('.model-status')].some(s => s.textContent.includes('Не установлено') && s.closest('.model-card')?.textContent.includes('Распознавание текста')), { timeout: 20000 });
console.log('   параллельная загрузка speech + OCR…');
await page.evaluate(() => {
  const clickCard = (title) => [...document.querySelectorAll('.model-card')].find(c => c.querySelector('.model-title')?.textContent === title)?.querySelector('.model-download')?.click();
  clickCard('Распознавание речи');
  clickCard('Распознавание текста');
});
await page.waitForFunction(() => document.querySelectorAll('.model-progress').length >= 2, { timeout: 30000, polling: 200 });
const bars = await page.evaluate(() => document.querySelectorAll('.model-progress').length);
ok('Две модели качаются параллельно, шкалы видны', bars >= 2, `bars=${bars}`);
const statusText = await page.evaluate(() => [...document.querySelectorAll('.model-download-state .model-status-text')].map(s => s.textContent));
ok('Статус без имён файлов', statusText.every(t => !/\.tzf|\.onnx|\.bin|\.tpar|model_/.test(t ?? '')), JSON.stringify(statusText));
await page.screenshot({ path: join(shots, '50-models-parallel-1440.png') });
await page.waitForFunction(() => document.querySelectorAll('.model-progress').length === 0, { timeout: 300000, polling: 500 });
const installed = await page.evaluate(() => [...document.querySelectorAll('.model-card')].map(c => ({ t: c.querySelector('.model-title')?.textContent, s: c.querySelector('.model-status')?.textContent?.trim() })));
ok('Обе модели установились', installed.every(c => c.s?.includes('Установлено')), JSON.stringify(installed));

// Цикл обновления: деплой v1.2.0.
const noteTitleBefore = await page.evaluate(() => document.querySelector('.note-title')?.textContent);
serve = 'dist-update/';
console.log('   деплой v1.2.0, ручная проверка обновления…');
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
await page.waitForFunction(() => document.body.innerText.includes('О приложении'), { timeout: 10000 });
await page.evaluate(() => [...document.querySelectorAll('.models-row')].find(b => b.textContent?.includes('Проверить обновления'))?.click());
await page.waitForSelector('.update-dialog', { timeout: 60000 });
const dialogText = await page.evaluate(() => document.querySelector('.update-dialog')?.textContent);
ok('Диалог обновления с версией 1.2.0', /Версия 1\.2\.0/.test(dialogText ?? ''), dialogText?.slice(0, 60));
const t0 = await page.evaluate(() => performance.timeOrigin);
await page.evaluate(() => [...document.querySelectorAll('.update-dialog .dialog-actions button')].find(b => b.textContent === 'Обновить')?.click());
let reloaded = false;
for (let i = 0; i < 60; i++) {
  await new Promise(r => setTimeout(r, 500));
  try { if (await page.evaluate(() => performance.timeOrigin) !== t0) { reloaded = true; break; } } catch { reloaded = true; break; }
}
ok('Обновление применилось перезагрузкой', reloaded);
await page.waitForSelector('.search', { timeout: 30000 });
await new Promise(r => setTimeout(r, 1500));
const state2 = await page.evaluate(async () => ({ isolated: self.crossOriginIsolated, controlled: Boolean(navigator.serviceWorker.controller) }));
ok('После обновления COI и контроль сохранены', state2.isolated && state2.controlled, JSON.stringify(state2));
ok('Заметка пережила обновление', await page.evaluate((t) => document.querySelector('.note-title')?.textContent === t, noteTitleBefore));

console.log('\nerrors:', errors.length ? errors.join(' | ') : 'нет');
await browser.close(); server.close(); process.exit(0);
