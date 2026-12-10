import { describe, it, expect } from 'vitest';
import { assignWords, cluster, diarize, FRAMES, powerset, soloAudio, WINDOW } from './core';
const v = (i: number) => Float32Array.from({length:192}, (_,k) => Number(k === i));
const scores = (label: number) => Float32Array.from({length:FRAMES*7}, (_,i) => Number(i%7 === label));
describe('diarization primitives', () => {
  it('decodes all seven powerset classes', () => expect([0,1,2,3,4,5,6].map(i => powerset(scores(i))[0])).toEqual([0,1,2,4,3,5,6]));
  it('never embeds overlap', () => expect(soloAudio(new Float32Array(WINDOW), 0, powerset(scores(4)), 0).length).toBe(0));
  it('merges the same voice across windows, not distinct local voices', () => expect(cluster([{window:0,vector:v(0)},{window:0,vector:v(0)},{window:1,vector:v(0)},{window:2,vector:v(1)}])).toEqual([1,2,1,3]));
  it('keeps silence empty', async () => expect(await diarize(new Float32Array(WINDOW), async () => scores(0), async () => {throw Error('must not embed silence');})).toEqual([]));
  it('merges one voice over multiple windows', async () => expect(await diarize(new Float32Array(WINDOW*2), async () => scores(1), async () => v(0))).toEqual([{start:0,end:20,speakerId:1}]));
  it('keeps ambiguous words and never invents text', () => {
    const words = [{text:'Hello',start:0,end:1},{text:'world',start:1,end:2},{text:'!',join:true,start:2,end:2}];
    const output = assignWords(words,[{start:0,end:2,speakerId:1},{start:1,end:2,speakerId:2}]);
    expect(output.map(w=>w.speakerId)).toEqual([1,null,null]);
    expect(output.map(w=>w.text)).toEqual(words.map(w=>w.text));
  });
});
