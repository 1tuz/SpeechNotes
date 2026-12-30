import { describe, expect, it } from 'vitest';
import { languageTag, WrenTokenizer } from './tokenizer';

function table(entries: [number, number, number][]): ArrayBuffer {
  const data = new ArrayBuffer(entries.length * 8);
  const view = new DataView(data);
  entries.sort((a, b) => a[0] - b[0] || a[1] - b[1]);
  entries.forEach(([left, right, rank], i) => {
    const word = (BigInt(left) << 40n) | (BigInt(right) << 20n) | BigInt(rank);
    view.setBigUint64(i * 8, word, true);
  });
  return data;
}

describe('Wren tokenizer', () => {
  const vocab = ['a', 'b', 'c', 'ab', 'bc', 'abc', '▁', '<0xF0>', '<0x9F>', '<0x90>', '<0x88>', '«', '»', '<eos>'];
  const tokenizer = new WrenTokenizer(vocab, table([[0, 1, 0], [1, 2, 1], [3, 2, 2]]));

  it('merges by rank and falls back to UTF-8 bytes', () => {
    expect(tokenizer.encode('abc 🐈')).toEqual([5, 6, 7, 8, 9, 10]);
    expect(tokenizer.decode([5, 6, 7, 8, 9, 10, 13])).toBe('abc 🐈');
  });

  it('normalizes quotation spacing and validates language', () => {
    expect(tokenizer.decode([11, 6, 0, 6, 12])).toBe('«a»');
    expect(languageTag('ru')).toBe(256052);
    expect(languageTag('en')).toBe(256016);
    expect(languageTag('uk')).toBe(256065);
    expect(() => languageTag('fr')).toThrow();
  });
});
