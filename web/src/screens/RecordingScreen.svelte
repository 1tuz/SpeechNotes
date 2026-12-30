<script lang="ts">
  import { tick } from 'svelte';
  import Icon from '../Icon.svelte';
  import DiarizationToggle from '../diarization/DiarizationToggle.svelte';
  import AudioWaveform from '../components/AudioWaveform.svelte';
  import { languageName } from '../speech/dictation';
  import type { WaveformMeter } from '../speech/waveform';

  interface Props {
    diarization?: boolean;
    diarizationStatus?: string;
    onDiarization?: (value: boolean) => void;
    onSkipDiarization?: () => void;
    seconds?: number;
    paused?: boolean;
    finishing?: boolean;
    cancelling?: boolean;
    starting?: boolean;
    language?: string | null;
    committedText?: string;
    partialText?: string;
    error?: string;
    meter: WaveformMeter;
    onCancel?: () => void;
    onPause?: () => void;
    onSave?: () => void;
    onCopy?: () => void;
  }

  let {
    diarization = false,
    diarizationStatus = '',
    onDiarization = () => {},
    onSkipDiarization = () => {},
    seconds = 0,
    paused = false,
    finishing = false,
    cancelling = false,
    starting = false,
    language = null,
    committedText = '',
    partialText = '',
    error = '',
    meter,
    onCancel = () => {},
    onPause = () => {},
    onSave = () => {},
    onCopy = () => {}
  }: Props = $props();

  let transcriptBody = $state<HTMLDivElement>();

  const clock = (total: number) => {
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = Math.floor(total % 60);
    return h ? `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}` : `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  };
  function copyTranscript() {
    const text = [committedText, partialText].filter(Boolean).join(' ');
    if (!text) return;
    navigator.clipboard.writeText(text).then(() => onCopy(), () => {});
  }
  async function autoScroll() {
    await tick();
    if (transcriptBody && !transcriptBody.dataset.holdScroll) transcriptBody.scrollTop = transcriptBody.scrollHeight;
  }
  function holdScroll() {
    if (!transcriptBody) return;
    const nearBottom = transcriptBody.scrollHeight - transcriptBody.scrollTop - transcriptBody.clientHeight < 48;
    transcriptBody.dataset.holdScroll = nearBottom ? '' : 'hold';
  }
  let statusLabel = $derived(starting ? 'Подключение источника…' : cancelling ? 'Отмена…' : finishing ? (diarizationStatus || 'Сохранение…') : paused ? 'Пауза' : 'Идёт запись');
  let langLine = $derived(language || committedText ? languageName(language) : paused ? languageName(null) : 'Ожидание речи');
  let clockLabel = $derived(clock(seconds));
  // Пропуск доступен только пока идёт диаризация после остановки (заметка уже сохранена).
  let diarizationRunning = $derived(finishing && diarizationStatus.startsWith('Разделение спикеров'));
  $effect(() => {
    committedText; partialText;
    void autoScroll();
  });
</script>

<header class="editor-top">
  <button class="icon" aria-label="Отменить запись" disabled={finishing || cancelling || starting} onclick={onCancel}><Icon name="arrow_back" /></button>
  <span class="screen-title">Диктовка</span>
</header>
<div class="dictation">
  <div class="dictation-monitor">
  <div class={["status-pill", { paused, finishing }]}>
    <span class="dot"></span>{statusLabel}
    {#if diarizationRunning}<button class="diarization-skip" onclick={onSkipDiarization}>Пропустить</button>{/if}
  </div>
  <div class="clock">{clockLabel}</div>
  <div class="language-line">
    <Icon name="translate" />
    <span>{langLine}</span>
  </div>
  <div class="wave-holder">
    <AudioWaveform {meter} active={!paused && !finishing && !cancelling} />
  </div>
  </div>
  <div class="dictation-space"></div>
  <section class="transcript-window" aria-label="Транскрипция">
    <div class="transcript-header">
      <span>Транскрипция</span>
      <DiarizationToggle enabled={diarization} disabled={finishing || cancelling || starting} onToggle={onDiarization} />
      <button class="icon" aria-label="Скопировать текст" disabled={!committedText && !partialText} onclick={copyTranscript}><Icon name="content_copy" /></button>
    </div>
    <div class="transcript-body" bind:this={transcriptBody} onscroll={holdScroll}>
      {#if cancelling}
        <p class="transcript-empty">Запись отменяется…</p>
      {:else if paused}
        <h3>Запись на паузе</h3>
        <p>Продолжите, чтобы надиктовать ещё</p>
      {:else if !committedText && !partialText}
        <h3>Начните говорить…</h3>
        <p>Текст появится автоматически</p>
      {:else}
        <p class="transcript-text">{committedText}{#if partialText}&nbsp;<span class="partial">{partialText}</span>{/if}</p>
      {/if}
    </div>
  </section>
  {#if error}
    <p class="dictation-error"><Icon name="error_outline" />{error}</p>
  {/if}
  <div class="record-controls">
    <button class="round-control" disabled={finishing || cancelling || starting} onclick={onCancel}><Icon name="close" /><span>Отмена</span></button>
    <button class="record-button" disabled={finishing || cancelling || starting} onclick={onSave}><Icon name="stop" /><span>{finishing ? 'Сохранение…' : 'Сохранить'}</span></button>
    <button class="round-control" disabled={finishing || cancelling || starting} onclick={onPause}><Icon name={paused ? 'play_arrow' : 'pause'} /><span>{paused ? 'Продолжить' : 'Пауза'}</span></button>
  </div>
</div>
