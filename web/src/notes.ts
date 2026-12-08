import type { AttachmentRef } from './attachments';
export interface Note { id: string; title: string; text: string; updatedAt: number; pinned: boolean; audio?: Blob; attachment?: AttachmentRef }
export function sortedNotes(notes: Note[]): Note[] { return [...notes].sort((a,b) => Number(b.pinned)-Number(a.pinned) || b.updatedAt-a.updatedAt); }
// Веб хранит markdown, а превью и заголовки должны показывать чистый текст без разметки.
// Структура строк сохраняется; маркеры списков — глифы Android (●, ☐, ☑).
export function previewText(markdown: string): string {
  return markdown
    .replace(/```[\s\S]*?(```|$)/g, ' ')
    .replace(/`([^`]*)`/g, '$1')
    .replace(/!\[([^\]]*)\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g, '$1')
    .replace(/\[([^\]]*)\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g, '$1')
    .replace(/^[ \t]{0,3}#{1,6}[ \t]+/gm, '')
    .replace(/^[ \t]*>[ \t]?/gm, '')
    .replace(/^[ \t]*[-*+][ \t]+\[[xX]\][ \t]*/gm, '☑ ')
    .replace(/^[ \t]*[-*+][ \t]+\[[ ]\][ \t]*/gm, '☐ ')
    .replace(/^[ \t]*[-*+][ \t]+/gm, '● ')
    .replace(/\*\*([^*]+)\*\*/g, '$1')
    .replace(/__([^_]+)__/g, '$1')
    .replace(/\*([^*]+)\*/g, '$1')
    .replace(/_([^_]+)_/g, '$1')
    .replace(/~~([^~]+)~~/g, '$1')
    .replace(/[ \t]+$/gm, '')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
}
export function notePreview(title: string, text: string): string { const content = previewText(text); return content.startsWith(title) && title ? content.slice(title.length).trim() : content; }
export function generatedTitle(text: string, limit = 60): string { const line = previewText(text).split('\n')[0] || ''; if (line.length <= limit) return line; const cut = line.slice(0, limit).replace(/\s+\S*$/, '').trim(); return (cut || line.slice(0,limit)) + '…'; }
export function wrapSelection(text: string, start: number, end: number, before: string, after: string) {
  return { text: text.slice(0, start) + before + text.slice(start, end) + after + text.slice(end), start: start + before.length, end: end + before.length };
}
