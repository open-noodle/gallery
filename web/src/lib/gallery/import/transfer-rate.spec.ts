import { TransferRate, formatTimeLeft } from '#lib/gallery/import/transfer-rate.ts';

describe('TransferRate', () => {
  it('waits for a few seconds of uploads before it answers', () => {
    const rate = new TransferRate();
    expect(rate.bytesPerSecond).toBeUndefined();
    rate.add(4000, 4000);
    expect(rate.bytesPerSecond).toBeUndefined();
    rate.add(1000, 1000);
    expect(rate.bytesPerSecond).toBe(1000);
  });

  it('follows the last minute', () => {
    const rate = new TransferRate();
    rate.add(60_000, 60_000);
    rate.add(600_000, 60_000);
    expect(rate.bytesPerSecond).toBe(10_000);
  });
});

describe('formatTimeLeft', () => {
  it.each([
    [5, '1 minute'],
    [59 * 60, '59 minutes'],
    [3600, '1 hour'],
    [2 * 3600 + 13 * 60, '2 hours 10 minutes'],
    [3600 + 58 * 60, '2 hours'],
  ])('shows %i seconds as %s', (seconds, text) => {
    expect(formatTimeLeft(seconds, 'en')).toBe(text);
  });
});
