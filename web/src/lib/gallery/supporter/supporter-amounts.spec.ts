import {
  AMOUNTS,
  MIN_AMOUNT,
  addMonths,
  monthsFor,
  readKeyFromHash,
} from '#lib/gallery/supporter/supporter-amounts.ts';
import { describe, expect, it } from 'vitest';

describe('supporter amounts', () => {
  it('amount buttons map to 1/2/6/12/24 months', () => {
    expect(AMOUNTS.map((amount) => [amount, monthsFor(amount)])).toEqual([
      [5, 1],
      [10, 2],
      [30, 6],
      [50, 12],
      [100, 24],
    ]);
  });

  it('gifts under five euros give no supporter time, and three euros is the smallest gift', () => {
    expect([monthsFor(3), monthsFor(4), MIN_AMOUNT]).toEqual([0, 0, 3]);
  });

  it('adds calendar months, clamped to the end of the month', () => {
    expect(addMonths('2027-01-31', 1)).toBe('2027-02-28');
    expect(addMonths('2027-03-10', 2)).toBe('2027-05-10');
  });

  it('reads a key from the URL fragment', () => {
    expect(readKeyFromHash('#key=GS1-ABC')).toBe('GS1-ABC');
    expect(readKeyFromHash('#other=1')).toBeNull();
    expect(readKeyFromHash('')).toBeNull();
  });
});
