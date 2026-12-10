import { decodeFilePcm, type Word } from '../transcription';
import { diarizeFilePcm } from './runtime';
import { assignWords } from './core';
import { speakerMarkdown } from './format';
export async function diarizeRecording(blob: Blob, words: Word[], status: (text:string)=>void, signal?: AbortSignal): Promise<string|null> {
  const pcm = await decodeFilePcm(blob);
  // Refuse to align missing or inconsistent timestamps rather than guess.
  const timed = words.filter(w=>Number.isFinite(w.start)&&Number.isFinite(w.end)&&w.end!>w.start!);
  if (!timed.length || timed.some(w=>w.start!<0||w.end!>pcm.length/16000+0.25)) return null;
  const result = await diarizeFilePcm(pcm,status,signal);
  if (result.warning) throw new Error(result.warning);
  const labeled = assignWords(words,result.turns);
  return labeled.some(w=>w.speakerId!==null) ? speakerMarkdown(labeled) : null;
}
