// Полный UI-сценарий OCR в Zen (форк Firefox): импорт изображения через
// скрытый file input, открытие редактора, кнопка «Распознать текст».
// Запуск: node scripts/zen-ocr-ui-test.mjs [url]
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
  args: ['-no-remote', '-profile', `/tmp/zen-ocr-ui-${Date.now()}`],
  dumpio: false,
});
const page = await browser.newPage();
const net = [];
page.on('response', r => { if (/ort-wasm|ocr\/runtime|jsdelivr/.test(r.url())) net.push(`${r.status()} ${r.url()}`); });

const logs = [];
page.on('pageerror', e => logs.push(`[pageerror] ${e.message}`));
page.on('console', m => { if (m.type() === 'error') logs.push(`[console.error] ${m.text().slice(0, 300)}`); });

const url = process.argv[2] ?? 'http://127.0.0.1:8788/';
await page.goto(url, { waitUntil: 'networkidle2', timeout: 60000 });
await page.waitForSelector('.search', { timeout: 20000 });
// Перезагрузка: первая навигация не контролируется свежеустановленным SW.
await page.reload({ waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 20000 });

// 1. Импорт изображения через скрытый input (DataTransfer, как выбор файла).
await page.evaluate(async () => {
  const canvas = document.createElement('canvas');
  canvas.width = 560; canvas.height = 160;
  const ctx = canvas.getContext('2d');
  ctx.fillStyle = '#ffffff'; ctx.fillRect(0, 0, canvas.width, canvas.height);
  ctx.fillStyle = '#111111'; ctx.font = 'bold 42px Arial';
  ctx.fillText('Сценарий 5678', 24, 96);
  const dataUrl = canvas.toDataURL('image/png');
  const file = new File(await (await fetch(dataUrl)).blob().then(b => [b]), 'shot.png', { type: 'image/png' });
  const dt = new DataTransfer();
  dt.items.add(file);
  const input = document.querySelector('input[type="file"]');
  input.files = dt.files;
  input.dispatchEvent(new Event('change', { bubbles: true }));
});

// 2. Редактор: дождаться кнопки OCR и нажать.
await page.waitForFunction(() => [...document.querySelectorAll('button')].some(b => b.textContent?.includes('Распознать текст')), { timeout: 15000 });
await page.evaluate(() => [...document.querySelectorAll('button')].find(b => b.textContent?.includes('Распознать текст')).click());

// 3. Дождаться результата.
let result;
try {
  result = await page.waitForFunction(() => {
  const status = document.querySelector('.transcription-controls [role="status"]');
  const done = [...document.querySelectorAll('button')].find(b => b.textContent?.includes('Вставить'));
  if (status && (status.textContent?.includes('завершено') || status.textContent?.includes('не удал'))) {
    return (status.textContent?.includes('завершено') ? 'OK ' : 'FAIL ') + status.textContent + ' | найдено: ' + (document.body.innerText.match(/Сценарий 5678/)?.[0] ?? 'нет');
  }
  return false;
}, { timeout: 120000, polling: 500 });
} catch {
  const dump = await page.evaluate(async () => {
    const url = new URL('ocr/runtime/ort-wasm-simd-threaded.jsep.mjs', location.href).href;
    const out = { controlled: Boolean(navigator.serviceWorker.controller), body: document.body.innerText.slice(0, 300) };
    try { const r = await fetch(url); out.fetch = `${r.status} ${r.headers.get('content-type')}`; } catch (e) { out.fetch = String(e); }
    try { await import(url); out.mainImport = 'ok'; } catch (e) { out.mainImport = String(e).slice(0, 200); }
    out.workerImport = await new Promise(resolve => {
      const code = `import(${JSON.stringify(url)}).then(() => postMessage('ok'), e => postMessage('fail: ' + e));`;
      const w = new Worker(URL.createObjectURL(new Blob([code], { type: 'text/javascript' })), { type: 'module' });
      w.onmessage = e => resolve(e.data);
      w.onerror = e => resolve('onerror: ' + (e.message || '(no message)'));
      setTimeout(() => resolve('timeout'), 15000);
    });
    return out;
  });
  console.log('TIMEOUT DUMP:', JSON.stringify(dump, null, 2));
  console.log('--- logs ---');
  for (const l of logs) console.log(l);
  await browser.close(); server.close(); process.exit(1);
}

console.log('=== zen ui ===');
console.log('--- logs ---');
for (const l of logs) console.log(l);
const verdict = await page.evaluate(() => {
  const status = document.querySelector('.transcription-controls [role="status"]')?.textContent ?? null;
  const body = document.body.innerText;
  return { status, recognized: body.includes('Сценарий 5678'), snippet: body.split('\n').filter(l => l.includes('Сценарий')).join(' / ').slice(0, 120) };
});
console.log(JSON.stringify(verdict, null, 2));
console.log('--- ocr net ---');
for (const l of net) console.log(l);
await browser.close();
server.close();
