// E2E диктовки в вебе: фейковый микрофон проигрывает реальную речь (bench wav),
// запись сохраняется, включённая диаризация доразмечает заметку после остановки.
// Запуск: node scripts/diar-dictation-test.mjs (профиль с моделями переиспользуется).
import puppeteer from 'puppeteer-core';
import { createServer } from 'node:http';
import { readFile, mkdir, writeFile } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { extname, join } from 'node:path';

const dist = new URL('../dist', import.meta.url).pathname;
if (!existsSync(dist)) { console.error('НЕТ dist — сначала npm run build'); process.exit(1); }
const mime = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.png': 'image/png', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.wav': 'audio/wav' };
const server = createServer(async (req, res) => {
  try {
    const path = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    const file = join(dist, path === '/' ? 'index.html' : path);
    const body = await readFile(file);
    if (/sw\.js$|manifest\.webmanifest$|index\.html$/.test(file)) res.setHeader('Cache-Control', 'no-cache');
    res.setHeader('Content-Type', mime[extname(file)] ?? 'application/octet-stream');
    res.end(body);
  } catch { res.writeHead(404); res.end('nf'); }
});
await new Promise(r => server.listen(8798, '127.0.0.1', r));

const profile = '/tmp/zen-diar-profile2';
await mkdir(profile, { recursive: true });
await writeFile(join(profile, 'user.js'), ['user_pref("app.update.disabledForTesting", true);'].join('\n'), { flag: 'a' });
const browser = await puppeteer.launch({
  browser: 'firefox',
  executablePath: '/Applications/Zen.app/Contents/MacOS/zen',
  protocol: 'webdriver',
  headless: true,
  args: ['-no-remote', '-profile', profile],
  protocolTimeout: 600_000,
});
const page = await browser.newPage();
await page.setViewport({ width: 1440, height: 900 });
const logs = [];
page.on('pageerror', e => logs.push(`[pageerror] ${e.message.slice(0, 200)}`));
page.on('console', m => { if (m.type() === 'error') logs.push(`[error] ${m.text().slice(0, 200)}`); });

const results = [];
const ok = (name, pass, extra = '') => { results.push(`${pass ? 'OK  ' : 'FAIL'} ${name}${extra ? ' · ' + extra : ''}`); console.log(results[results.length - 1]); };

await page.goto('http://127.0.0.1:8798/', { waitUntil: 'domcontentloaded', timeout: 60000 });
await new Promise(r => setTimeout(r, 2500));
await page.reload({ waitUntil: 'domcontentloaded', timeout: 60000 });
await page.waitForSelector('.app', { timeout: 30000 });
const coi = await page.evaluate(() => self.crossOriginIsolated);
ok('crossOriginIsolated', coi);

// Фейковый микрофон: петля реальной речи из bench-фикстуры в MediaStreamDestination.
const wavBytes = await readFile(new URL('./bench/speech-87s.wav', import.meta.url));
await page.evaluate(async (base64) => {
  const binary = atob(base64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  const context = new AudioContext();
  const buffer = await context.decodeAudioData(bytes.buffer);
  const patch = async () => {
    const destination = context.createMediaStreamDestination();
    const source = context.createBufferSource();
    source.buffer = buffer; source.loop = true;
    source.connect(destination); source.start();
    navigator.mediaDevices.getUserMedia = async () => destination.stream;
  };
  await patch();
  window.__patchMic = patch;
}, wavBytes.toString('base64'));

await page.evaluate(() => { document.querySelectorAll('dialog[open]').forEach(d => d.close()); [...document.querySelectorAll('.welcome-dialog .dialog-actions button')].find(b => b.textContent === 'Позже')?.click(); });

// FAB → «Диктовать».
await page.evaluate(() => document.querySelector('.fab')?.click());
await page.waitForSelector('.create-menu', { timeout: 10000 });
await page.evaluate(() => {
  const item = [...document.querySelectorAll('.create-menu button')].find(b => /Диктовать/.test(b.textContent));
  item?.click();
});
await page.waitForSelector('.record-controls', { timeout: 20000 });
// Сразу после старта патч может слететь при перезапуске контекста — повторить при необходимости.
await page.evaluate(async () => { if (window.__patchMic) await window.__patchMic(); });
// Включить «Спикеры» до записи.
await page.evaluate(() => document.querySelector('.diarization-toggle')?.click());
const pressed = await page.$eval('.diarization-toggle', el => el.getAttribute('aria-pressed'));
ok('переключатель Спикеры включён до записи', pressed === 'true');

// Записываем ~14 с (распознавание идёт на живом потоке).
await new Promise(r => setTimeout(r, 14000));
const committed = await page.evaluate(() => document.querySelector('.transcript-text')?.textContent?.slice(0, 90) ?? '');
ok('живой текст распознан', committed.trim().length > 15, committed);

// Промежуточный текст: partial-события воркера видны в UI во время записи
// (после commit спан на мгновение пуст — опрашиваем, пока не появится).
let partial = '';
try {
  await page.waitForFunction(() => {
    const span = document.querySelector('.transcript-text .partial');
    return span !== null && (span.textContent ?? '').trim().length > 0;
  }, { timeout: 20000, polling: 1000 });
  partial = await page.evaluate(() => document.querySelector('.transcript-text .partial')?.textContent ?? '');
} catch { /* пустой partial провалит проверку ниже с диагностикой */ }
ok('промежуточный текст виден во время записи', partial.trim().length > 0, partial.slice(0, 60));

// Сохранить: заметка сохранится сразу, диаризация доразметит после остановки.
await page.evaluate(() => [...document.querySelectorAll('.record-button')].find(b => b.textContent.includes('Сохранить'))?.click());
// Ждём конца finishing: либо редактор с заметкой, либо снекбар.
try {
  await page.waitForFunction(() => !document.querySelector('.record-controls') && Boolean(document.querySelector('.app')), { timeout: 240000, polling: 2000 });
} catch { /* продолжим по состоянию */ }
await new Promise(r => setTimeout(r, 1500));
const snackbars = await page.evaluate(() => [...document.querySelectorAll('.snackbar span')].map(s => s.textContent));
const noteText = await page.evaluate(() => document.querySelector('.md-editor .ProseMirror')?.textContent ?? '');
ok('диаризация после остановки отмечала реплики', /Спикер \d/.test(noteText) || snackbars.some(s => /Спикер|Диаризация|разделить/.test(s)), JSON.stringify(snackbars));
ok('текст заметки не пустой', noteText.trim().length > 40, `chars=${noteText.length}`);
console.log('  текст:', noteText.slice(0, 160).replace(/\n/g, ' | '));
console.log('--- ошибки ---');
for (const line of logs.slice(-6)) console.log(line);
await browser.close();
server.close();
const failed = results.filter(r => r.startsWith('FAIL'));
console.log(failed.length ? `ПРОВАЛЕНО: ${failed.length}` : 'ВСЕ ПРОВЕРКИ ПРОЙДЕНЫ');
process.exit(failed.length ? 1 : 0);
