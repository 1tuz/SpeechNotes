<script lang="ts">
  interface Props {
    enabled?: boolean;
    disabled?: boolean;
    onToggle?: (value: boolean) => void;
  }

  let { enabled = false, disabled = false, onToggle = () => {} }: Props = $props();
</script>
<button type="button" class={["diarization-toggle", { enabled }]} {disabled} aria-label="Разделение спикеров" aria-pressed={enabled} title={enabled ? 'Разделение спикеров включено' : 'Разделение спикеров выключено. При первом запуске загрузятся модели (около 24 МБ)'} onclick={() => onToggle(!enabled)}>
  <svg viewBox="0 0 24 24" width="20" height="20" aria-hidden="true"><path fill="currentColor" d="M16 11c1.66 0 3-1.34 3-3s-1.34-3-3-3-3 1.34-3 3 1.34 3 3 3ZM8 11c1.66 0 3-1.34 3-3S9.66 5 8 5 5 6.34 5 8s1.34 3 3 3Zm0 2c-2.33 0-7 1.17-7 3.5V19h14v-2.5C15 14.17 10.33 13 8 13Zm8 0c-.29 0-.62.02-.97.05 1.16.84 1.97 1.97 1.97 3.45V19h6v-2.5c0-2.33-4.67-3.5-7-3.5Z"/></svg>
  <span>Спикеры</span>
</button>
<style>
  .diarization-toggle { display:inline-flex; align-items:center; gap:6px; min-height:40px; padding:0 12px; border-radius:20px; border:1px solid var(--outline); background:transparent; color:var(--text); font:inherit; font-size:0.875rem; cursor:pointer; }
  .diarization-toggle.enabled { background:var(--selected); color:var(--on-selected); border-color:transparent; }
  .diarization-toggle:disabled { opacity:.45; cursor:default; }
  .diarization-toggle:focus-visible { outline:2px solid var(--primary); outline-offset:2px; }
</style>
