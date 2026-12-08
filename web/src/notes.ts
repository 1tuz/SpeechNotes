import type { AttachmentRef } from './attachments';
export interface Note { id: string; title: string; text: string; updatedAt: number; pinned: boolean; audio?: Blob; attachment?: AttachmentRef }
export function sortedNotes(notes: Note[]): Note[] { return [...notes].sort((a,b) => Number(b.pinned)-Number(a.pinned) || b.updatedAt-a.updatedAt); }
export function notePreview(title: string, text: string): string { const content = text.trim(); return content.startsWith(title) && title ? content.slice(title.length).trim() : content; }
export function generatedTitle(text: string, limit = 60): string { const line = text.trim().split('\n')[0] || ''; if (line.length <= limit) return line; const cut = line.slice(0, limit).replace(/\s+\S*$/, '').trim(); return (cut || line.slice(0,limit)) + '…'; }
export function wrapSelection(text: string, start: number, end: number, before: string, after: string) {
  return { text: text.slice(0, start) + before + text.slice(start, end) + after + text.slice(end), start: start + before.length, end: end + before.length };
}
