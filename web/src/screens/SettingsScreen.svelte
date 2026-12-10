<script lang="ts">
  import { onMount } from 'svelte';
  import Icon from '../Icon.svelte';
  import { paletteList, palettePreview } from '../theme';
  import { modelCards, formatBytes, type ModelCard } from '../models/registry';

  export let theme: 'system' | 'light' | 'dark' = 'system';
  export let palette = 'metal';
  export let fastStart = false;
  export let onBack: () => void = () => {};
  export let onTheme: (value: 'system' | 'light' | 'dark') => void = () => {};
  export let onPalette: (id: string) => void = () => {};
  export let onModels: () => void = () => {};
  export let onFastStart: (value: boolean) => void = () => {};
  export let onCacheReset: () => void = () => {};
  export let onCheckUpdates: () => void = () => {};

  $: paletteName = paletteList.find((item) => item.id === palette)?.name ?? palette;
  let modelsSummary: { installed: number; total: number; bytes: number } | null = null;
  let showPalette = false;
  let showCacheReset = false;
  onMount(() => {
    void modelCards().then((cards: ModelCard[]) => {
      modelsSummary = {
        installed: cards.filter((card) => card.installed).length,
        total: cards.length,
        bytes: cards.reduce((sum, card) => sum + (card.installed && card.bytes ? card.bytes : 0), 0),
      };
    });
  });
  function pick(id: string) {
    onPalette(id);
    showPalette = false;
  }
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
  <div class="settings-card models-row-card">
    <button class="models-row" on:click={() => (showPalette = true)}>
      <span class="palette-preview models-row-icon" style:background={palettePreview(palette).bg}><span class="palette-accent" style:background={palettePreview(palette).accent}></span></span>
      <span class="models-row-text">
        <span class="models-row-title">Палитра</span>
        <span class="models-row-sub">{paletteName}</span>
      </span>
      <Icon name="expand_more" />
    </button>
  </div>
  <h2>Локальные модели</h2>
  <div class="settings-card models-row-card">
    <div class="models-row models-row-static">
      <span class="model-icon models-row-icon"><Icon name="bolt" /></span>
      <span class="models-row-text">
        <span class="models-row-title">Быстрый запуск моделей</span>
        <span class="models-row-sub models-row-sub-wrap">Подготавливать модели заранее и сохранять их в памяти. Ускоряет начало обработки, но увеличивает потребление оперативной памяти</span>
      </span>
      <button class="switch" role="switch" aria-checked={fastStart} aria-label="Быстрый запуск моделей" on:click={() => onFastStart(!fastStart)}><span class="switch-thumb"></span></button>
    </div>
  </div>
  <div class="settings-card models-row-card">
    <button class="models-row" on:click={onModels}>
      <span class="model-icon models-row-icon"><Icon name="memory" /></span>
      <span class="models-row-text">
        <span class="models-row-title">Модели</span>
        <span class="models-row-sub">{modelsSummary ? (modelsSummary.installed === modelsSummary.total ? 'Все модели установлены' : `${modelsSummary.installed} из ${modelsSummary.total} установлены`) + (modelsSummary.bytes ? ` · ${formatBytes(modelsSummary.bytes)}` : '') : 'Проверка состояния…'}</span>
      </span>
      <Icon name="expand_more" />
    </button>
  </div>
  <h2>О приложении</h2>
  <div class="settings-card models-row-card">
    <div class="models-row models-row-static">
      <span class="model-icon models-row-icon"><Icon name="info" /></span>
      <span class="models-row-text">
        <span class="models-row-title">Версия</span>
        <span class="models-row-sub">SpeechNotes {__APP_VERSION__} для веба</span>
      </span>
    </div>
  </div>
  <div class="settings-card models-row-card">
    <button class="models-row" on:click={onCheckUpdates}>
      <span class="model-icon models-row-icon"><Icon name="system_update" /></span>
      <span class="models-row-text">
        <span class="models-row-title">Проверить обновления</span>
        <span class="models-row-sub">Обновления находятся автоматически при запуске и возврате в приложение</span>
      </span>
    </button>
  </div>
  <h2>Хранилище</h2>
  <div class="settings-card models-row-card">
    <button class="models-row" on:click={() => (showCacheReset = true)}>
      <span class="model-icon models-row-icon models-row-danger"><Icon name="delete" /></span>
      <span class="models-row-text">
        <span class="models-row-title">Сбросить кэш</span>
        <span class="models-row-sub">Аварийный сброс, если что-то зависнет: очищает кэш и модели, заметки не трогает</span>
      </span>
    </button>
  </div>
</section>

{#if showPalette}
  <div class="dialog-scrim" role="presentation" on:click|self={() => (showPalette = false)}>
    <div class="dialog dialog-wide" role="dialog" aria-modal="true" aria-label="Палитра">
      <h2>Палитра</h2>
      <div class="palette-scroll">
        <div class="palette-grid" role="radiogroup" aria-label="Палитра">
          {#each paletteList as item (item.id)}
            <button role="radio" aria-checked={palette === item.id} class="palette-chip" class:palette-selected={palette === item.id} on:click={() => pick(item.id)}>
              <span class="palette-preview" style:background={palettePreview(item.id).bg}><span class="palette-accent" style:background={palettePreview(item.id).accent}></span></span>
              <span class="palette-name">{item.name}</span>
            </button>
          {/each}
        </div>
      </div>
      <div class="dialog-actions">
        <button on:click={() => (showPalette = false)}>Закрыть</button>
      </div>
    </div>
  </div>
{/if}

{#if showCacheReset}
  <div class="dialog-scrim" role="presentation" on:click|self={() => (showCacheReset = false)}>
    <div class="dialog" role="alertdialog" aria-modal="true" aria-label="Сбросить кэш?">
      <h2>Сбросить кэш?</h2>
      <p>Будут удалены кэш браузера и загруженные модели (распознавание речи, улучшение текста, распознавание текста). Заметки и их аудио останутся. После сброса приложение перезагрузится.</p>
      <div class="dialog-actions">
        <button on:click={() => (showCacheReset = false)}>Отмена</button>
        <button class="danger" on:click={() => { showCacheReset = false; onCacheReset(); }}>Сбросить</button>
      </div>
    </div>
  </div>
{/if}
