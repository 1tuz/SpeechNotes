// AudioWorklet: микширует вход в моно, буферизует до 20 мс и шлёт в контроллер
// срезы Float32 и RMS-уровень окна (как WaveformMeter в Android: windowMillis=20).
class PcmCollector extends AudioWorkletProcessor {
  constructor() {
    super();
    this.size = Math.round(sampleRate * 0.02);
    this.buffer = new Float32Array(this.size);
    this.filled = 0;
  }
  process(inputs) {
    const input = inputs[0];
    if (!input || !input[0]) return true;
    const channels = input.length;
    for (let i = 0; i < input[0].length; i++) {
      let sample = 0;
      for (let c = 0; c < channels; c++) sample += input[c][i] || 0;
      this.buffer[this.filled++] = sample / channels;
      if (this.filled === this.size) {
        let sum = 0;
        for (let j = 0; j < this.size; j++) sum += this.buffer[j] * this.buffer[j];
        const slice = this.buffer.slice();
        this.port.postMessage({ rms: Math.sqrt(sum / this.size), slice }, [slice.buffer]);
        this.filled = 0;
      }
    }
    return true;
  }
}
registerProcessor('pcm-collector', PcmCollector);
