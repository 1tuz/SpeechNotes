
// Общий wasm-модуль движка: tinylid — часть tinyasr (tinylid.h в той же библиотеке),
// поэтому воркер определения языка инстанцирует тот же файл, что и воркер распознавания.
// relaxed-SIMD сборка (int8 dot product для int4-слоёв) там, где браузер её поддерживает,
// иначе plain SIMD128; файл лежит в precache сервис-воркера.
export async function fetchAsrWasm(): Promise<ArrayBuffer> {
  const base = `${import.meta.env.BASE_URL}asr/`;
  for (const name of ['tinyasr-relaxed.wasm', 'tinyasr.wasm']) {
    const response = await fetch(`${base}${name}`).catch(() => null);
    if (!response?.ok) continue;
    const bytes = await response.arrayBuffer();
    if (WebAssembly.validate(bytes)) return bytes;
  }
  throw new Error('Не удалось загрузить движок распознавания.');
}
