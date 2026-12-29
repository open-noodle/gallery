import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import type { TimelineAsset } from '#lib/managers/timeline-manager/types.ts';
import { fromISODateTimeUTCToObject } from '#lib/utils/timeline-util.ts';
import { factory } from '#test/unit/factories.ts';
import { AssetOrderBy } from '@immich/sdk';
import { KeptPlace } from './kept-place';
import { nearestBucketDate } from './nearest-photo';
import { resolveTemporalAnchor } from './timeline-anchor';

const ROW = 200;
const HEADER = 48;
const VIEWPORT = 600;

const photo = (id: string, date: string) => {
  const localDateTime = fromISODateTimeUTCToObject(`${date}.000Z`);
  return factory.timelineAsset({ id, localDateTime, fileCreatedAt: localDateTime });
};

/** One photo to a row and a month to every yyyy-mm, as a loaded timeline has them. */
const buildTimeline = (assets: TimelineAsset[]) => {
  const byMonth = Map.groupBy(assets, ({ localDateTime: { year, month } }) => `${year}-${month}`);
  let top = 0;
  const months = Array.from(byMonth.values(), (photos) => {
    const { year, month } = photos[0].localDateTime;
    const monthTop = top;
    const height = HEADER + photos.length * ROW;
    top += height;
    const topOf = (id: string) => photos.findIndex((asset) => asset.id === id) * ROW;
    const has = (id: string) => photos.some((asset) => asset.id === id);
    const time = ({ localDateTime: at }: TimelineAsset) => Date.UTC(at.year, at.month - 1, at.day, at.hour, at.minute);
    return {
      yearMonth: { year, month },
      top: monthTop,
      height,
      isLoaded: true,
      timelineDays: [
        { top: 0, viewerAssets: photos.map((asset) => ({ asset, position: { top: topOf(asset.id), height: ROW } })) },
      ],
      findAssetById: ({ id }: { id: string }) => photos.find((asset) => asset.id === id),
      findAssetAbsolutePosition: (id: string) =>
        has(id) ? { top: monthTop + HEADER + topOf(id), height: ROW } : undefined,
      findClosest: (date: TimelineAsset['localDateTime']) => {
        const wanted = Date.UTC(date.year, date.month - 1, date.day, date.hour, date.minute);
        return photos.toSorted((a, b) => Math.abs(time(a) - wanted) - Math.abs(time(b) - wanted))[0];
      },
    };
  });
  const timeline = {
    isInitialized: true,
    grouping: 'day',
    assetCount: assets.length,
    months,
    timelineBuckets: assets.map(({ localDateTime: { year, month, day } }) => ({ date: { year, month, day } })),
    viewportHeight: VIEWPORT,
    viewportWidth: 390,
    headerHeight: HEADER,
    maxScroll: Math.max(0, top - VIEWPORT),
    scrollTop: 0,
    scrollTo: (to: number) => (timeline.scrollTop = to),
    getOrderBy: () => AssetOrderBy.TakenAt,
    getTimelineMonthByAssetId: (id: string) => months.find((month) => month.findAssetById({ id })),
    loadTimelineMonth: () => Promise.resolve(),
  };
  return timeline as unknown as TimelineManager & { scrollTop: number; viewportWidth: number };
};

const go = (timeline: TimelineManager, place: KeptPlace) => async (anchor: ReturnType<KeptPlace['keep']>) => {
  if (anchor) {
    expect(await resolveTemporalAnchor(timeline, anchor, undefined, () => false)).toBe(true);
  }
  return place.arrive(timeline);
};

const offset = (timeline: TimelineManager, id: string) =>
  timeline.getTimelineMonthByAssetId(id)!.findAssetAbsolutePosition(id)!.top - timeline.scrollTop;

const many = (month: string, prefix: string) =>
  Array.from({ length: 12 }, (_, index) => photo(`${prefix}${28 - index}`, `${month}-${28 - index}T12:00:00`));

describe('nearestBucketDate', () => {
  it('crosses into another month when that is closer in time', () => {
    const buckets = [
      { year: 2026, month: 11, day: 2 },
      { year: 2026, month: 10, day: 1 },
    ].map((date) => ({ date }));
    expect(nearestBucketDate(buckets, { year: 2026, month: 10, day: 23 })).toEqual(buckets[0].date);
    expect(nearestBucketDate(buckets, { year: 2026, month: 10, day: 9 })).toEqual(buckets[1].date);
  });

  it('is as precise as the buckets are', () => {
    const years = [{ date: { year: 2027 } }, { date: { year: 2026 } }];
    expect(nearestBucketDate(years, { year: 2026, month: 12, day: 31 })).toEqual({ year: 2026 });
    expect(nearestBucketDate([], { year: 2026 })).toBeUndefined();
  });
});

describe('KeptPlace', () => {
  const all = [...many('2026-12', 'd'), ...many('2026-11', 'n'), ...many('2026-10', 'o'), ...many('2026-09', 's')];
  const withoutOctober = all.filter(({ id }) => !id.startsWith('o'));

  it('goes to the nearest match, and back to the photo at the same height', async () => {
    const place = new KeptPlace();
    const before = buildTimeline(all);
    before.scrollTop = before.getTimelineMonthByAssetId('o22')!.findAssetAbsolutePosition('o22')!.top - 30;

    const filtered = buildTimeline(withoutOctober);
    expect(await go(filtered, place)(place.keep(before))).toBe('s28');

    const after = buildTimeline(all);
    expect(await go(after, place)(place.keep(filtered))).toBe('o22');
    expect(offset(after, 'o22')).toBe(30);
  });

  it('prefers the photo the address names while it is on screen', () => {
    const before = buildTimeline(all);
    before.scrollTop = before.getTimelineMonthByAssetId('o23')!.findAssetAbsolutePosition('o23')!.top - 400;
    expect(new KeptPlace().keep(before, { atAssetId: 'o23' })?.assetId).toBe('o23');
    expect(new KeptPlace().keep(before, { atAssetId: 'd28' })?.assetId).toBe('o25');
  });

  it('starts from where the user scrolled to meanwhile', async () => {
    const place = new KeptPlace();
    const before = buildTimeline(all);
    before.scrollTop = 5000;
    const filtered = buildTimeline(withoutOctober);
    await go(filtered, place)(place.keep(before));
    filtered.scrollTop = 700;
    expect(place.keep(filtered)?.assetId).toBe('d25');
  });

  describe('when the width changes', () => {
    /** Filtered, with the match on screen; `slide` lays the rows out anew at each width, which moves them. */
    const filter = async () => {
      const place = new KeptPlace();
      const before = buildTimeline(all);
      before.scrollTop = 5000;
      const { assetId } = place.keep(before)!;
      const filtered = buildTimeline(withoutOctober);
      const match = (await go(filtered, place)(place.keep(before)))!;
      const slide = async (moved: number, ...widths: number[]) => {
        for (const width of widths) {
          filtered.viewportWidth = width;
          filtered.scrollTop += moved;
          await place.relayout(filtered);
        }
      };
      return { place, filtered, assetId, match, slide };
    };

    it('holds the match at its height while the filter panel slides, however far the rows move', async () => {
      const { place, filtered, assetId, match, slide } = await filter();
      const height = offset(filtered, match);
      for (const widths of [
        [300, 330, 350],
        [330, 300, 285],
      ]) {
        place.hold(filtered);
        await slide(900, ...widths);
        expect(offset(filtered, match)).toBe(height);
      }
      expect(place.keep(filtered)?.assetId).toBe(assetId);
    });

    it('leaves the user where they scrolled to before the panel slid', async () => {
      const { place, filtered, assetId, slide } = await filter();
      filtered.scrollTop -= 150;
      const { scrollTop } = filtered;
      place.hold(filtered);
      await slide(0, 330, 285);
      expect(filtered.scrollTop).toBe(scrollTop);
      expect(place.keep(filtered)?.assetId).not.toBe(assetId);
    });

    it('holds the match when a phone is turned, only while it is on screen', async () => {
      const { place, filtered, assetId, match, slide } = await filter();
      const height = offset(filtered, match);
      await slide(-100, 660);
      expect(offset(filtered, match)).toBe(height);

      filtered.scrollTop = 0;
      await slide(0, 390);
      expect(filtered.scrollTop).toBe(0);
      filtered.scrollTop = 700;
      expect(place.keep(filtered)?.assetId).not.toBe(assetId);
    });
  });

  it('does not take rounding for scrolling', async () => {
    const place = new KeptPlace();
    const before = buildTimeline(all);
    before.scrollTop = 5000;
    const { assetId } = place.keep(before)!;
    const filtered = buildTimeline(withoutOctober);
    await go(filtered, place)(place.keep(before));
    filtered.scrollTop += 6;
    expect(place.keep(filtered)?.assetId).toBe(assetId);
  });

  it('survives an empty result', async () => {
    const place = new KeptPlace();
    const before = buildTimeline(all);
    before.scrollTop = 5000;
    const { assetId } = place.keep(before)!;
    const empty = buildTimeline([]);
    expect(await go(empty, place)(place.keep(empty))).toBeUndefined();
    expect(place.keep(empty)?.assetId).toBe(assetId);
  });

  it('has no place at the top', () => {
    expect(new KeptPlace().keep(buildTimeline(all))).toBeUndefined();
  });
});
