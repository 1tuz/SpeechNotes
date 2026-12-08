<script lang="ts">
  import { onMount } from 'svelte';
  import NoteList from './components/NoteList.svelte';
  import EditorScreen from './screens/EditorScreen.svelte';
  import RecordingScreen from './screens/RecordingScreen.svelte';
  import SettingsScreen from './screens/SettingsScreen.svelte';
  import { db } from './db';
  import { attachments } from './attachments';
  import { fileKind, fileMime } from './file-kind';
  import { generatedTitle, type Note } from './notes';

  let notes: Note[] = [];
  let active: Note | null = null;
  let query = '';
  let creating = false;
  let error = '';
  let settings = false;
  let theme: 'system' | 'light' | 'dark' = 'system';
  let saveState: 'saving' | 'saved' | 'error' = 'saved';
  let saveQueue = Promise.resolve();
  let saveRevision = 0;
  let importKind: 'image' | 'audio' = 'image';
  let importInput: HTMLInputElement;
  let dialog: { title: string; text: string; confirm: string; danger: boolean; run: () => void } | null = null;

  let recording = false;
  let paused = false;
  let seconds = 0;
  let recorder: MediaRecorder | undefined;
  let stream: MediaStream | undefined;
  let chunks: Blob[] = [];
  let timer: ReturnType<typeof setInterval> | undefined;
  let recoveryUrl = '';
  let attachmentUrl = '';
  let attachmentKey = '';
  let attachmentVersion = 0;

  function setTheme(value: 'system' | 'light' | 'dark') {
    theme = value;
    document.documentElement.dataset.theme = value;
    try { localStorage.setItem('speech-notes-theme', value); } catch { error = 'Не удалось сохранить настройку темы.'; }
  }
  onMount(() => {
    try {
      const saved = localStorage.getItem('speech-notes-theme');
      if (saved === 'system' || saved === 'light' || saved === 'dark') { theme = saved; document.documentElement.dataset.theme = saved; }
    } catch {}
    void (async () => {
      try { notes = await db.notes.toArray(); navigator.storage?.persist?.().catch(() => {}); }
      catch { error = 'Не удалось открыть локальное хранилище.'; }
    })();
    return () => {
      attachmentVersion++;
      stream?.getTracks().forEach((track) => track.stop());
      if (timer) clearInterval(timer);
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
  }
  function openImport(kind: 'image' | 'audio') {
    importKind = kind;
    importInput.accept = kind === 'image' ? 'image/*' : 'audio/*,video/*,.mp3,.m4a,.aac,.wav,.flac,.ogg,.oga,.opus,.webm,.amr,.aif,.aiff,.mp4,.m4v,.mov,.mkv';
    importInput.click();
  }

  async function startRecording() {
    try {
      if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') throw new Error();
      stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      chunks = [];
      recorder = new MediaRecorder(stream);
      recorder.ondataavailable = (event) => { if (event.data.size) chunks.push(event.data); };
      recorder.onstop = async () => {
        const blob = new Blob(chunks, { type: recorder?.mimeType || 'audio/webm' });
        try {
          const attachment = await attachments.put(blob, 'recording');
          const note: Note = { id: crypto.randomUUID(), title: 'Аудиозапись', text: '', updatedAt: Date.now(), pinned: false, attachment };
          active = note;
          if (!(await save(note))) throw new Error('Note could not be saved');
          error = 'Заметка сохранена';
        } catch {
          if (recoveryUrl) URL.revokeObjectURL(recoveryUrl);
          recoveryUrl = URL.createObjectURL(blob);
          error = 'Не удалось сохранить аудиозапись. Скачайте её, прежде чем закрыть страницу.';
        } finally { stream?.getTracks().forEach((track) => track.stop()); }
      };
      recorder.start();
      recording = true; paused = false; seconds = 0; settings = false; creating = false;
      timer = setInterval(() => { if (!paused) seconds++; }, 1000);
    } catch { error = 'Не удалось начать запись. Проверьте доступ к микрофону и настройки браузера.'; }
  }
  function pauseRecording() {
    if (!recorder) return;
    if (paused) recorder.resume();
    else recorder.pause();
    paused = !paused;
  }
  function saveRecording() {
    if (!recorder) return;
    recording = false;
    recorder.stop();
    if (timer) clearInterval(timer);
    paused = false;
  }
  function cancelRecording() {
    dialog = {
      title: 'Отменить запись?',
      text: 'Запись будет удалена без сохранения.',
      confirm: 'Отменить',
      danger: true,
      run: () => {
        recorder?.stop();
        chunks = [];
        recording = false; paused = false;
        if (timer) clearInterval(timer);
        stream?.getTracks().forEach((track) => track.stop());
      },
    };
  }

  function handleDrop(event: DragEvent) {
    const file = event.dataTransfer?.files[0];
    if (file) { event.preventDefault(); void importFile(file); }
  }
  function handlePaste(event: ClipboardEvent) {
    const file = Array.from(event.clipboardData?.items || []).find((item) => item.kind === 'file' && item.type.startsWith('image/'))?.getAsFile();
    if (file) { event.preventDefault(); void importFile(file); }
  }
  $: {
    const key = active?.attachment?.id || (active?.audio ? 'legacy-' + active.id : '');
    if (key !== attachmentKey) { attachmentKey = key; void loadAttachment(active); }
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
</script>

<svelte:window on:dragover={(e) => { if (e.dataTransfer?.types.includes('Files')) e.preventDefault(); }} on:drop={handleDrop} on:paste={handlePaste} />
<div class="app">
  <aside class="sidebar" class:mobile-hidden={!!active || recording || settings}>
    <NoteList
      notes={notes}
      activeId={active?.id ?? null}
      query={query}
      creating={creating}
      onSearch={(value) => (query = value)}
      onToggleMenu={() => (creating = !creating)}
      onOpen={(note) => { active = note; settings = false; creating = false; }}
      onDictate={() => { creating = false; void startRecording(); }}
      onWrite={() => { creating = false; void create(); }}
      onImportImage={() => { creating = false; openImport('image'); }}
      onImportAudio={() => { creating = false; openImport('audio'); }}
      onTogglePin={togglePin}
      onShare={share}
      onExport={download}
      onRemove={removeNote}
      onSettings={() => { settings = true; creating = false; }}
    />
  </aside>
  <main class="workspace" class:mobile-hidden={!active && !recording && !settings}>
    {#if settings}
      <SettingsScreen theme={theme} onBack={() => (settings = false)} onTheme={setTheme} />
    {:else if recording}
      <RecordingScreen {seconds} {paused} onCancel={cancelRecording} onPause={pauseRecording} onSave={saveRecording} />
    {:else if active}
      <EditorScreen
        note={active}
        attachmentUrl={attachmentUrl}
        saveState={saveState}
        onBack={() => (active = null)}
        onUpdate={update}
        onRemove={() => active && removeNote(active)}
        onExport={() => active && download(active)}
        onError={(message) => (error = message)}
      />
    {:else}
      <div class="workspace-empty">Выберите заметку или создайте новую</div>
    {/if}
  </main>
</div>

{#if dialog}
  <!-- svelte-ignore a11y_no_static_element_interactions: закрываем диалог кликом по подложке -->
  <div class="dialog-scrim" on:click|self={() => (dialog = null)}>
    <div class="dialog" role="alertdialog" aria-modal="true" aria-label={dialog.title}>
      <h2>{dialog.title}</h2>
      <p>{dialog.text}</p>
      <div class="dialog-actions">
        <button on:click={() => (dialog = null)}>Отмена</button>
        <button class:danger={dialog?.danger} on:click={() => { const run = dialog?.run; if (run) { dialog = null; run(); } }}>{dialog?.confirm}</button>
      </div>
    </div>
  </div>
{/if}

{#if error || recoveryUrl}
  <div class="snackbar" role="alert">
    <span>{error || 'Аудиозапись не сохранена'}</span>
    {#if recoveryUrl}<a href={recoveryUrl} download="SpeechNotes-recording.webm">Скачать</a>
    {:else}<button on:click={() => (error = '')}>Закрыть</button>{/if}
  </div>
{/if}

<input
  bind:this={importInput}
  type="file"
  hidden
  on:change={(e) => { const file = e.currentTarget.files?.[0]; if (file) void importFile(file); e.currentTarget.value = ''; }}
/>
