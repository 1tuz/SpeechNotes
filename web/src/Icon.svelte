<script lang="ts">
  import icons from './icons.json';
  export let name: keyof typeof icons;
</script>
<svg viewBox={name === 'auto_awesome' ? '0 0 24 24' : '0 -960 960 960'} width="24" height="24" aria-hidden="true" focusable="false">{#each icons[name] as path}<path d={path} fill="currentColor" />{/each}</svg>
