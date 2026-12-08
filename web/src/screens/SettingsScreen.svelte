<script lang="ts">
  import Icon from '../Icon.svelte';

  export let theme: 'system' | 'light' | 'dark' = 'system';
  export let onBack: () => void = () => {};
  export let onTheme: (value: 'system' | 'light' | 'dark') => void = () => {};
</script>

<header class="editor-top">
  <button class="icon" aria-label="Назад" on:click={onBack}><Icon name="arrow_back" /></button>
  <span class="settings-title">Настройки</span>
</header>
<section class="settings-content" aria-label="Настройки приложения">
  <h2>Оформление</h2>
  <div class="settings-card">
    <p class="settings-description">Тема приложения</p>
    <div class="segmented" role="radiogroup" aria-label="Тема приложения">
      {#each [['system', 'Система'], ['light', 'Светлая'], ['dark', 'Тёмная']] as [value, label]}
        <button role="radio" aria-checked={theme === value} class="segment" class:segment-selected={theme === value} on:click={() => onTheme(value as 'system' | 'light' | 'dark')}>{label}</button>
      {/each}
    </div>
  </div>
</section>
