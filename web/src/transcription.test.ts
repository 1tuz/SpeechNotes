import { describe, expect, it } from 'vitest';
import { transcriptWords } from './transcription';
describe('speech transcript', () => {
  it('joins punctuation and preserves spaces between words', () => {
    expect(transcriptWords([{ text: 'Привет' }, { text: ',', join: true }, { text: 'мир' }, { text: '!', join: true }])).toBe('Привет, мир!');
  });
  it('preserves paragraph breaks without adding leading spaces', () => {
    expect(transcriptWords([{ text: 'Первое' }, { text: '\n' }, { text: 'Второе' }])).toBe('Первое\nВторое');
  });
});

describe('language detection', () => {
  it('only accepts a supported language above the confidence threshold', async () => {
    const { selectLanguage } = await import('./transcription');
    expect(selectLanguage(['ru', 'en', 'fr'], [0.1, 0.88, 0.02])).toBe('en');
    expect(selectLanguage(['ru', 'en', 'fr'], [0.5, 0.3, 0.2])).toBe(null);
    expect(selectLanguage(['ru', 'en', 'fr'], [0.02, 0.03, 0.95])).toBe(null);
  });
});
