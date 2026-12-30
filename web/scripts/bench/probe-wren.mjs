// From web/: npm run build && node scripts/bench/probe-wren.mjs
// Isolated browser profile, real UI and model, public download followed by offline checks.
import puppeteer from 'puppeteer-core';
import { createServer } from 'node:http';
import { readFile, mkdtemp, rm, mkdir } from 'node:fs/promises';
import { extname, resolve, sep } from 'node:path';
import assert from 'node:assert/strict';

// WREN_PREVIEW=1 exercises the deployed wizard and settings.
const preview = process.env.WREN_PREVIEW === '1';
const root = resolve(process.env.WREN_DIST || 'dist');
const base = process.env.WREN_BASE || '/';
const tmp = resolve('../native/wren/.cache/web');
await mkdir(tmp, {recursive:true});
const profile = await mkdtemp(tmp+'/zen-');
const mime = { '.html':'text/html', '.js':'application/javascript', '.css':'text/css',
  '.wasm':'application/wasm', '.png':'image/png', '.webmanifest':'application/manifest+json' };
let offline = false;
const server = createServer(async (req,res) => {
  if (offline) return res.destroy();
  try {
    const path = new URL(req.url,'http://localhost').pathname;
    if (!path.startsWith(base)) throw new Error('Bad base');
    const file = resolve(root, path===base ? 'index.html' : path.slice(base.length));
    if (!file.startsWith(root+sep)) throw new Error('Bad path');
    const data = await readFile(file);
    res.setHeader('content-type', mime[extname(file)] || 'application/octet-stream');
    res.end(data);
  } catch { res.writeHead(404); res.end(); }
});
await new Promise(r=>server.listen(0,'127.0.0.1',r));
let browser;
try {
  const url = preview ? 'https://1tuz.github.io/SpeechNotes/' : 'http://127.0.0.1:'+server.address().port+base;
  browser = await puppeteer.launch({browser:'firefox',protocol:'webdriver',
    executablePath:process.env.WREN_BROWSER || '/Applications/Zen.app/Contents/MacOS/zen',
    headless:true,userDataDir:profile,args:['-no-remote','-profile',profile]});
  const page = await browser.newPage();
  page.setDefaultTimeout(45000);
  page.on('pageerror', e=>console.error('pageerror',e.message.slice(0,200)));
  page.on('console', m=>{if(m.type()==='error')console.error(m.text().slice(0,200))});
  const panel = '.translate-panel';
  const click = async sel => (await page.waitForSelector(sel,{visible:true})).click();
  async function button(container, title) {
    await page.waitForFunction((container,title)=>[...document.querySelectorAll(container+' button')]
      .some(b=>b.innerText.trim()===title && !b.disabled),{},container,title);
    await page.evaluate((container,title)=>[...document.querySelectorAll(container+' button')]
      .find(b=>b.innerText.trim()===title && !b.disabled).click(),container,title);
  }
  async function openPanel(){
    await click('[aria-label="Действия с заметкой"]');
    await button('.editor-menu','Перевести');
    await page.waitForSelector(panel);
    await page.waitForFunction(()=>!document.querySelector('.translate-panel [role=status]'));
    const error=await page.evaluate(()=>document.querySelector('.translate-panel [role=alert]')?.innerText);
    if(error) throw Error(error);
  }
  async function translate(from,to,input){
    await page.evaluate((from,to,input)=>{
      const pane=document.querySelector('.translate-panel');
      const [a,b]=pane.querySelectorAll('select');
      for (const [el,v] of [[a,from],[b,to]]) {
        el.value=v; el.dispatchEvent(new Event('change',{bubbles:true}));
      }
      const ta=pane.querySelector('textarea');
      ta.value=input;ta.dispatchEvent(new Event('input',{bubbles:true}));
    },from,to,input);
    const start=performance.now();
    await button(panel,'Перевести');
    await page.waitForFunction(()=>document.querySelector('.translate-panel .result, .translate-panel [role=alert]') &&
      !document.querySelector('.translate-panel textarea:disabled'));
    const output=await page.$eval('.translate-panel .result, .translate-panel [role=alert]',e=>{
      if (e.role==='alert'||e.matches('[role=alert]')) throw Error(e.innerText);
      return e.innerText;
    });
    console.log(from,to,Math.round(performance.now()-start),output.slice(0,160));
    assert(output.length>1 && output!==input);
    return output;
  }
  let downloads = 0;
  page.on('request',req=>{ if (req.url().includes('SpeechNotes-Translate-INT8-v1.zip')) downloads++; });
  await page.goto(url);
  await page.waitForSelector('.welcome-dialog');
  assert.match(await page.$eval('.welcome-dialog',e=>e.innerText),/дополнительно, 300 МБ/);
  assert.equal(downloads,0);
  if (preview) {
    await button('.welcome-dialog','Выбрать модели');
    const card = '[data-model="translation"]';
    await page.waitForSelector(card);
    assert.match(await page.$eval(card,e=>e.innerText),/300 MB/);
    assert.equal(downloads,0);
    await button(card,'Скачать');
    await page.waitForFunction(()=>document.querySelector('[data-model=translation] .model-delete, .dictation-error'),{timeout:600000});
    assert.ok(await page.$(card+' .model-delete'),'translation download did not install');
    assert.equal(downloads,1);
    assert.ok(!await page.$('[data-model=speech] .model-delete'),'unexpected speech install');
    console.log('wizard opt-in, download and model status OK');
    await click(card+' .model-delete');
    await button('[role=alertdialog]','Удалить');
    await page.waitForFunction(()=>!document.querySelector('[data-model=translation] .model-delete'));
    await page.waitForSelector(card+' button.model-download');
    console.log('settings removal OK');
  } else {
    await button('.welcome-dialog','Позже');
    await click('.fab');
    await button('.create-menu','Написать');
    await openPanel();
    console.log('panel ready');
    const start=performance.now();
    await button(panel,'Скачать');
    await page.waitForFunction(()=>document.querySelector('.translate-panel [role=alert]') || document.querySelector('.translate-panel button.action')?.innerText.trim()==='Перевести',{timeout:600000});
    const error=await page.evaluate(()=>document.querySelector('.translate-panel [role=alert]')?.innerText);
    if(error) throw Error(error);
    console.log('installed ms',Math.round(performance.now()-start));
    const result=await translate('ru','en','Привет, как дела?');
    assert.match(result,/how are you/i);
    await button(panel,'Добавить в заметку');
    await page.waitForFunction(result=>document.querySelector('.ProseMirror')?.innerText.includes(result),{},result);
    await page.waitForFunction(()=>document.querySelector('.editor-label .saved')?.innerText.includes('Сохранено'));
    console.log('insert OK');
    await page.waitForFunction(()=>!!navigator.serviceWorker.controller);
    offline=true;
    await page.reload({waitUntil:'domcontentloaded'});
    await page.waitForSelector('.note-card');
    await click('.note-card');
    await openPanel();
    console.log('reopened offline');
    assert.ok(await page.$(panel+' button.action'),'Model is not available offline');
    assert.ok((await page.$eval(panel+' textarea',el=>el.value)).includes(result),'Inserted text was lost');
    const meeting=await translate('en','ru','Do not cancel the 3:15 meeting. Move it to Friday, May 12.');
    assert.match(meeting,/3:15/); assert.match(meeting,/12 мая/);
    const phrases=[
      ['uk','ru','Я не зможу прийти завтра, зателефонуйте мені після обіду.'],
      ['en','uk','The train leaves at half past six, not at seven.'],
      ['ru','uk','Пожалуйста, не выключайте свет до десяти вечера.'],
      ['uk','en','До відправлення залишилося п’ятнадцять хвилин.'],
      ['ru','en','Запиши, пожалуйста, что рейс SU 123 задержали на два часа.'],
      ['ru','en','Не отправляй счёт на 12 500 рублей, пока я не подтвержу оплату.'],
      ['ru','en','Мне нужен счёт на оплату, а не чек.'],
      ['en','ru','I didn’t say the delivery was free. I said the first return was free.'],
      ['en','ru','Could you spell your last name and repeat the apartment number?'],
      ['ru','en','Встречу перенесли с понедельника на среду.'],
    ];
    for (const row of phrases) await translate(...row);
    await button(panel,'Перевести');
    await button(panel,'Отменить');
    assert.match(await page.$eval(panel+' [role=status]',node=>node.innerText),/отменён/);
    assert.match(await translate('ru','en','Привет, как дела?'),/how are you/i);
    console.log('cancel and restart OK');
    page.once('dialog',dialog=>dialog.accept());
    await button(panel,'Удалить модель');
    await page.waitForFunction(()=>document.querySelector('.translate-panel button.action')?.innerText.trim()==='Скачать');
    await button(panel,'Закрыть');
    await openPanel();
    assert.equal(await page.$eval(panel+' button.action',el=>el.innerText.trim()),'Скачать');
    console.log('removed OK');
  }
} finally {
  await browser?.close();
  server.close();
  await rm(profile,{recursive:true,force:true});
}
