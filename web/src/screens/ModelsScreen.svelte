<script lang="ts">
  import { onMount } from 'svelte';
  import { termsUrl } from '../translation/package';
  import Icon from '../Icon.svelte';
  import icons from '../icons.json';
  import { modelCards, downloadModel, deleteModel, formatBytes, type ModelCard } from '../models/registry';

  type IconName = keyof typeof icons;

  interface Props {
    onBack?: () => void;
    onBusyChange?: (delta: number) => void;
  }

  let { onBack = () => {}, onBusyChange = () => {} }: Props = $props();

  let cards: ModelCard[] = $state([]);
  // Состояние по каждой карточке отдельно: разные модели могут качаться параллельно.
  let downloading: Set<ModelCard['id']> = $state(new Set());
  let deleting: Set<ModelCard['id']> = $state(new Set());
  let statuses: Partial<Record<ModelCard['id'], { label: string; percent: number | null }>> = $state({});
  let failed: ModelCard['id'] | null = $state(null);
  let confirmDelete: ModelCard | null = $state(null);
  let error = $state('');

  async function refresh() {
    try { cards = await modelCards(); }
    catch { error = 'Не удалось проверить состояние моделей.'; }
  }
  onMount(() => { void refresh(); });

  function setStatus(id: ModelCard['id'], status: { label: string; percent: number | null }) {
    statuses = { ...statuses, [id]: status };
  }

  async function download(card: ModelCard) {
    if (downloading.has(card.id) || deleting.has(card.id)) return;
    downloading = new Set(downloading).add(card.id);
    onBusyChange(1);
    failed = null;
    error = '';
    setStatus(card.id, { label: 'Подготовка…', percent: null });
    try {
      await downloadModel(card.id, (status) => setStatus(card.id, status));
      // Установка считается успешной только после подтверждения фактического
      // наличия всех файлов (иначе после скачивания мог оставаться статус «Не установлено»).
      setStatus(card.id, { label: 'Проверка файлов…', percent: null });
      await refresh();
      if (!cards.some((item) => item.id === card.id && item.installed)) throw new Error('incomplete model');
    } catch {
      failed = card.id;
      await refresh();
      error = card.id === 'translation'
        ? 'Не удалось установить перевод. Проверьте подключение и свободное место.'
        : 'Не удалось скачать модель: проверьте подключение и повторите попытку.';
    } finally {
      const next = new Set(downloading);
      next.delete(card.id);
      downloading = next;
      onBusyChange(-1);
    }
  }
  async function remove(card: ModelCard) {
    if (busy(card.id)) return;
    confirmDelete = null;
    deleting = new Set(deleting).add(card.id);
    onBusyChange(1);
    error = '';
    try { await deleteModel(card.id); await refresh(); }
    catch { error = 'Не удалось удалить модель.'; }
    finally {
      const next = new Set(deleting);
      next.delete(card.id);
      deleting = next;
      onBusyChange(-1);
    }
  }
  function busy(id: ModelCard['id']): boolean {
    return downloading.has(id) || deleting.has(id);
  }
  let installedCount = $derived(cards.filter((card) => card.installed).length);
  let totalBytes = $derived(cards.reduce((sum, card) => sum + (card.installed && card.bytes ? card.bytes : 0), 0));
  // Размер загрузки и размер установленной модели — не взаимозаменяемы: хранится
  // распакованное. Приближение помечается «≈», при отсутствии метаданных — ничего.
  const downloadLabel = (card: ModelCard): string =>
    card.downloadBytes === null ? '' : ` · ${card.downloadApprox ? '≈ ' : ''}${formatBytes(card.downloadBytes)}`;
</script>

<header class="editor-top">
  <button class="icon" aria-label="Назад" onclick={onBack}><Icon name="arrow_back" /></button>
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
    <div class="settings-card model-card" data-model={card.id}>
      <div class="model-card-head">
        <span class="model-icon" style:background={`color-mix(in srgb, var(--models-${card.id}) 14%, transparent)`}><Icon name={card.icon as IconName} /></span>
        <div class="model-card-title">
          <span class="model-title">{card.title}</span>
          <span class="model-category">{card.category}</span>
        </div>
        {#if failed === card.id}
          <button class="ai-apply model-download" disabled={deleting.has(card.id)} onclick={() => download(card)}>Повторить</button>
        {:else if card.installed && !downloading.has(card.id)}
          <button class="icon model-delete" disabled={deleting.has(card.id)} aria-label="Удалить {card.title}" title="Удалить модель" onclick={() => (confirmDelete = card)}><Icon name="delete" /></button>
        {:else if !downloading.has(card.id)}
          <button class="ai-apply model-download" disabled={deleting.has(card.id)} onclick={() => download(card)}>Скачать</button>
        {/if}
      </div>
      {#if card.id === 'translation' && !card.installed && !busy(card.id)}
        <div class="package-actions">
          Для личного некоммерческого тестирования.
          <a href={termsUrl} target="_blank" rel="noreferrer">Условия Wren и Gemma (§ 3.2)</a>
        </div>
      {/if}
      <div class="model-status">
        {#if downloading.has(card.id)}
          <div class="model-download-state" role="status" aria-label="Скачивание {card.title}">
            <span class="model-status-text">{statuses[card.id]?.label ?? 'Скачивание…'}</span>
            {#if statuses[card.id]?.percent === undefined || statuses[card.id]?.percent === null}
              <div class="model-progress"><div class="model-progress-indeterminate"></div></div>
            {:else}
              <div class="model-progress"><div class="model-progress-fill" style:width="{statuses[card.id]?.percent}%"></div></div>
            {/if}
          </div>
        {:else if deleting.has(card.id)}
          <span class="model-busy-indicator" aria-hidden="true"></span>
          <span class="model-status-text">Удаление…</span>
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
        <button onclick={() => (confirmDelete = null)}>Отмена</button>
        <button class="danger" onclick={() => remove(confirmDelete as ModelCard)}>Удалить</button>
      </div>
    </div>
  </div>
{/if}

<style>
  .package-actions { display: flex; flex-wrap: wrap; gap: 6px 16px; color: var(--muted); font-size: 13px; }
  .package-actions a { cursor: pointer; color: var(--primary); padding: 8px 0; font-weight: 500; }
</style>
