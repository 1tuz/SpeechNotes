// Замер файловой транскрибации в браузере (Zen/Gecko headless): cold/warm, RTF,
// потоки, режим языка. Запуск: node scripts/bench/run-file-asr-bench.mjs --root <папка dist> --port N --tag имя
// Результат: scripts/bench/results-<tag>.json (+ лог статусов).
import puppeteer from 'puppeteer-core';
import { createServer } from 'node:http';
import { readFile, mkdir, writeFile } from 'node:fs/promises';
import { extname, join, resolve } from 'node:path';

const args = Object.fromEntries(process.argv.slice(2).reduce((acc, v, i, a) => (v.startsWith('--') ? [...acc, [v.slice(2), a[i + 1]]] : acc), []));
const root = args.root || 'dist';
const port = Number(args.port || 8790);
const tag = args.tag || 'run';
const profileArg = args.profile;
const serveRoot = resolve(process.cwd(), root);

const mime = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.png': 'image/png', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.wav': 'audio/wav' };
const server = createServer(async (req, res) => {
  try {
    const p = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    const f = p.startsWith('/scripts/') ? join(process.cwd(), p.slice(1)) : join(serveRoot, p === '/' ? 'index.html' : p.slice(1));
    if (/sw\.js$|manifest\.webmanifest$|index\.html$/.test(f)) res.setHeader('Cache-Control', 'no-cache');
    res.setHeader('Content-Type', mime[extname(f)] ?? 'application/octet-stream');
    res.end(await readFile(f));
  } catch { res.writeHead(404); res.end('nf'); }
});
await new Promise(r => server.listen(port, '127.0.0.1', r));

// Файлы: имя → [режим языка]. Первый — cold (модели скачиваются в чистом профиле).
const plan = [
  ['speech-8.7s.wav', 'auto'],      // cold: скачивание моделей + загрузка движка
  ['speech-8.7s.wav', 'auto'],      // warm: рантайм переиспользуется
  ['ru-long.wav', 'auto'],          // LID → ru, один языковой проход
  ['ru-long.wav', 'multilingual'],  // всегда ru,en,uk
  ['uk-long.wav', 'auto'],
  ['en-long.wav', 'auto'],
  ['mixed-ru-en-uk.wav', 'auto'],   // консенсуса окон нет → мультиязычный проход
  ['speech-87s.wav', 'auto'],
  ['long-20m.wav', 'auto'],         // длинный файл ≈20.6 мин
];

const profile = profileArg || `/tmp/zen-bench-${tag}-${Date.now()}`;
if (!profileArg) await mkdir(profile, { recursive: true });
const browser = await puppeteer.launch({
  browser: 'firefox', executablePath: '/Applications/Zen.app/Contents/MacOS/zen', protocol: 'webdriver',
  headless: true, args: ['-no-remote', '-profile', profile], dumpio: false, protocolTimeout: 900_000,
});
const page = await browser.newPage();
await page.setViewport({ width: 1440, height: 900 });
const results = [], benchLog = [];
page.on('pageerror', e => { results.push({ pageerror: e.message.slice(0, 300) }); console.error(`[${tag}] pageerror:`, e.message.slice(0, 200)); });
page.on('console', m => { if (m.type() === 'error') { benchLog.push({ consoleError: m.text().slice(0, 200) }); console.error(`[${tag}] console:`, m.text().slice(0, 200)); } });

const url = `http://127.0.0.1:${port}/`;
await page.goto(url, { waitUntil: 'networkidle2', timeout: 60_000 });
await page.waitForSelector('.search', { timeout: 30_000 });
await page.reload({ waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 30_000 });
try { await page.waitForFunction(() => document.body.innerText.includes('Модели для Speech Notes'), { timeout: 3000 }); await page.evaluate(() => [...document.querySelectorAll('.dialog-actions button')].find(b => b.textContent === 'Позже')?.click()); } catch {}
const coi = await page.evaluate(() => ({ isolated: self.crossOriginIsolated, cores: navigator.hardwareConcurrency }));

await page.evaluate(() => {
  window.__wlog = [];
  window.__bench = [];
  const Orig = window.Worker;
  window.Worker = class extends Orig {
    constructor(u, o) { super(u, o); window.__wlog.push({ t: Math.round(performance.now()), ev: 'construct', url: String(u).split('/').pop().slice(0, 30) }); }
    postMessage(m, tr) { window.__wlog.push({ t: Math.round(performance.now()), ev: 'in', type: m?.type, mt: m?.mt !== undefined, threads: m?.threads }); return super.postMessage(m, tr); }
    set onmessage(fn) { super.onmessage = (e) => { window.__wlog.push({ t: Math.round(performance.now()), ev: 'out', type: e.data?.type, threads: e.data?.threads, rtf: e.data?.rtf }); fn(e); }; }
    get onmessage() { return super.onmessage; }
  };
  const origDebug = console.debug.bind(console);
  console.debug = (...a) => {
    if (String(a[0]) === '[file-asr]') { try { window.__bench.push(JSON.parse(JSON.stringify(a[1]))); } catch {} }
    origDebug(...a);
  };
});

const sleep = (ms) => new Promise(r => setTimeout(r, ms));

for (const [file, mode] of plan) {
  const entry = { file, mode };
  const t0 = Date.now();
  try {
    await page.evaluate(async (name) => {
      const buf = await (await fetch(`/scripts/bench/${name}`)).arrayBuffer();
      const dt = new DataTransfer(); dt.items.add(new File([buf], name, { type: 'audio/wav' }));
      const input = document.querySelector('input[type="file"]');
      input.files = dt.files;
      input.dispatchEvent(new Event('change', { bubbles: true }));
    }, file);
    await page.waitForFunction(() => [...document.querySelectorAll('button')].some(b => b.textContent?.trim() === 'Распознать речь'), { timeout: 30_000 });
    // Ждём, что редактор уже показывает новую заметку (заголовок = имя файла).
    const base = file.replace(/\.wav$/, '');
    await page.waitForFunction((b) => document.querySelector('textarea.title')?.value?.includes(b.slice(0, 12)), { timeout: 15_000 }, base);
    const hasModes = await page.evaluate(() => [...document.querySelectorAll('.lang-segmented button')].length > 0);
    if (hasModes && mode === 'multilingual') {
      await page.evaluate(() => [...document.querySelectorAll('.lang-segmented button')].find(b => b.textContent?.trim() === 'Несколько языков')?.click());
    }
    entry.uiHasLanguageMode = hasModes;
    const constructsBefore = await page.evaluate(() => window.__wlog.filter(e => e.ev === 'construct').length);
    await page.evaluate(() => [...document.querySelectorAll('button')].find(b => b.textContent?.trim() === 'Распознать речь')?.click());
    entry.statusSeen = [];
    let done = false, failed = false;
    for (let i = 0; i < 450 && !done && !failed; i++) {
      await sleep(2000);
      const snap = await page.evaluate(() => ({
        status: [...document.querySelectorAll('[role="status"]')].map(s => s.textContent),
        result: document.querySelector('.transcription-result p')?.textContent ?? null,
        idle: [...document.querySelectorAll('button')].some(b => b.textContent?.trim() === 'Распознать речь'),
        wlog: window.__wlog.slice(-4),
        bench: window.__bench.slice(-1),
      }));
      const status = snap.status.find(s => s && s.length);
      if (status && !entry.statusSeen.includes(status)) { entry.statusSeen.push(status); console.log(`[${tag}]   статус: ${status}`); }
      if (snap.result) { entry.result = snap.result; entry.resultLength = snap.result.length; done = true; }
      // Кнопка вернулась в «Распознать речь» без результата — операция завершилась сбоем.
      else if (i > 5 && snap.idle && status === undefined) failed = true;
      if (snap.bench?.[0]) entry.diagnostics = snap.bench[0];
    }
    if (failed) entry.failed = true;
    entry.wallSec = (Date.now() - t0) / 1000;
    const constructsAfter = await page.evaluate(() => window.__wlog.filter(e => e.ev === 'construct').length);
    entry.workerConstructs = constructsAfter - constructsBefore;
    entry.readyThreads = await page.evaluate(() => [...window.__wlog].reverse().find(e => e.ev === 'out' && e.type === 'ready')?.threads ?? null);
    entry.rtfLog = await page.evaluate(() => [...window.__wlog].reverse().find(e => e.type === 'filedone')?.rtf ?? null);
    if (!done) entry.timeout = true;
  } catch (e) { entry.error = String(e).slice(0, 300); }
  results.push(entry);
  console.log(`[${tag}] ${file} (${mode}): ${entry.timeout ? 'TIMEOUT' : entry.error ? 'ERROR' : 'ok'} · wall ${entry.wallSec?.toFixed(1) ?? '?'}s · rtf ${entry.diagnostics?.rtf ?? '?'} · threads ${entry.readyThreads ?? '?'} · constructs ${entry.workerConstructs ?? '?'}`);
}
await writeFile(new URL(`results-${tag}.json`, import.meta.url).pathname, JSON.stringify({ coi, results, benchLog }, null, 2));
await browser.close();
server.close();
console.log(`[${tag}] готово → results-${tag}.json`);
process.exit(0);
