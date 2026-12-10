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

describe('file language policy', () => {
  it('restricts the pass to one confidently detected language in auto mode', async () => {
    const { fileLangsFor } = await import('./transcription');
    expect(fileLangsFor('ru', 'auto')).toBe('ru');
    expect(fileLangsFor('uk', 'auto')).toBe('uk');
  });
  it('falls back to all languages without detection or in multilingual mode', async () => {
    const { fileLangsFor } = await import('./transcription');
    expect(fileLangsFor(null, 'auto')).toBe('ru,en,uk');
    expect(fileLangsFor('ru', 'multilingual')).toBe('ru,en,uk');
    expect(fileLangsFor(null, 'multilingual')).toBe('ru,en,uk');
  });
});

describe('lid window consensus', () => {
  it('accepts identical confident votes from all windows', async () => {
    const { lidAgrees } = await import('./transcription');
    expect(lidAgrees(['ru'])).toBe(true);
    expect(lidAgrees(['ru', 'ru', 'ru'])).toBe(true);
  });
  it('rejects disagreement, empty votes and undecided windows', async () => {
    const { lidAgrees } = await import('./transcription');
    expect(lidAgrees(['ru', 'ru', 'en'])).toBe(false);
    expect(lidAgrees(['ru', null])).toBe(false);
    expect(lidAgrees([null, 'ru'])).toBe(false);
    expect(lidAgrees([])).toBe(false);
  });
});

describe('file progress status', () => {
  it('shows percent without estimate until progress is steady', async () => {
    const { fileProgressStatus } = await import('./transcription');
    expect(fileProgressStatus(0.42, 3000, false)).toBe('Распознавание аудио: 42%');
    expect(fileProgressStatus(0, 3000, true)).toBe('Распознавание аудио: 0%');
    expect(fileProgressStatus(1, 3000, true)).toBe('Распознавание аудио: 100%');
  });
  it('estimates remaining time in seconds and minutes once steady', async () => {
    const { fileProgressStatus } = await import('./transcription');
    // Половина за 30 с → осталось ≈30 с.
    expect(fileProgressStatus(0.5, 30_000, true)).toBe('Распознавание аудио: 50% · осталось ≈30 с');
    // Четверть за 60 с → осталось ≈3 мин.
    expect(fileProgressStatus(0.25, 60_000, true)).toBe('Распознавание аудио: 25% · осталось ≈3:00');
  });
});

describe('transcription cancellation', () => {
  it('marks the abort error so the UI can show it without a failure toast', async () => {
    const { abortError } = await import('./transcription');
    const error = abortError();
    expect(error.name).toBe('AbortError');
    expect(error.message).toBe('Распознавание отменено.');
  });
  it('aborts a queued recognition through the signal', async () => {
    const { transcribeFile } = await import('./transcription');
    const controller = new AbortController();
    const job = transcribeFile(new Blob([]), () => {}, { signal: controller.signal });
    controller.abort();
    await expect(job).rejects.toMatchObject({ name: 'AbortError' });
  });
});
