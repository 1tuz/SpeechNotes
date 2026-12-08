import { describe, expect, it } from 'vitest';
import { sortedNotes, notePreview, generatedTitle, previewText } from './notes';

describe('notes', () => {
  it('places pinned notes first and sorts each group by newest', () => {
    const notes = [{id:'a', title:'a', text:'', updatedAt:3, pinned:false}, {id:'b', title:'b', text:'', updatedAt:1, pinned:true}, {id:'c', title:'c', text:'', updatedAt:2, pinned:true}];
    expect(sortedNotes(notes).map(n => n.id)).toEqual(['c', 'b', 'a']);
  });
  it('does not repeat an automatically generated title in the preview', () => {
    expect(notePreview('Первая строка', 'Первая строка\nВторая строка')).toBe('Вторая строка');
  });
  it('does not cut a generated title in the middle of a word', () => {
    expect(generatedTitle('Один два три четыре', 11)).toBe('Один два…');
  });
});

describe('previewText', () => {
  it('strips heading markers and converts list markers to glyphs', () => {
    expect(previewText('## Купить молоко\n\n* [x] Купить хлеб\n- обычный пункт\n2. нумерованный')).toBe('Купить молоко\n\n☑ Купить хлеб\n● обычный пункт\n2. нумерованный');
  });
  it('strips inline styles, quotes and links', () => {
    expect(previewText('# Заголовок\n\n> Цитата с **жирным** и *курсивом*\n[Ссылка](https://example.com)')).toBe('Заголовок\n\nЦитата с жирным и курсивом\nСсылка');
  });
  it('keeps cyrillic words intact when stripping markers', () => {
    expect(previewText('- [ ] Позвонить маме')).toBe('☐ Позвонить маме');
  });
});

describe('markdown editing', () => {
  it('wraps selected text and keeps it selected', async () => {
    const { wrapSelection } = await import('./notes');
    expect(wrapSelection('до текст после', 3, 8, '**', '**')).toEqual({ text: 'до **текст** после', start: 5, end: 10 });
  });
});
