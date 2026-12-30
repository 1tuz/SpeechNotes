const RANK_MASK = (1 << 20) - 1;

export function languageTag(lang: string): number {
  switch (lang) {
    case 'en': return 256016;
    case 'ru': return 256052;
    case 'uk': return 256065;
    default: throw new Error('Unsupported Wren language');
  }
}

export class WrenTokenizer {
  private readonly ids = new Map<string, number>();
  private readonly ranks: DataView;

  private readonly vocab: string[];
  constructor(vocab: string[], merges: ArrayBuffer) {
    this.vocab = vocab;
    if (!merges.byteLength || merges.byteLength % 8 || merges.byteLength > 8 * 1024 * 1024) {
      throw new Error('Invalid BPE table size');
    }
    vocab.forEach((token, id) => this.ids.set(token, id));
    this.ranks = new DataView(merges);
  }

  private rank(left: number, right: number): number {
    const pair = left * (1 << 20) + right;
    let lo = 0;
    let hi = this.ranks.byteLength / 8;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      const offset = mid * 8;
      const key = this.ranks.getUint32(offset + 4, true) * 4096
        + (this.ranks.getUint32(offset, true) >>> 20);
      if (key < pair) lo = mid + 1;
      else hi = mid;
    }
    if (lo === this.ranks.byteLength / 8) return RANK_MASK;
    const offset = lo * 8;
    const word = this.ranks.getUint32(offset, true);
    const key = this.ranks.getUint32(offset + 4, true) * 4096 + (word >>> 20);
    return key === pair ? word & RANK_MASK : RANK_MASK;
  }

  encode(text: string): number[] {
    text = text.replace(/[’‘‚]/g, "'").replace(/[“”„]/g, '"')
      .replace(/–/g, '-').replace(/ /g, '▁');
    const ids: number[] = [];
    const encoder = new TextEncoder();
    for (const char of text) {
      const id = this.ids.get(char);
      if (id !== undefined) ids.push(id);
      else for (const byte of encoder.encode(char)) {
        const token = `<0x${byte.toString(16).toUpperCase().padStart(2, '0')}>`;
        const byteId = this.ids.get(token);
        if (byteId === undefined) throw new Error(`Missing byte token ${token}`);
        ids.push(byteId);
      }
    }
    const priorities: number[] = [];
    for (let i = 0; i + 1 < ids.length; i++) priorities.push(this.rank(ids[i], ids[i + 1]));
    while (priorities.length) {
      let best = 0;
      for (let i = 1; i < priorities.length; i++) {
        if (priorities[i] < priorities[best]) best = i;
      }
      if (priorities[best] === RANK_MASK) break;
      const merged = this.ids.get(this.vocab[ids[best]] + this.vocab[ids[best + 1]]);
      if (merged === undefined) throw new Error('Missing merged BPE token');
      ids.splice(best, 2, merged);
      priorities.splice(best, 1);
      if (best > 0) priorities[best - 1] = this.rank(ids[best - 1], ids[best]);
      if (best < priorities.length) priorities[best] = this.rank(ids[best], ids[best + 1]);
    }
    return ids;
  }

  decode(ids: number[]): string {
    const encoder = new TextEncoder();
    const bytes: number[] = [];
    for (const id of ids) {
      const token = this.vocab[id];
      if (token === undefined) throw new Error(`Invalid token id ${id}`);
      if (token === '<eos>' || /^<unused(?:114|150|163)>$/.test(token)) continue;
      const byte = /^<0x([0-9A-F]{2})>$/.exec(token);
      if (byte) bytes.push(parseInt(byte[1], 16));
      else for (const value of encoder.encode(token)) bytes.push(value);
    }
    return new TextDecoder().decode(new Uint8Array(bytes)).replace(/▁/g, ' ')
      .replace(/([«“《]) /g, '$1').replace(/ ([»”》])/g, '$1');
  }
}
