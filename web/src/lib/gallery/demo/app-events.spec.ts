import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { trackAppEvent } from './app-events.ts';

describe('trackAppEvent', () => {
  beforeEach(() => void vi.useFakeTimers());
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('resolves once the event is received', async () => {
    const track = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('umami', { track });
    await trackAppEvent('App QR scanned', { device: 'ios' });
    expect(track).toHaveBeenCalledExactlyOnceWith('App QR scanned', { device: 'ios' });
  });

  it('waits for a tracker that loads after the page', async () => {
    const track = vi.fn().mockResolvedValue(undefined);
    const sent = trackAppEvent('App QR scanned', {});
    await vi.advanceTimersByTimeAsync(200);
    vi.stubGlobal('umami', { track });
    await vi.advanceTimersByTimeAsync(100);
    await sent;
    expect(track).toHaveBeenCalledOnce();
  });

  it.each([
    ['is blocked', undefined],
    ['never answers', { track: () => new Promise(() => {}) }],
  ])('gives up after 1.5 seconds when the tracker %s', async (_, umami) => {
    vi.stubGlobal('umami', umami);
    const done = vi.fn();
    void trackAppEvent('App QR scanned', {}).then(done);
    await vi.advanceTimersByTimeAsync(1400);
    expect(done).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(200);
    expect(done).toHaveBeenCalledOnce();
  });

  it('swallows a failing tracker', async () => {
    vi.stubGlobal('umami', { track: vi.fn().mockRejectedValue(new Error('offline')) });
    await expect(trackAppEvent('App QR scanned', {})).resolves.toBeUndefined();
  });
});
