// E2E-сценарий веб-версии: импорт WAV, включённые «Спикеры», распознавание
// с диаризацией. Профиль переиспользуется — модели в IndexedDB не перекачиваются.
// Запуск: node scripts/diar-e2e-test.mjs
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
await new Promise(r => server.listen(8799, '127.0.0.1', r));

const profile = '/tmp/zen-diar-profile';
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
page.on('pageerror', e => logs.push(`[pageerror] ${e.message}`));
page.on('console', async m => {
  if (m.type() === 'debug' && m.text().includes('[file-asr]')) {
    try {
      const args = await Promise.all(m.args().map(a => a.jsonValue().catch(() => '?')));
      logs.push('[file-asr] ' + JSON.stringify(args.find(a => typeof a === 'object') ?? args));
    } catch { logs.push('[file-asr] <unserializable>'); }
  } else if (m.type() === 'error') logs.push(`[error] ${m.text().slice(0, 300)}`);
});
page.on('requestfailed', r => { if (!r.url().includes('favicon')) logs.push(`[reqfail] ${r.url().slice(-90)} ${r.failure()?.errorText}`); });

const url = 'http://127.0.0.1:8799/';
const results = [];
const ok = (name, pass, extra = '') => { results.push(`${pass ? 'OK  ' : 'FAIL'} ${name}${extra ? ' · ' + extra : ''}`); console.log(results[results.length - 1]); };

await page.goto(url, { waitUntil: 'domcontentloaded', timeout: 60000 });
await new Promise(r => setTimeout(r, 2500));
await page.reload({ waitUntil: 'domcontentloaded', timeout: 60000 });
await page.waitForSelector('.app', { timeout: 30000 });
const coi = await page.evaluate(() => self.crossOriginIsolated);
ok('crossOriginIsolated после SW', coi);
await page.evaluate(() => {
  const button = [...document.querySelectorAll('.welcome-dialog .dialog-actions button')].find(b => b.textContent === 'Позже');
  button?.click();
});

async function snackbars() {
  return page.evaluate(() => [...document.querySelectorAll('.snackbar span')].map(s => s.textContent));
}

async function runImport(wavPath, label) {
  const input = await page.$('input[type="file"][hidden]');
  await input.uploadFile(wavPath);
  await page.waitForSelector('.editor', { timeout: 30000 });
  await new Promise(r => setTimeout(r, 400));
  await page.waitForSelector('.diarization-toggle', { timeout: 10000 });
  // Диалог обновления PWA (новый dist → новый SW): закрываем «Пропустить»;
  // клики по контролнам дублируем evaluate-кликом — они не зависят от hit-testing.
  for (let attempt = 0; attempt < 5; attempt++) {
    const dismissed = await page.evaluate(() => {
      const skip = [...document.querySelectorAll('.update-dialog button')].find(b => b.textContent === 'Пропустить' && !b.disabled);
      if (skip) { skip.click(); return true; }
      document.querySelectorAll('dialog[open]').forEach(d => d.close());
      return false;
    });
    if (!dismissed) break;
    await new Promise(r => setTimeout(r, 600));
  }
  const before = await snackbars();
  await page.evaluate(() => document.querySelector('.diarization-toggle')?.click());
  let pressed = await page.$eval('.diarization-toggle', el => el.getAttribute('aria-pressed'));
  if (pressed !== 'true') { await page.evaluate(() => document.querySelector('.diarization-toggle')?.click()); pressed = await page.$eval('.diarization-toggle', el => el.getAttribute('aria-pressed')); }
  ok(`${label}: переключатель включён`, pressed === 'true');
  await page.evaluate(() => {
    const button = [...document.querySelectorAll('.transcription-controls .transcribe-button')].find(b => b.textContent.includes('Распознать'));
    button.click();
  });
  try {
    await page.waitForFunction(() => {
      const status = [...document.querySelectorAll('.transcription-controls span[role="status"]')].map(s => s.textContent).join(' ');
      return status.includes('Распознавание завершено') || /не удал/i.test(status);
    }, { timeout: 720000, polling: 2000 });
  } catch { ok(`${label}: распознавание завершилось`, false, 'таймаут'); return; }
  const statusText = await page.evaluate(() => [...document.querySelectorAll('.transcription-controls span[role="status"]')].map(s => s.textContent).join(' | '));
  await new Promise(r => setTimeout(r, 800));
  const after = await snackbars();
  const hasSpeakers = await page.$('.speaker-transcript') !== null;
  const speakerLabels = hasSpeakers ? await page.$$eval('.speaker-transcript .speaker', els => els.map(e => e.textContent.trim())) : [];
  const textStats = await page.evaluate(() => {
    const plain = document.querySelector('.transcription-result p')?.textContent ?? '';
    const speakerChars = [...document.querySelectorAll('.speaker-transcript .words')].reduce((sum, el) => sum + el.textContent.length, 0);
    return { plain, speakerChars };
  });
  ok(`${label}: статус`, statusText.includes('Распознавание завершено'), statusText);
  ok(`${label}: блок спикеров`, hasSpeakers, `labels=${JSON.stringify(speakerLabels.slice(0, 8))}`);
  ok(`${label}: текст не пустой`, textStats.plain.length > 40 || textStats.speakerChars > 40, `plain=${textStats.plain.length} speakerChars=${textStats.speakerChars}`);
  if (after.filter(s => !before.includes(s)).length) console.log(`  [${label}] снекбары: ${JSON.stringify(after)}`);
  console.log(`  [${label}] plain: ${textStats.plain.slice(0, 100) || '(текст в блоках спикеров)'}`);
}

await runImport(new URL('./bench/mixed-ru-en-uk.wav', import.meta.url).pathname, 'mixed 34.8s');
await page.evaluate(() => { document.querySelector('.editor-top .back')?.click(); });
await new Promise(r => setTimeout(r, 600));
await runImport(new URL('./bench/speech-87s.wav', import.meta.url).pathname, 'single 87s');

console.log('--- [file-asr] и ошибки ---');
for (const line of logs.filter(l => l.includes('[file-asr]') || l.startsWith('[error]') || l.startsWith('[pageerror]') || l.startsWith('[reqfail]'))) console.log(line);
await page.screenshot({ path: '/tmp/diar-e2e.png' });
await browser.close();
server.close();
const failed = results.filter(r => r.startsWith('FAIL'));
console.log(failed.length ? `\nПРОВАЛЕНО: ${failed.length}` : '\nВСЕ ПРОВЕРКИ ПРОЙДЕНЫ');
process.exit(failed.length ? 1 : 0);
