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
  let filter: 'all' | 'pinned' | 'audio' | 'image' = 'all';
  const timeFormat = new Intl.DateTimeFormat(document.documentElement.lang || undefined, { dateStyle: 'medium', timeStyle: 'short' });
  $: visible = sortedNotes(notes).filter((note) => {
    const matchesText = `${note.title} ${note.text}`.toLocaleLowerCase().includes(query.toLocaleLowerCase());
    const type = note.attachment?.type || '';
    return matchesText && (filter === 'all' || (filter === 'pinned' && note.pinned) || (filter === 'audio' && (Boolean(note.audio) || type.startsWith('audio/') || type.startsWith('video/'))) || (filter === 'image' && type.startsWith('image/')));
  });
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
  <a class="icon repo-link" href="https://github.com/1tuz/SpeechNotes" target="_blank" rel="noopener noreferrer" aria-label="Репозиторий Speech Notes на GitHub" title="Репозиторий на GitHub"><svg viewBox="0 0 24 24" aria-hidden="true"><path fill="currentColor" d="M12 .75a11.25 11.25 0 0 0-3.56 21.92c.56.1.77-.24.77-.54v-1.9c-3.14.68-3.8-1.33-3.8-1.33-.51-1.3-1.25-1.64-1.25-1.64-1.02-.7.08-.68.08-.68 1.13.08 1.73 1.16 1.73 1.16 1 1.72 2.64 1.22 3.28.93.1-.73.39-1.22.7-1.5-2.5-.29-5.14-1.25-5.14-5.57 0-1.23.44-2.24 1.16-3.03-.12-.29-.5-1.44.11-2.99 0 0 .95-.3 3.1 1.16a10.8 10.8 0 0 1 5.64 0c2.15-1.46 3.1-1.16 3.1-1.16.61 1.55.23 2.7.11 2.99.72.79 1.16 1.8 1.16 3.03 0 4.33-2.64 5.28-5.16 5.56.4.35.76 1.04.76 2.1v2.71c0 .3.2.65.78.54A11.25 11.25 0 0 0 12 .75Z" /></svg></a>
  <button class="icon" aria-label="Настройки" title="Настройки" on:click={onSettings}><Icon name="settings" /></button>
</header>
<div class="list">
  <div class="search-filters" aria-label="Фильтры заметок">
    {#each [{id:'all', label:'Все'}, {id:'pinned', label:'Закреплённые'}, {id:'audio', label:'Аудио'}, {id:'image', label:'Изображения'}] as item}
      <button class:filter-selected={filter === item.id} aria-pressed={filter === item.id} on:click={() => filter = item.id as typeof filter}>{item.label}</button>
    {/each}
  </div>
  {#if visible.length === 0}
    <div class="empty">
      <div class="empty-icon"><Icon name="mic" /></div>
      <p class="empty-title">{query || filter !== 'all' ? 'Ничего не найдено' : 'Здесь пока пусто'}</p>
      <p class="empty-hint">{query || filter !== 'all' ? 'Попробуйте изменить запрос или фильтр' : 'Первая запись появится в этом списке'}</p>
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
