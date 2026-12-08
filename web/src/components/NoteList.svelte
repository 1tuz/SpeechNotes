<script lang="ts">
  import Icon from '../Icon.svelte';
  import { generatedTitle, notePreview, sortedNotes, type Note } from '../notes';

  export let notes: Note[] = [];
  export let activeId: string | null = null;
  export let query = '';
  export let creating = false;
  export let sidebarOpen = true;
  export let onToggleSidebar: () => void = () => {};
  export let dictateAvailable = true;
  export let onSearch: (value: string) => void = () => {};
  export let onToggleMenu: () => void = () => {};
  export let onOpen: (note: Note) => void = () => {};
  export let onDictate: () => void = () => {};
  export let onWrite: () => void = () => {};
  export let onImportImage: () => void = () => {};
  export let onImportAudio: () => void = () => {};
  export let onCapture: () => void = () => {};
  export let onTogglePin: (note: Note) => void = () => {};
  export let onShare: (note: Note) => void = () => {};
  export let onExport: (note: Note) => void = () => {};
  export let onRemove: (note: Note) => void = () => {};
  export let onSettings: () => void = () => {};

  let menu: string | null = null;
  const timeFormat = new Intl.DateTimeFormat(document.documentElement.lang || undefined, { dateStyle: 'medium', timeStyle: 'short' });
  $: visible = sortedNotes(notes).filter((note) => `${note.title} ${note.text}`.toLocaleLowerCase().includes(query.toLocaleLowerCase()));
  function closeMenu() { menu = null; }
  function dismissOutside(event: PointerEvent) {
    if (menu && event.target instanceof Element && !event.target.closest('.more')) closeMenu();
  }
</script>

<svelte:window on:pointerdown={dismissOutside} on:keydown={(event) => { if (event.key === 'Escape') closeMenu(); }} />
<header class="top">
  <button class="icon sidebar-toggle" aria-label={sidebarOpen ? 'Скрыть список заметок' : 'Показать список заметок'} aria-expanded={sidebarOpen} title={sidebarOpen ? 'Скрыть список заметок' : 'Показать список заметок'} on:click={onToggleSidebar}><Icon name="side_navigation" /></button>
  <h1>SpeechNotes</h1>
  <div class="search">
    <Icon name="search" />
    <input aria-label="Поиск заметок" title="Поиск заметок (Ctrl или ⌘ + F)" placeholder="Поиск заметок" value={query} on:input={(e) => onSearch(e.currentTarget.value)} />
    {#if query}<button class="icon" aria-label="Очистить поиск" title="Очистить поиск" on:click={() => onSearch('')}><Icon name="close" /></button>{/if}
  </div>
  <button class="icon" aria-label="Настройки" title="Настройки" on:click={onSettings}><Icon name="settings" /></button>
</header>
<div class="list">
  {#if visible.length === 0}
    <div class="empty">
      <div class="empty-icon"><Icon name="mic" /></div>
      <p class="empty-title">{query ? 'Ничего не найдено' : 'Здесь пока пусто'}</p>
      <p class="empty-hint">{query ? 'Попробуйте изменить запрос' : 'Первая запись появится в этом списке'}</p>
    </div>
  {/if}
  {#each visible as note (note.id)}
    <div class="note-card" class:selected={activeId === note.id}>
      <button class="note-main" on:click={() => { closeMenu(); onOpen(note); }}>
        <span class="note-title">{note.title || generatedTitle(note.text) || 'Без названия'}{#if note.pinned} <span class="pin" aria-label="Закреплено"><Icon name="push_pin" /></span>{/if}</span>
        {#if notePreview(note.title, note.text)}<span class="preview">{notePreview(note.title, note.text)}</span>{/if}
        <time>{timeFormat.format(note.updatedAt)}</time>
      </button>
      <div class="more">
        <button class="icon" aria-label="Меню заметки" on:click={() => menu = menu === note.id ? null : note.id}><Icon name="more_vert" /></button>
        {#if menu === note.id}
          <div class="popup">
            <button on:click={() => { onTogglePin(note); closeMenu(); }}><Icon name="push_pin" /><span>{note.pinned ? 'Открепить' : 'Закрепить'}</span></button>
            <button on:click={() => { onShare(note); closeMenu(); }}><Icon name="share" /><span>Поделиться</span></button>
            <button on:click={() => { onExport(note); closeMenu(); }}><Icon name="download" /><span>Экспортировать</span></button>
            <button class="danger" on:click={() => { onRemove(note); closeMenu(); }}><Icon name="delete" /><span>Удалить</span></button>
          </div>
        {/if}
      </div>
    </div>
  {/each}
</div>
<button class="fab" class:open={creating} aria-label={creating ? 'Закрыть меню' : 'Создать заметку'} on:click={onToggleMenu}><Icon name={creating ? 'close' : 'add'} /><span>Создать заметку</span></button>
{#if creating}
  <button class="scrim" aria-label="Закрыть меню" on:click={onToggleMenu}></button>
  <div class="create-menu">
    {#if dictateAvailable}<button class="create-record" on:click={onDictate}><Icon name="mic" /><span>Диктовать</span></button>{/if}
    <button on:click={onWrite}><Icon name="edit_square" /><span>Написать</span></button>
    <button on:click={onCapture}><Icon name="photo_camera" /><span>Сделать снимок</span></button>
    <button on:click={onImportImage}><Icon name="document_scanner" /><span>Из изображения</span></button>
    <button on:click={onImportAudio}><Icon name="audio_file" /><span>Из аудиофайла</span></button>
  </div>
{/if}
