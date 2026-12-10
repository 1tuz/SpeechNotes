// Целевой тест цикла обновления: dist (v1.1.0) → деплой dist-update (v1.2.1) → диалог → «Обновить» → перезагрузка.
import puppeteer from 'puppeteer-core';
import { createServer } from 'node:http';
import { readFile, mkdir } from 'node:fs/promises';
import { extname, join } from 'node:path';

let serve = 'dist';
const mime = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.png': 'image/png', '.json': 'application/json', '.webmanifest': 'application/manifest+json' };
const server = createServer(async (req, res) => {
  try {
    const p = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    const f = p.startsWith('/scripts/') ? join(process.cwd(), p.slice(1)) : join(process.cwd(), serve, p === '/' ? 'index.html' : p.slice(1));
    if (/sw\.js$|manifest\.webmanifest$|index\.html$/.test(f)) res.setHeader('Cache-Control', 'no-cache');
    res.setHeader('Content-Type', mime[extname(f)] ?? 'application/octet-stream');
    res.end(await readFile(f));
  } catch { res.writeHead(404); res.end('nf'); }
});
await new Promise(r => server.listen(8793, '127.0.0.1', r));

const profile = `/tmp/zen-update-${Date.now()}`;
await mkdir(profile, { recursive: true });
const browser = await puppeteer.launch({
  browser: 'firefox', executablePath: '/Applications/Zen.app/Contents/MacOS/zen', protocol: 'webdriver',
  headless: true, args: ['-no-remote', '-profile', profile], dumpio: false, protocolTimeout: 300_000,
});
const page = await browser.newPage();
const ok = (name, pass, extra = '') => console.log(`${pass ? 'OK  ' : 'FAIL'} ${name}${extra ? ' · ' + extra : ''}`);
const sleep = (ms) => new Promise(r => setTimeout(r, ms));

await page.goto('http://127.0.0.1:8793/', { waitUntil: 'networkidle2', timeout: 60_000 });
await page.waitForSelector('.search', { timeout: 30_000 });
await page.reload({ waitUntil: 'networkidle2' });
await page.waitForSelector('.search', { timeout: 30_000 });
try { await page.waitForFunction(() => document.body.innerText.includes('Модели для Speech Notes'), { timeout: 4000 }); await page.evaluate(() => [...document.querySelectorAll('.dialog-actions button')].find(b => b.textContent === 'Позже')?.click()); } catch {}
await sleep(1000);

// Деплой новой версии и проверка обновлений.
serve = 'dist-update/';
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
await page.waitForFunction(() => document.body.innerText.includes('О приложении'), { timeout: 10_000 });
await page.evaluate(() => [...document.querySelectorAll('.models-row')].find(b => b.textContent?.includes('Проверить обновления'))?.click());
await page.waitForSelector('.update-dialog', { timeout: 90_000 });
const dialogText = await page.evaluate(() => document.querySelector('.update-dialog')?.textContent);
ok('Диалог с версией 1.2.1', /Версия 1\.2\.1/.test(dialogText ?? ''), dialogText?.slice(0, 60));

const t0 = await page.evaluate(() => performance.timeOrigin);
const swStates = [];
await page.evaluate(() => [...document.querySelectorAll('.update-dialog .dialog-actions button')].find(b => b.textContent === 'Обновить')?.click());
let reloaded = false;
for (let i = 0; i < 90 && !reloaded; i++) {
  await sleep(500);
  if (i % 2 === 0) {
    const st = await page.evaluate(async () => {
      const reg = await navigator.serviceWorker.getRegistration();
      const s = (w) => w ? w.state : '-';
      return reg ? `waiting=${s(reg.waiting)} active=${s(reg.active)} ctrl=${navigator.serviceWorker.controller ? 'yes' : 'no'}` : 'no-reg';
    }).catch(() => 'nav');
    if (swStates.at(-1) !== st) { swStates.push(st); console.log('   SW:', st); }
  }
  try { if (await page.evaluate(() => performance.timeOrigin) !== t0) reloaded = true; } catch { reloaded = true; }
}
ok('Обновление применилось перезагрузкой', reloaded);
try {
  await page.waitForSelector('.search', { timeout: 30_000 });
  await sleep(1500);
} catch { /* страница могла уже быть готова */ }
await page.evaluate(() => [...document.querySelectorAll('.top button')].find(b => b.getAttribute('aria-label') === 'Настройки')?.click());
await sleep(800);
const versionText = await page.evaluate(() => [...document.querySelectorAll('.models-row-title')].find(t => t.textContent === 'Версия')?.closest('.models-row')?.querySelector('.models-row-sub')?.textContent);
ok('Версия после обновления — 1.2.1', /1\.2\.1/.test(versionText ?? ''), versionText ?? 'не прочитана');
const state2 = await page.evaluate(() => ({ isolated: self.crossOriginIsolated, controlled: Boolean(navigator.serviceWorker.controller) }));
ok('После обновления COI и контроль сохранены', state2.isolated && state2.controlled, JSON.stringify(state2));

await browser.close(); server.close(); process.exit(0);
