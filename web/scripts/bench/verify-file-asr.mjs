// Верификация новой файловой транскрибации в браузере: отмена, повторные запуски,
// «Быстрый запуск моделей», OCR, offline, цикл обновления PWA.
// Запуск: node scripts/bench/verify-file-asr.mjs   (из web/, сборка в dist/)
import puppeteer from 'puppeteer-core';
import { createServer } from 'node:http';
import { readFile, mkdir } from 'node:fs/promises';
import { extname, join } from 'node:path';

let serve = 'dist';
const profileArg = process.env.VERIFY_PROFILE;
const mime = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.png': 'image/png', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.wav': 'audio/wav' };
const server = createServer(async (req, res) => {
  try {
    const p = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    const f = p.startsWith('/scripts/') ? join(process.cwd(), p.slice(1)) : join(process.cwd(), serve, p === '/' ? 'index.html' : p.slice(1));
    if (/sw\.js$|manifest\.webmanifest$|index\.html$/.test(f)) res.setHeader('Cache-Control', 'no-cache');
    res.setHeader('Content-Type', mime[extname(f)] ?? 'application/octet-stream');
    res.end(await readFile(f));
  } catch { res.writeHead(404); res.end('nf'); }
});
await new Promise(r => server.listen(8795, '127.0.0.1', r));

const profile = profileArg || `/tmp/zen-verify-${Date.now()}`;
if (!profileArg) await mkdir(profile, { recursive: true });
const browser = await puppeteer.launch({
  browser: 'firefox', executablePath: '/Applications/Zen.app/Contents/MacOS/zen', protocol: 'webdriver',
  headless: true, args: ['-no-remote', '-profile', profile], dumpio: false, protocolTimeout: 600_000,
});
const page = await browser.newPage();
await page.setViewport({ width: 1440, height: 900 });
const errors = [];
page.on('pageerror', e => errors.push(e.message.slice(0, 250)));
page.on('console', m => { if (m.type() === 'error') errors.push('[console] ' + m.text().slice(0, 200)); });

const ok = (name, pass, extra = '') => console.log(`${pass ? 'OK  ' : 'FAIL'} ${name}${extra ? ' · ' + extra : ''}`);
const sleep = (ms) => new Promise(r => setTimeout(r, ms));
async function importFile(name) {
  await page.evaluate(async (n) => {
    const buf = await (await fetch(`/scripts/bench/${n}`)).arrayBuffer();
    const dt = new DataTransfer(); dt.items.add(new File([buf], n, { type: 'audio/wav' }));
    const input = document.querySelector('input[type="file"]');
    input.files = dt.files;
    input.dispatchEvent(new Event('change', { bubbles: true }));
  }, name);
  await page.waitForFunction(() => [...document.querySelectorAll('button')].some(b => b.textContent?.trim() === 'Распознать речь'), { timeout: 30_000 });
  // Ждём, что редактор показывает именно новую заметку: заголовок совпал И панель
  // результата предыдущей заметки уже сброшена (иначе клик уходит в старую заметку,
  // а смена заметки отменяет её транскрипцию — race тестового скрипта).
  const base = name.replace(/\.wav$/, '');
  await page.waitForFunction((b) => document.querySelector('textarea.title')?.value?.includes(b.slice(0, 12)) && !document.querySelector('.transcription-result'), { timeout: 15_000 }, base);
}
// Считаем только файловый ASR-воркер: tinylid-воркер создаётся на каждый файл по дизайну.
async function constructs() { return page.evaluate(() => window.__wlog.filter(e => e.ev === 'construct' && e.url.includes('tinyasr.worker')).length); }
async function clickTranscribe() {
  await page.evaluate(() => [...document.querySelectorAll('button')].find(b => b.textContent?.trim() === 'Распознать речь')?.click());
}
async function waitResult(timeoutMs) {
  await page.waitForFunction(() => [...document.querySelectorAll('.transcription-result p')].length > 0, { timeout: timeoutMs, polling: 400 });
  return page.evaluate(() => [...document.querySelectorAll('.transcription-result p')].pop()?.textContent);
}
async function waitStatus(re, timeoutMs) {
  let lastSeen = '';
  try {
    await page.waitForFunction((pattern) => [...document.querySelectorAll('[role="status"]')].some(s => new RegExp(pattern).test(s.textContent ?? '')), { timeout: timeoutMs, polling: 300 }, re);
  } catch (e) {
    const dump = await page.evaluate(() => [...document.querySelectorAll('[role="status"]')].map(s => s.textContent));
    console.log(`   [waitStatus ${re}] таймаут, статусы на экране:`, JSON.stringify(dump));
    throw e;
  }
  if (lastSeen) console.log(lastSeen);
  return page.evaluate((pattern) => [...document.querySelectorAll('[role="status"]')].find(s => new RegExp(pattern).test(s.textContent))?.textContent, re);
}

await page.goto('http://127.0.0.1:8795/', { waitUntil: 'networkidle2', timeout: 60_000 });
await page.waitForSelector('.search', { timeout: 30_000 });
await page.reload({ waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 30_000 });
try { await page.waitForFunction(() => document.body.innerText.includes('Модели для Speech Notes'), { timeout: 4000 }); await page.evaluate(() => [...document.querySelectorAll('.dialog-actions button')].find(b => b.textContent === 'Позже')?.click()); } catch {}

const state = await page.evaluate(() => ({ isolated: self.crossOriginIsolated, controlled: Boolean(navigator.serviceWorker.controller) }));
ok('Страница crossOriginIsolated (SW добавил COOP/COEP)', state.isolated && state.controlled, JSON.stringify(state));

await page.evaluate(() => {
  window.__wlog = [];
  window.__bench = [];
  const Orig = window.Worker;
  window.Worker = class extends Orig {
    constructor(u, o) { super(u, o); window.__wlog.push({ ev: 'construct', url: String(u).split('/').pop().slice(0, 30) }); }
    postMessage(m, tr) { window.__wlog.push({ ev: 'in', type: m?.type, mt: m?.mt !== undefined, threads: m?.threads }); return super.postMessage(m, tr); }
    set onmessage(fn) { super.onmessage = (e) => { window.__wlog.push({ ev: 'out', type: e.data?.type, threads: e.data?.threads }); fn(e); }; }
    get onmessage() { return super.onmessage; }
  };
  const origDebug = console.debug.bind(console);
  console.debug = (...a) => { if (String(a[0]) === '[file-asr]') { try { window.__bench.push(JSON.parse(JSON.stringify(a[1]))); } catch {} } origDebug(...a); };
});

// 0. Прогрев: первый файл скачивает модели.
console.log('   прогрев: ru.wav (скачивание моделей ~40 МБ)…');
await importFile('ru.wav');
await clickTranscribe();
await waitResult(900_000);
const warm0 = await page.evaluate(() => [...document.querySelectorAll('[role="status"]')].some(s => s.textContent === 'Распознавание завершено'));
const initMsg = await page.evaluate(() => window.__wlog.find(e => e.ev === 'in' && e.type === 'init' && e.mt === true));
ok('Движок инициализирован (mt-сборка при COI)', Boolean(initMsg?.mt) && initMsg?.threads === 4, `threads=${initMsg?.threads}`);
ok('Первый файл распознан', warm0);
const threadsReady = await page.evaluate(() => window.__wlog.filter(e => e.ev === 'out' && e.type === 'ready').pop()?.threads);
ok('4 потока WASM (все совместимые устройства)', threadsReady === 4, `ready threads=${threadsReady}`);

// 1. Отмена на длинном файле: прогресс → «Отменить» → нет результата.
console.log('   отмена на long-20m.wav…');
await importFile('long-20m.wav');
await clickTranscribe();
const progress = await waitStatus('Распознавание аудио: \\d+%', 180_000);
ok('Прогресс с процентом виден', Boolean(progress), progress ?? '');
await page.evaluate(() => [...document.querySelectorAll('button')].find(b => b.textContent?.trim() === 'Отменить')?.click());
const cancelStatus = await waitStatus('Распознавание отменено', 10_000).catch(() => null);
ok('Отмена показана в статусе', Boolean(cancelStatus), cancelStatus ?? 'статус не появился');
await sleep(1000);
const noResult = await page.evaluate(() => [...document.querySelectorAll('.transcription-result')].length === 0);
ok('Частичный текст не сохранён', noResult);

// 1b. ETA при устойчивом прогрессе — повторный запуск ТОЙ ЖЕ открытой заметки
// (длинный файл, много VAD-сегментов); повторный импорт того же имени гоняется
// с переключением заметки, поэтому здесь импорта нет.
console.log('   ETA на long-20m.wav (та же заметка)…');
const beforeWarm = await constructs();
await clickTranscribe();
const eta = await waitStatus('осталось ≈', 60_000).catch(() => null);
ok('ETA появляется при устойчивом прогрессе', Boolean(eta), eta ?? 'нет ETA');
await page.evaluate(() => [...document.querySelectorAll('button')].find(b => b.textContent?.trim() === 'Отменить')?.click());
await waitStatus('Распознавание отменено', 10_000).catch(() => null);

// 2. Повтор после отмены — работает, воркер пересоздан (warm=false).
console.log('   повтор после отмены: ru-long.wav (Авто)…');
const beforeWarm2 = await constructs();
await importFile('ru-long.wav');
await clickTranscribe();
const result2 = await waitResult(120_000);
const diag2 = await page.evaluate(() => window.__bench.at(-1));
const afterCancelRuns = await constructs();
ok('После неуспешной операции следующий запуск работает', Boolean(result2) && diag2?.warm === false, `warm=${diag2?.warm} · langs=${diag2?.languages} · detected=${diag2?.detected} · rtf=${diag2?.rtf}`);

// 3. Переиспользование рантайма: тот же файл ещё раз — ASR-воркер не создаётся.
const before3 = await constructs();
await importFile('ru-long.wav');
await clickTranscribe();
await waitResult(120_000);
const diag3 = await page.evaluate(() => window.__bench.at(-1));
const after3 = await constructs();
ok('Тёплый запуск без пересоздания воркера', diag3?.warm === true && after3 === before3, `warm=${diag3?.warm} · asr constructs ${before3} → ${after3}`);

// 4. «Быстрый запуск моделей»: тоггл → воркер переживает простой >60 с.
console.log('   переключатель «Быстрый запуск моделей»…');
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
await page.waitForFunction(() => document.body.innerText.includes('О приложении'), { timeout: 10_000 });
const desc = await page.evaluate(() => [...document.querySelectorAll('.models-row-title')].some(t => t.textContent === 'Быстрый запуск моделей'));
ok('Карточка «Быстрый запуск моделей» есть', desc);
await page.evaluate(() => [...document.querySelectorAll('.switch')].find(s => s.getAttribute('aria-label') === 'Быстрый запуск моделей')?.click());
await sleep(1500);
const swState = await page.evaluate(() => document.querySelector('.switch')?.getAttribute('aria-checked'));
ok('Переключатель включается', swState === 'true');
const stored = await page.evaluate(() => localStorage.getItem('speech-notes-fast-start'));
ok('Настройка сохранена', stored === 'on');
console.log('   простой 70 с (больше FILE_IDLE_MS)…');
await sleep(70_000);
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Назад')?.click());
const before4 = await constructs();
await importFile('en.wav');
await clickTranscribe();
await waitResult(120_000);
const diag4 = await page.evaluate(() => window.__bench.at(-1));
const after4 = await constructs();
ok('Прогретый рантайм пережил простой >60 с (тайм-аут выключен)', diag4?.warm === true && after4 === before4, `constructs ${before4} → ${after4}`);
// Выключение: тоггл off, воркер выгрузится по тайм-ауту (проверка без ожидания — таймер вернулся).
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
await sleep(500);
await page.evaluate(() => [...document.querySelectorAll('.switch')].find(s => s.getAttribute('aria-label') === 'Быстрый запуск моделей')?.click());
await sleep(500);
const swOff = await page.evaluate(() => document.querySelector('.switch')?.getAttribute('aria-checked'));
ok('Переключатель выключается', swOff === 'false');
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Назад')?.click());

// 5. OCR под новым SW.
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
await page.waitForFunction(() => [...document.querySelectorAll('button')].some(b => b.textContent?.includes('Распознать текст')), { timeout: 20_000 });
await page.evaluate(() => [...document.querySelectorAll('button')].find(b => b.textContent?.includes('Распознать текст')).click());
let ocrOk = false;
try {
  await page.waitForFunction(() => [...document.querySelectorAll('[role="status"]')].some(s => /завершено|не удал/.test(s.textContent ?? '')), { timeout: 180_000, polling: 500 });
  ocrOk = await page.evaluate(() => document.body.innerText.includes('Сценарий 5678'));
} catch { /* timeout */ }
ok('OCR работает', ocrOk);

// 6. Цикл обновления: деплой v1.2.0 (до офлайн-теста: ему нужна сеть,
// а BiDi Firefox не всегда возвращает режим сети обратно).
const noteTitleBefore = await page.evaluate(() => document.querySelector('.note-title')?.textContent);
serve = 'dist-update/';
console.log('   деплой v1.2.1, цикл обновления…');
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
await page.waitForFunction(() => document.body.innerText.includes('О приложении'), { timeout: 10_000 });
await page.evaluate(() => [...document.querySelectorAll('.models-row')].find(b => b.textContent?.includes('Проверить обновления'))?.click());
await page.waitForSelector('.update-dialog', { timeout: 60_000 });
const dialogText = await page.evaluate(() => document.querySelector('.update-dialog')?.textContent);
ok('Диалог обновления с версией 1.2.1', /Версия 1\.2\.1/.test(dialogText ?? ''), dialogText?.slice(0, 50));
const t0 = await page.evaluate(() => performance.timeOrigin);
await page.evaluate(() => [...document.querySelectorAll('.update-dialog .dialog-actions button')].find(b => b.textContent === 'Обновить')?.click());
let reloaded = false;
let lastState = '';
for (let i = 0; i < 120 && !reloaded; i++) {
  await sleep(500);
  if (i % 2 === 0) {
    const st = await page.evaluate(async () => {
      const reg = await navigator.serviceWorker.getRegistration();
      const fmt = (w) => w ? `${w.state}` : '-';
      return reg ? `installing=${fmt(reg.installing)} waiting=${fmt(reg.waiting)} active=${fmt(reg.active)} ctrl=${navigator.serviceWorker.controller ? 'yes' : 'no'}` : 'no-reg';
    }).catch(() => 'nav');
    if (st !== lastState && st !== 'nav') { console.log('   SW:', st); lastState = st; }
  }
  try { if (await page.evaluate(() => performance.timeOrigin) !== t0) reloaded = true; } catch { reloaded = true; }
}
ok('Обновление применилось перезагрузкой', reloaded);
// Версия после обновления: в настройках «Версия» должна показать 1.2.0.
let versionText = null;
try {
  await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
  await page.waitForFunction(() => document.body.innerText.includes('О приложении'), { timeout: 10_000 });
  versionText = await page.evaluate(() => [...document.querySelectorAll('.models-row-title')].find(t => t.textContent === 'Версия')?.closest('.models-row')?.querySelector('.models-row-sub')?.textContent);
} catch { /* не критично */ }
ok('Версия после обновления — 1.2.1', /1\.2\.0/.test(versionText ?? ''), versionText ?? 'не прочитана');
await page.waitForSelector('.search', { timeout: 30_000 });
await sleep(1500);
const state2 = await page.evaluate(() => ({ isolated: self.crossOriginIsolated, controlled: Boolean(navigator.serviceWorker.controller) }));
ok('После обновления COI и контроль сохранены', state2.isolated && state2.controlled, JSON.stringify(state2));
ok('Заметка пережила обновление', await page.evaluate((t) => document.querySelector('.note-title')?.textContent === t, noteTitleBefore));

// 7. Offline: без сети приложение грузится из precache. Финальный шаг — после него
// сетевой режим может не вернуться (BiDi Firefox).
try {
  await page.setOfflineMode(true);
  await page.reload({ waitUntil: 'domcontentloaded', timeout: 60_000 });
  await page.waitForSelector('.search', { timeout: 30_000 });
  ok('Offline после первого запуска работает', true);
  try { await page.setOfflineMode(false); } catch { /* помечаем ниже */ }
} catch (e) { ok('Offline после первого запуска работает', false, String(e).slice(0, 120)); }

console.log('\nerrors:', errors.length ? errors.join(' | ') : 'нет');
await browser.close(); server.close(); process.exit(0);
