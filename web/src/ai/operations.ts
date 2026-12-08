// Порт ai/LocalAiRuntime.kt: операции, промпты и параметры генерации.
// Промпт = инструкция операции (system) + сырой текст заметки (user), без обвязки.
export type AiOperationId = 'PROOFREAD' | 'STRUCTURE' | 'CHECKLIST' | 'SHORTEN' | 'TITLE';

export type AiOperation = {
  id: AiOperationId;
  label: string;
  icon: string;
  running: string;
  instruction: string;
  maxNewTokens: number;
  // Границы отношения длины результата к источнику (после чистки).
  ratio: [number, number] | null;
  // Короткий источник для TITLE.
  sourceLimit?: number;
  requireSourceFacts: boolean;
};

export const RETRY_REMINDER = '\n\nНапоминание: в ответе должен быть только текст для вставки в заметку, без анализа и пояснений.';

export const AI_OPERATIONS: Record<AiOperationId, AiOperation> = {
  PROOFREAD: {
    id: 'PROOFREAD',
    label: 'Исправить ошибки',
    icon: 'check',
    running: 'Исправляем ошибки…',
    instruction: 'Исправь орфографические, грамматические и пунктуационные ошибки. Сохрани исходный язык, смысл, факты, имена, числа, ссылки и Markdown. Не сокращай и не пересказывай текст. Верни только исправленный текст без анализа, пояснений и служебных заголовков',
    maxNewTokens: 1024,
    ratio: [0.3, 2.5],
    requireSourceFacts: true,
  },
  STRUCTURE: {
    id: 'STRUCTURE',
    label: 'Структурировать текст',
    icon: 'account_tree',
    running: 'Структурируем текст…',
    instruction: 'Оформи текст как аккуратную заметку в Markdown: заголовки разделов и списки там, где это уместно. Сохрани исходный язык, смысл, факты, имена, числа и ссылки. Ничего не добавляй и не сокращай. Верни только оформленный текст без пояснений',
    maxNewTokens: 1024,
    ratio: [0.5, 2.2],
    requireSourceFacts: true,
  },
  CHECKLIST: {
    id: 'CHECKLIST',
    label: 'Создать чек-лист',
    icon: 'check_circle',
    running: 'Создаём чек-лист…',
    instruction: 'Преврати перечисленные в тексте задачи и действия в Markdown чек-лист: по одной задаче в строке, в виде «- [ ] задача». Сохрани исходный язык, факты, имена и числа. Существующие чекбоксы и их состояние («[x]» — выполнено) сохраняй как есть. Не выдумывай задачи из обычных абзацев: если во фрагменте нет явных задач, верни фрагмент без изменений. Верни только чек-лист без пояснений',
    maxNewTokens: 1024,
    ratio: [0.1, 4.0],
    requireSourceFacts: true,
  },
  SHORTEN: {
    id: 'SHORTEN',
    label: 'Сократить',
    icon: 'short_text',
    running: 'Сокращаем текст…',
    instruction: 'Сократи текст, сохранив главные мысли, факты, имена, числа и исходный язык. Верни только сокращённый текст без пояснений',
    maxNewTokens: 1024,
    ratio: [0.15, 1.05],
    requireSourceFacts: false,
  },
  TITLE: {
    id: 'TITLE',
    label: 'Создать заголовок',
    icon: 'title',
    running: 'Создаём заголовок…',
    instruction: 'Придумай короткий заголовок из 3–7 слов на языке текста. Верни только заголовок без кавычек и точки',
    maxNewTokens: 48,
    ratio: null,
    sourceLimit: 1200,
    requireSourceFacts: false,
  },
};

// Чанкинг длинных заметок: абзацы в группы заданного бюджета, код-фенсы не режутся.
export function splitIntoChunks(text: string, budgetChars = 1800): string[] {
  if (text.length <= budgetChars) return [text];
  const lines = text.split('\n');
  const chunks: string[] = [];
  let current: string[] = [];
  let size = 0;
  let inFence = false;
  for (const line of lines) {
    if (line.trimStart().startsWith('```')) inFence = !inFence;
    if (!inFence && size + line.length + 1 > budgetChars && current.length) {
      chunks.push(current.join('\n'));
      current = [];
      size = 0;
    }
    current.push(line);
    size += line.length + 1;
  }
  if (current.length) chunks.push(current.join('\n'));
  return chunks.filter((chunk) => chunk.trim().length > 0);
}
