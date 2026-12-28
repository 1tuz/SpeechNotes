<script lang="ts">
  import icons from './icons.json';
  interface Props {
    name: keyof typeof icons;
  }

  let { name }: Props = $props();
  // Иконки из набора Material Symbols (24px-сетка, их догружает scripts/fetch-icons.mjs)
  // живут в координатах 0..24; остальной набор — старая 960-сетка Material Icons.
  const SYMBOLS_24 = new Set(['auto_awesome', 'dark_mode', 'error_outline', 'group', 'light_mode', 'push_pin']);
</script>
<svg viewBox={SYMBOLS_24.has(name) ? '0 0 24 24' : '0 -960 960 960'} width="24" height="24" aria-hidden="true" focusable="false">{#each icons[name] as path}<path d={path} fill="currentColor" />{/each}</svg>
