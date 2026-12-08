<script lang="ts">
  import { onMount, tick } from 'svelte';
  import Icon from './Icon.svelte';
  import { db } from './db';
  import { attachments } from './attachments';
  import { fileKind, fileMime } from './file-kind';
  import { generatedTitle, notePreview, sortedNotes, wrapSelection, type Note } from './notes';
  let notes: Note[] = [];
  let active: Note | null = null;
  let query = '';
  let menu: string | null = null;
  let creating = false;
  let error = '';
  let recording = false;
  let paused = false;
  let seconds = 0;
  let recorder: MediaRecorder | undefined;
  let stream: MediaStream | undefined;
  let chunks: Blob[] = [];
  let timer: ReturnType<typeof setInterval> | undefined;
  let attachmentUrl = '';
  let recoveryUrl = '';
  let attachmentKey = '';
  let attachmentVersion = 0;
  let fileInput: HTMLInputElement;
  let editorInput: HTMLTextAreaElement;
  let selectionStart = 0;
  let selectionEnd = 0;
  let editorMenu = false;
  let ocrBusy = false;
  let ocrStatus = '';
  let ocrResult = '';
  let ocrNoteId = '';
  async function runOcr(note: Note) { if (ocrBusy || !note.attachment) return; ocrBusy = true; ocrNoteId = note.id; ocrResult = ''; try { const image = await attachments.get(note.attachment); const { recognizeImage } = await import('./ocr'); ocrResult = await recognizeImage(image, value => ocrStatus = value); ocrStatus = ocrResult ? 'Распознавание завершено' : 'Текст не найден'; } catch (reason) { ocrStatus = ''; error = reason instanceof Error ? `Не удалось распознать изображение: ${reason.message}` : 'Не удалось распознать изображение.'; } finally { ocrBusy = false; } }
  function insertOcr() { if (!active || active.id !== ocrNoteId || !ocrResult) return; update('text', [active.text.trimEnd(), ocrResult].filter(Boolean).join('\n\n')); ocrResult = ''; ocrStatus = ''; }
  let transcribing = false;
  let transcriptionStatus = '';
  let transcriptionResult = '';
  let transcriptionNoteId = '';
  async function transcribe(note: Note) { if (transcribing) return; transcribing = true; transcriptionResult = ''; transcriptionNoteId = note.id; try { const audio = note.attachment ? await attachments.get(note.attachment) : note.audio; if (!audio) throw new Error('Аудиозапись не найдена.'); const { transcribeFile } = await import('./transcription'); transcriptionResult = await transcribeFile(audio, value => transcriptionStatus = value); transcriptionStatus = transcriptionResult ? 'Распознавание завершено' : 'Речь не обнаружена'; } catch (reason) { transcriptionStatus = ''; error = reason instanceof Error ? reason.message : 'Не удалось распознать аудио.'; } finally { transcribing = false; } }
  function insertTranscription() { if (!active || active.id !== transcriptionNoteId || !transcriptionResult) return; update('text', [active.text.trimEnd(), transcriptionResult].filter(Boolean).join('\n\n')); transcriptionResult = ''; transcriptionStatus = ''; }
  let settings = false;
  let theme: 'system' | 'light' | 'dark' = 'system';
  function setTheme(value: 'system' | 'light' | 'dark') { theme = value; document.documentElement.dataset.theme = value; try { localStorage.setItem('speech-notes-theme', value); } catch { error = 'Не удалось сохранить настройку темы.'; } }
  let saveState: 'saving' | 'saved' | 'error' = 'saved';
  let saveQueue = Promise.resolve();
  let saveRevision = 0;
  function captureSelection() { selectionStart = editorInput.selectionStart; selectionEnd = editorInput.selectionEnd; }
  async function format(before: string, after = '') { if (!active) return; const result = wrapSelection(active.text, selectionStart, selectionEnd, before, after); update('text', result.text); await tick(); editorInput.focus(); editorInput.setSelectionRange(result.start, result.end); captureSelection(); }
  $: visible = sortedNotes(notes).filter(n => `${n.title} ${n.text}`.toLocaleLowerCase().includes(query.toLocaleLowerCase()));
  $: { const key = active?.attachment?.id || (active?.audio ? 'legacy-' + active.id : ''); if (key !== attachmentKey) { attachmentKey = key; void loadAttachment(active); } }
  async function loadAttachment(note: Note | null) { const version = ++attachmentVersion; if (attachmentUrl) URL.revokeObjectURL(attachmentUrl); attachmentUrl = ''; if (!note) return; try { const data = note.attachment ? await attachments.get(note.attachment) : note.audio; if (data && version === attachmentVersion) attachmentUrl = URL.createObjectURL(data); } catch { if (version === attachmentVersion) error = 'Не удалось открыть вложение.'; } }
  onMount(() => { try { const saved = localStorage.getItem('speech-notes-theme'); if (saved === 'system' || saved === 'light' || saved === 'dark') { theme = saved; document.documentElement.dataset.theme = saved; } } catch {} void (async () => { try { notes = await db.notes.toArray(); navigator.storage?.persist?.().catch(() => {}); } catch { error = 'Не удалось открыть локальное хранилище.'; } })(); return () => { attachmentVersion++; stream?.getTracks().forEach(t => t.stop()); if (timer) clearInterval(timer); if (attachmentUrl) URL.revokeObjectURL(attachmentUrl); if (recoveryUrl) URL.revokeObjectURL(recoveryUrl); }; });
  async function save(note: Note) { const revision = ++saveRevision; saveState = 'saving'; notes = [...notes.filter(n => n.id !== note.id), note]; saveQueue = saveQueue.catch(() => {}).then(async () => { await db.notes.put(note); }); try { await saveQueue; if (revision === saveRevision) saveState = 'saved'; return true; } catch { if (revision === saveRevision) saveState = 'error'; error = 'Не удалось сохранить заметку. Проверьте доступное место.'; return false; } }
  async function create() { const note: Note = { id: crypto.randomUUID(), title: '', text: '', updatedAt: Date.now(), pinned: false }; active = note; settings = false; creating = false; await save(note); }
  function update(field: 'title' | 'text', value: string) { if (!active) return; active = { ...active, [field]: value, updatedAt: Date.now() }; void save(active); }
  async function togglePin(note: Note) { const changed = {...note, pinned: !note.pinned}; if (active?.id === note.id) active = changed; menu = null; await save(changed); }
  async function remove(note: Note) { menu = null; if (!confirm('Удалить заметку?')) return; try { await saveQueue.catch(() => {}); await db.notes.delete(note.id); if (note.attachment) await attachments.remove(note.attachment).catch(() => {}); notes = notes.filter(n => n.id !== note.id); if (active?.id === note.id) active = null; } catch { error = 'Не удалось удалить заметку.'; } }
  function download(note: Note) { const a = document.createElement('a'); const url = URL.createObjectURL(new Blob([note.text], {type:'text/markdown'})); a.href = url; a.download = `${note.title || generatedTitle(note.text) || 'Заметка'}.md`; a.click(); setTimeout(() => URL.revokeObjectURL(url), 1000); }
  async function importFile(file: File) { try { let note: Note; const kind = fileKind(file.name, file.type); if (kind === 'text') { const text = await file.text(); note = {id: crypto.randomUUID(), title: generatedTitle(text), text, updatedAt: Date.now(), pinned: false}; } else if (kind === 'image' || kind === 'audio' || kind === 'video') { const media = file.slice(0, file.size, fileMime(file.name, file.type)); const attachment = await attachments.put(media, file.name); note = {id: crypto.randomUUID(), title: file.name || (kind === 'image' ? 'Изображение' : 'Аудиозапись'), text: '', updatedAt: Date.now(), pinned: false, attachment}; } else { error = 'Этот формат пока не поддерживается.'; return; } active = note; settings = false; creating = false; await save(note); } catch { error = 'Не удалось импортировать файл. Проверьте доступное место.'; } }
  async function startRecording() { try { if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') throw new Error(); stream = await navigator.mediaDevices.getUserMedia({ audio: true }); chunks = []; recorder = new MediaRecorder(stream); recorder.ondataavailable = e => { if (e.data.size) chunks.push(e.data); }; recorder.onstop = async () => { const blob = new Blob(chunks, { type: recorder?.mimeType || 'audio/webm' }); try { const attachment = await attachments.put(blob, 'recording'); const note: Note = { id: crypto.randomUUID(), title: 'Аудиозапись', text: '', updatedAt: Date.now(), pinned: false, attachment }; active = note; if (!await save(note)) throw new Error('Note could not be saved'); } catch { if (recoveryUrl) URL.revokeObjectURL(recoveryUrl); recoveryUrl = URL.createObjectURL(blob); error = 'Не удалось сохранить аудиозапись. Скачайте её, прежде чем закрыть страницу.'; } finally { stream?.getTracks().forEach(t => t.stop()); } }; recorder.start(); recording = true; settings = false; creating = false; seconds = 0; timer = setInterval(() => { if (!paused) seconds++; }, 1000); } catch { error = 'Не удалось начать запись. Проверьте доступ к микрофону и настройки браузера.'; } }
  function pauseRecording() { if (!recorder) return; if (paused) recorder.resume(); else recorder.pause(); paused = !paused; }
  function stopRecording() { recorder?.stop(); if (timer) clearInterval(timer); recording = false; paused = false; }
  function handleDrop(e: DragEvent) { const file = e.dataTransfer?.files[0]; if (file) { e.preventDefault(); void importFile(file); } }
  function handlePaste(e: ClipboardEvent) { const file = Array.from(e.clipboardData?.items || []).find(item => item.kind === 'file' && item.type.startsWith('image/'))?.getAsFile(); if (file) { e.preventDefault(); void importFile(file); } }
</script>
<svelte:window on:dragover={(e) => { if (e.dataTransfer?.types.includes('Files')) e.preventDefault(); }} on:drop={handleDrop} on:paste={handlePaste}/>
<div class="app">
  <aside class:mobile-hidden={!!active || recording || settings} class="sidebar">
    <header class="top"><h1>SpeechNotes</h1><button class="icon" aria-label="Настройки" title="Настройки" on:click={() => { settings = true; creating = false; }}><Icon name="settings" /></button></header>
    <div class="search"><Icon name="search" /><input aria-label="Поиск заметок" placeholder="Поиск заметок" bind:value={query}/>{#if query}<button class="icon" aria-label="Очистить поиск" on:click={() => query = ''}><Icon name="close" /></button>{/if}</div>
    <div class="list">
      {#if visible.length === 0}<div class="empty">{query ? 'Ничего не найдено' : 'Заметок пока нет'}</div>{/if}
      {#each visible as note (note.id)}
        <div class:selected={active?.id === note.id} class="note-card">
          <button class="note-main" on:click={() => { active = note; settings = false; selectionStart = 0; selectionEnd = 0; menu = null; }}><span class="note-title">{note.title || generatedTitle(note.text) || 'Без названия'} {#if note.pinned}<span class="pin" aria-label="Закреплено"><Icon name="push_pin" /></span>{/if}</span>{#if notePreview(note.title, note.text)}<span class="preview">{notePreview(note.title, note.text)}</span>{/if}<time>{new Intl.DateTimeFormat(undefined, {dateStyle:'medium', timeStyle:'short'}).format(note.updatedAt)}</time></button>
          <div class="more"><button class="icon" aria-label="Действия с заметкой" on:click={() => menu = menu === note.id ? null : note.id}><Icon name="more_vert" /></button>{#if menu === note.id}<div class="popup"><button on:click={() => togglePin(note)}>{note.pinned ? 'Открепить' : 'Закрепить'}</button><button on:click={() => { download(note); menu = null; }}>Экспортировать</button><button on:click={() => remove(note)}>Удалить</button></div>{/if}</div>
        </div>
      {/each}
    </div>
    <button class="fab" aria-label="Создать заметку" on:click={() => creating = !creating}><Icon name={creating ? "close" : "add"} /></button>
    {#if creating}<button class="scrim" aria-label="Закрыть меню" on:click={() => creating = false}></button><div class="create-menu"><button on:click={() => fileInput.click()}><Icon name="document_scanner" /><span>Импорт файла</span></button><button on:click={create}><Icon name="edit_note" /><span>Написать</span></button><button class="create-record" on:click={startRecording}><Icon name="mic" /><span>Записать аудио</span></button></div>{/if}
    <input bind:this={fileInput} type="file" accept="text/*,.md,.txt,image/*,audio/*,video/*,.mp3,.m4a,.aac,.wav,.flac,.ogg,.oga,.opus,.webm,.amr,.aif,.aiff,.mp4,.m4v,.mov,.mkv" hidden on:change={(e) => { const file = e.currentTarget.files?.[0]; if (file) void importFile(file); e.currentTarget.value = ''; }}/>
  </aside>
  <main class:mobile-hidden={!active && !recording && !settings} class="workspace">
    {#if settings}
      <header class="editor-top"><button class="icon" aria-label="Назад" on:click={() => settings = false}><Icon name="arrow_back" /></button><span class="settings-title">Настройки</span></header>
      <section class="settings-content" aria-labelledby="appearance-heading"><h2 id="appearance-heading">Внешний вид</h2><p class="settings-description">Тема приложения</p><div class="theme-options" role="radiogroup" aria-label="Тема приложения"><label><input type="radio" name="theme" checked={theme === 'system'} on:change={() => setTheme('system')} /> Как в системе</label><label><input type="radio" name="theme" checked={theme === 'light'} on:change={() => setTheme('light')} /> Светлая</label><label><input type="radio" name="theme" checked={theme === 'dark'} on:change={() => setTheme('dark')} /> Тёмная</label></div></section>
    {:else if recording}
      <header class="editor-top"><button class="icon" aria-label="Назад" on:click={stopRecording}><Icon name="arrow_back" /></button><span>Запись</span></header><div class="recorder"><div class="record-dot"></div><div class="clock">{String(Math.floor(seconds / 60)).padStart(2,'0')}:{String(seconds % 60).padStart(2,'0')}</div><p>Запись аудио</p><p class="muted">Распознавание речи пока недоступно</p><div class="record-actions"><button on:click={pauseRecording}>{paused ? 'Продолжить' : 'Пауза'}</button><button class="primary" on:click={stopRecording}>Сохранить</button></div></div>
    {:else if active}
      <header class="editor-top"><button class="icon back" aria-label="Назад" on:click={() => active = null}><Icon name="arrow_back" /></button><span class="editor-label"><span class="saved" class:save-error={saveState === 'error'}>{#if saveState === 'saved'}<Icon name="check_circle" /> Сохранено{:else if saveState === 'saving'}Сохранение…{:else}Не сохранено{/if}</span></span><button class="icon" aria-label="Копировать" title="Копировать" disabled={!active.text} on:click={() => navigator.clipboard.writeText(active?.text || '').catch(() => error = 'Не удалось скопировать текст.')}><Icon name="content_copy" /></button><button class="icon" aria-label="Экспортировать" title="Экспортировать" on:click={() => active && download(active)}><Icon name="save_alt" /></button><div class="editor-menu"><button class="icon" aria-label="Действия с заметкой" aria-expanded={editorMenu} on:click={() => editorMenu = !editorMenu}><Icon name="more_vert" /></button>{#if editorMenu}<div class="popup"><button on:click={() => { editorMenu = false; if (active) remove(active); }}>Удалить</button></div>{/if}</div></header>
      <div class="editor"><input class="title" aria-label="Название заметки" placeholder="Название" value={active.title} on:input={(e) => update('title', e.currentTarget.value)} />{#if attachmentUrl}{#if active.attachment?.type.startsWith('image/')}<img class="attachment-image" src={attachmentUrl} alt={active.attachment.name || 'Изображение'} />{:else if active.attachment?.type.startsWith('video/')}<!-- svelte-ignore a11y_media_has_caption: user-provided videos have no caption source -->
<video controls src={attachmentUrl}></video>{:else}<audio controls src={attachmentUrl}></audio>{/if}<a class="attachment-download" href={attachmentUrl} download={active.attachment?.name || 'recording.webm'}>Скачать вложение</a>{#if active.attachment?.type.startsWith('image/')}<div class="transcription-controls"><button class="transcribe-button" disabled={ocrBusy} on:click={() => active && runOcr(active)}>{ocrBusy && ocrNoteId === active.id ? 'Распознавание…' : 'Распознать текст'}</button>{#if ocrNoteId === active.id && ocrStatus}<span role="status">{ocrStatus}</span>{/if}</div>{#if ocrNoteId === active.id && ocrResult}<section class="transcription-result" aria-label="Результат распознавания изображения"><h2>Текст изображения</h2><p>{ocrResult}</p><button class="transcribe-button" on:click={insertOcr}>Добавить в заметку</button></section>{/if}{/if}{#if active.audio || active.attachment?.type.startsWith('audio/') || active.attachment?.type.startsWith('video/')}<div class="transcription-controls"><button class="transcribe-button" disabled={transcribing} on:click={() => active && transcribe(active)}>{transcribing && transcriptionNoteId === active.id ? 'Распознавание…' : 'Распознать речь'}</button>{#if transcriptionNoteId === active.id && transcriptionStatus}<span role="status">{transcriptionStatus}</span>{/if}</div>{#if transcriptionNoteId === active.id && transcriptionResult}<section class="transcription-result" aria-label="Результат распознавания"><h2>Текст записи</h2><p>{transcriptionResult}</p><button class="transcribe-button" on:click={insertTranscription}>Добавить в заметку</button></section>{/if}{/if}{/if}<textarea bind:this={editorInput} aria-label="Текст заметки" placeholder="Начните писать…" value={active.text} on:input={(e) => { update('text', e.currentTarget.value); captureSelection(); }} on:select={captureSelection} on:keyup={captureSelection} on:click={captureSelection}></textarea><div class="editor-toolbar" aria-label="Форматирование"><button class="icon" aria-label="Полужирный" title="Полужирный" disabled={selectionStart === selectionEnd} on:mousedown={(e) => e.preventDefault()} on:click={() => format('**', '**')}><Icon name="format_bold" /></button><button class="icon" aria-label="Курсив" title="Курсив" disabled={selectionStart === selectionEnd} on:mousedown={(e) => e.preventDefault()} on:click={() => format('*', '*')}><Icon name="format_italic" /></button><button class="icon" aria-label="Маркированный список" title="Маркированный список" on:mousedown={(e) => e.preventDefault()} on:click={() => format('- ')}><Icon name="format_list_bulleted" /></button><button class="icon" aria-label="Контрольный список" title="Контрольный список" on:mousedown={(e) => e.preventDefault()} on:click={() => format('- [ ] ')}><Icon name="checklist" /></button></div></div>
    {:else}<div class="workspace-empty">Выберите заметку или создайте новую</div>{/if}
  </main>
</div>
{#if error || recoveryUrl}<div class="snackbar" role="alert"><span>{error || 'Аудиозапись не сохранена'}</span>{#if recoveryUrl}<a href={recoveryUrl} download="SpeechNotes-recording.webm">Скачать</a>{/if}{#if !recoveryUrl}<button on:click={() => error = ''}>Закрыть</button>{/if}</div>{/if}
