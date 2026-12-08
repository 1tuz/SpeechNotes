// Диагностика OCR в Zen (форк Firefox, Gecko): puppeteer через WebDriver BiDi.
// Запуск: node scripts/zen-ocr-test.mjs [url]
import puppeteer from 'puppeteer-core';
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { extname, join } from 'node:path';

const root = new URL('../dist', import.meta.url).pathname;
const mime = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.png': 'image/png', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.tar': 'application/x-tar' };
const server = createServer(async (req, res) => {
  try {
    const path = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    const file = join(root, path === '/' ? 'index.html' : path);
    res.setHeader('Content-Type', mime[extname(file)] ?? 'application/octet-stream');
    res.end(await readFile(file));
  } catch { res.writeHead(404); res.end('nf'); }
});
await new Promise(r => server.listen(8788, '127.0.0.1', r));

const browser = await puppeteer.launch({
  browser: 'firefox',
  executablePath: '/Applications/Zen.app/Contents/MacOS/zen',
  protocol: 'webdriver',
  headless: true,
  args: ['-no-remote', '-profile', `/tmp/zen-ocr-${Date.now()}`],
  dumpio: true,
});
const page = await browser.newPage();
const logs = [];
page.on('console', m => logs.push(`[${m.type()}] ${m.text()}`));
page.on('pageerror', e => logs.push(`[pageerror] ${e.message}`));
page.on('requestfailed', r => logs.push(`[reqfail] ${r.url()} :: ${r.failure()?.errorText}`));
page.on('response', r => { if (/ort-wasm|ocr\/runtime|jsdelivr/.test(r.url())) logs.push(`[net] ${r.status()} ${r.url()}`); });

const url = process.argv[2] ?? 'http://127.0.0.1:8788/';
await page.goto(url, { waitUntil: 'networkidle2', timeout: 60000 });
await page.waitForSelector('.search', { timeout: 20000 });

// Сценарий пользователя: отравленные v1-кэши от старого SW; после загрузки
// новой версии миграция в main.ts должна их удалить и OCR должен работать.
const poisoned = await page.evaluate(async () => {
  const w = new URL('assets/worker-entry-C9UNuyOJ-EhIzhVdm.js', location.href).href;
  await (await caches.open('ocr-runtime-v1')).put(w, new Response('<html>poisoned</html>', { status: 200, headers: { 'Content-Type': 'text/html' } }));
  const base = 'https://cdn.jsdelivr.net/npm/onnxruntime-web@1.24.3/dist/';
  const c = await caches.open('ocr-onnx-v1');
  for (const n of ['ort-wasm-simd-threaded.jsep.mjs', 'ort-wasm-simd-threaded.jsep.wasm']) await c.put(base + n, new Response('poisoned', { status: 200, headers: { 'Content-Type': 'text/html' } }));
  return (await caches.keys()).filter(k => k.startsWith('ocr-'));
});
console.log('poisoned before reload:', JSON.stringify(poisoned));
await page.reload({ waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 20000 });
const after = await page.evaluate(async () => (await caches.keys()).filter(k => k.startsWith('ocr-')));
console.log('ocr caches after reload:', JSON.stringify(after));
const controlled = await page.evaluate(() => Boolean(navigator.serviceWorker.controller));
console.log('page controlled by SW:', controlled);

const outcome = await page.evaluate(async () => {
  const canvas = document.createElement('canvas');
  canvas.width = 560; canvas.height = 160;
  const ctx = canvas.getContext('2d');
  ctx.fillStyle = '#ffffff'; ctx.fillRect(0, 0, canvas.width, canvas.height);
  ctx.fillStyle = '#111111'; ctx.font = 'bold 42px Arial';
  ctx.fillText('Тест 1234 распознавания', 24, 96);
  const blob = await new Promise(r => canvas.toBlob(b => r(b), 'image/png'));
  const html = await (await fetch(location.href)).text();
  const main = html.match(/assets\/index-[A-Za-z0-9_-]+\.js/)?.[0];
  if (!main) throw new Error('main chunk not found');
  const code = await (await fetch(new URL(main, location.href).href)).text();
  const m = code.match(/ocr-[A-Za-z0-9_-]+\.js/)?.[0];
  if (!m) throw new Error('ocr chunk not found in main chunk');
  const mod = await import(new URL('assets/' + m, location.href).href);
  const t0 = Date.now();
  try {
    const text = await mod.recognizeImage(blob, () => {});
    return { ok: true, text, ms: Date.now() - t0 };
  } catch (e) {
    return { ok: false, error: e instanceof Error ? `${e.name}: ${e.message}` : String(e), stack: e instanceof Error ? e.stack : undefined, ms: Date.now() - t0 };
  }
});

console.log('=== zen ===');
console.log(JSON.stringify(outcome, null, 2));
console.log('--- console ---');
for (const l of logs) console.log(l);
await browser.close();
server.close();
process.exit(outcome.ok ? 0 : 1);
