import 'fake-indexeddb/auto';
import { afterEach, describe, expect, it } from 'vitest';
import { NotesDB } from './db';
import { AttachmentStore } from './attachments';

const databases: NotesDB[] = [];
afterEach(async () => { await Promise.all(databases.splice(0).map(db => db.delete())); });
describe('attachment storage', () => {
  it('falls back to IndexedDB when the browser denies OPFS access', async () => {
    const db = new NotesDB(`attachments-${crypto.randomUUID()}`); databases.push(db);
    const store = new AttachmentStore(db, async () => { throw new DOMException('unavailable', 'SecurityError'); });
    const ref = await store.put(new Blob(['image'], {type: 'image/png'}));
    expect(ref.storage).toBe('indexeddb');
    expect(await (await store.get(ref)).text()).toBe('image');
  });
  it('stores, reads and deletes a binary attachment when OPFS is unavailable', async () => {
    const db = new NotesDB(`attachments-${crypto.randomUUID()}`); databases.push(db);
    const store = new AttachmentStore(db, undefined);
    const data = new Blob(['actual recording'], { type: 'audio/webm' });
    const ref = await store.put(data);
    expect(ref.storage).toBe('indexeddb');
    expect(await (await store.get(ref)).text()).toBe('actual recording');
    await store.remove(ref);
    await expect(store.get(ref)).rejects.toThrow();
  });
});
