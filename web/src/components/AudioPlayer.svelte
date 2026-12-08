<script lang="ts">
  import { onDestroy, onMount } from 'svelte';
  import Icon from '../Icon.svelte';

  export let src: string;
  export let name = 'Аудиозапись';
  export let onError: (message: string) => void = () => {};

  let audio: HTMLAudioElement;
  let canvas: HTMLCanvasElement;
  let playing = false;
  let ready = false;
  let duration = 0;
  let position = 0;
  let peaks: number[] = [];
  let seeking = false;
  let resizeObserver: ResizeObserver | undefined;

  const clock = (total: number) => {
    if (!Number.isFinite(total)) return '--:--';
    const m = Math.floor(total / 60);
    const s = Math.floor(total % 60);
    return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  };

  onMount(() => { void loadWave(); resizeObserver = new ResizeObserver(() => drawWave()); resizeObserver.observe(canvas); });
  onDestroy(() => { resizeObserver?.disconnect(); });
  $: src, void loadWave();
  $: position, duration, drawWave();

  async function loadWave() {
    ready = false;
    peaks = [];
    duration = 0;
    position = 0;
    playing = false;
    if (!src || !canvas) return;
    try {
      const response = await fetch(src);
      const buffer = await response.arrayBuffer();
      const context = new AudioContext();
      try {
        const decoded = await context.decodeAudioData(buffer);
        const channel = decoded.getChannelData(0);
        duration = decoded.duration;
        peaks = computePeaks(channel);
        ready = true;
        drawWave();
      } finally { void context.close(); }
    } catch {
      // Декодирование недоступно — плеер работает без волны.
      ready = true;
    }
  }
  function computePeaks(channel: Float32Array): number[] {
    const bars = 96;
    const size = Math.max(1, Math.floor(channel.length / bars));
    const result: number[] = [];
    for (let i = 0; i < bars; i++) {
      let peak = 0;
      const start = i * size;
      const end = Math.min(start + size, channel.length);
      for (let j = start; j < end; j += 4) peak = Math.max(peak, Math.abs(channel[j]));
      result.push(peak);
    }
    const max = Math.max(...result, 0.01);
    return result.map((value) => Math.max(value / max, 0.04));
  }
  function drawWave() {
    if (!canvas || !peaks.length) return;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const width = canvas.clientWidth;
    const height = canvas.clientHeight;
    if (!width) return;
    canvas.width = Math.round(width * dpr);
    canvas.height = Math.round(height * dpr);
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, height);
    const progress = duration > 0 ? position / duration : 0;
    const barWidth = 3;
    const pitch = width / peaks.length;
    const cy = height / 2;
    const played = getComputedStyle(canvas).getPropertyValue('--wave-played').trim() || '#365f75';
    const rest = getComputedStyle(canvas).getPropertyValue('--wave-rest').trim() || '#9aa6ad';
    peaks.forEach((peak, index) => {
      const half = Math.max((peak * (height - 8)) / 2, 1.5);
      ctx.fillStyle = index / peaks.length <= progress ? played : rest;
      ctx.beginPath();
      ctx.roundRect(index * pitch + (pitch - barWidth) / 2, cy - half, barWidth, half * 2, barWidth / 2);
      ctx.fill();
    });
  }
  function seek(event: PointerEvent) {
    if (!canvas || !duration) return;
    const rect = canvas.getBoundingClientRect();
    const fraction = Math.min(Math.max((event.clientX - rect.left) / rect.width, 0), 1);
    audio.currentTime = fraction * duration;
    position = audio.currentTime;
    void audio.play().catch(() => {});
  }
  function toggle() {
    if (!audio) return;
    if (playing) audio.pause();
    else void audio.play().catch(() => onError('Не удалось воспроизвести аудио.'));
  }
</script>

<div class="player">
  <div class="wave-holder" role="slider" aria-label="Перемотка записи" aria-valuemin={0} aria-valuemax={Math.round(duration)} aria-valuenow={Math.round(position)} tabindex="0"
       on:pointerdown={(e) => { seeking = true; (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId); seek(e); }}
       on:pointermove={(e) => { if (seeking) seek(e); }}
       on:pointerup={() => (seeking = false)}
       on:pointerleave={() => (seeking = false)}
       on:keydown={(e) => {
         if (!audio || !duration) return;
         if (e.key === 'ArrowLeft') audio.currentTime = Math.max(0, audio.currentTime - 5);
         if (e.key === 'ArrowRight') audio.currentTime = Math.min(duration, audio.currentTime + 5);
         if (e.key === ' ' || e.key === 'Enter') { e.preventDefault(); toggle(); }
       }}>
    <canvas bind:this={canvas}></canvas>
  </div>
  <div class="player-controls">
    <button class="icon play" aria-label={playing ? 'Пауза' : 'Воспроизвести'} disabled={!ready || !duration} on:click={toggle}><Icon name={playing ? 'pause' : 'play_arrow'} /></button>
    <span class="player-time">{clock(position)} / {clock(duration)}</span>
    <span class="player-flex"></span>
    <a class="icon" aria-label="Скачать аудио" title="Скачать аудио" href={src} download={name}><Icon name="download" /></a>
  </div>
  <audio bind:this={audio} src={src} preload="metadata"
         on:play={() => (playing = true)}
         on:pause={() => (playing = false)}
         on:ended={() => (playing = false)}
         on:loadedmetadata={() => { if (Number.isFinite(audio.duration)) duration = audio.duration; }}
         on:timeupdate={() => { if (!seeking) position = audio.currentTime; }}
         on:error={() => onError('Не удалось открыть аудио.')}></audio>
</div>
