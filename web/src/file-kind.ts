export type FileKind = 'audio' | 'video' | 'image' | 'text' | 'unsupported';
const types: Record<string, string> = {
  mp3:'audio/mpeg', m4a:'audio/mp4', aac:'audio/aac', wav:'audio/wav', wave:'audio/wav', flac:'audio/flac', ogg:'audio/ogg', oga:'audio/ogg', opus:'audio/ogg', webm:'audio/webm', amr:'audio/amr', aiff:'audio/aiff', aif:'audio/aiff', mp4:'video/mp4', m4v:'video/mp4', mov:'video/quicktime', mkv:'video/x-matroska', jpg:'image/jpeg', jpeg:'image/jpeg', png:'image/png', webp:'image/webp', gif:'image/gif', heic:'image/heic', txt:'text/plain', md:'text/markdown'
};
export function fileKind(name: string, type: string): FileKind {
  const mime = type.toLowerCase();
  for (const kind of ['audio','video','image','text'] as const) if (mime.startsWith(kind + '/')) return kind;
  const ext = name.toLowerCase().split('.').pop() || '';
  const guessed = types[ext] || '';
  for (const kind of ['audio','video','image','text'] as const) if (guessed.startsWith(kind + '/')) return kind;
  return 'unsupported';
}
export function fileMime(name: string, type: string): string {
  return type && type !== 'application/octet-stream' ? type : types[name.toLowerCase().split('.').pop() || ''] || type;
}
