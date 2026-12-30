export type Request =
  | { action: 'installed' | 'remove' }
  | { action: 'download'; url: string }
  | { action: 'translate'; text: string; from: string; to: string };

export class WrenClient {
  private worker?: Worker;
  private cancel?: () => void;

  private async request<T>(message: Request, progress?: (percent: number) => void): Promise<T> {
    if (this.cancel) throw new Error('Подождите завершения текущей операции.');
    const worker = this.worker ??= new Worker(new URL('./wren.worker.ts', import.meta.url), { type: 'module' });
    return new Promise<T>((resolve, reject) => {
      this.cancel = () => reject(new DOMException('Отменено', 'AbortError'));
      worker.onmessage = ({ data }) => {
        if (typeof data.progress === 'number') { progress?.(data.progress); return; }
        this.cancel = undefined;
        if (data.error) reject(new Error(data.error));
        else resolve(data.result);
      };
      worker.onerror = () => {
        this.cancel = undefined;
        this.close();
        reject(new Error('Не удалось запустить Wren. Проверьте поддержку WebAssembly SIMD и доступную память.'));
      };
      worker.postMessage(message);
    });
  }

  download(url: string, progress?: (percent: number) => void) {
    return this.request<void>({ action: 'download', url }, progress);
  }
  installed() { return this.request<boolean>({ action: 'installed' }); }
  remove() { return this.request<void>({ action: 'remove' }); }
  translate(text: string, from: string, to: string) {
    return this.request<string>({ action: 'translate', text, from, to });
  }
  close() {
    this.worker?.terminate();
    this.worker = undefined;
    this.cancel?.();
    this.cancel = undefined;
  }
}
