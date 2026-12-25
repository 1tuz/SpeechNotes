// Single serialized TinyLID worker for imported files. Live dictation is unchanged.
// tinylid живёт в wasm-модуле tinyasr (tinylid.h — часть библиотеки): воркер
// инстанцирует тот же файл, что и движок распознавания, отдельного tinylid.wasm нет.
import { fetchAsrWasm } from './asrWasm';
let worker: Worker | undefined;
let languages: string[] = [];
let queue: Promise<void> = Promise.resolve();
let idle: ReturnType<typeof setTimeout> | undefined;
let keepWarm = false, busy = false, serial = 0, generation = 0;
let rejectCurrent: ((error: Error) => void) | undefined;
function cancelIdle() { if (idle !== undefined) clearTimeout(idle); idle = undefined; }
export function resetFileLid() {
  generation++; cancelIdle(); worker?.terminate(); worker = undefined; languages = [];
  rejectCurrent?.(new Error('TinyLID stopped'));
}
function scheduleIdle() { cancelIdle(); if (!keepWarm && !busy && worker) idle = setTimeout(resetFileLid, 60_000); }
export function setFileLidKeepWarm(on: boolean) { keepWarm = on; scheduleIdle(); }
export function releaseIdleFileLid() { if (!keepWarm && !busy) resetFileLid(); }
function enqueue<T>(job: () => Promise<T>): Promise<T> {
  const result = queue.then(async () => { busy = true; cancelIdle(); try { return await job(); } finally { busy = false; scheduleIdle(); } });
  queue = result.then(()=>{},()=>{}); return result;
}
function request<T>(w: Worker, message: object, transfer: Transferable[], accept: (data:any) => T | undefined, signal?: AbortSignal): Promise<T> {
  return new Promise((resolve,reject) => {
    let done = false;
    const finish = (error?: Error, value?: T) => {
      if (done) return; done = true; clearTimeout(timer); signal?.removeEventListener('abort',abort);
      rejectCurrent = undefined; w.onmessage = null;
      if (error) { if (worker === w) resetFileLid(); reject(error); }
      else { w.onerror = () => { if(worker === w) resetFileLid(); }; w.onmessageerror = () => { if(worker === w) resetFileLid(); }; resolve(value!); }
    };
    const abort = () => finish(new DOMException('Aborted','AbortError'));
    const timer = setTimeout(()=>finish(new Error('TinyLID timeout')),30_000);
    rejectCurrent = e => finish(e);
    w.onerror = e => finish(new Error(e.message || 'TinyLID failed'));
    w.onmessageerror = () => finish(new Error('TinyLID message error'));
    w.onmessage = ({data}) => { try { const result = accept(data); if (result !== undefined) finish(undefined,result); } catch (e) { finish(new Error(String(e))); } };
    signal?.addEventListener('abort',abort,{once:true});
    if (signal?.aborted) { abort(); return; }
    try { w.postMessage(message,transfer); } catch (e) { finish(new Error(String(e))); }
  });
}
async function ready(load: () => Promise<ArrayBuffer>, signal?: AbortSignal): Promise<Worker> {
  signal?.throwIfAborted();
  if (worker) return worker;
  const version = generation;
  const [model, wasm] = await Promise.all([load(), fetchAsrWasm()]);
  signal?.throwIfAborted();
  if (version !== generation) throw new Error('TinyLID stopped');
  const w = new Worker(new URL('./tinylid.worker.js',import.meta.url),{type:'module'}); worker = w;
  languages = await request<string[]>(w,{type:'init',model,wasm},[model,wasm], d=>d.type==='ready' ? d.langs : undefined,signal);
  return w;
}
export function warmFileLid(load: () => Promise<ArrayBuffer>) { return enqueue(async ()=>{ await ready(load); }); }
export function fileLidVotes(pcm: Float32Array, load: () => Promise<ArrayBuffer>, select: (langs:string[], scores:ArrayLike<number>)=>string|null, signal?: AbortSignal): Promise<string|null> {
  return enqueue(async () => {
    if (pcm.length < 32000) return null;
    const w = await ready(load,signal);
    const width = Math.min(160000,Math.max(32000,Math.floor(pcm.length/3)));
    const starts = pcm.length >= width*3 ? [0,Math.floor((pcm.length-width)/2),pcm.length-width] : pcm.length >= width*2 ? [0,pcm.length-width] : [0];
    let first: string|null = null;
    for (let i=0;i<starts.length;i++) {
      const x=pcm.slice(starts[i],starts[i]+width), id=++serial;
      const scores=await request<ArrayLike<number>|null>(w,{type:'predict',id,x},[x.buffer],d=>d.type==='probs'&&d.id===id ? d.probs : undefined,signal);
      const vote=scores?select(languages,scores):null;
      if (!vote || (i>0 && vote!==first)) return null;
      first=vote;
    }
    return first;
  });
}
