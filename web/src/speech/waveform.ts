// Порт WaveformMeter.kt: дБ-метр с адаптивным полом, АГС по недавнему пику и спадом за 330 мс.
const SILENCE_DB = -100;
const SCALE_LOW_DB = -48;
const SCALE_HIGH_DB = -8.4;

export class WaveformMeter {
  level = 0;
  private floorDb = Infinity;
  private peakDb = -Infinity;
  private lastTimeMillis = 0;
  private hasWindow = false;
  private readonly releasePerWindow: number;
  private readonly peakDecayPerWindow: number;
  private readonly floorRisePerWindow: number;

  constructor(
    private readonly windowMillis = 20,
    private readonly silenceDb = -60,
    private readonly gateAboveFloorDb = 10,
    private readonly floorRiseDbPerSecond = 3,
    private readonly peakRefDb = -12,
    private readonly minGainDb = -6,
    private readonly maxGainDb = 24,
    private readonly peakDecayDbPerSecond = 12,
    private readonly releaseMillis = 330,
  ) {
    this.releasePerWindow = windowMillis / releaseMillis;
    this.peakDecayPerWindow = (peakDecayDbPerSecond / 1000) * windowMillis;
    this.floorRisePerWindow = (floorRiseDbPerSecond / 1000) * windowMillis;
  }

  push(rms: number, timestampMillis: number) {
    const db = Number.isFinite(rms) && rms > 0 ? Math.min(Math.max(20 * Math.log10(rms), SILENCE_DB), 0) : SILENCE_DB;
    const windows = this.hasWindow ? Math.min(Math.max((timestampMillis - this.lastTimeMillis) / this.windowMillis, 1), 25) : 1;
    this.hasWindow = true;
    this.lastTimeMillis = timestampMillis;
    this.floorDb = db < this.floorDb ? db : Math.min(this.floorDb + this.floorRisePerWindow * windows, db);
    if (db < Math.max(this.silenceDb, this.floorDb + this.gateAboveFloorDb)) {
      this.level = Math.max(0, this.level - this.releasePerWindow * windows);
      return;
    }
    this.peakDb = Math.max(db, this.peakDb - this.peakDecayPerWindow * windows);
    const gainDb = Math.min(Math.max(this.peakRefDb - this.peakDb, this.minGainDb), this.maxGainDb);
    this.level = Math.min(Math.max((db + gainDb - SCALE_LOW_DB) / (SCALE_HIGH_DB - SCALE_LOW_DB), 0), 1);
  }

  reset() {
    this.level = 0;
    this.floorDb = Infinity;
    this.peakDb = -Infinity;
    this.lastTimeMillis = 0;
    this.hasWindow = false;
  }
}

// Геометрия и форма ряда из AudioWaveform.kt: сетка закреплена, полосы — «pill» с шириной 3–7 px
// на питче 14 px; высота каждой полосы — её доля от метра с фиксированным профилем ряда.
export const BAR_PITCH = 14;
export const BAR_MIN_WIDTH = 3;
export const BAR_MAX_WIDTH = 7;
export const BAR_MIN_HEIGHT = 5;
export const MAX_BARS = 128;

export function barShape(t: number, index: number): number {
  const middle = Math.sin(Math.PI * t);
  const character = 0.78 + 0.22 * fraction(index * 12.9898);
  return (0.5 + 0.5 * middle) * character;
}

function fraction(value: number): number {
  const v = Math.sin(value) * 43758.5453;
  return v - Math.floor(v);
}
