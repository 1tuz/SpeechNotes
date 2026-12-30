<script lang="ts">
  import { onDestroy, onMount, untrack } from 'svelte';
  import { termsUrl, packageUrl } from './package';
  import { WrenClient } from './client';

  interface Props {
    initialText: string;
    onInsert: (text: string) => void;
    onClose: () => void;
    onBusyChange?: (delta: number) => void;
  }
  let { initialText, onInsert, onClose, onBusyChange = () => {} }: Props = $props();
  let source = $state(untrack(() => initialText));
  let from = $state('ru');
  let to = $state('en');
  let result = $state('');
  let error = $state('');
  let status = $state('Проверка модели…');
  let installed = $state(false);
  let busy = $state(false);
  let alive = true;
  let generation = 0;
  let counted = false;
  const client = new WrenClient();
  const languages = [{ code: 'ru', name: 'Русский' }, { code: 'en', name: 'English' }, { code: 'uk', name: 'Українська' }];

  function finish() {
    if (counted) { counted = false; onBusyChange(-1); }
    busy = false;
  }
  async function run(label: string, operation: (current: () => boolean) => Promise<void>) {
    if (busy) return;
    const current = ++generation;
    busy = true; counted = true; onBusyChange(1); error = ''; status = label;
    try {
      await operation(() => alive && current === generation);
      if (alive && current === generation) status = '';
    } catch (reason) {
      if (alive && current === generation) {
        error = reason instanceof Error ? reason.message : String(reason);
        status = '';
      }
    } finally {
      if (current === generation) finish();
    }
  }
  function cancel() {
    generation++;
    client.close();
    finish();
    status = 'Перевод отменён';
  }
  onMount(() => {
    void run('Проверка модели…', async current => { const value = await client.installed(); if (current()) installed = value; });
  });
  onDestroy(() => { alive = false; generation++; client.close(); finish(); });

  function translate() {
    if (!source.trim()) return;
    result = '';
    void run('Перевод…', async current => { const value = await client.translate(source, from, to); if (current()) result = value; });
  }
  async function copy() {
    try { await navigator.clipboard.writeText(result); status = 'Перевод скопирован'; }
    catch { error = 'Не удалось скопировать перевод.'; }
  }
</script>

<section class="translate-panel" aria-label="Перевод заметки">
  <div class="panel-header"><h2>SpeechNotes Translate · INT8</h2><button class="text-button" onclick={onClose}>Закрыть</button></div>
  <label class="field">Исходный текст<textarea bind:value={source} oninput={() => result = ''} rows="4" disabled={busy}></textarea></label>
  <div class="languages">
    <label class="field">С языка<select bind:value={from} onchange={() => result = ''} disabled={busy}>{#each languages as language}<option value={language.code}>{language.name}</option>{/each}</select></label>
    <label class="field">На язык<select bind:value={to} onchange={() => result = ''} disabled={busy}>{#each languages as language}<option value={language.code}>{language.name}</option>{/each}</select></label>
  </div>
  {#if installed}
    <div class="actions">
      {#if busy && status === 'Перевод…'}<button class="action" onclick={cancel}>Отменить</button>{:else}<button class="action" onclick={translate} disabled={busy || !source.trim() || from === to}>Перевести</button>{/if}
      <button class="text-button" disabled={busy} onclick={() => confirm('Удалить переводчик из этого браузера?') && run('Удаление модели…', async current => { await client.remove(); if (current()) { installed = false; result = ''; } })}>Удалить модель</button>
    </div>
  {:else}
    <p>Для перевода нужен отдельный пакет (300 МБ). Диктовка и расшифровка работают без него.</p>
    {#if !busy}
        <button class="action" onclick={() => run('Скачивание…', async current => {
          await client.download(packageUrl, n => { if (current()) status = n >= 99 ? 'Проверка…' : `Скачивание… ${n}%`; });
          if (current()) installed = true;
        })}>Скачать</button>
      <p>Для личного некоммерческого тестирования. <a href={termsUrl} target="_blank" rel="noreferrer">Условия Wren и Gemma (§ 3.2)</a></p>
    {/if}
  {/if}
  {#if status}<p role="status">{status}</p>{/if}
  {#if error}<p class="error" role="alert">{error}</p>{/if}
  {#if result}
    <h3>Результат</h3><p class="result">{result}</p>
    <div class="actions"><button class="action" onclick={copy}>Скопировать</button><button class="action" onclick={() => onInsert(result)}>Добавить в заметку</button></div>
  {/if}
</section>

<style>
  .translate-panel { background: var(--container); border-radius: 20px; padding: 16px; margin: 0 0 16px; overflow-y: auto; max-height: 60vh; flex-shrink: 0; }
  a { color: var(--primary); margin: 0 8px; }
  .panel-header, .actions, .languages { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
  .panel-header { justify-content: space-between; }
  h2, h3 { font-size: 16px; margin: 0 0 8px; }
  p { margin: 8px 0; }
  .field { display: flex; flex-direction: column; gap: 6px; flex: 1; min-width: 120px; margin: 8px 0; }
  textarea, select { font: inherit; color: var(--text); background: var(--surface); border: 1px solid var(--muted); border-radius: 8px; padding: 8px; }
  textarea { resize: vertical; width: 100%; box-sizing: border-box; }
  .action, .text-button { font: inherit; color: var(--text); border: 0; border-radius: 22px; min-height: 44px; padding: 10px 16px; cursor: pointer; }
  .action { background: var(--selected-strong); }
  .text-button { background: transparent; }
  button:disabled { opacity: .6; cursor: default; }
  .result { white-space: pre-wrap; overflow-wrap: anywhere; }
  .error { color: var(--error); }
</style>
