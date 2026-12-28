<script lang="ts">
  import { diffWords } from 'diff';
  import Icon from '../Icon.svelte';
  import icons from '../icons.json';
  import { aiRuntime, type AiProgress } from '../ai/aiRuntime';
  import { AI_OPERATIONS, type AiOperationId } from '../ai/operations';

  type IconName = keyof typeof icons;

  interface Props {
    text: string;
    onApplyText?: (markdown: string) => void;
    onApplyTitle?: (title: string) => void;
    onError?: (message: string) => void;
    // Генерация блокирует применение обновления приложения.
    onBusyChange?: (delta: number) => void;
  }

  let {
    text,
    onApplyText = () => {},
    onApplyTitle = () => {},
    onError = () => {},
    onBusyChange = () => {}
  }: Props = $props();

  type Phase = 'idle' | 'running' | 'result';
  let phase = $state<Phase>('idle');
  let operation: AiOperationId = $state('PROOFREAD');
  let source = $state('');
  let result = $state('');
  let unchangedChunks = $state(0);
  let progress: AiProgress | null = $state(null);
  let cancelling = $state(false);
  let menuOpen = $state(false);
  let tab: 'original' | 'changes' | 'result' = $state('original');

  type DiffPart = { kind: 'added' | 'removed' | 'same'; value: string };

  function buildParts(original: string, changed: string): DiffPart[] {
    if (!original || !changed || original === changed) return [];
    const raw = diffWords(original, changed);
    const collapsed: DiffPart[] = [];
    for (const part of raw) {
      const kind = part.added ? 'added' : part.removed ? 'removed' : 'same';
      const previous = collapsed[collapsed.length - 1];
      if (previous && previous.kind === kind) previous.value += part.value;
      else collapsed.push({ kind, value: part.value });
    }
    // Длинные неизменные фрагменты схлопываем, как в DiffText Android (> 420 символов).
    return collapsed.map((part) =>
      part.kind === 'same' && part.value.length > 420
        ? { kind: part.kind, value: `${part.value.slice(0, 120)} … ${part.value.slice(-120)}` }
        : part,
    );
  }

  async function run(id: AiOperationId) {
    if (!text.trim()) { onError('В заметке нет текста для обработки'); return; }
    operation = id;
    phase = 'running';
    progress = null;
    cancelling = false;
    source = text;
    result = '';
    tab = 'original';
    onBusyChange(1);
    try {
      const outcome = await aiRuntime.process(id, source, (update) => (progress = update));
      result = outcome.result;
      unchangedChunks = outcome.unchangedChunks;
      phase = 'result';
      tab = id === 'TITLE' ? 'result' : 'changes';
    } catch (reason) {
      const message = reason instanceof Error ? reason.message : String(reason);
      if (message === 'cancelled') return;
      phase = 'idle';
      onError(message.includes('Не удалось загрузить') || message.includes('модель')
        ? 'Не удалось загрузить модель. Проверьте подключение и повторите.'
        : message);
    } finally {
      onBusyChange(-1);
      progress = null;
    }
  }
  function cancelRun() {
    if (cancelling) return;
    cancelling = true;
    aiRuntime.cancel();
    phase = 'idle';
    cancelling = false;
    progress = null;
  }
  function apply() {
    if (operation === 'TITLE') {
      if (result) onApplyTitle(result);
    } else if (result) {
      onApplyText(result);
    }
    phase = 'idle';
    result = '';
    source = '';
  }
  function dismiss() {
    phase = 'idle';
    result = '';
    source = '';
  }
  let parts = $derived(buildParts(source, result));
  let tabsAvailable = $derived(phase === 'result');
</script>

{#if phase === 'idle'}
  <div class="ai-menu-host">
    <button class="icon ai-menu-trigger" aria-label="Улучшить текст" title="Улучшить текст" aria-expanded={menuOpen} disabled={!text.trim()} onclick={() => menuOpen = !menuOpen}><Icon name="auto_awesome" /></button>
    {#if menuOpen}<div class="ai-menu popup">
      {#each Object.values(AI_OPERATIONS) as item (item.id)}
        <button onclick={() => { menuOpen = false; void run(item.id); }}><Icon name={item.icon as IconName} /><span>{item.label}</span></button>
      {/each}
    </div>{/if}
  </div>
  <div class="ai-bar" role="toolbar" aria-label="Улучшение текста">
    <span class="ai-bar-label"><Icon name="auto_awesome" />Улучшить</span>
    {#each Object.values(AI_OPERATIONS) as item (item.id)}
      <button class="ai-action" onclick={() => run(item.id)} disabled={!text.trim()}>
        <Icon name={item.icon as IconName} /><span>{item.label}</span>
      </button>
    {/each}
  </div>
{:else if phase === 'running'}
  <div class="ai-bar ai-running">
    <Icon name="auto_awesome" />
    <div class="ai-running-text">
      <span>{progress?.stage || AI_OPERATIONS[operation].running}</span>
      {#if progress?.percent !== null && progress?.percent !== undefined}
        <div class="ai-progress-line"><div class="ai-progress-fill" style:width="{progress.percent}%"></div></div>
      {:else}
        <div class="ai-progress-line"><div class="ai-progress-indeterminate"></div></div>
      {/if}
      {#if progress?.chunksTotal && progress.chunksTotal > 1}
        <span class="ai-chunks">Обработано {progress.chunksDone} из {progress.chunksTotal}</span>
      {/if}
    </div>
    <button class="ai-text-button" onclick={cancelRun}>{cancelling ? 'Отмена…' : 'Отмена'}</button>
  </div>
{:else}
  <div class="ai-review">
    {#if operation !== 'TITLE'}
      <div class="segmented ai-tabs" role="radiogroup" aria-label="Вкладки предпросмотра">
        {#each [['original', 'Оригинал'], ['changes', 'Изменения'], ['result', 'Результат']] as [value, label]}
          <button role="radio" aria-checked={tab === value} class={["segment", { "segment-selected": tab === value }]} onclick={() => (tab = value as 'original' | 'changes' | 'result')}>{label}</button>
        {/each}
      </div>
    {/if}
    <div class="ai-review-body">
      {#if operation === 'TITLE'}
        <p class="ai-title-preview">{result}</p>
      {:else if tab === 'original'}
        <p class="ai-plain">{source}</p>
      {:else if tab === 'changes'}
        <div class="ai-legend">
          <span class="legend-added">Добавлено</span>
          <span class="legend-removed">Удалено</span>
        </div>
        <p class="ai-plain ai-diff">
          {#each parts as part}
            {#if part.kind === 'added'}<ins>{part.value}</ins>
            {:else if part.kind === 'removed'}<del>{part.value}</del>
            {:else}{part.value}{/if}
          {/each}
        </p>
      {:else}
        <p class="ai-plain">{result}</p>
      {/if}
    </div>
    <div class="ai-review-actions">
      <div class="ai-review-status">
        <Icon name="check_circle" />
        <span>Изменения готовы</span>
        {#if unchangedChunks > 0}<span class="ai-unchanged">Фрагментов оставлено без изменений: {unchangedChunks}</span>{/if}
      </div>
      <button class="ai-text-button" onclick={dismiss}>Отмена</button>
      <button class="ai-apply" onclick={apply}>Применить</button>
    </div>
  </div>
{/if}
