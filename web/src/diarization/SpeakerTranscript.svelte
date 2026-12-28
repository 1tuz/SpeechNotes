<script lang="ts">
  import type { SpeakerWord } from './core';
  import { transcriptWords } from '../transcription';
  interface Props {
    words?: SpeakerWord[];
  }

  let { words = [] }: Props = $props();
  function blocks(input: SpeakerWord[]) {
    const groups: {speakerId:number|null; words:SpeakerWord[]}[] = [];
    for (const word of input) {
      const last = groups[groups.length-1];
      if (last && last.speakerId === word.speakerId) last.words.push(word);
      else groups.push({speakerId:word.speakerId,words:[word]});
    }
    return groups;
  }
  let groups = $derived(blocks(words));
</script>
<div class="speaker-transcript">
  {#each groups as group}
    <div class="turn">
      {#if group.speakerId !== null}<div class="speaker"><span class="dot" style:background={`hsl(${(group.speakerId * 137.508) % 360} 48% 49%)`}></span>Спикер {group.speakerId}</div>{/if}
      <div class="words">{transcriptWords(group.words)}</div>
    </div>
  {/each}
</div>
<style>
  .speaker-transcript { display:grid; gap:8px; }
  .speaker { display:flex; align-items:center; gap:6px; font-size:.75rem; opacity:.8; }
  .dot { width:8px; height:8px; border-radius:50%; flex:none; }
  .words { white-space:pre-wrap; overflow-wrap:anywhere; }
</style>
