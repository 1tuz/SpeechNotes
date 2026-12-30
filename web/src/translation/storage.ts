import { Unzip, UnzipInflate } from 'fflate';
import index from './wren-index.json';

const database = 'speechnotes-wren';
const store = 'assets';
const sizes: Record<string, number> = {
  'model.bin': index.source.size,
  'shared_vocabulary.json': 3224596,
  'merges.bin': 4183248,
  'config.json': 292,
};
const hashes: Record<string, string> = index.sha256;

function openDatabase(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(database, 1);
    request.onupgradeneeded = () => request.result.createObjectStore(store);
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
    request.onblocked = () => reject(new Error('Wren database is blocked'));
  });
}

async function transaction<T>(mode: IDBTransactionMode, action: (store: IDBObjectStore) => T): Promise<T> {
  const db = await openDatabase();
  try {
    return await new Promise<T>((resolve, reject) => {
      const tx = db.transaction(store, mode);
      let result: T;
      try {
        result = action(tx.objectStore(store));
      } catch (error) {
        tx.abort();
        reject(error);
        return;
      }
      tx.oncomplete = () => resolve(result);
      tx.onabort = () => reject(tx.error ?? new Error('Wren database transaction aborted'));
      tx.onerror = () => reject(tx.error ?? new Error('Wren database transaction failed'));
    });
  } finally {
    db.close();
  }
}

function validName(name: string): boolean {
  return Object.hasOwn(sizes, name);
}

async function digest(blob: Blob): Promise<string> {
  const hash = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer());
  return Array.from(new Uint8Array(hash), byte => byte.toString(16).padStart(2, '0')).join('');
}

export async function installed(): Promise<boolean> {
  const requests = await transaction('readonly', objectStore => ({
    marker: objectStore.get('manifest'),
    assets: Object.keys(sizes).map(name => objectStore.get(name)),
  }));
  return requests.marker.result === JSON.stringify(hashes) && requests.assets.every((request, i) =>
    request.result instanceof Blob && request.result.size === sizes[Object.keys(sizes)[i]]);
}

export async function readAsset(name: string): Promise<Blob> {
  if (!validName(name)) throw new Error(`Unknown Wren asset: ${name}`);
  const request = await transaction('readonly', objectStore => objectStore.get(name));
  if (!(request.result instanceof Blob) || request.result.size !== sizes[name]) {
    throw new Error(`Wren asset is not installed: ${name}`);
  }
  return request.result;
}

export async function remove(): Promise<void> {
  await transaction('readwrite', objectStore => { objectStore.clear(); });
}

export async function install(file: Response, progress?: (percent: number) => void): Promise<void> {
  // Check decompressed assets individually. ZIP timestamps and compression may vary.
  const input = file.body;
  const length = Number(file.headers.get('content-length'));
  if (!input || length > 360_000_000) {
    throw new Error('Invalid Wren ZIP archive');
  }

  const assets = new Map<string, Blob>();
  const seen = new Set<string>();
  const completed: Array<{ name: string; blob: Blob }> = [];
  let entries = 0;
  const unzip = new Unzip(entry => {
    if (++entries > 16) throw new Error('Too many Wren ZIP entries');
    if (!entry.name.startsWith('wren/')) throw new Error('Unexpected ZIP entry');
    const name = entry.name.slice(5);
    if (!validName(name)) return;
    if (seen.has(name) || entry.originalSize !== sizes[name]) throw new Error(`Invalid ZIP entry: ${name}`);
    seen.add(name);
    let total = 0;
    let chunks: Uint8Array<ArrayBuffer>[] = [];
    entry.ondata = (error, data, final) => {
      if (error) throw error;
      total += data.length;
      if (total > sizes[name]) throw new Error(`Wren asset too large: ${name}`);
      chunks.push(data as Uint8Array<ArrayBuffer>);
      if (final) {
        if (total !== sizes[name]) throw new Error(`Invalid Wren asset size: ${name}`);
        completed.push({ name, blob: new Blob(chunks) });
        chunks = [];
      }
    };
    entry.start();
  });
  unzip.register(UnzipInflate);
  const reader = input.getReader();
  let received = 0, last = -1;
  try {
    for (;;) {
      const { value, done } = await reader.read();
      received += value?.length ?? 0;
      if (received > 360_000_000) throw new Error('Archive too large');
      const percent = length ? Math.min(99, Math.floor(received * 100 / length)) : 0;
      if (percent !== last) { last = percent; progress?.(percent); }
      unzip.push(value ?? new Uint8Array(), done);
      while (completed.length) {
        const { name, blob } = completed.shift()!;
        if (await digest(blob) !== hashes[name]) throw new Error(`Invalid Wren asset hash: ${name}`);
        assets.set(name, blob);
      }
      if (done) break;
    }
  } finally {
    await reader.cancel();
    reader.releaseLock();
  }
  if (assets.size !== Object.keys(sizes).length) throw new Error('Wren ZIP is missing assets');
  await transaction('readwrite', objectStore => {
    objectStore.clear();
    for (const [name, blob] of assets) objectStore.put(blob, name);
    objectStore.put(JSON.stringify(hashes), 'manifest');
  });
}
