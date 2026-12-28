<script lang="ts">
  import { onDestroy, onMount, untrack } from 'svelte';
  import { Editor, editorViewCtx, rootCtx, defaultValueCtx } from '@milkdown/kit/core';
  import { commonmark } from '@milkdown/kit/preset/commonmark';
  import { gfm, taskCheckboxPlugin } from '@milkdown/kit/preset/gfm';
  import { history } from '@milkdown/kit/plugin/history';
  import { listener, listenerCtx } from '@milkdown/kit/plugin/listener';
  import { getMarkdown, replaceAll } from '@milkdown/kit/utils';
  import type { EditorAction } from './commands';

  interface Props {
    value?: string;
    editable?: boolean;
    onChange?: (markdown: string) => void;
    onSelection?: (hasTextSelection: boolean) => void;
  }

  let {
    value = '',
    editable = true,
    onChange = () => {},
    onSelection = () => {}
  }: Props = $props();

  let container = $state<HTMLDivElement>(undefined!);
  let editor: Editor | undefined = $state.raw();
  let lastMarkdown = untrack(() => value);
  let hasSelection = false;

  onMount(() => {
    void Editor.make()
      .config((ctx) => {
        ctx.set(rootCtx, container);
        ctx.set(defaultValueCtx, value);
        ctx.get(listenerCtx).markdownUpdated((_, markdown) => {
          lastMarkdown = markdown;
          onChange(markdown);
        });
      })
      .use(commonmark)
      .use(gfm)
      .use(taskCheckboxPlugin)
      .use(history)
      .use(listener)
      .create()
      .then((created) => {
        editor = created;
        setEditable(editable);
        syncSelection();
      });
    document.addEventListener('selectionchange', syncSelection);
  });
  onDestroy(() => {
    document.removeEventListener('selectionchange', syncSelection);
    void editor?.destroy();
    editor = undefined;
  });
  function syncSelection() {
    editor?.action((ctx) => {
      const { empty } = ctx.get(editorViewCtx).state.selection;
      if (empty === hasSelection) return;
      hasSelection = empty;
      onSelection(!empty);
    });
  }
  function setEditable(next: boolean) {
    editor?.action((ctx) => { ctx.get(editorViewCtx).setProps({ editable: () => next }); });
  }
  $effect(() => {
    if (editor) setEditable(editable);
  });

  export function run(action: EditorAction) {
    action.command.run?.(action.argument);
    container.querySelector<HTMLElement>('.ProseMirror')?.focus();
  }
  export function markdown(): string { return editor ? editor.action(getMarkdown()) : lastMarkdown; }
  export function replaceText(markdown: string) {
    if (markdown === lastMarkdown) return;
    lastMarkdown = markdown;
    editor?.action(replaceAll(markdown));
  }
  export function focusEditor() { container.querySelector<HTMLElement>('.ProseMirror')?.focus(); }
</script>

<div class="milkdown-host" bind:this={container}></div>

<style>
  .milkdown-host { display: flex; flex-direction: column; flex: 1; min-height: 0; }
  .milkdown-host :global(.milkdown) { outline: none; height: 100%; }
</style>
