// Комплексный UI-сценарий веб-версии в Zen (форк Firefox): List–Detail, пустое
// состояние, редактор, диктовка с реальной загрузкой моделей, менеджер моделей,
// цикл обновления PWA (пропустить/применить) и сохранность данных.
// Запуск: node scripts/update-ui-test.mjs
import puppeteer from 'puppeteer-core';
import { createServer } from 'node:http';
import { readFile, mkdir, writeFile } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { extname, join } from 'node:path';

const dist = new URL('../dist', import.meta.url).pathname;
const distUpdate = new URL('../dist-update', import.meta.url).pathname;
const shots = new URL('../ui-review', import.meta.url).pathname;
if (!existsSync(distUpdate)) { console.error('НЕТ dist-update — сначала подготовьте его (см. команды в отчёте)'); process.exit(1); }

const mime = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.png': 'image/png', '.json': 'application/json', '.webmanifest': 'application/manifest+json', '.tar': 'application/x-tar' };
let root = dist;
const server = createServer(async (req, res) => {
  try {
    const path = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    const file = join(root, path === '/' ? 'index.html' : path);
    const body = await readFile(file);
    // sw.js и manifest не кэшируются: проверка обновления должна видеть новый деплой.
    if (/sw\.js$|manifest\.webmanifest$|index\.html$/.test(file)) res.setHeader('Cache-Control', 'no-cache');
    res.setHeader('Content-Type', mime[extname(file)] ?? 'application/octet-stream');
    res.end(body);
  } catch { res.writeHead(404); res.end('nf'); }
});
await new Promise(r => server.listen(8799, '127.0.0.1', r));

const profile = `/tmp/zen-speechnotes-${Date.now()}`;
await mkdir(profile, { recursive: true });
await writeFile(join(profile, 'user.js'), [
  'user_pref("media.navigator.permission.disabled", true);',
  'user_pref("media.navigator.streams.fake", true);',
  'user_pref("app.update.disabledForTesting", true);',
].join('\n'));

await mkdir(shots, { recursive: true });
const browser = await puppeteer.launch({
  browser: 'firefox',
  executablePath: '/Applications/Zen.app/Contents/MacOS/zen',
  protocol: 'webdriver',
  headless: true,
  args: ['-no-remote', '-profile', profile],
  dumpio: false,
  protocolTimeout: 600_000,
});
const page = await browser.newPage();
const errors = [];
page.on('pageerror', e => errors.push(`[pageerror] ${e.message}`));
page.on('console', m => { if (m.type() === 'error') errors.push(`[console.error] ${m.text().slice(0, 220)}`); });

const url = 'http://127.0.0.1:8799/';
const results = [];
const ok = (name, pass, extra = '') => { results.push(`${pass ? 'OK  ' : 'FAIL'} ${name}${extra ? ' · ' + extra : ''}`); console.log(results[results.length - 1]); };
async function shot(name) { await page.screenshot({ path: join(shots, name) }); }
async function setViewport(width, height) { await page.setViewport({ width, height }); }
async function overflow() {
  return page.evaluate(() => {
    const doc = document.documentElement;
    const bad = [...document.querySelectorAll('body *')].filter((el) => el.getBoundingClientRect().right > doc.clientWidth + 1 && getComputedStyle(el).position !== 'fixed' && el.clientWidth > 0);
    return { overflow: doc.scrollWidth > doc.clientWidth + 1, offenders: bad.slice(0, 4).map(el => `${el.tagName}.${el.className?.toString().slice(0, 40)}`) };
  });
}
async function clickByText(selector, text) {
  await page.evaluate((selector, text) => {
    const el = [...document.querySelectorAll(selector)].find((b) => b.textContent?.trim().includes(text));
    if (!el) throw new Error(`не найдено: ${text}`);
    el.click();
  }, selector, text);
}
// Клик по кнопке конкретной карточки модели (в списке несколько «Скачать»).
async function clickModelAction(title) {
  await page.evaluate((title) => {
    const card = [...document.querySelectorAll('.model-card')].find((c) => c.querySelector('.model-title')?.textContent === title);
    const el = card?.querySelector('.model-download, .model-delete');
    if (!el) throw new Error(`нет действия для ${title}`);
    el.click();
  }, title);
}
// Ждём фактического появления записей моделей в IndexedDB (db.models).
// Каждый вызов предиката обязан resolve быстро (лимит protocolTimeout у BiDi),
// поэтому считаем по одному опросу, а не одной длинной Promise.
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
async function waitText(text, timeout = 20000) {
  await page.waitForFunction((t) => document.body.innerText.includes(t), { timeout }, text);
}
// Headless-браузер не даёт микрофон: подменяем getUserMedia синтетическим потоком —
// осциллятор через LFO на усилителе даёт меняющийся RMS, волна и метр работают по-настоящему.
async function installFakeMic() {
  await page.evaluate(() => {
    const media = navigator.mediaDevices;
    if (!media || media.__fakeMic) return;
    media.__fakeMic = true;
    media.getUserMedia = async () => {
      const ctx = new AudioContext();
      const osc = ctx.createOscillator();
      osc.frequency.value = 220;
      const gain = ctx.createGain();
      const lfo = ctx.createOscillator();
      lfo.frequency.value = 2.7;
      const lfoGain = ctx.createGain();
      lfoGain.gain.value = 0.35;
      gain.gain.value = 0.5;
      lfo.connect(lfoGain).connect(gain.gain);
      osc.connect(gain);
      const dest = ctx.createMediaStreamDestination();
      gain.connect(dest);
      osc.start(); lfo.start();
      return dest.stream;
    };
  });
}

// --- Фаза A: первый запуск v1.1.0 ---
await setViewport(1440, 900);
await page.goto(url, { waitUntil: 'networkidle2', timeout: 60000 });
await page.waitForSelector('.search', { timeout: 20000 });
// Регистрация SW идёт при монтировании; первая навигация не контролируется — перезагружаем.
await page.reload({ waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 20000 });
await new Promise(r => setTimeout(r, 1200));

const swState1 = await page.evaluate(async () => {
  const reg = await navigator.serviceWorker.getRegistration();
  return { controlled: Boolean(navigator.serviceWorker.controller), active: Boolean(reg?.active), waiting: Boolean(reg?.waiting) };
});
ok('SW зарегистрирован и контролирует страницу', swState1.controlled && swState1.active, JSON.stringify(swState1));

// Приветствие моделей закрываем.
try { await waitText('Модели для Speech Notes', 4000); await clickByText('.dialog-actions button', 'Позже'); } catch { console.log('   (приветствие уже закрыто)'); }

ok('Пустое состояние: заголовок и подпись', await page.evaluate(() =>
  document.querySelector('.workspace-empty h2')?.textContent === 'Нет открытой заметки' &&
  document.querySelector('.workspace-empty p')?.textContent === 'Выберите заметку или создайте новую'));
await shot('30-empty-desktop-1440.png');
const ovEmpty = await overflow();
ok('Без горизонтального переполнения (1440, пусто)', !ovEmpty.overflow, ovEmpty.offenders.join(', '));
ok('FAB виден на пустом состоянии', await page.evaluate(() => getComputedStyle(document.querySelector('.fab')).display !== 'none'));

// --- Настройки: версия и секция «О приложении» ---
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
await waitText('О приложении');
const versionRow = await page.evaluate(() => [...document.querySelectorAll('.models-row-sub')].map(s => s.textContent).find(t => t?.includes('SpeechNotes')));
ok('Настройки показывают версию приложения', Boolean(versionRow), versionRow ?? '');
ok('Есть строка проверки обновлений', await page.evaluate(() => [...document.querySelectorAll('.models-row-title')].some(t => t.textContent === 'Проверить обновления')));
await shot('31-settings-desktop-1440.png');

// --- Менеджер моделей до установки ---
await clickByText('.models-row', 'Модели');
await waitText('Локальные модели');
await new Promise(r => setTimeout(r, 800));
const cards0 = await page.evaluate(() => [...document.querySelectorAll('.model-card')].map(c => ({
  title: c.querySelector('.model-title')?.textContent,
  status: c.querySelector('.model-status')?.textContent?.trim(),
})));
console.log('   карточки:', JSON.stringify(cards0));
ok('Speech: не установлено, размер загрузки из метаданных', cards0.some(c => c.title === 'Распознавание речи' && /Не установлено · 39 MB/.test(c.status ?? '')));
ok('AI: приближение с ≈', cards0.some(c => c.title === 'Улучшение текста' && /≈ 298 MB/.test(c.status ?? '')));
ok('OCR: точный размер комплекта', cards0.some(c => c.title === 'Распознавание текста' && /13 MB/.test(c.status ?? '')));
await shot('32-models-desktop-1440.png');

// --- Диктовка: реальная запись с загрузкой моделей ---
await page.goto(url, { waitUntil: 'networkidle2' });
await page.waitForSelector('.fab', { timeout: 20000 });
await installFakeMic();
await page.click('.fab');
await waitText('Диктовать');
await clickByText('.create-menu button', 'Диктовать');
// Модели скачиваются при старте диктовки (TinyLID автоматически, без отдельной кнопки).
await waitText('Диктовка', 20000);
console.log('   ждём загрузку моделей и старт записи (до 5 мин)…');
await waitText('Идёт запись', 240000);
// Сохранять можно только после фактической загрузки всех трёх ASR-моделей:
// reload до этого момента обрывает скачивание (у пользователя запись дольше).
await waitModelsStored(3, 300000);
ok('ASR-модели (включая TinyLID) скачались автоматически при диктовке', true);
await new Promise(r => setTimeout(r, 1500));
await shot('33-dictation-desktop-1440.png');
const dictState = await page.evaluate(() => ({
  present: Boolean(document.querySelector('.dictation')),
  clock: document.querySelector('.clock')?.textContent,
  lang: document.querySelector('.language-line span')?.textContent,
  fabHidden: !document.querySelector('.fab') || getComputedStyle(document.querySelector('.fab')).display === 'none',
}));
ok('Запись продолжается (экран диктовки активен)', dictState.present, `таймер ${dictState.clock ?? '—'}`);
ok('FAB скрыт во время диктовки', dictState.fabHidden);
const dictOverflow = await overflow();
ok('Диктовка без переполнения (1440)', !dictOverflow.overflow, dictOverflow.offenders.join(', '));
const dictGeometry = await page.evaluate(() => {
  const d = document.querySelector('.dictation')?.getBoundingClientRect();
  const w = document.querySelector('.workspace')?.getBoundingClientRect();
  if (!d || !w) return { inContainer: false, dictWidth: 0 };
  return { inContainer: d.left >= w.left && d.right <= w.right, dictWidth: Math.round(d.width) };
});
ok('Диктовка внутри рабочего контейнера', dictGeometry.inContainer, `ширина колонны ${dictGeometry.dictWidth}px`);
// Сохраняем запись → заметка с аудио.
await clickByText('.record-controls button', 'Сохранить');
await waitText('Заметка сохранена', 30000);
ok('Запись сохранена в заметку', true);
await new Promise(r => setTimeout(r, 600));
await shot('34-editor-desktop-1440.png');
const editorState = await page.evaluate(() => ({
  container: getComputedStyle(document.querySelector('.workspace')).backgroundColor,
  editorBg: getComputedStyle(document.querySelector('.editor')).backgroundColor,
  toolbar: Boolean(document.querySelector('.editor-toolbar')),
  player: Boolean(document.querySelector('.audio-group')),
}));
ok('Редактор внутри тонального контейнера', editorState.container !== editorState.editorBg, `workspace=${editorState.container} editor=${editorState.editorBg}`);
ok('Toolbar форматирования и плеер на месте', editorState.toolbar && editorState.player);

// --- Модели: скачивание OCR, удаление, повторное скачивание ---
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
await waitText('О приложении');
await clickByText('.models-row', 'Модели');
await waitText('Локальные модели');
await new Promise(r => setTimeout(r, 600));
const speechCard = await page.evaluate(() => [...document.querySelectorAll('.model-card')].map(c => ({ t: c.querySelector('.model-title')?.textContent, s: c.querySelector('.model-status')?.textContent?.trim() })).find(c => c.t === 'Распознавание речи'));
ok('Speech установился после диктовки (45 MB)', /Установлено · 45 MB/.test(speechCard?.s ?? ''), speechCard?.s ?? '');
await clickModelAction('Распознавание текста');
console.log('   скачиваем OCR (до 2 мин)…');
await page.waitForFunction(() => [...document.querySelectorAll('.model-status')].some(s => s.textContent.includes('Установлено') && s.closest('.model-card')?.querySelector('.model-title')?.textContent === 'Распознавание текста'), { timeout: 120000 });
ok('OCR скачался: статус установки подтвердился', true);
// Удаление через прямую контурную иконку + стандартный диалог подтверждения.
await page.evaluate(() => {
  const card = [...document.querySelectorAll('.model-card')].find(c => c.querySelector('.model-title')?.textContent === 'Распознавание текста');
  card.querySelector('.model-delete')?.click();
});
await waitText('Удалить «Распознавание текста»?');
await shot('35-models-delete-dialog-1440.png');
await clickByText('.dialog-actions button', 'Удалить');
await page.waitForFunction(() => [...document.querySelectorAll('.model-status')].some(s => s.textContent.includes('Не установлено') && s.closest('.model-card')?.querySelector('.model-title')?.textContent === 'Распознавание текста'), { timeout: 20000 });
ok('OCR удалился, статус вернулся к «Не установлено»', true);
await clickModelAction('Распознавание текста');
await page.waitForFunction(() => [...document.querySelectorAll('.model-status')].some(s => s.textContent.includes('Установлено') && s.closest('.model-card')?.querySelector('.model-title')?.textContent === 'Распознавание текста'), { timeout: 120000 });
ok('OCR скачался повторно', true);
const summaryBytes = await page.evaluate(() => document.querySelector('.models-summary .settings-description')?.textContent);
ok('Сводка занятого места считается', Boolean(summaryBytes), summaryBytes ?? '');

// --- Мобильная компоновка (до обновления, данные уже есть) ---
for (const [w, h, name] of [[360, 780, '36-mobile-360'], [390, 844, '37-mobile-390'], [768, 1024, '38-tablet-768']]) {
  await setViewport(w, h);
  await page.goto(url, { waitUntil: 'networkidle2' });
  await page.waitForSelector('.search', { timeout: 20000 });
  await new Promise(r => setTimeout(r, 700));
  // DOMRect теряет поля при BiDi-сериализации — все сравнения считаем внутри страницы.
  const st = await page.evaluate((w, h) => {
    const fab = document.querySelector('.fab')?.getBoundingClientRect();
    return {
      sidebarVisible: getComputedStyle(document.querySelector('.sidebar')).display !== 'none',
      workspaceVisible: getComputedStyle(document.querySelector('.workspace')).display !== 'none',
      fabInside: Boolean(fab) && fab.right <= w + 1 && fab.bottom <= h + 1 && fab.top >= -1 && fab.left >= -1,
    };
  }, w, h);
  const ov = await overflow();
  if (w === 768) {
    ok('768px: двухпанельный List–Detail, без переполнения', st.sidebarVisible && st.workspaceVisible && !ov.overflow, ov.offenders.join(', '));
  } else {
    ok(`${w}px: одна активная панель, без переполнения`, st.sidebarVisible !== st.workspaceVisible && !ov.overflow, ov.offenders.join(', '));
  }
  ok(`${w}px: FAB в пределах экрана`, st.fabInside);
  await shot(`${name}.png`);
  if (w === 390) {
    // Редактор на мобильном.
    await page.evaluate(() => document.querySelector('.note-card .note-main')?.click());
    await new Promise(r => setTimeout(r, 800));
    await shot('39-editor-mobile-390.png');
    const ovEd = await overflow();
    ok('Редактор 390px без переполнения', !ovEd.overflow, ovEd.offenders.join(', '));
    ok('Toolbar доступен внизу редактора', await page.evaluate(() => { const t = document.querySelector('.editor-toolbar')?.getBoundingClientRect(); return t && t.bottom <= window.innerHeight + 1 && t.top >= 0; }));
    // Возврат из редактора к списку.
    await page.evaluate(() => document.querySelector('.editor-top .back')?.click());
    await new Promise(r => setTimeout(r, 500));
    ok('Возврат из редактора к списку', await page.evaluate(() => document.querySelector('.sidebar') && getComputedStyle(document.querySelector('.sidebar')).display !== 'none'));
    // Диктовка на мобильном.
    await installFakeMic();
    await page.click('.fab');
    await waitText('Диктовать');
    await clickByText('.create-menu button', 'Диктовать');
    await waitText('Идёт запись', 60000);
    await new Promise(r => setTimeout(r, 1200));
    await shot('40-dictation-mobile-390.png');
    const ovDict = await overflow();
    ok('Диктовка 390px без переполнения', !ovDict.overflow, ovDict.offenders.join(', '));
    ok('Кнопки диктовки не перекрыты', await page.evaluate(() => { const c = document.querySelector('.record-controls')?.getBoundingClientRect(); return c && c.top < window.innerHeight; }));
    // Отмена записи.
    await page.evaluate(() => [...document.querySelectorAll('.record-controls button')].find(b => b.textContent.includes('Отмена'))?.click());
    await waitText('Отменить запись?');
    await clickByText('.dialog-actions button', 'Отменить');
    await new Promise(r => setTimeout(r, 800));
  }
}
// Ланчскейп: низкий вьюпорт.
await setViewport(844, 390);
await page.goto(url, { waitUntil: 'networkidle2' });
await page.waitForSelector('.fab', { timeout: 20000 });
await installFakeMic();
await page.click('.fab');
await waitText('Диктовать');
await clickByText('.create-menu button', 'Диктовать');
await waitText('Идёт запись', 60000);
await new Promise(r => setTimeout(r, 800));
await shot('41-dictation-landscape-844x390.png');
const ovLand = await overflow();
ok('Диктовка 844×390 без переполнения', !ovLand.overflow, ovLand.offenders.join(', '));
await page.evaluate(() => [...document.querySelectorAll('.record-controls button')].find(b => b.textContent.includes('Отмена'))?.click());
await waitText('Отменить запись?');
await clickByText('.dialog-actions button', 'Отменить');
await new Promise(r => setTimeout(r, 600));

// --- Фаза B: обновление v1.1.0 → v1.2.0 ---
await setViewport(1440, 900);
await page.goto(url, { waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 20000 });
const noteTitleBefore = await page.evaluate(() => document.querySelector('.note-title')?.textContent);
root = distUpdate;
console.log('   деплой v1.2.0 подан на сервер; проверяем обновление вручную из настроек…');
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
await waitText('О приложении');
await clickByText('.models-row', 'Проверить обновления');
await page.waitForSelector('.update-dialog', { timeout: 60000 });
const dialogText = await page.evaluate(() => document.querySelector('.update-dialog')?.textContent);
ok('Диалог обновления показан', /Доступно обновление/.test(dialogText ?? ''), dialogText?.slice(0, 80));
ok('Диалог показывает номер новой версии', /Версия 1\.2\.0/.test(dialogText ?? ''));
await shot('42-update-dialog-1440.png');
// Пропустить.
await clickByText('.update-dialog .dialog-actions button', 'Пропустить');
await new Promise(r => setTimeout(r, 500));
ok('Пропуск закрыл диалог', await page.evaluate(() => !document.querySelector('.update-dialog')));
// Автопоказ не возвращается (фокус/видимость).
await page.evaluate(() => { window.dispatchEvent(new Event('focus')); document.dispatchEvent(new Event('visibilitychange')); });
await new Promise(r => setTimeout(r, 800));
ok('Пропущенное не предлагается повторно автоматически', await page.evaluate(() => !document.querySelector('.update-dialog')));
// Ручная проверка предлагает снова, применяем.
await clickByText('.models-row', 'Проверить обновления');
await page.waitForSelector('.update-dialog', { timeout: 60000 });
const timeOriginBefore = await page.evaluate(() => performance.timeOrigin);
await clickByText('.update-dialog .dialog-actions button', 'Обновить');
let reloaded = false;
for (let i = 0; i < 40; i++) {
  await new Promise(r => setTimeout(r, 500));
  try { const t = await page.evaluate(() => performance.timeOrigin); if (t !== timeOriginBefore) { reloaded = true; break; } } catch { reloaded = true; break; }
}
ok('Обновление перезагрузило страницу', reloaded);
await page.waitForSelector('.search', { timeout: 30000 });
await new Promise(r => setTimeout(r, 1500));
// Не должно быть циклических перезагрузок.
const timeOriginAfter = await page.evaluate(() => performance.timeOrigin);
await new Promise(r => setTimeout(r, 6000));
const timeOriginStable = await page.evaluate(() => performance.timeOrigin);
ok('Нет циклических перезагрузок (6 с без reload)', timeOriginAfter === timeOriginStable);
const swState2 = await page.evaluate(async () => {
  const reg = await navigator.serviceWorker.getRegistration();
  return { controlled: Boolean(navigator.serviceWorker.controller), waiting: Boolean(reg?.waiting) };
});
ok('Новый SW активен, ждущих нет', swState2.controlled && !swState2.waiting, JSON.stringify(swState2));
const noteAfter = await page.evaluate(() => document.querySelector('.note-title')?.textContent);
ok('Заметка пережила обновление', Boolean(noteAfter) && noteAfter === noteTitleBefore, `${noteTitleBefore} → ${noteAfter}`);
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
await waitText('О приложении');
const versionAfter = await page.evaluate(() => [...document.querySelectorAll('.models-row-sub')].map(s => s.textContent).find(t => t?.includes('SpeechNotes')));
ok('Версия приложения обновилась', /1\.2\.0/.test(versionAfter ?? ''), versionAfter ?? '');
await clickByText('.models-row', 'Модели');
await waitText('Локальные модели');
await new Promise(r => setTimeout(r, 600));
const speechAfter = await page.evaluate(() => [...document.querySelectorAll('.model-card')].map(c => ({ t: c.querySelector('.model-title')?.textContent, s: c.querySelector('.model-status')?.textContent?.trim() })).find(c => c.t === 'Распознавание речи'));
ok('Модели пережили обновление', /Установлено · 45 MB/.test(speechAfter?.s ?? ''), speechAfter?.s ?? '');
await shot('43-after-update-models-1440.png');
await setViewport(1920, 1080);
await page.goto(url, { waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 20000 });
await new Promise(r => setTimeout(r, 700));
await shot('44-desktop-1920.png');
const ov1920 = await overflow();
ok('1920px без переполнения', !ov1920.overflow, ov1920.offenders.join(', '));
// 1024.
await setViewport(1024, 768);
await page.reload({ waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 20000 });
await new Promise(r => setTimeout(r, 600));
await shot('45-desktop-1024.png');
const ov1024 = await overflow();
ok('1024px без переполнения', !ov1024.overflow, ov1024.offenders.join(', '));

console.log('\n--- Ошибки страницы/консоли ---');
console.log(errors.length ? errors.join('\n') : '(нет)');
console.log('\n--- Итог ---');
console.log([...new Set(results)].join('\n'));
await browser.close();
server.close();
process.exit(0);
