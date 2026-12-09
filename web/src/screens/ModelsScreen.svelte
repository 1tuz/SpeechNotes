<script lang="ts">
  import { onMount } from 'svelte';
  import Icon from '../Icon.svelte';
  import icons from '../icons.json';
  import { modelCards, downloadModel, deleteModel, formatBytes, type ModelCard } from '../models/registry';

  type IconName = keyof typeof icons;

  export let onBack: () => void = () => {};
  export let onBusyChange: (delta: number) => void = () => {};

  let cards: ModelCard[] = [];
  let busy: ModelCard['id'] | null = null;
  let busyStatus = '';
  let failed: ModelCard['id'] | null = null;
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
    onBusyChange(1);
    failed = null;
    error = '';
    busyStatus = 'Подготовка…';
    try {
      await downloadModel(card.id, (text) => (busyStatus = text));
      await refresh();
      // Установка считается успешной только после подтверждения фактического
      // наличия всех файлов (иначе после скачивания мог оставаться статус «Не установлено»).
      if (!cards.some((item) => item.id === card.id && item.installed)) throw new Error('incomplete model');
    } catch {
      failed = card.id;
      await refresh();
      error = 'Не удалось скачать модель: проверьте подключение и повторите попытку.';
    } finally { busy = null; busyStatus = ''; onBusyChange(-1); }
  }
  async function remove(card: ModelCard) {
    if (busy) return;
    confirmDelete = null;
    busy = card.id;
    onBusyChange(1);
    busyStatus = 'Удаление…';
    error = '';
    try { await deleteModel(card.id); await refresh(); }
    catch { error = 'Не удалось удалить модель.'; }
    finally { busy = null; busyStatus = ''; onBusyChange(-1); }
  }
  $: installedCount = cards.filter((card) => card.installed).length;
  $: totalBytes = cards.reduce((sum, card) => sum + (card.installed && card.bytes ? card.bytes : 0), 0);
  // Размер загрузки и размер установленной модели — не взаимозаменяемы: хранится
  // распакованное. Приближение помечается «≈», при отсутствии метаданных — ничего.
  const downloadLabel = (card: ModelCard): string =>
    card.downloadBytes === null ? '' : ` · ${card.downloadApprox ? '≈ ' : ''}${formatBytes(card.downloadBytes)}`;
</script>

<header class="editor-top">
  <button class="icon" aria-label="Назад" on:click={onBack}><Icon name="arrow_back" /></button>
  <span class="settings-title">Локальные модели</span>
</header>
<section class="settings-content" aria-label="Локальные модели">
  {#if installedCount > 0}
    <div class="settings-card models-summary">
      <p class="settings-description">Занято на устройстве · {formatBytes(totalBytes)}</p>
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
        {#if busy === card.id}
          <span class="model-busy-indicator" aria-hidden="true"></span>
        {:else if failed === card.id}
          <button class="ai-apply model-download" disabled={busy !== null} on:click={() => download(card)}>Повторить</button>
        {:else if card.installed}
          <button class="icon model-delete" disabled={busy !== null} aria-label="Удалить {card.title}" title="Удалить модель" on:click={() => (confirmDelete = card)}><Icon name="delete" /></button>
        {:else}
          <button class="ai-apply model-download" disabled={busy !== null} on:click={() => download(card)}>Скачать</button>
        {/if}
      </div>
      <div class="model-status">
        {#if busy === card.id}
          <span class="model-status-text">{busyStatus}</span>
        {:else if failed === card.id}
          <span class="model-status-text model-status-error">Ошибка загрузки</span>
        {:else if card.installed}
          <Icon name="check_circle" /><span>Установлено{card.bytes ? ` · ${formatBytes(card.bytes)}` : ''}</span>
        {:else}
          <span class="model-status-text">Не установлено{downloadLabel(card)}</span>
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
