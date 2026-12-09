<script lang="ts">
  // Material 3 Basic Dialog: контейнерная поверхность, скругление 28 dp (общий .dialog),
  // скрим через ::backdrop, текстовые действия с выделенным filled-подтверждением.
  export let applying = false;
  export let version: string | null = null;
  export let onSkip: () => void;
  export let onUpdate: () => void;
  function modal(node: HTMLDialogElement) {
    node.showModal();
    return { destroy: () => node.close() };
  }
</script>

<dialog class="dialog update-dialog" use:modal aria-labelledby="update-title" aria-describedby="update-description" on:cancel|preventDefault={() => { if (!applying) onSkip(); }}>
  <h2 id="update-title">Доступно обновление</h2>
  <p id="update-description">Новая версия SpeechNotes готова к установке. Заметки, аудиозаписи и модели сохранятся.</p>
  {#if version}<p class="update-version">Версия {version}</p>{/if}
  <div class="dialog-actions">
    <button disabled={applying} on:click={onSkip}>Пропустить</button>
    <button class="update-confirm" disabled={applying} on:click={onUpdate}>{applying ? 'Обновление…' : 'Обновить'}</button>
  </div>
</dialog>
