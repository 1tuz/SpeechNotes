<script lang="ts">
  import { onMount } from 'svelte';
  import Icon from '../Icon.svelte';
  import icons from '../icons.json';
  import { modelCards, downloadModel, deleteModel, formatBytes, type ModelCard } from '../models/registry';

  type IconName = keyof typeof icons;

  export let onBack: () => void = () => {};

  let cards: ModelCard[] = [];
  let busy: ModelCard['id'] | null = null;
  let busyStatus = '';
  let menu: ModelCard['id'] | null = null;
  let confirmDelete: ModelCard | null = null;
  let error = '';

  async function refresh() {
    try { cards = await modelCards(); }
    catch { error = 'Не удалось проверить состояние моделей.'; }
  }
  onMount(() => { void refresh(); });

  async function download(card: ModelCard) {
    if (busy) return;
    busy = card.id;
    busyStatus = 'Подготовка…';
    try {
      await downloadModel(card.id, (text) => (busyStatus = text));
      await refresh();
    } catch {
      error = 'Не удалось скачать модель: проверьте подключение и повторите попытку.';
    } finally { busy = null; busyStatus = ''; }
  }
  async function remove(card: ModelCard) {
    confirmDelete = null;
    menu = null;
    await deleteModel(card.id);
    await refresh();
  }
  const installedCount = () => cards.filter((card) => card.installed).length;
  const totalBytes = () => cards.reduce((sum, card) => sum + (card.installed && card.bytes ? card.bytes : 0), 0);
  // Ожидаемые размеры загрузки, когда модель ещё не скачивалась.
  const expectedBytes = (card: ModelCard): number | null =>
    card.bytes !== null ? null : card.id === 'ai' ? 288_000_000 : card.id === 'ocr' ? 6_300_000 : 145_000_000;
</script>

<header class="editor-top">
  <button class="icon" aria-label="Назад" on:click={onBack}><Icon name="arrow_back" /></button>
  <span class="settings-title">Локальные модели</span>
</header>
<section class="settings-content" aria-label="Локальные модели">
  {#if installedCount() > 0}
    <div class="settings-card models-summary">
      <p class="settings-description">Занято на устройстве · {formatBytes(totalBytes())}</p>
      <div class="models-chart">
        {#each cards.filter((card) => card.installed && card.bytes) as card (card.id)}
          <div class="models-chart-segment" style:background={`var(--models-${card.id})`} style:flex={String(card.bytes as number)}></div>
        {/each}
      </div>
      <div class="models-legend">
        {#each cards.filter((card) => card.installed && card.bytes) as card (card.id)}
          <span class="models-legend-item"><i style:background={`var(--models-${card.id})`}></i>{card.title}</span>
        {/each}
      </div>
    </div>
  {/if}
  {#each cards as card (card.id)}
    <div class="settings-card model-card">
      <div class="model-card-head">
        <span class="model-icon" style:background={`color-mix(in srgb, var(--models-${card.id}) 14%, transparent)`}><Icon name={card.icon as IconName} /></span>
        <div class="model-card-title">
          <span class="model-title">{card.title}</span>
          <span class="model-category">{card.category}</span>
        </div>
        {#if card.installed}
          <div class="model-menu">
            <button class="icon" aria-label="Меню модели" on:click={() => (menu = menu === card.id ? null : card.id)}><Icon name="more_vert" /></button>
            {#if menu === card.id}
              <div class="popup">
                <button class="danger" on:click={() => (confirmDelete = card)}><Icon name="delete" /><span>Удалить</span></button>
              </div>
            {/if}
          </div>
        {:else}
          <button class="ai-apply model-download" disabled={busy !== null} on:click={() => download(card)}>Скачать</button>
        {/if}
      </div>
      <div class="model-status">
        {#if busy === card.id}
          <span class="model-status-text">{busyStatus}</span>
        {:else if card.installed}
          <Icon name="check_circle" /><span>Установлено{card.bytes ? ` · ${formatBytes(card.bytes)}` : ''}</span>
        {:else}
          <span class="model-status-text">Не установлено{expectedBytes(card) ? ` · ${formatBytes(expectedBytes(card))} для загрузки` : ''}</span>
        {/if}
      </div>
    </div>
  {/each}
  {#if error}<p class="dictation-error">{error}</p>{/if}
</section>

{#if confirmDelete}
  <div class="dialog-scrim" role="presentation">
    <div class="dialog" role="alertdialog" aria-modal="true" aria-label={confirmDelete.title}>
      <h2>Удалить «{confirmDelete.title}»?</h2>
      <p>{confirmDelete.warning}</p>
      <div class="dialog-actions">
        <button on:click={() => (confirmDelete = null)}>Отмена</button>
        <button class="danger" on:click={() => remove(confirmDelete as ModelCard)}>Удалить</button>
      </div>
    </div>
  </div>
{/if}
