// Раннер изолированного движкового бенчмарка (harness.html): COOP/COEP для mt,
// Zen headless. Запуск: node scripts/bench/run-engine-bench.mjs
import puppeteer from 'puppeteer-core';
import { createServer } from 'node:http';
import { readFile, mkdir } from 'node:fs/promises';
import { extname, join } from 'node:path';

const root = new URL('../../', import.meta.url).pathname; // web/
const mime = { '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.wasm': 'application/wasm', '.f32le': 'application/octet-stream' };
const server = createServer(async (req, res) => {
  try {
    const path = decodeURIComponent(new URL(req.url, 'http://x').pathname);
    res.setHeader('Cross-Origin-Opener-Policy', 'same-origin');
    res.setHeader('Cross-Origin-Embedder-Policy', 'require-corp');
    res.setHeader('Content-Type', mime[extname(path)] ?? 'application/octet-stream');
    res.end(await readFile(join(root, path.slice(1))));
  } catch { res.writeHead(404); res.end('nf'); }
});
await new Promise(r => server.listen(8795, '127.0.0.1', r));

const profile = `/tmp/zen-engbench-${Date.now()}`;
await mkdir(profile, { recursive: true });
const browser = await puppeteer.launch({
  browser: 'firefox', executablePath: '/Applications/Zen.app/Contents/MacOS/zen', protocol: 'webdriver',
  headless: true, args: ['-no-remote', '-profile', profile], dumpio: false, protocolTimeout: 600_000,
});
const page = await browser.newPage();
page.on('console', m => { if (m.type() === 'log') console.log(m.text()); });
page.on('pageerror', e => console.log('[pageerror]', e.message));
await page.goto('http://127.0.0.1:8795/scripts/bench/harness.html', { waitUntil: 'networkidle2', timeout: 180000 });
await page.waitForFunction(() => document.getElementById('out').textContent.includes('ГОТОВО') || document.getElementById('out').textContent.includes('ОШИБКА'), { timeout: 600000, polling: 1000 });
await browser.close(); server.close(); process.exit(0);
