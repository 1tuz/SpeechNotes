<script lang="ts">
  import { onDestroy, onMount, untrack } from 'svelte';
  import Icon from '../Icon.svelte';
  import DiarizationToggle from '../diarization/DiarizationToggle.svelte';
  import SpeakerTranscript from '../diarization/SpeakerTranscript.svelte';
  import { speakerMarkdown } from '../diarization/format';
  import type { SpeakerWord } from '../diarization/core';
  import MarkdownEditor from '../markdown/MarkdownEditor.svelte';
  import AudioPlayer from '../components/AudioPlayer.svelte';
  import AiPanel from '../components/AiPanel.svelte';
  import TranslatePanel from '../translation/TranslatePanel.svelte';
  import { actions, type EditorAction } from '../markdown/commands';
  import { attachments } from '../attachments';
  import type { Note } from '../notes';


  interface Props {
    note: Note;
    attachmentUrl?: string;
    saveState?: 'saving' | 'saved' | 'error';
    onBack?: () => void;
    onUpdate?: (field: 'title' | 'text', value: string) => void;
    onRemove?: () => void;
    onExport?: () => void;
    onError?: (message: string) => void;
    // Пока идёт распознавание, обновление приложения блокируется (как запись и AI).
    onBusyChange?: (delta: number) => void;
  }

  let {
    note,
    attachmentUrl = '',
    saveState = 'saved',
    onBack = () => {},
    onUpdate = () => {},
    onRemove = () => {},
    onExport = () => {},
    onError = () => {},
    onBusyChange = () => {}
  }: Props = $props();

  let editorRef = $state.raw<MarkdownEditor>();
  let hasSelection = $state(false);
  let editorMenu = $state(false);
  let translateOpen = $state(false);
  let translateSource = $state('');
  let linkMenu = $state(false);
  let linkHref = $state('');
  let titleInput = $state<HTMLTextAreaElement>();
  let saveTimer: ReturnType<typeof setTimeout> | undefined;
  let pendingMarkdown: string | null = $state(null);
  let ocrBusy = $state(false);
  let ocrStatus = $state('');
  let ocrResult = $state('');
  let transcribing = $state(false);
  let transcriptionStatus = $state('');
  let transcriptionResult = $state('');
  // «Авто» — один уверенно определённый язык; «Несколько языков» — прежний
  // мультиязычный проход. Режим действует на текущее распознавание.
  let languageMode: 'auto' | 'multilingual' = $state('auto');
  let diarization = $state(false);
  let speakerWords: SpeakerWord[] = $state([]);
  let transcriptionAbort: AbortController | undefined;
  let alive = true;

  const isImage = () => note.attachment?.type.startsWith('image/') ?? false;
  const isVideo = () => note.attachment?.type.startsWith('video/') ?? false;
  const isAudio = () => Boolean(note.audio) || note.attachment?.type.startsWith('audio/') || note.attachment?.type.startsWith('video/');

  onMount(() => { autoGrowTitle(); });
  onDestroy(() => { alive = false; if (saveTimer) clearTimeout(saveTimer); });

  function keepSelection(event: MouseEvent) { event.preventDefault(); }
  function autoGrowTitle() {
    if (!titleInput) return;
    titleInput.style.height = 'auto';
    titleInput.style.height = `${titleInput.scrollHeight}px`;
  }
  function changeTitle(value: string) {
    onUpdate('title', value);
    autoGrowTitle();
  }
  function onMarkdown(markdown: string) {
    pendingMarkdown = markdown;
    if (saveTimer) clearTimeout(saveTimer);
    saveTimer = setTimeout(() => { saveTimer = undefined; if (alive) onUpdate('text', markdown); }, 300);
  }
  export function flushPending() {
    if (saveTimer) {
      clearTimeout(saveTimer);
      saveTimer = undefined;
      if (pendingMarkdown !== null && alive) onUpdate('text', pendingMarkdown);
    }
    pendingMarkdown = null;
  }
  function applyAiText(markdown: string) {
    pendingMarkdown = markdown;
    editorRef?.replaceText(markdown);
    flushPending();
  }
  function applyAiTitle(title: string) {
    changeTitle(title);
  }
  function run(action: EditorAction) {
    editorRef?.run(action);
    if (linkMenu) { linkMenu = false; linkHref = ''; }
  }
  function applyLink() {
    if (!linkHref.trim()) run(actions.unlink);
    else run(actions.link(linkHref.trim()));
    linkMenu = false; linkHref = '';
  }
  async function runOcr() {
    if (ocrBusy || !note.attachment) return;
    ocrBusy = true; ocrResult = '';
    onBusyChange(1);
    try {
      const image = await attachments.get(note.attachment);
      const { recognizeImage } = await import('../ocr');
      ocrResult = await recognizeImage(image, (value) => (ocrStatus = value));
      ocrStatus = ocrResult ? 'Распознавание завершено' : 'Текст не найден';
    } catch (reason) {
      ocrStatus = '';
      onError(reason instanceof Error ? `Не удалось распознать изображение: ${reason.message}` : 'Не удалось распознать изображение.');
    } finally { ocrBusy = false; onBusyChange(-1); }
  }
  async function transcribe() {
    if (transcribing) {
      // Отмена: синхронный WASM-цикл в воркере прерывается terminate() внутри
      // transcribeFile; частичный текст не сохраняется.
      transcriptionAbort?.abort();
      return;
    }
    transcribing = true; transcriptionResult = ''; speakerWords = [];
    transcriptionAbort = new AbortController();
    onBusyChange(1);
    try {
      const audio = note.attachment ? await attachments.get(note.attachment) : note.audio;
      if (!audio) throw new Error('Аудиозапись не найдена.');
      const { transcribeFile } = await import('../transcription');
      transcriptionResult = await transcribeFile(audio, (value) => (transcriptionStatus = value), {
        languageMode, signal: transcriptionAbort.signal, diarization,
        onSpeakers: words => { speakerWords = words; }, onDiarizationWarning: onError,
      });
      transcriptionStatus = transcriptionResult ? 'Распознавание завершено' : 'Речь не обнаружена';
    } catch (reason) {
      transcriptionStatus = '';
      if (reason instanceof Error && reason.name === 'AbortError') transcriptionStatus = 'Распознавание отменено';
      else onError(reason instanceof Error ? reason.message : 'Не удалось распознать аудио.');
    } finally { transcribing = false; transcriptionAbort = undefined; onBusyChange(-1); }
  }
  function appendText(result: string) {
    if (!result) return;
    const markdown = editorRef?.markdown() ?? note.text;
    const next = [markdown.trimEnd(), result].filter(Boolean).join('\n\n');
    // Explicit insertion must survive a reload before the editor's debounced notification.
    if (saveTimer) clearTimeout(saveTimer);
    saveTimer = undefined;
    pendingMarkdown = null;
    editorRef?.replaceText(next);
    onUpdate('text', next);
  }
  function insertResult(result: string) {
    appendText(result);
    ocrResult = ''; ocrStatus = ''; transcriptionResult = ''; transcriptionStatus = ''; speakerWords = [];
  }
  function resetPanels() {
    // Запись сменилась — запущенное распознавание отменяется, его события
    // не должны попадать в панель другой заметки.
    transcriptionAbort?.abort();
    transcriptionAbort = undefined;
    ocrResult = ''; ocrStatus = ''; transcriptionResult = ''; transcriptionStatus = ''; speakerWords = []; diarization = false;
    hasSelection = false; editorMenu = false; linkMenu = false; translateOpen = false;
    if (saveTimer) { clearTimeout(saveTimer); saveTimer = undefined; }
    pendingMarkdown = null;
    void editorRef?.replaceText(note.text);
  }
  const noteId = $derived(note.id);
  $effect(() => {
    noteId;
    untrack(resetPanels);
  });
</script>

<header class="editor-top">
  <button class="icon back" aria-label="Назад" onclick={() => { flushPending(); onBack(); }}><Icon name="arrow_back" /></button>
  <span class="editor-label"><span class={["saved", { "save-error": saveState === 'error' }]}>{#if saveState === 'saved'}<Icon name="check_circle" /> Сохранено{:else if saveState === 'saving'}Сохранение{:else}Ошибка сохранения{/if}</span></span>
  <button class="icon" aria-label="Копировать" title="Копировать" disabled={!note.text && !pendingMarkdown} onclick={() => { flushPending(); navigator.clipboard.writeText(editorRef?.markdown() ?? note.text).catch(() => onError('Не удалось скопировать текст.')); }}><Icon name="content_copy" /></button>
  <button class="icon" aria-label="Экспортировать" title="Экспортировать" onclick={() => { flushPending(); onExport(); }}><Icon name="download" /></button>
  <div class="editor-menu">
    <button class="icon" aria-label="Действия с заметкой" aria-expanded={editorMenu} onclick={() => editorMenu = !editorMenu}><Icon name="more_vert" /></button>
    {#if editorMenu}<div class="popup"><button onclick={() => { editorMenu = false; translateSource = editorRef?.markdown() ?? pendingMarkdown ?? note.text; translateOpen = true; }}>Перевести</button><button onclick={() => { editorMenu = false; onRemove(); }}>Удалить</button></div>{/if}
  </div>
</header>
<div class="editor">
  <div class="editor-toolbar" aria-label="Форматирование">
    <button class="icon" aria-label="Отменить" title="Отменить" onmousedown={keepSelection} onclick={() => run(actions.undo)}><Icon name="undo" /></button>
    <button class="icon" aria-label="Повторить" title="Повторить" onmousedown={keepSelection} onclick={() => run(actions.redo)}><Icon name="redo" /></button>
    <span class="toolbar-divider"></span>
    {#each [{ label: 'H1', action: actions.h1 }, { label: 'H2', action: actions.h2 }, { label: 'H3', action: actions.h3 }] as heading}
      <button class="icon heading" aria-label={`Заголовок ${heading.label}`} title={`Заголовок ${heading.label}`} onmousedown={keepSelection} onclick={() => run(heading.action)}><span class="heading-label">{heading.label}</span></button>
    {/each}
    <button class="icon" aria-label="Маркированный список" title="Маркированный список" onmousedown={keepSelection} onclick={() => run(actions.bullet)}><Icon name="format_list_bulleted" /></button>
    <button class="icon" aria-label="Нумерованный список" title="Нумерованный список" onmousedown={keepSelection} onclick={() => run(actions.ordered)}><Icon name="format_list_numbered" /></button>
    <button class="icon" aria-label="Контрольный список" title="Контрольный список" onmousedown={keepSelection} onclick={() => run(actions.tasks)}><Icon name="checklist" /></button>
    <button class="icon" aria-label="Цитата" title="Цитата" onmousedown={keepSelection} onclick={() => run(actions.quote)}><Icon name="format_quote" /></button>
    <span class="toolbar-divider"></span>
    <button class="icon" aria-label="Полужирный" title="Полужирный" disabled={!hasSelection} onmousedown={keepSelection} onclick={() => run(actions.bold)}><Icon name="format_bold" /></button>
    <button class="icon" aria-label="Курсив" title="Курсив" disabled={!hasSelection} onmousedown={keepSelection} onclick={() => run(actions.italic)}><Icon name="format_italic" /></button>
    <button class="icon" aria-label="Зачёркнутый" title="Зачёркнутый" disabled={!hasSelection} onmousedown={keepSelection} onclick={() => run(actions.strike)}><Icon name="format_strikethrough" /></button>
    <button class="icon" aria-label="Код" title="Код" disabled={!hasSelection} onmousedown={keepSelection} onclick={() => run(actions.code)}><Icon name="code" /></button>
    <div class="link-host">
      <button class="icon" aria-label="Ссылка" title="Ссылка" disabled={!hasSelection} aria-expanded={linkMenu} onmousedown={keepSelection} onclick={() => { linkMenu = !linkMenu; linkHref = ''; }}><Icon name="link" /></button>
      {#if linkMenu}<div class="link-popup"><input aria-label="Адрес ссылки" placeholder="https://" bind:value={linkHref} onkeydown={(e) => { if (e.key === 'Enter') applyLink(); }} /><button class="link-ok" onclick={applyLink}>Готово</button></div>{/if}
    </div>
  </div>
  <div class="editor-ai">
    <AiPanel text={pendingMarkdown ?? note.text} onApplyText={applyAiText} onApplyTitle={applyAiTitle} onError={onError} {onBusyChange} />
  </div>
  {#if translateOpen}<TranslatePanel initialText={translateSource} onInsert={appendText} onClose={() => translateOpen = false} {onBusyChange} />{/if}
  <textarea class="title" bind:this={titleInput} rows="1" aria-label="Название заметки" placeholder="Название заметки" value={note.title} oninput={(e) => changeTitle(e.currentTarget.value)}></textarea>
  {#if attachmentUrl}
    {#if isImage()}<img class="attachment-image" src={attachmentUrl} alt={note.attachment?.name || 'Изображение'} />
    {:else if isVideo()}<!-- svelte-ignore a11y_media_has_caption: user_provided videos have no caption source -->
<video controls src={attachmentUrl}></video>
    {:else}
      <div class="audio-group"><AudioPlayer src={attachmentUrl} name={note.attachment?.name || 'recording.webm'} onError={onError} />
        <div class="transcription-controls"><button class="transcribe-button" onclick={transcribe}>{transcribing ? 'Отменить' : 'Распознать речь'}</button><div class="segmented lang-segmented" role="radiogroup" aria-label="Язык распознавания"><button class={["segment", { "segment-selected": languageMode === 'auto' }]} role="radio" aria-checked={languageMode === 'auto'} onclick={() => (languageMode = 'auto')}>Авто</button><button class={["segment", { "segment-selected": languageMode === 'multilingual' }]} role="radio" aria-checked={languageMode === 'multilingual'} onclick={() => (languageMode = 'multilingual')}>Несколько языков</button></div>{#if transcriptionStatus}<span role="status">{transcriptionStatus}</span>{/if}</div>
      </div>
    {/if}
    {#if isImage() || isVideo()}<a class="attachment-download" href={attachmentUrl} download={note.attachment?.name || 'recording.webm'}>Скачать вложение</a>{/if}
    {#if isImage()}
      <div class="transcription-controls"><button class="transcribe-button" disabled={ocrBusy} onclick={runOcr}>{ocrBusy ? 'Распознавание…' : 'Распознать текст'}</button>{#if ocrStatus}<span role="status">{ocrStatus}</span>{/if}</div>
      {#if ocrResult}<section class="transcription-result" aria-label="Результат распознавания изображения"><h2>Текст изображения</h2><p>{ocrResult}</p><button class="transcribe-button" onclick={() => insertResult(ocrResult)}>Добавить в заметку</button></section>{/if}
    {/if}
    {#if isAudio()}
      {#if isVideo()}<div class="transcription-controls"><button class="transcribe-button" onclick={transcribe}>{transcribing ? 'Отменить' : 'Распознать речь'}</button><div class="segmented lang-segmented" role="radiogroup" aria-label="Язык распознавания"><button class={["segment", { "segment-selected": languageMode === 'auto' }]} role="radio" aria-checked={languageMode === 'auto'} onclick={() => (languageMode = 'auto')}>Авто</button><button class={["segment", { "segment-selected": languageMode === 'multilingual' }]} role="radio" aria-checked={languageMode === 'multilingual'} onclick={() => (languageMode = 'multilingual')}>Несколько языков</button></div>{#if transcriptionStatus}<span role="status">{transcriptionStatus}</span>{/if}</div>{/if}
      <div class="transcription-controls"><DiarizationToggle enabled={diarization} disabled={transcribing} onToggle={value => (diarization = value)} /></div>
      {#if transcriptionResult}<section class="transcription-result" aria-label="Результат распознавания"><h2>Текст записи</h2>{#if diarization && speakerWords.some(w => w.speakerId !== null)}<SpeakerTranscript words={speakerWords} />{:else}<p>{transcriptionResult}</p>{/if}<button class="transcribe-button" onclick={() => insertResult(diarization && speakerWords.some(w => w.speakerId !== null) ? speakerMarkdown(speakerWords) : transcriptionResult)}>Добавить в заметку</button></section>{/if}
    {/if}
  {/if}
  <div class="md-editor">
    <MarkdownEditor bind:this={editorRef} value={note.text} onChange={onMarkdown} onSelection={(value) => hasSelection = value} />
  </div>

</div>
