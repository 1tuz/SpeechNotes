<script lang="ts">
  // Material 3 Basic Dialog: контейнерная поверхность, скругление 28 dp (общий .dialog),
  // скрим через ::backdrop, текстовые действия с выделенным filled-подтверждением.
  interface Props {
    applying?: boolean;
    version?: string | null;
    onSkip: () => void;
    onUpdate: () => void;
  }

  let {
    applying = false,
    version = null,
    onSkip,
    onUpdate
  }: Props = $props();
  function modal(node: HTMLDialogElement) {
    node.showModal();
    return () => node.close();
  }
</script>

<dialog class="dialog update-dialog" {@attach modal} aria-labelledby="update-title" aria-describedby="update-description" oncancel={(event) => { event.preventDefault(); if (!applying) onSkip(); }}>
  <h2 id="update-title">Доступно обновление</h2>
  <p id="update-description">Новая версия SpeechNotes готова к установке. Заметки, аудиозаписи и модели сохранятся.</p>
  {#if version}<p class="update-version">Версия {version}</p>{/if}
  <div class="dialog-actions">
    <button disabled={applying} onclick={onSkip}>Пропустить</button>
    <button class="update-confirm" disabled={applying} onclick={onUpdate}>{applying ? 'Обновление…' : 'Обновить'}</button>
  </div>
</dialog>
