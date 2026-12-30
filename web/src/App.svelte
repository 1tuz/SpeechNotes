<script lang="ts">
  import { onMount, untrack } from 'svelte';
  import NoteList from './components/NoteList.svelte';
  import EditorScreen from './screens/EditorScreen.svelte';
  import RecordingScreen from './screens/RecordingScreen.svelte';
  import SettingsScreen from './screens/SettingsScreen.svelte';
  import ModelsScreen from './screens/ModelsScreen.svelte';
  import UpdateDialog from './components/UpdateDialog.svelte';
  import { watchWebUpdates } from './web-updates';
  import { db } from './db';
  import { attachments } from './attachments';
  import { fileKind, fileMime } from './file-kind';
  import { generatedTitle, type Note } from './notes';
  import { DictationController, type AudioSource } from './speech/dictation';
  import { WaveformMeter } from './speech/waveform';
  import { applyTheme } from './theme';
  import Icon from './Icon.svelte';
  import type { Word } from './transcription';

  let notes: Note[] = $state.raw([]);
  let active: Note | null = $state.raw(null);
  let query = $state('');
  let creating = $state(false);
  let sidebarOpen = $state(true);
  let error = $state('');
  let settings = $state(false);
  let settingsView: 'main' | 'models' = $state('main');
  let theme: 'system' | 'light' | 'dark' = $state('system');
  let dark = $state(false);
  let palette = $state('metal');
  let fastStart = $state(false);
  let saveState: 'saving' | 'saved' | 'error' = $state('saved');
  let saveQueue = Promise.resolve();
  let saveRevision = 0;
  let importKind: 'image' | 'audio' = 'image';
  let importInput: HTMLInputElement | undefined = $state();
  let editorScreen: EditorScreen | undefined = $state();
  let captureInput: HTMLInputElement | undefined = $state();
  let dialog: { title: string; text: string; confirm: string; danger: boolean; run: () => void; onDismiss?: () => void } | null = $state(null);
  let welcomePending = $state(false);
  let showWelcome = $state(false);
  let snackbarTimer: ReturnType<typeof setTimeout> | undefined;

  // Обновление PWA: диалог показывается только когда ни одна операция не может
  // пострадать от перезагрузки; пропущенное обновление не предлагается повторно
  // в текущей сессии, новая версия (другой воркер) предложится снова.
  let pendingUpdate: ServiceWorker | null = $state(null);
  let pendingUpdateVersion: string | null = $state(null);
  let skippedUpdate: ServiceWorker | null = $state(null);
  let updateApplying = $state(false);
  let manualUpdate = $state(false);
  let updateWatcher: ReturnType<typeof watchWebUpdates> | undefined;
  let importing = $state(0);
  let modelOperations = $state(0);
  let initializing = $state(true);

  // Быстрые подтверждения гаснут сами (как Short-снекбар Android); ошибки остаются.
  const TRANSIENT_SNACKBARS = new Set(['Заметка сохранена', 'Транскрипция скопирована']);
  function showMessage(message: string) {
    error = message;
    if (snackbarTimer) clearTimeout(snackbarTimer);
    snackbarTimer = undefined;
    if (TRANSIENT_SNACKBARS.has(message)) snackbarTimer = setTimeout(() => { error = ''; snackbarTimer = undefined; }, 4000);
  }

  let recording = $state(false);
  let startingRecording = $state(false);
  let chooseSource = $state(false);
  let audioSource: AudioSource = $state('microphone');
  let paused = $state(false);
  let finishing = $state(false);
  let cancelling = $state(false);
  let seconds = $state(0);
  let dictation: DictationController | undefined;
  let meter: WaveformMeter | undefined = $state();
  let dictError = $state('');
  let dictLanguage: string | null = $state(null);
  let committedText = $state('');
  let partialText = $state('');
  let diarization = $state(false);
  let diarizationStatus = $state('');
  let diarizationAbort: AbortController | undefined = $state();
  let recoveryUrl = $state('');
  let attachmentUrl = $state('');
  const attachmentKey = $derived.by(() => active?.attachment?.id || (active?.audio ? 'legacy-' + active.id : ''));
  let attachmentVersion = 0;

  // Слова коммитов приходят порциями; правило склейки — как в transcriptWords.
  function appendWords(base: string, words: Word[]): string {
    let result = base;
    for (const word of words) {
      if (!word.text) continue;
      if (word.text.startsWith('\n')) result += word.text;
      else result += (result && !result.endsWith('\n') && !word.join ? ' ' : '') + word.text;
    }
    return result;
  }

  function setTheme(value: 'system' | 'light' | 'dark') {
    theme = value;
    try { localStorage.setItem('speech-notes-theme', value); } catch { error = 'Не удалось сохранить настройку темы.'; }
    dark = applyTheme(palette, theme);
  }
  function setPalette(id: string) {
    palette = id;
    try { localStorage.setItem('speech-notes-palette', id); localStorage.removeItem('speechnotes-palette'); } catch { error = 'Не удалось сохранить настройку палитры.'; }
    dark = applyTheme(palette, theme);
  }
  // «Быстрый запуск моделей»: включённый прогрев переживает перезагрузку —
  // применяем и при старте, и при переключении.
  function setFastStart(value: boolean) {
    fastStart = value;
    try { localStorage.setItem('speech-notes-fast-start', value ? 'on' : 'off'); } catch { error = 'Не удалось сохранить настройку.'; }
    void import('./fastStart').then((module) => module.applyFastStart(value));
  }
  // Аварийный сброс: кэши PWA и моделей, SW-регистрации, записи моделей и их файлы.
  // Заметки и их вложения не трогаются; после сброса страница перезагружается.
  async function emergencyCacheReset() {
    try {
      try { localStorage.removeItem('speechnotes-ai-model'); } catch { /* не было */ }
      const rows = await db.models.toArray();
      for (const row of rows) await attachments.remove(row.ref).catch(() => {});
      await db.models.clear().catch(() => {});
      if (typeof caches !== 'undefined') {
        const keys = await caches.keys();
        await Promise.all(keys.map((key) => caches.delete(key)));
      }
      const registrations = await navigator.serviceWorker?.getRegistrations?.() || [];
      for (const registration of registrations) await registration.unregister().catch(() => {});
      window.location.reload();
    } catch {
      error = 'Не удалось сбросить кэш. Попробуйте очистить данные сайта в настройках браузера.';
    }
  }
  onMount(() => {
    updateWatcher = watchWebUpdates((worker, version) => { pendingUpdate = worker; pendingUpdateVersion = version; });
    try {
      const saved = localStorage.getItem('speech-notes-theme');
      if (saved === 'system' || saved === 'light' || saved === 'dark') theme = saved;
      // Миграция старого ключа и чтение текущей палитры.
      const legacyPalette = localStorage.getItem('speechnotes-palette');
      if (legacyPalette) { localStorage.setItem('speech-notes-palette', legacyPalette); localStorage.removeItem('speechnotes-palette'); }
      const savedPalette = localStorage.getItem('speech-notes-palette');
      if (savedPalette) palette = savedPalette;
      if (localStorage.getItem('speech-notes-fast-start') === 'on') {
        fastStart = true;
        void import('./fastStart').then((module) => module.applyFastStart(true));
      }
    } catch {}
    dark = applyTheme(palette, theme);
    const media = matchMedia('(prefers-color-scheme: dark)');
    const onSystemChange = () => { if (theme === 'system') dark = applyTheme(palette, theme); };
    media.addEventListener?.('change', onSystemChange);
    void (async () => {
      try { notes = await db.notes.toArray(); navigator.storage?.persist?.().catch(() => {}); }
      catch { error = 'Не удалось открыть локальное хранилище.'; }
    })();
    void (async () => {
      await checkDrafts();
      try { welcomePending = localStorage.getItem('speech-notes-models-welcome') !== 'done'; }
      catch { welcomePending = true; }
      finally { initializing = false; }
    })();
    return () => {
      updateWatcher?.dispose();
      media.removeEventListener?.('change', onSystemChange);
      attachmentVersion++;
      if (attachmentUrl) URL.revokeObjectURL(attachmentUrl);
      if (recoveryUrl) URL.revokeObjectURL(recoveryUrl);
    };
  });

  async function save(note: Note) {
    const revision = ++saveRevision;
    saveState = 'saving';
    notes = [...notes.filter((n) => n.id !== note.id), note];
    saveQueue = saveQueue.catch(() => {}).then(async () => { await db.notes.put(note); });
    try { await saveQueue; if (revision === saveRevision) saveState = 'saved'; return true; }
    catch {
      if (revision === saveRevision) saveState = 'error';
      error = 'Не удалось сохранить заметку. Проверьте доступное место.';
      return false;
    }
  }
  function update(field: 'title' | 'text', value: string) {
    if (!active || active[field] === value) return;
    active = { ...active, [field]: value, updatedAt: Date.now() };
    void save(active);
  }
  async function create() {
    editorScreen?.flushPending();
    const note: Note = { id: crypto.randomUUID(), title: '', text: '', updatedAt: Date.now(), pinned: false };
    active = note; settings = false; creating = false;
    await save(note);
  }
  function togglePin(note: Note) {
    const changed = { ...note, pinned: !note.pinned };
    if (active?.id === note.id) active = changed;
    void save(changed);
  }
  function share(note: Note) {
    if (navigator.share) void navigator.share({ title: note.title || undefined, text: note.text }).catch(() => {});
    else download(note);
  }
  function download(note: Note) {
    const url = URL.createObjectURL(new Blob([note.text], { type: 'text/markdown' }));
    const link = document.createElement('a');
    link.href = url;
    link.download = `${note.title || generatedTitle(note.text) || 'Заметка'}.md`;
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
  function removeNote(note: Note) {
    dialog = {
      title: 'Удалить заметку?',
      text: 'Заметка будет удалена. Её можно будет восстановить сразу после удаления.',
      confirm: 'Удалить',
      danger: true,
      run: () => {
        void (async () => {
          try {
            await saveQueue.catch(() => {});
            await db.notes.delete(note.id);
            if (note.attachment) await attachments.remove(note.attachment).catch(() => {});
            notes = notes.filter((n) => n.id !== note.id);
            if (active?.id === note.id) active = null;
          } catch { error = 'Не удалось удалить заметку.'; }
        })();
      },
    };
  }
  async function importFile(file: File) {
    editorScreen?.flushPending();
    importing += 1;
    try {
      let note: Note;
      const kind = fileKind(file.name, file.type);
      if (kind === 'text') {
        const text = await file.text();
        note = { id: crypto.randomUUID(), title: generatedTitle(text), text, updatedAt: Date.now(), pinned: false };
      } else if (kind === 'image' || kind === 'audio' || kind === 'video') {
        const media = file.slice(0, file.size, fileMime(file.name, file.type));
        const attachment = await attachments.put(media, file.name);
        note = { id: crypto.randomUUID(), title: file.name || (kind === 'image' ? 'Изображение' : 'Аудиозапись'), text: '', updatedAt: Date.now(), pinned: false, attachment };
      } else { error = 'Этот формат пока не поддерживается.'; return; }
      active = note; settings = false; creating = false;
      await save(note);
    } catch { error = 'Не удалось импортировать файл. Проверьте доступное место.'; }
    finally { importing -= 1; }
  }
  function openImport(kind: 'image' | 'audio') {
    importKind = kind;
    if (!importInput) return;
    importInput.accept = kind === 'image' ? 'image/*' : 'audio/*,video/*,.mp3,.m4a,.aac,.wav,.flac,.ogg,.oga,.opus,.webm,.amr,.aif,.aiff,.mp4,.m4v,.mov,.mkv';
    importInput.click();
  }

  async function startRecording() {
    if (startingRecording) return;
    chooseSource = false;
    startingRecording = true;
    let captureEnded = false;
    editorScreen?.flushPending();
    try {
      dictation = new DictationController();
      meter = new WaveformMeter();
      dictError = '';
      dictLanguage = null;
      committedText = '';
      partialText = '';
      seconds = 0;
      recording = true; paused = false; finishing = false; cancelling = false;
      settings = false; creating = false;
      await dictation.start({
        captureEnded: () => {
          captureEnded = true;
          if (!startingRecording) { showMessage('Передача звука завершена. Запись сохраняется.'); void saveRecording(); }
        },
        level: (rms) => { if (meter && !paused && !finishing && !cancelling) meter.push(rms, performance.now()); },
        speech: (value) => (seconds = value),
        commit: (newWords) => (committedText = appendWords(committedText, newWords)),
        partial: (text) => (partialText = text),
        language: (code) => (dictLanguage = code),
        error: (message) => (dictError = message),
      }, audioSource);
      startingRecording = false;
      if (captureEnded) { showMessage('Передача звука завершена. Запись сохраняется.'); void saveRecording(); }
    } catch (reason) {
      recording = false;
      dictation = undefined;
      error = reason instanceof Error ? reason.message : 'Не удалось начать запись. Проверьте настройки браузера.';
    } finally { startingRecording = false; }
  }
  function pauseRecording() {
    if (!dictation || finishing || cancelling) return;
    if (paused) dictation.resume();
    else dictation.pause();
    paused = !paused;
  }
  async function saveRecording() {
    if (!dictation || finishing) return;
    finishing = true;
    partialText = '';
    let result: Awaited<ReturnType<DictationController['stop']>> | undefined;
    let baseSaved = false;
    try {
      result = await dictation.stop();
      dictation = undefined;
      paused = false;
      if (!result.blob.size) throw new Error('Пустая аудиозапись');
      const attachment = await attachments.put(result.blob, 'recording');
      const note: Note = { id: crypto.randomUUID(), title: '', text: result.transcript, updatedAt: Date.now(), pinned: false, attachment };
      active = note;
      if (!await save(note)) throw new Error('Не удалось сохранить заметку');
      baseSaved = true;
      if (diarization && !result.words.length) {
        showMessage('Не удалось разделить спикеров: нет распознанных слов. Аудиозапись сохранена.');
        return;
      }
      if (diarization) {
        diarizationStatus = 'Разделение спикеров: подготовка…';
        try {
          const { diarizeRecording } = await import('./diarization/recording');
          diarizationAbort = new AbortController();
          const labeled = await diarizeRecording(result.blob, result.words, status => (diarizationStatus = status.startsWith('Разделение спикеров') ? status : `Разделение спикеров: ${status}`), diarizationAbort.signal);
          if (labeled) {
            active = { ...note, text: labeled, updatedAt: Date.now() };
            if (!await save(active)) return;
          } else {
            showMessage('Не удалось уверенно разделить спикеров. Обычная транскрипция сохранена.');
            return;
          }
        } catch (reason) {
          if (reason instanceof Error && reason.name === 'AbortError') showMessage('Разделение спикеров пропущено. Транскрипция сохранена.');
          else showMessage(`Диаризация не завершена. Транскрипция сохранена. ${reason instanceof Error ? reason.message : String(reason)}`);
          return;
        } finally { diarizationAbort = undefined; }
      }
      showMessage('Заметка сохранена');
    } catch (reason) {
      if (!baseSaved && result?.blob.size) {
        if (recoveryUrl) URL.revokeObjectURL(recoveryUrl);
        recoveryUrl = URL.createObjectURL(result.blob);
        error = 'Не удалось сохранить аудиозапись. Скачайте её, прежде чем закрыть страницу.';
      } else error = reason instanceof Error ? reason.message : 'Не удалось завершить запись.';
    } finally { finishing = false; recording = false; paused = false; diarizationStatus = ''; }
  }
  function cancelRecording() {
    dialog = {
      title: 'Отменить запись?',
      text: 'Запись будет удалена без сохранения.',
      confirm: 'Отменить',
      danger: true,
      run: () => {
        void (async () => {
          cancelling = true;
          await dictation?.cancel();
          dictation = undefined;
          recording = false; cancelling = false; paused = false;
        })();
      },
    };
  }
  async function checkDrafts() {
    try {
      const drafts = await DictationController.restoreDrafts();
      if (!drafts.length) return;
      const draft = drafts[0];
      const when = new Intl.DateTimeFormat(document.documentElement.lang || undefined, { dateStyle: 'long', timeStyle: 'short' }).format(draft.startedAt);
      dialog = {
        title: 'Восстановить диктовку?',
        text: `Незавершённая запись от ${when}. Она будет сохранена как заметка с аудио.`,
        confirm: 'Восстановить',
        danger: false,
        run: () => {
          void (async () => {
            try {
              const attachment = await attachments.put(draft.blob, 'recording');
              const note: Note = { id: crypto.randomUUID(), title: '', text: '', updatedAt: Date.now(), pinned: false, attachment };
              active = note;
              await save(note);
              await DictationController.discardDraft(draft.id);
            } catch { error = 'Не удалось восстановить запись. Проверьте доступное место.'; }
          })();
        },
        onDismiss: () => { void DictationController.discardDraft(draft.id); },
      };
    } catch { /* проверки черновиков не блокируют запуск */ }
  }

  function handleDrop(event: DragEvent) {
    const file = event.dataTransfer?.files[0];
    if (file) { event.preventDefault(); void importFile(file); }
  }
  function handlePaste(event: ClipboardEvent) {
    const file = Array.from(event.clipboardData?.items || []).find((item) => item.kind === 'file' && item.type.startsWith('image/'))?.getAsFile();
    if (file) { event.preventDefault(); void importFile(file); }
  }
  function showNotes() {
    editorScreen?.flushPending();
    active = null; settings = false; creating = false;
  }
  function showSettings() {
    editorScreen?.flushPending();
    settingsView = 'main'; settings = true; creating = false;
  }

  function skipUpdate() {
    skippedUpdate = pendingUpdate;
    manualUpdate = false;
  }
  async function checkUpdates() {
    if (!updateWatcher) return;
    manualUpdate = true;
    skippedUpdate = null;
    try {
      const installing = await updateWatcher.check(true);
      if (!pendingUpdate && !installing) { manualUpdate = false; showMessage('Новых обновлений пока нет.'); }
      else if (installing && !pendingUpdate) showMessage('Проверка обновления…');
      else if (!updateSafe) showMessage('Обновление будет предложено после завершения текущей операции.');
    } catch {
      manualUpdate = false;
      showMessage('Не удалось проверить обновления.');
    }
  }
  async function applyUpdate() {
    if (!pendingUpdate || !updateSafe || updateApplying || !updateWatcher) return;
    updateApplying = true;
    try {
      await saveQueue;
      if (!updateSafe || !pendingUpdate) throw new Error('busy');
      await updateWatcher.apply(pendingUpdate);
    } catch {
      updateApplying = false;
      showMessage('Не удалось обновить приложение. Повторите попытку.');
    }
  }
  function finishWelcome(openModels: boolean) {
    try { localStorage.setItem('speech-notes-models-welcome', 'done'); } catch { /* доступ к настройкам может быть отключён */ }
    showWelcome = false;
    if (openModels) { settings = true; settingsView = 'models'; }
  }
  function handleKeydown(event: KeyboardEvent) {
    if (event.defaultPrevented || event.isComposing || dialog || recording) return;
    if (chooseSource) {
      if (event.key === 'Escape') { chooseSource = false; event.preventDefault(); }
      return;
    }
    if (event.key === 'Escape' && creating) { creating = false; event.preventDefault(); return; }
    if ((event.ctrlKey || event.metaKey) && !event.altKey && !event.shiftKey && event.key.toLowerCase() === 'f') {
      const search = document.querySelector<HTMLInputElement>('.search input');
      if (search?.getClientRects().length) { event.preventDefault(); search.focus(); search.select(); }
    }
  }
  async function loadAttachment(note: Note | null) {
    const version = ++attachmentVersion;
    if (attachmentUrl) URL.revokeObjectURL(attachmentUrl);
    attachmentUrl = '';
    if (!note) return;
    try {
      const data = note.attachment ? await attachments.get(note.attachment) : note.audio;
      if (data && version === attachmentVersion) attachmentUrl = URL.createObjectURL(data);
    } catch { if (version === attachmentVersion) error = 'Не удалось открыть вложение.'; }
  }
  $effect.pre(() => {
    if (welcomePending && !dialog && !recording) { showWelcome = true; welcomePending = false; }
  });
  // Обновление предлагается, когда приложение в покое: идёт запись/сохранение/импорт,
  // распознавание или AI, открыты диалоги и приветствие, либо есть несохранённый текст.
  // В настройках диалог появляется только после ручной проверки, чтобы не мешать.
  let updateSafe = $derived(!initializing && !modelOperations && !recording && !finishing && !cancelling && !importing && !dialog && !showWelcome && !welcomePending && !creating && !chooseSource && !recoveryUrl && saveState === 'saved');
  let showUpdate = $derived(!!pendingUpdate && pendingUpdate !== skippedUpdate && updateSafe && (!settings || (manualUpdate && settingsView === 'main')));
  $effect.pre(() => {
    // При правке текста сохраняем URL уже открытого вложения.
    attachmentKey;
    untrack(() => { void loadAttachment(active); });
  });
</script>

<svelte:window ondragover={(e) => { if (e.dataTransfer?.types.includes('Files')) e.preventDefault(); }} ondrop={handleDrop} onpaste={handlePaste} onkeydown={handleKeydown} />
<div class={['app', { 'recording-active': recording }]} inert={showUpdate}>
  <nav class="navigation-rail" aria-label="Основная навигация" inert={recording}>
    <button class={{ 'nav-selected': !settings }} aria-current={!settings ? 'page' : undefined} title="Заметки" onclick={showNotes}><Icon name="short_text" /><span>Заметки</span></button>
    <button class={{ 'nav-selected': settings }} aria-current={settings ? 'page' : undefined} title="Настройки" onclick={showSettings}><Icon name="settings" /><span>Настройки</span></button>
  </nav>
  <aside class={['sidebar', { 'sidebar-collapsed': !sidebarOpen, 'mobile-hidden': !!active || recording || settings }]} inert={recording}>
    <NoteList
      notes={notes}
      activeId={active?.id ?? null}
      query={query}
      creating={creating}
      {sidebarOpen}
      {dark}
      onToggleTheme={() => setTheme(dark ? 'light' : 'dark')}
      onToggleSidebar={() => (sidebarOpen = !sidebarOpen)}
      onSearch={(value) => (query = value)}
      onToggleMenu={() => (creating = !creating)}
      onOpen={(note) => { editorScreen?.flushPending(); active = active?.id === note.id ? active : note; settings = false; creating = false; }}
      onDictate={() => { creating = false; audioSource = 'microphone'; diarization = false; chooseSource = true; }}
      onWrite={() => { creating = false; void create(); }}
      onCapture={() => { creating = false; captureInput?.click(); }}
      onImportImage={() => { creating = false; openImport('image'); }}
      onImportAudio={() => { creating = false; openImport('audio'); }}
      onTogglePin={togglePin}
      onShare={share}
      onExport={download}
      onRemove={removeNote}
      onSettings={showSettings}
    />
  </aside>
  <main class={['workspace', { 'mobile-hidden': !active && !recording && !settings }]}>
    {#if settings}
      {#if settingsView === 'models'}
        <ModelsScreen onBack={() => (settingsView = 'main')} onBusyChange={(delta) => (modelOperations += delta)} />
      {:else}
        <SettingsScreen {theme} {palette} {fastStart} onBack={() => (settings = false)} onTheme={setTheme} onPalette={setPalette} onFastStart={setFastStart} onModels={() => (settingsView = 'models')} onCacheReset={() => void emergencyCacheReset()} onCheckUpdates={() => void checkUpdates()} />
      {/if}
    {:else if recording}
      <RecordingScreen
        {seconds}
        {paused}
        {finishing}
        {cancelling}
        starting={startingRecording}
        language={dictLanguage}
        {committedText}
        {diarization}
        {diarizationStatus}
        onDiarization={value => (diarization = value)}
        onSkipDiarization={() => diarizationAbort?.abort()}
        partialText={partialText}
        error={dictError}
        meter={meter || new WaveformMeter()}
        onCancel={cancelRecording}
        onPause={pauseRecording}
        onSave={() => void saveRecording()}
        onCopy={() => showMessage('Транскрипция скопирована')}
      />
    {:else if active}
      <EditorScreen
        bind:this={editorScreen}
        note={active}
        attachmentUrl={attachmentUrl}
        saveState={saveState}
        onBack={() => (active = null)}
        onUpdate={update}
        onRemove={() => active && removeNote(active)}
        onExport={() => active && download(active)}
        onError={(message) => (error = message)}
        onBusyChange={(delta) => (modelOperations += delta)}
      />
    {:else}
      <div class="workspace-empty">
        <Icon name="description" />
        <h2>Нет открытой заметки</h2>
        <p>Выберите заметку или создайте новую</p>
      </div>
    {/if}
  </main>
</div>

{#if showUpdate}
  <UpdateDialog applying={updateApplying} version={pendingUpdateVersion} onSkip={skipUpdate} onUpdate={() => void applyUpdate()} />
{/if}

{#if showWelcome}
  <div class="dialog-scrim" role="presentation">
    <div class="dialog welcome-dialog" role="dialog" aria-modal="true" aria-labelledby="welcome-title" aria-describedby="welcome-description">
      <h2 id="welcome-title">Модели для Speech Notes</h2>
      <p id="welcome-description">Для диктовки и расшифровки аудио достаточно скачать распознавание речи (39 МБ).</p>
      <p>Перевод · дополнительно, 300 МБ. Установите SpeechNotes Translate отдельно при выборе моделей или позже в настройках.</p>
      <div class="dialog-actions">
        <button onclick={() => finishWelcome(false)}>Позже</button>
        <button onclick={() => finishWelcome(true)}>Выбрать модели</button>
      </div>
    </div>
  </div>
{/if}

{#if chooseSource}
  <div class="dialog-scrim" role="presentation">
    <div class="dialog source-dialog" role="dialog" aria-modal="true" aria-labelledby="source-title">
      <h2 id="source-title">Источник звука</h2>
      <div class="source-options">
        <label><input type="radio" name="audio-source" value="microphone" bind:group={audioSource} /> Микрофон</label>
        <label><input type="radio" name="audio-source" value="system" bind:group={audioSource} /> Звук вкладки или системы</label>
        <label><input type="radio" name="audio-source" value="both" bind:group={audioSource} /> Микрофон и звук вкладки или системы</label>
      </div>
      <label class="source-diarization"><input type="checkbox" bind:checked={diarization} /> Разделение спикеров</label>
      {#if diarization}
        <p>После остановки записи приложение разделит реплики. При первом запуске загрузятся модели (24 МБ).</p>
      {/if}
      {#if audioSource !== 'microphone'}
        <p>В диалоге браузера выберите вкладку или экран и включите передачу звука. Эта возможность зависит от браузера и системы. Изображение не записывается.</p>
      {/if}
      <div class="dialog-actions">
        <button onclick={() => (chooseSource = false)}>Отмена</button>
        <button onclick={() => void startRecording()}>Начать</button>
      </div>
    </div>
  </div>
{/if}

{#if dialog}
  <div class="dialog-scrim" role="presentation" onclick={(event) => { if (event.target === event.currentTarget) { const dismiss = dialog?.onDismiss; dialog = null; dismiss?.(); } }}>
    <div class="dialog" role="alertdialog" aria-modal="true" aria-label={dialog.title}>
      <h2>{dialog.title}</h2>
      <p>{dialog.text}</p>
      <div class="dialog-actions">
        <button onclick={() => { const dismiss = dialog?.onDismiss; dialog = null; dismiss?.(); }}>Отмена</button>
        <button class={{ danger: dialog?.danger }} onclick={() => { const run = dialog?.run; if (run) { dialog = null; run(); } }}>{dialog?.confirm}</button>
      </div>
    </div>
  </div>
{/if}

{#if error || recoveryUrl}
  <div class={['snackbar', { 'snackbar-editor': !!active && !recording && !settings }]} role="alert">
    <span>{error || 'Аудиозапись не сохранена'}</span>
    {#if recoveryUrl}<a href={recoveryUrl} download="SpeechNotes-recording.webm">Скачать</a>
    {:else}<button onclick={() => (error = '')}>Закрыть</button>{/if}
  </div>
{/if}

<input
  bind:this={importInput}
  type="file"
  hidden
  onchange={(e) => { const file = e.currentTarget.files?.[0]; if (file) void importFile(file); e.currentTarget.value = ''; }}
/>

<!-- Камера на мобильных: системныйcapture-режим открывает приложение камеры. -->
<input
  bind:this={captureInput}
  type="file"
  accept="image/*"
  capture="environment"
  hidden
  onchange={(e) => { const file = e.currentTarget.files?.[0]; if (file) void importFile(file); e.currentTarget.value = ''; }}
/>
