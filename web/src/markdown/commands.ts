import { toggleEmphasisCommand, toggleInlineCodeCommand, toggleLinkCommand, toggleStrongCommand, wrapInBlockquoteCommand, wrapInBulletListCommand, wrapInHeadingCommand, wrapInOrderedListCommand } from '@milkdown/kit/preset/commonmark';
import { toggleStrikethroughCommand, toggleTaskListCommand } from '@milkdown/kit/preset/gfm';
import { redoCommand, undoCommand } from '@milkdown/kit/plugin/history';

// В Milkdown 7.24 команды — плагин-функции: .run назначается при создании редактора,
// после чего команду вызывают напрямую с payload.
export type EditorCommand = { run?: (payload?: any) => boolean };
export type EditorAction = { command: EditorCommand; argument?: unknown };

export const actions = {
  bold: { command: toggleStrongCommand },
  italic: { command: toggleEmphasisCommand },
  strike: { command: toggleStrikethroughCommand },
  code: { command: toggleInlineCodeCommand },
  link: (href: string): EditorAction => ({ command: toggleLinkCommand, argument: href }),
  unlink: { command: toggleLinkCommand, argument: '' },
  h1: { command: wrapInHeadingCommand, argument: 1 },
  h2: { command: wrapInHeadingCommand, argument: 2 },
  h3: { command: wrapInHeadingCommand, argument: 3 },
  paragraph: { command: wrapInHeadingCommand, argument: 0 },
  bullet: { command: wrapInBulletListCommand },
  ordered: { command: wrapInOrderedListCommand },
  tasks: { command: toggleTaskListCommand },
  quote: { command: wrapInBlockquoteCommand },
  undo: { command: undoCommand },
  redo: { command: redoCommand },
} satisfies Record<string, EditorAction | ((argument: string) => EditorAction)>;
