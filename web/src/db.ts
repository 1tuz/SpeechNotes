import Dexie, { type Table } from 'dexie';
import type { Note } from './notes';
import type { AttachmentRef } from './attachments';
export class NotesDB extends Dexie {
  notes!: Table<Note, string>;
  attachments!: Table<{ id: string; data: Blob }, string>;
  models!: Table<{ id: string; ref: AttachmentRef }, string>;
  constructor(name = 'SpeechNotesWeb') {
    super(name);
    this.version(1).stores({ notes: 'id, updatedAt, pinned' });
    this.version(2).stores({ notes: 'id, updatedAt, pinned', attachments: 'id' });
    this.version(3).stores({ notes: 'id, updatedAt, pinned', attachments: 'id', models: 'id' });
  }
}
export const db = new NotesDB();
