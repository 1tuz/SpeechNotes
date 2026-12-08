import Dexie, { type Table } from 'dexie';
import type { Note } from './notes';
import type { AttachmentRef } from './attachments';
export class NotesDB extends Dexie {
  notes!: Table<Note, string>;
  attachments!: Table<{ id: string; data: Blob }, string>;
  models!: Table<{ id: string; ref: AttachmentRef }, string>;
  drafts!: Table<{ id: string; startedAt: number }, string>;
  constructor(name = 'SpeechNotesWeb') {
    super(name);
    this.version(1).stores({ notes: 'id, updatedAt, pinned' });
    this.version(2).stores({ notes: 'id, updatedAt, pinned', attachments: 'id' });
    this.version(3).stores({ notes: 'id, updatedAt, pinned', attachments: 'id', models: 'id' });
    this.version(4).stores({ notes: 'id, updatedAt, pinned', attachments: 'id', models: 'id', drafts: 'id, startedAt' });
  }
}
export const db = new NotesDB();
