// Фазовый бенчмарк транскрибации файла в приложении: границы фаз из статусной строки,
// сообщения движка (wasm init, load модели, RTF) — через подмену window.Worker.
// Запуск: node scripts/bench/transcribe-phase-bench.mjs (dist уже собран).
import puppeteer from 'puppeteer-core';
import { createServer } from 'node:http';
import { readFile, mkdir } from 'node:fs/promises';
import { extname, join } from 'node:path';

const root = new URL('../../', import.meta.url).pathname; // web/
const bench = new URL('.', import.meta.url).pathname;
const mime = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.png': 'image/png', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.wav': 'audio/wav' };
const server = createServer(async (req, res) => {
  try {
    const path = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    // '/' и бандл приложения — из dist; bench-файлы (wav) — из scripts/bench.
    const file = path.startsWith('/scripts/') ? join(root, path.slice(1)) : path === '/' ? join(root, 'dist/index.html') : join(root, 'dist', path.slice(1));
    res.setHeader('Content-Type', mime[extname(file)] ?? 'application/octet-stream');
    res.end(await readFile(file));
  } catch { res.writeHead(404); res.end('nf'); }
});
await new Promise(r => server.listen(8796, '127.0.0.1', r));

const profile = `/tmp/zen-bench-${Date.now()}`;
await mkdir(profile, { recursive: true });
const browser = await puppeteer.launch({
  browser: 'firefox', executablePath: '/Applications/Zen.app/Contents/MacOS/zen', protocol: 'webdriver',
  headless: true, args: ['-no-remote', '-profile', profile], dumpio: false, protocolTimeout: 600_000,
});
const page = await browser.newPage();
await page.setViewport({ width: 1440, height: 900 });
const errors = [];
page.on('pageerror', e => errors.push(e.message));

await page.goto('http://127.0.0.1:8796/', { waitUntil: 'networkidle2', timeout: 60000 });
await page.waitForSelector('.search', { timeout: 20000 });
await page.reload({ waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 20000 });
try { await page.waitForFunction(() => document.body.innerText.includes('Модели для Speech Notes'), { timeout: 4000 }); await page.evaluate(() => [...document.querySelectorAll('.dialog-actions button')].find(b => b.textContent === 'Позже')?.click()); } catch {}

// Перехват Worker: входящие (в воркер) и исходящие (из воркера) сообщения движка.
await page.evaluate(() => {
  window.__wlog = [];
  const Orig = window.Worker;
  window.Worker = class extends Orig {
    #om = null;
    constructor(u, o) { super(u, o); window.__wlog.push({ t: Math.round(performance.now()), ev: 'construct', url: String(u).split('/').pop() }); }
    postMessage(m, tr) { window.__wlog.push({ t: Math.round(performance.now()), ev: 'in', type: m?.type, file: m?.file, mt: m?.mt !== undefined, threads: m?.threads, bytes: m?.x?.length, transfer: tr?.length ?? 0 }); return super.postMessage(m, tr); }
    set onmessage(fn) {
      super.onmessage = (e) => { window.__wlog.push({ t: Math.round(performance.now()), ev: 'out', type: e.data?.type, ms: e.data?.ms, rtf: e.data?.rtf, threads: e.data?.threads, done: e.data?.done, lang: e.data?.lang }); fn(e); };
      this.#om = fn;
    }
    get onmessage() { return this.#om; }
  };
  window.__timeline = [];
  window.__timer = setInterval(() => {
    const el = document.querySelector('.transcription-controls [role="status"]');
    const text = el?.textContent ?? null;
    const last = window.__timeline[window.__timeline.length - 1];
    if (last?.text !== text) window.__timeline.push({ t: Math.round(performance.now()), text });
  }, 50);
});

async function importWav(name) {
  await page.evaluate(async (name) => {
    const buf = await (await fetch(`/scripts/bench/${name}`)).arrayBuffer();
    const file = new File([buf], name, { type: 'audio/wav' });
    const dt = new DataTransfer();
    dt.items.add(file);
    const input = document.querySelector('input[type="file"]');
    input.files = dt.files;
    input.dispatchEvent(new Event('change', { bubbles: true }));
  }, name);
  await page.waitForFunction(() => [...document.querySelectorAll('button')].some(b => b.textContent?.includes('Распознать речь')), { timeout: 20000 });
}

async function transcribe(label) {
  await page.evaluate(() => { window.__t0 = Math.round(performance.now()); });
  await page.evaluate(() => [...document.querySelectorAll('button')].find(b => b.textContent?.includes('Распознать речь')).click());
  await page.waitForFunction(() => [...document.querySelectorAll('[role="status"]')].some(s => s.textContent?.includes('Распознавание завершено')), { timeout: 600000, polling: 200 });
  const total = await page.evaluate(() => Math.round(performance.now()) - window.__t0);
  const data = await page.evaluate(() => ({ t0: window.__t0, timeline: window.__timeline, wlog: window.__wlog }));
  console.log(`\n=== ${label} · total ${total} ms ===`);
  for (const row of data.timeline) console.log(`  [+${row.t - data.t0} ms] ${row.text}`);
  for (const row of data.wlog.filter(r => r.ev !== 'in' || r.type !== 'audio')) console.log(`  [w +${row.t - data.t0}] ${row.ev} ${row.type ?? ''} ${row.ms !== undefined ? `${Math.round(row.ms)} ms` : ''} ${row.rtf !== undefined ? `rtf=${row.rtf.toFixed(3)}` : ''} ${row.threads !== undefined ? `threads=${row.threads + 1}` : ''} ${row.bytes ? `${(row.bytes / 1048576).toFixed(1)} MB pcm` : ''} ${row.done !== undefined ? `done=${(row.done * 100).toFixed(0)}%` : ''} ${row.mt ? '(mt!)' : ''}`);
  await page.evaluate(() => { window.__wlog = []; window.__timeline = []; });
  return total;
}

console.log('isolated:', await page.evaluate(() => self.crossOriginIsolated), 'cores:', await page.evaluate(() => navigator.hardwareConcurrency));

// Прогрев: первая транскрибация скачивает модели (~40 МБ).
console.log('   прогрев: первая транскрибация (скачивание моделей)…');
await importWav('speech-8.7s.wav');
const warmup = await transcribe('прогрев 8.7s (скачивание моделей)');

for (let i = 0; i < 3; i++) await transcribe(`8.7s, прогон ${i + 1}`);
await importWav('speech-87s.wav');
for (let i = 0; i < 2; i++) await transcribe(`87s, прогон ${i + 1}`);

console.log('\npageerrors:', errors.length ? errors.join(' | ') : 'нет');
await browser.close(); server.close(); process.exit(0);
