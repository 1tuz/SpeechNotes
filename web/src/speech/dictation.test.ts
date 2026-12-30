import { afterEach, describe, expect, it, vi } from 'vitest';
import { DictationController, type DictationCallbacks } from './dictation';

vi.mock('../db', () => ({ db: { drafts: { put: vi.fn(async () => {}), delete: vi.fn(async () => {}) } } }));
vi.mock('../transcription', () => ({ models: [], releaseIdleFileRuntime: vi.fn(), transcriptWords: (words: Array<{text: string}>) => words.map(w => w.text).join(' '), loadAsrEngine: () => new Promise(() => {}), modelFile: () => new Promise(() => {}) }));

const callbacks: DictationCallbacks = { captureEnded: vi.fn(), level: vi.fn(), speech: vi.fn(), commit: vi.fn(), partial: vi.fn(), language: vi.fn(), error: vi.fn() };
class Track extends EventTarget {
  readyState = 'live';
  stop = vi.fn(() => { this.readyState = 'ended'; });
  end() { this.readyState = 'ended'; this.dispatchEvent(new Event('ended')); }
}
class Stream {
  constructor(public audio: Track[], public video: Track[] = []) {}
  getTracks() { return [...this.audio, ...this.video]; }
  getAudioTracks() { return this.audio; }
  getVideoTracks() { return this.video; }
}
class Context {
  audioWorklet = { addModule: async () => {} };
  createMediaStreamDestination() { return { stream: new Stream([new Track()]) }; }
  createMediaStreamSource() { return { connect: vi.fn() }; }
  createGain() { return { gain: { value: 1 }, connect: vi.fn() }; }
  close = vi.fn(async () => {});
  suspend = vi.fn(async () => {});
  resume = vi.fn(async () => {});
}
class Recorder {
  static isTypeSupported() { return true; }
  state = 'inactive';
  start() { this.state = 'recording'; }
  stop() { this.state = 'inactive'; }
  pause() { this.state = 'paused'; }
  resume() { this.state = 'recording'; }
}
afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); vi.clearAllMocks(); });
function setup(display: Stream, microphone = new Stream([new Track()])) {
  const getDisplayMedia = vi.fn(async () => display);
  const getUserMedia = vi.fn(async () => microphone);
  vi.stubGlobal('navigator', { mediaDevices: { getDisplayMedia, getUserMedia }, storage: {} });
  vi.stubGlobal('MediaRecorder', Recorder);
  vi.stubGlobal('MediaStream', class { constructor(public tracks: Track[]) {} });
  vi.stubGlobal('AudioContext', Context);
  vi.stubGlobal('AudioWorkletNode', class { port = { onmessage: null }; });
  return { getDisplayMedia, getUserMedia };
}

describe('источники диктовки', () => {
  it('для микрофона не запрашивает экран и освобождает микрофон', async () => {
    const mic = new Track();
    const { getDisplayMedia } = setup(new Stream([]), new Stream([mic]));
    const controller = new DictationController();
    await controller.start(callbacks);
    expect(getDisplayMedia).not.toHaveBeenCalled();
    await controller.cancel();
    expect(mic.stop).toHaveBeenCalledOnce();
  });
  it('при отсутствии аудио закрывает видеодорожку и не запрашивает микрофон', async () => {
    const video = new Track();
    const { getDisplayMedia, getUserMedia } = setup(new Stream([], [video]));
    const controller = new DictationController();
    await expect(controller.start(callbacks, 'both')).rejects.toThrow('Звук не передан');
    expect(getDisplayMedia).toHaveBeenCalledWith({ video: true, audio: true, systemAudio: 'include' });
    expect(getUserMedia).not.toHaveBeenCalled();
    expect(video.stop).toHaveBeenCalledOnce();
  });
  it('смешивает источники и сообщает об остановке демонстрации один раз', async () => {
    const audio = new Track(), video = new Track(), mic = new Track();
    setup(new Stream([audio], [video]), new Stream([mic]));
    const controller = new DictationController();
    await controller.start(callbacks, 'both');
    video.end(); audio.end();
    expect(callbacks.captureEnded).toHaveBeenCalledOnce();
    await controller.cancel();
    expect(audio.stop).toHaveBeenCalledOnce();
    expect(video.stop).toHaveBeenCalledOnce();
    expect(mic.stop).toHaveBeenCalledOnce();
  });
  it('закрывает демонстрацию при отказе в доступе к микрофону', async () => {
    const audio = new Track(), video = new Track();
    const { getUserMedia } = setup(new Stream([audio], [video]));
    getUserMedia.mockRejectedValueOnce(new Error('denied'));
    await expect(new DictationController().start(callbacks, 'both')).rejects.toThrow('Нет доступа к микрофону');
    expect(audio.stop).toHaveBeenCalledOnce();
    expect(video.stop).toHaveBeenCalledOnce();
  });
  it('дожидается итоговых слов, если обработка после остановки занимает больше трёх секунд', async () => {
    vi.useFakeTimers();
    setup(new Stream([]));
    const controller = new DictationController();
    const worker = {
      onmessage: (_event: { data: unknown }) => {},
      postMessage() {
        setTimeout(() => {
          worker.onmessage({ data: { type: 'events', ev: [{ type: 'commit', words: [{ text: 'тест' }] }] } });
          worker.onmessage({ data: { type: 'stopped' } });
        }, 4000);
      },
      terminate: vi.fn(),
    };
    (controller as unknown as { asr: unknown }).asr = worker;
    const result = controller.stop();
    await vi.advanceTimersByTimeAsync(4000);
    expect((await result).transcript).toBe('тест');
    expect(worker.terminate).toHaveBeenCalledOnce();
  });

});
