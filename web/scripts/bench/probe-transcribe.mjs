import puppeteer from 'puppeteer-core';
import { createServer } from 'node:http';
import { readFile, mkdir } from 'node:fs/promises';
import { extname, join } from 'node:path';
const root = '/Users/antony/Documents/projects/SpeechRuntimeAndroid/web';
const mime = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.png': 'image/png', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.wav': 'audio/wav' };
let serve = 'dist';
const server = createServer(async (req, res) => {
  try { const p = decodeURIComponent(new URL(req.url, 'http://x').pathname); const f = p.startsWith('/scripts/') ? join(root, p.slice(1)) : join(root, serve, p === '/' ? 'index.html' : p.slice(1)); res.setHeader('Content-Type', mime[extname(f)] ?? 'application/octet-stream'); res.end(await readFile(f)); }
  catch { res.writeHead(404); res.end('nf'); }
});
await new Promise(r => server.listen(8787, '127.0.0.1', r));
const profile = `/tmp/zen-tr-${Date.now()}`;
await mkdir(profile, { recursive: true });
const browser = await puppeteer.launch({ browser: 'firefox', executablePath: '/Applications/Zen.app/Contents/MacOS/zen', protocol: 'webdriver', headless: true, args: ['-no-remote', '-profile', profile], dumpio: false, protocolTimeout: 300000 });
const page = await browser.newPage();
page.on('pageerror', e => console.log('[pageerror]', e.message.slice(0, 300)));
page.on('console', m => { if (m.type() === 'error') console.log('[console]', m.text().slice(0, 250)); });
await page.goto('http://127.0.0.1:8787/', { waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 20000 });
await page.reload({ waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 20000 });
try { await page.waitForFunction(() => document.body.innerText.includes('Модели для Speech Notes'), { timeout: 3000 }); await page.evaluate(() => [...document.querySelectorAll('.dialog-actions button')].find(b => b.textContent === 'Позже')?.click()); } catch {}
await page.evaluate(() => {
  window.__wlog = [];
  const Orig = window.Worker;
  window.Worker = class extends Orig {
    #om = null;
    constructor(u, o) { super(u, o); window.__wlog.push({ t: Math.round(performance.now()), ev: 'construct', url: String(u).split('/').pop().slice(0, 30) }); }
    postMessage(m, tr) { window.__wlog.push({ t: Math.round(performance.now()), ev: 'in', type: m?.type, mt: m?.mt !== undefined, threads: m?.threads }); return super.postMessage(m, tr); }
    set onmessage(fn) { super.onmessage = (e) => { window.__wlog.push({ t: Math.round(performance.now()), ev: 'out', type: e.data?.type, threads: e.data?.threads, rtf: e.data?.rtf }); fn(e); }; this.#om = fn; }
    get onmessage() { return this.#om; }
  };
});
await page.evaluate(async () => {
  const buf = await (await fetch('/scripts/bench/speech-8.7s.wav')).arrayBuffer();
  const dt = new DataTransfer(); dt.items.add(new File([buf], 'speech-8.7s.wav', { type: 'audio/wav' }));
  const input = document.querySelector('input[type="file"]');
  input.files = dt.files;
  input.dispatchEvent(new Event('change', { bubbles: true }));
});
await page.waitForFunction(() => [...document.querySelectorAll('button')].some(b => b.textContent?.includes('Распознать речь')), { timeout: 30000 });
console.log('импорт выполнен, кнопка есть — клик…');
await page.evaluate(() => [...document.querySelectorAll('button')].find(b => b.textContent?.includes('Распознать речь')).click());
for (let i = 0; i < 20; i++) {
  await new Promise(r => setTimeout(r, 3000));
  const snap = await page.evaluate(() => ({
    status: [...document.querySelectorAll('[role="status"]')].map(s => s.textContent?.slice(0, 60)),
    snackbar: document.querySelector('.snackbar span')?.textContent?.slice(0, 80) ?? null,
    wlog: (window.__wlog || []).slice(-6),
  }));
  console.log(`+${(i + 1) * 3}s`, JSON.stringify(snap));
  if (snap.status?.some(s => s?.includes('завершено'))) break;
}
await browser.close(); server.close(); process.exit(0);
