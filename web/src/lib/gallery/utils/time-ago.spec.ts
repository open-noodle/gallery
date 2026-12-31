import { formatTimeAgo } from '#lib/gallery/utils/time-ago.ts';

const MINUTE = 60_000;
const ago = (ms: number) => new Date(Date.now() - ms).toISOString();

describe('formatTimeAgo', () => {
  beforeEach(() => void vi.useFakeTimers({ now: new Date('2026-12-30T12:00:00Z') }));
  afterEach(() => void vi.useRealTimers());

  it('says it in the language it is given', () => {
    expect(formatTimeAgo(ago(10 * 24 * 60 * MINUTE), 'en')).toBe('10d ago');
    expect(formatTimeAgo(ago(10 * 24 * 60 * MINUTE), 'hu')).toBe('10 napja');
    expect(formatTimeAgo(ago(3 * 60 * MINUTE), 'de')).toBe('vor 3 Std.');
  });

  it('counts minutes up to an hour, hours up to a day, then days', () => {
    expect(formatTimeAgo(ago(59 * MINUTE), 'hu')).toBe('59 perce');
    expect(formatTimeAgo(ago(60 * MINUTE), 'hu')).toBe('1 órája');
    expect(formatTimeAgo(ago(24 * 60 * MINUTE), 'hu')).toBe('1 napja');
  });

  it('never speaks of the future, not for this very moment nor for a server clock that runs ahead', () => {
    expect(formatTimeAgo(ago(0), 'hu')).toBe('0 perce');
    expect(formatTimeAgo(ago(-5 * MINUTE), 'hu')).toBe('0 perce');
  });
});
