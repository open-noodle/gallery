const WINDOW_MS = 60_000;
const MIN_SAMPLE_MS = 5000;

/**
How fast the import has been going lately, in bytes per second. It is fed the time each file took,
so pauses do not count, and old samples drop out as the mix of photos and videos changes.
*/
export class TransferRate {
  #samples: Array<{ bytes: number; ms: number }> = [];

  add(bytes: number, ms: number): void {
    this.#samples.push({ bytes, ms });
    let total = this.#samples.reduce((sum, sample) => sum + sample.ms, 0);
    while (this.#samples.length > 1 && total - this.#samples[0].ms >= WINDOW_MS) {
      total -= this.#samples.shift()!.ms;
    }
  }

  /** Undefined until there is enough to go on. */
  get bytesPerSecond(): number | undefined {
    const ms = this.#samples.reduce((sum, sample) => sum + sample.ms, 0);
    const bytes = this.#samples.reduce((sum, sample) => sum + sample.bytes, 0);
    return ms >= MIN_SAMPLE_MS && bytes > 0 ? (bytes / ms) * 1000 : undefined;
  }
}

/** "5 minutes", "2 hours 10 minutes" */
export function formatTimeLeft(seconds: number, locale?: string): string {
  const unit = (value: number, name: 'hour' | 'minute') =>
    new Intl.NumberFormat(locale, { style: 'unit', unit: name, unitDisplay: 'long' }).format(value);
  const minutes = Math.max(1, Math.round(seconds / 60));
  if (minutes < 60) {
    return unit(minutes, 'minute');
  }
  // Beyond an hour, to the nearest ten minutes: the estimate is no better than that.
  const rounded = Math.round(minutes / 10) * 10;
  const hours = Math.floor(rounded / 60);
  return rounded % 60 === 0 ? unit(hours, 'hour') : `${unit(hours, 'hour')} ${unit(rounded % 60, 'minute')}`;
}
