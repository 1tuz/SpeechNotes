// Порт ai/AiOutputValidator.kt: чистка вывода, отбраковка «разбора вместо текста»,
// контроль длины и сохранность фактов. Не доверяем модели без проверки.
import type { AiOperation } from './operations';

const commentaryLabels = /^\s*(?:вот|here(?:'s| is)|исправленный|отредактированный|структурированный|сокращённый|результат|проверенный|итоговый|final|result|corrected|edited)\b[^а-яa-z\n]{0,40}/i;
const leakedTags = /<\/?(?:system|instruction|user|assistant|context|input|output)>/i;
const listMarkers = /^\s*(?:[-*+]\s+|\d+[.)]\s+|#{1,6}\s+|>\s*)+/;

export function cleanOutput(raw: string): string {
  let output = raw.replace(/<think>[\s\S]*?<\/think>/gi, '').replace(/<think>[\s\S]*$/i, '').trim();
  // Разворот лишнего код-фенса вокруг всего ответа.
  const fenced = output.match(/^```(?:\w+)?\n([\s\S]*?)\n?```$/);
  if (fenced) output = fenced[1].trim();
  return output;
}

export function cleanTitle(raw: string): string {
  let title = cleanOutput(raw).split('\n').map((line) => line.trim()).find((line) => line.length > 0) || '';
  title = title
    .replace(listMarkers, '')
    .replace(/^\[([ xX])\]\s*/, '')
    .replace(/^[☐☑●■◦•\-*]+\s*/, '')
    .replace(/^["«'\"„\s]+|["»'\"“.\s]+$/g, '')
    .trim();
  const words = title.split(/\s+/).filter(Boolean);
  if (words.length > 7) title = words.slice(0, 7).join(' ');
  if (title.length > 80) title = title.slice(0, 80).replace(/\s+\S*$/, '').trim();
  return title.replace(/[.…]+$/, '').trim();
}

function ratioOk(operation: AiOperation, source: string, output: string): boolean {
  if (!operation.ratio) return true;
  const [min, max] = operation.ratio;
  const ratio = output.length / Math.max(source.length, 1);
  // Для длинных источников сжимающие операции требуют пропорциональности сильнее.
  if (operation.id === 'PROOFREAD' && source.length >= 40) return ratio >= 0.5 && ratio <= 1.6;
  return ratio >= min && ratio <= max;
}

function missingFacts(source: string, output: string): string | null {
  const urls = source.match(/https?:\/\/[^\s)\]]+/g) || [];
  if (urls.some((url) => !output.includes(url.replace(/[),.]+$/, '')))) return 'ссылки';
  const numbers = new Set((source.match(/\d[\d\s.,:/-]{0,15}\d|\b\d+\b/g) || []).map((value) => value.trim()).filter((value) => value.length >= 2));
  const lost = [...numbers].filter((value) => !output.replace(/\s+/g, ' ').includes(value.replace(/\s+/g, ' ')));
  if (numbers.size && lost.length > Math.min(2, Math.ceil(numbers.size / 4))) return 'числа';
  return null;
}

function scriptProfile(text: string): { cyrillic: number; latin: number } {
  const cyrillic = (text.match(/[а-яё]/gi) || []).length;
  const latin = (text.match(/[a-z]/gi) || []).length;
  return { cyrillic, latin };
}

export function rejectionReason(operation: AiOperation, source: string, output: string): string | null {
  if (!output.trim()) return 'Пустой ответ модели.';
  if (leakedTags.test(output) || commentaryLabels.test(output)) return 'Модель ответила разбором вместо текста.';
  if (operation.id === 'TITLE') {
    const title = cleanTitle(output);
    if (!title) return 'Модель не вернула заголовок.';
    return null;
  }
  if (!ratioOk(operation, source, output)) return 'Изменилась длина текста сверх допустимой.';
  if (operation.requireSourceFacts) {
    const lost = missingFacts(source, output);
    if (lost) return `Потеряны ${lost} из исходного текста.`;
  }
  const sourceProfile = scriptProfile(source);
  const outputProfile = scriptProfile(output);
  if (sourceProfile.cyrillic > sourceProfile.latin * 2 && outputProfile.latin > outputProfile.cyrillic) return 'Сменился алфавит текста.';
  return null;
}
