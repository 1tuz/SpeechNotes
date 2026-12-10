import { transcriptWords } from '../transcription';
import type { SpeakerWord } from './core';
export function speakerMarkdown(words: SpeakerWord[]): string {
  if (!words.some(w => w.speakerId !== null)) return transcriptWords(words);
  const groups: {id:number|null; words:SpeakerWord[]}[] = [];
  for (const word of words) {
    const last = groups[groups.length-1];
    if (last && last.id===word.speakerId) last.words.push(word);
    else groups.push({id:word.speakerId,words:[word]});
  }
  return groups.map(g => (g.id===null ? '' : `**Спикер ${g.id}**\n\n`) + transcriptWords(g.words)).join('\n\n');
}
