import { shouldCollapseSpaceCover } from '#lib/gallery/spaces/space-cover.ts';
import { describe, expect, it } from 'vitest';

describe('shouldCollapseSpaceCover', () => {
  it('keeps the cover open at the bottom of a four-photo space as the viewport grows', () => {
    expect(shouldCollapseSpaceCover(235, { scrollHeight: 666, clientHeight: 431 }, 220)).toBe(false);
    expect(shouldCollapseSpaceCover(125, { scrollHeight: 666, clientHeight: 541 }, 110)).toBe(false);
    expect(shouldCollapseSpaceCover(15, { scrollHeight: 666, clientHeight: 651 }, 0)).toBe(false);
  });

  it('requires more than 64 pixels of scroll range after the cover disappears', () => {
    expect(shouldCollapseSpaceCover(65, { scrollHeight: 715, clientHeight: 431 }, 220)).toBe(false);
    expect(shouldCollapseSpaceCover(65, { scrollHeight: 716, clientHeight: 431 }, 220)).toBe(true);
  });

  it('uses the visible height of the compact search cover throughout collapse', () => {
    expect(shouldCollapseSpaceCover(65, { scrollHeight: 592, clientHeight: 431 }, 96)).toBe(true);
    expect(shouldCollapseSpaceCover(65, { scrollHeight: 592, clientHeight: 479 }, 48)).toBe(true);
    expect(shouldCollapseSpaceCover(65, { scrollHeight: 592, clientHeight: 527 }, 0)).toBe(true);
  });

  it('collapses a long timeline past 64 pixels and reopens it at 64 pixels', () => {
    expect(shouldCollapseSpaceCover(65, { scrollHeight: 2000, clientHeight: 431 }, 220)).toBe(true);
    expect(shouldCollapseSpaceCover(64, { scrollHeight: 2000, clientHeight: 651 }, 0)).toBe(false);
  });

  it('uses only the scroll offset before the scroller is available', () => {
    expect(shouldCollapseSpaceCover(64, undefined, 220)).toBe(false);
    expect(shouldCollapseSpaceCover(65, undefined, 220)).toBe(true);
  });
});
