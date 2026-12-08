<script lang="ts">
  import icons from './icons.json';
  export let name: keyof typeof icons;
</script>
<svg viewBox="0 0 24 24" width="24" height="24" aria-hidden="true" focusable="false">{#each icons[name] as path}<path d={path} fill="currentColor" fill-rule="evenodd" />{/each}</svg>
