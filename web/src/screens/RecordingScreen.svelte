<script lang="ts">
  import Icon from '../Icon.svelte';

  export let seconds = 0;
  export let paused = false;
  export let finishing = false;
  export let onCancel: () => void = () => {};
  export let onPause: () => void = () => {};
  export let onSave: () => void = () => {};

  const clock = (total: number) => {
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = total % 60;
    return h ? `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}` : `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  };
  const status = () => finishing ? 'Сохранение…' : paused ? 'Пауза' : 'Идёт запись';
</script>

<header class="editor-top">
  <button class="icon" aria-label="Отменить запись" on:click={onCancel}><Icon name="arrow_back" /></button>
  <span class="screen-title">Диктовка</span>
</header>
<div class="dictation">
  <div class="status-pill" class:paused><span class="dot"></span>{status()}</div>
  <div class="clock">{clock(seconds)}</div>
  <div class="dictation-space"></div>
  <div class="record-controls">
    <button class="round-control" disabled={finishing} on:click={onCancel}><Icon name="close" /><span>Отмена</span></button>
    <button class="record-button" disabled={finishing} on:click={onSave}><Icon name="stop" /><span>{finishing ? 'Сохранение…' : 'Сохранить'}</span></button>
    <button class="round-control" disabled={finishing} on:click={onPause}><Icon name={paused ? 'play_arrow' : 'pause'} /><span>{paused ? 'Продолжить' : 'Пауза'}</span></button>
  </div>
</div>
