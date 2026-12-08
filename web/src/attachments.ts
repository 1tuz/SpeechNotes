import { db, type NotesDB } from './db';
export interface AttachmentRef { id: string; storage: 'opfs' | 'indexeddb'; type: string; name: string }
export class AttachmentStore {
  constructor(private db: NotesDB, private getRoot: (() => Promise<FileSystemDirectoryHandle>) | undefined) {}
  async put(data: Blob, name = ''): Promise<AttachmentRef> {
    const id = crypto.randomUUID();
    let root: FileSystemDirectoryHandle | undefined;
    try { root = this.getRoot ? await this.getRoot() : undefined; }
    catch (error) { if (!(error instanceof DOMException) || !['SecurityError', 'NotSupportedError'].includes(error.name)) throw error; }
    if (root) {
      const dir = await root.getDirectoryHandle('attachments', { create: true });
      const file = await dir.getFileHandle(id, { create: true });
      try { const writer = await file.createWritable(); await writer.write(data); await writer.close(); }
      catch (error) { await dir.removeEntry(id).catch(() => {}); throw error; }
      return { id, storage: 'opfs', type: data.type, name };
    }
    await this.db.attachments.put({ id, data });
    return { id, storage: 'indexeddb', type: data.type, name };
  }
  async get(ref: AttachmentRef): Promise<Blob> {
    if (ref.storage === 'indexeddb') {
      const row = await this.db.attachments.get(ref.id);
      if (!row) throw new Error('Attachment not found');
      return row.data;
    }
    if (!this.getRoot) throw new Error('OPFS unavailable');
    const dir = await (await this.getRoot()).getDirectoryHandle('attachments');
    const file = await (await dir.getFileHandle(ref.id)).getFile();
    return file.slice(0, file.size, ref.type);
  }
  async remove(ref: AttachmentRef): Promise<void> {
    if (ref.storage === 'indexeddb') { await this.db.attachments.delete(ref.id); return; }
    if (!this.getRoot) throw new Error('OPFS unavailable');
    const dir = await (await this.getRoot()).getDirectoryHandle('attachments');
    await dir.removeEntry(ref.id);
  }
}
export const attachments = new AttachmentStore(
  // The method is bound because some browser implementations require the receiver.
  // IndexedDB is the compatibility path when OPFS itself is unavailable.
  db,
  typeof navigator !== 'undefined' && navigator.storage?.getDirectory ? () => navigator.storage.getDirectory() : undefined,
);
