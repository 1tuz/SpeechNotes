<script lang="ts">
  import { onDestroy } from 'svelte';
  import { BAR_MAX_WIDTH, BAR_MIN_HEIGHT, BAR_MIN_WIDTH, BAR_PITCH, MAX_BARS, barShape, type WaveformMeter } from '../speech/waveform';

  interface Props {
    meter: WaveformMeter;
    active?: boolean;
    height?: number;
  }

  let { meter, active = true, height = 64 }: Props = $props();

  let canvas = $state<HTMLCanvasElement>();
  let frame: number | undefined;
  let lastFrameMillis = 0;
  let wasActive = false;
  const followers = new Float32Array(MAX_BARS);

  function draw() {
    if (!canvas) { frame = undefined; return; }
    const width = canvas.clientWidth;
    if (!width) { frame = active ? requestAnimationFrame(draw) : undefined; return; }
    const now = performance.now();
    const dt = lastFrameMillis === 0 ? 0 : Math.min(Math.max((now - lastFrameMillis) / 1000, 0), 0.1);
    lastFrameMillis = now;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const canvasHeight = height;
    if (canvas.width !== Math.round(width * dpr) || canvas.height !== Math.round(canvasHeight * dpr)) {
      canvas.width = Math.round(width * dpr);
      canvas.height = Math.round(canvasHeight * dpr);
    }
    const ctx = canvas.getContext('2d');
    if (!ctx) { frame = undefined; return; }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, width, canvasHeight);
    ctx.fillStyle = getComputedStyle(canvas).color;
    const barCount = Math.min(Math.max(Math.floor(width / BAR_PITCH), 8), MAX_BARS);
    const startX = (width - (barCount - 1) * BAR_PITCH) / 2;
    const cy = canvasHeight / 2;
    const minHalf = BAR_MIN_HEIGHT / 2;
    const target = meter.level;
    for (let index = 0; index < barCount; index++) {
      const t = barCount > 1 ? index / (barCount - 1) : 0.5;
      const edge = Math.abs(t - 0.5) * 2;
      const tau = target > followers[index] ? 0.02 + (0.05 - 0.02) * edge : 0.06 + (0.18 - 0.06) * edge;
      const step = dt === 0 ? 0 : 1 - Math.exp(-dt / tau);
      followers[index] += (target - followers[index]) * step;
      const share = Math.min(Math.max(followers[index] * barShape(t, index), 0), 1);
      const half = minHalf + share * (cy - minHalf);
      const barWidth = BAR_MIN_WIDTH + (BAR_MAX_WIDTH - BAR_MIN_WIDTH) * share;
      ctx.beginPath();
      ctx.roundRect(startX + index * BAR_PITCH - barWidth / 2, cy - half, barWidth, half * 2, barWidth / 2);
      ctx.fill();
    }
    // Волна замирает, когда active=false: цикл останавливается на текущем кадре.
    frame = active ? requestAnimationFrame(draw) : undefined;
  }

  function syncLoop() {
    if (!canvas) return;
    if (active && frame === undefined) {
      if (wasActive === false) lastFrameMillis = 0; // свежий dt после паузы, без скачка
      wasActive = true;
      frame = requestAnimationFrame(draw);
    } else if (!active) {
      wasActive = false;
    }
  }
  $effect(() => { syncLoop(); });
  onDestroy(() => { if (frame) cancelAnimationFrame(frame); frame = undefined; });
</script>

<canvas bind:this={canvas} style="height:{height}px; width:100%; display:block;" class="waveform" aria-label="Уровень входящего звука"></canvas>

<style>
  .waveform { color: var(--recording) }
</style>
