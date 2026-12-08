// Диагностика OCR-пайплайна в разных движках: Firefox (Gecko, как Zen) и Chromium.
// Запуск: node scripts/compat-ocr-test.mjs <firefox|chromium> [url]
// Сервит dist сам: `node scripts/compat-ocr-test.mjs firefox serve`
import { chromium as pwChromium, firefox } from 'playwright';
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { extname, join } from 'node:path';

const engine = process.argv[2] ?? 'firefox';
const target = process.argv[3]; // 'serve' | http URL
const root = new URL('../dist', import.meta.url).pathname;

let server;
let pageUrl = target;
if (!target || target === 'serve') {
  const mime = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.png': 'image/png', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.tar': 'application/x-tar' };
  server = createServer(async (req, res) => {
    try {
      const path = decodeURIComponent(new URL(req.url, 'http://x').pathname);
      const file = join(root, path === '/' ? 'index.html' : path);
      res.setHeader('Content-Type', mime[extname(file)] ?? 'application/octet-stream');
      res.end(await readFile(file));
    } catch { res.writeHead(404); res.end('nf'); }
  });
  await new Promise(r => server.listen(8788, '127.0.0.1', r));
  pageUrl = 'http://127.0.0.1:8788/';
}

const launcher = engine === 'chromium' ? pwChromium : firefox;
const profile = `/tmp/pw-${engine}-${Date.now()}`; // свежий профиль: без старых SW
const context = await launcher.launchPersistentContext(profile, { headless: false });
const browser = context.browser();
const page = await context.newPage();

const logs = [];
page.on('console', m => logs.push(`[${m.type()}] ${m.text()}`));
page.on('pageerror', e => logs.push(`[pageerror] ${e.message}`));
page.on('requestfailed', r => logs.push(`[reqfail] ${r.url()} :: ${r.failure()?.errorText}`));

await page.goto(pageUrl, { waitUntil: 'networkidle' });
await page.waitForSelector('.search', { timeout: 15000 });

// Прямой вызов recognizeImage на canvas-нарисованном изображении: воспроизводит
// именно слой PaddleOCR.create + predict без UI.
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
  const chunk = code.match(/ocr-[A-Za-z0-9_-]+\.js/)?.[0];
  if (!chunk) throw new Error('ocr chunk not found in main chunk');
  const mod = await import(new URL('assets/' + chunk, location.href).href);
  const t0 = Date.now();
  try {
    const text = await mod.recognizeImage(blob, () => {});
    return { ok: true, text, ms: Date.now() - t0 };
  } catch (e) {
    return { ok: false, error: e instanceof Error ? `${e.name}: ${e.message}` : String(e), stack: e instanceof Error ? e.stack : undefined, ms: Date.now() - t0 };
  }
});

console.log(`=== ${engine} @ ${pageUrl} ===`);
console.log(JSON.stringify(outcome, null, 2));
console.log('--- console ---');
for (const l of logs) console.log(l);
await browser.close();
server?.close();
process.exit(outcome.ok ? 0 : 1);
