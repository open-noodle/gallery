import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import type { TimelineManagerOptions } from '#lib/managers/timeline-manager/types.ts';
import { fromISODateTimeUTCToObject } from '#lib/utils/timeline-util.ts';
import { factory } from '#test/unit/factories.ts';
import { toResponseDto } from '#test/unit/gallery-time-bucket.ts';
import { AssetOrder, TimeBucketSize, type TimeBucketHighlightsResponseDto } from '@immich/sdk';
import { tick } from 'svelte';
import { mergeTimeBuckets } from './album-picker-support';
import { overviewSize } from './overview/overview-size.svelte';
import { toTimeBucketRequest, toTimeBucketsRequest } from './request-options';
import {
  TimelineBucket,
  aggregateDayBucketsByMonth,
  aggregateMonthBucketsByYear,
  getTimeBucketSizeForGrouping,
} from './timeline-bucket.svelte';

// In browser mode a spec's static imports are linked before an imported module's vi.mock runs, unless the spec
// hoists a vi.mock of its own. This one defers them, so the timeline manager gets sdk.mock.ts's spied SDK.
vi.mock('@immich/sdk', async (importOriginal) => {
  const module = await importOriginal<typeof import('@immich/sdk')>();
  const mocked = Object.fromEntries(
    Object.entries(module).map(([key, value]) => [key, typeof value === 'function' ? vi.fn() : value]),
  );
  return { ...mocked, default: mocked };
});

function buildTimelineAssetAt(id: string, isoDate: string) {
  const date = fromISODateTimeUTCToObject(isoDate);
  return {
    ...factory.timelineAsset({ id, fileCreatedAt: date }),
    localDateTime: date,
  };
}

function createDeferred<T>() {
  let resolve!: (value: T | PromiseLike<T>) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });

  return { promise, resolve, reject };
}

class TestTimelineManager extends TimelineManager {
  public addSegmentsForTest(assets: Parameters<TimelineManager['upsertAssets']>[0]) {
    this.addAssetsUpsertSegments(assets);
  }
}

describe('timeline grouping bucket helpers', () => {
  describe('mergeTimeBuckets', () => {
    it('sums counts when merging duplicate buckets', () => {
      const merged = mergeTimeBuckets(
        [{ timeBucket: '2024-01-01', count: 2 }],
        [{ timeBucket: '2024-01-01', count: 3 }],
        AssetOrder.Desc,
      );

      expect(merged).toEqual([
        {
          timeBucket: '2024-01-01',
          count: 5,
        },
      ]);
    });

    it('sums counts when secondary bucket has no corresponding primary', () => {
      const merged = mergeTimeBuckets(
        [{ timeBucket: '2024-01-01', count: 2 }],
        [{ timeBucket: '2024-01-01', count: 3 }],
        AssetOrder.Desc,
      );

      expect(merged).toEqual([
        {
          timeBucket: '2024-01-01',
          count: 5,
        },
      ]);
    });

    it('passes through buckets that only exist in the secondary query', () => {
      const merged = mergeTimeBuckets([], [{ timeBucket: '2023-01-01', count: 1 }], AssetOrder.Desc);

      expect(merged).toEqual([
        {
          timeBucket: '2023-01-01',
          count: 1,
        },
      ]);
    });
  });

  describe('grouping helpers', () => {
    it.each([
      ['year', TimeBucketSize.Year],
      ['month', TimeBucketSize.Month],
      ['day', TimeBucketSize.Day],
    ] as const)('maps grouping %s to SDK bucket size %s', (grouping, bucketSize) => {
      expect(getTimeBucketSizeForGrouping(grouping)).toBe(bucketSize);
    });

    it('strips manager-only fields from bucket metadata requests', () => {
      const assetFilter = new Set(['asset-1']);
      expect(
        toTimeBucketsRequest(
          {
            grouping: 'year',
            timelineAlbumId: 'album-1',
            timelineSpaceId: 'space-1',
            deferInit: false,
            assetFilter,
            personIds: ['person-1'],
            tagIds: ['tag-1'],
            takenAfter: '2024-01-01T00:00:00.000Z',
            takenBefore: '2025-01-01T00:00:00.000Z',
          },
          TimeBucketSize.Year,
        ),
      ).toEqual({
        bucketSize: TimeBucketSize.Year,
        personIds: ['person-1'],
        tagIds: ['tag-1'],
        takenAfter: '2024-01-01T00:00:00.000Z',
        takenBefore: '2025-01-01T00:00:00.000Z',
      });
    });

    it('strips manager-only fields from single bucket asset requests', () => {
      expect(
        toTimeBucketRequest(
          {
            grouping: 'day',
            timelineAlbumId: 'album-1',
            timelineSpaceId: 'space-1',
            personId: 'person-1',
          },
          '2024-01-01T00:00:00.000Z',
          TimeBucketSize.Month,
        ),
      ).toEqual({
        bucketSize: TimeBucketSize.Month,
        personId: 'person-1',
        timeBucket: '2024-01-01T00:00:00.000Z',
      });
    });

    it('knows its period, and nothing about its photos until they are loaded', () => {
      const bucket = new TimelineBucket({ topSectionHeight: 12 }, 'year', { timeBucket: '2015-01-01', count: 438 });

      expect(bucket).toMatchObject({
        grouping: 'year',
        count: 438,
        date: { year: 2015 },
        photos: undefined,
        places: [],
      });
      expect([bucket.top, bucket.height, bucket.isLoaded]).toEqual([12, 0, true]);
    });

    it('takes its place from the layout, below the top section', () => {
      const manager = { topSectionHeight: 12, placeOf: () => ({ left: 8, top: 100, width: 300, height: 208 }) };
      const bucket = new TimelineBucket(manager, 'year', { timeBucket: '2015-01-01', count: 438 });
      manager.topSectionHeight = 24;

      expect([bucket.top, bucket.height]).toEqual([124, 208]);
    });

    it('builds a month representative bucket without UTC/local date drift', () => {
      const manager = { topSectionHeight: 0 };
      const bucket = new TimelineBucket(manager, 'month', {
        timeBucket: '2011-08-01',
        count: 12,
      });
      expect(bucket.date).toEqual({ year: 2011, month: 8 });
      expect(bucket.viewId).toBe('month:2011-08-01');
    });

    it('aggregates day buckets into month counts across year and leap-day boundaries', () => {
      const months = aggregateDayBucketsByMonth([
        { timeBucket: '2024-02-29', count: 2 },
        { timeBucket: '2024-02-01', count: 3 },
        { timeBucket: '2024-01-01', count: 5 },
        { timeBucket: '2023-12-31', count: 7 },
      ]);
      expect(months.map(({ timeBucket, count }) => ({ timeBucket, count }))).toEqual([
        { timeBucket: '2024-02-01', count: 5 },
        { timeBucket: '2024-01-01', count: 5 },
        { timeBucket: '2023-12-01', count: 7 },
      ]);
    });

    it('preserves ascending order when aggregating day buckets into months', () => {
      const months = aggregateDayBucketsByMonth(
        [
          { timeBucket: '2023-12-31', count: 7 },
          { timeBucket: '2024-01-01', count: 5 },
          { timeBucket: '2024-02-01', count: 3 },
          { timeBucket: '2024-02-29', count: 2 },
        ],
        AssetOrder.Asc,
      );
      expect(months.map(({ timeBucket, count }) => ({ timeBucket, count }))).toEqual([
        { timeBucket: '2023-12-01', count: 7 },
        { timeBucket: '2024-01-01', count: 5 },
        { timeBucket: '2024-02-01', count: 5 },
      ]);
    });

    it('aggregates day buckets into a month with only timeBucket and count', () => {
      const months = aggregateDayBucketsByMonth([
        { timeBucket: '2024-02-29', count: 2 },
        { timeBucket: '2024-02-01', count: 3 },
      ]);

      expect(months[0]).toMatchObject({
        timeBucket: '2024-02-01',
        count: 5,
      });
      expect(months[0]).not.toHaveProperty('representativeAssetId');
      expect(months[0]).not.toHaveProperty('representativeThumbhash');
      expect(months[0]).not.toHaveProperty('representativeRatio');
    });

    it('sums month buckets into years that know their months, in the order given', () => {
      const months = [
        { timeBucket: '2016-02-01', count: 2 },
        { timeBucket: '2015-12-01', count: 3 },
        { timeBucket: '2015-01-01', count: 4 },
      ];

      expect(aggregateMonthBucketsByYear(months)).toEqual([
        { timeBucket: '2016-01-01', count: 2, months: [{ month: 2, count: 2 }] },
        {
          timeBucket: '2015-01-01',
          count: 7,
          months: [
            { month: 12, count: 3 },
            { month: 1, count: 4 },
          ],
        },
      ]);
      expect(aggregateMonthBucketsByYear(months.toReversed()).map(({ timeBucket }) => timeBucket)).toEqual([
        '2015-01-01',
        '2016-01-01',
      ]);
    });
  });
});

describe('TimelineManager grouping metadata', () => {
  beforeEach(() => {
    vi.resetAllMocks();
  });

  it('defaults to day grouping, requests day buckets, and aggregates them into detailed month containers', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue([
      { timeBucket: '2024-02-29', count: 2 },
      { timeBucket: '2024-02-01', count: 3 },
      { timeBucket: '2024-01-01', count: 5 },
      { timeBucket: '2023-12-31', count: 7 },
    ]);

    const timelineManager = new TimelineManager();
    await timelineManager.updateViewport({ width: 1588, height: 0 });
    await tick();

    expect(sdkMock.getTimeBuckets).toHaveBeenCalledWith(
      expect.objectContaining({ bucketSize: TimeBucketSize.Day }),
      expect.anything(),
    );
    expect(timelineManager.grouping).toBe('day');
    expect(timelineManager.timelineBuckets.map((bucket) => [bucket.grouping, bucket.timeBucket, bucket.count])).toEqual(
      [
        ['day', '2024-02-29', 2],
        ['day', '2024-02-01', 3],
        ['day', '2024-01-01', 5],
        ['day', '2023-12-31', 7],
      ],
    );
    expect(
      timelineManager.months.map((month) => ({
        year: month.yearMonth.year,
        month: month.yearMonth.month,
        count: month.assetsCount,
      })),
    ).toEqual([
      { year: 2024, month: 2, count: 5 },
      { year: 2024, month: 1, count: 5 },
      { year: 2023, month: 12, count: 7 },
    ]);
  });

  it('reads years by month, so that every year knows its months, without loading assets', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue([
      { timeBucket: '2015-08-01', count: 400 },
      { timeBucket: '2015-01-01', count: 38 },
      { timeBucket: '2007-01-01', count: 12 },
    ]);

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'year' });
    await timelineManager.updateViewport({ width: 1200, height: 900 });

    expect(sdkMock.getTimeBuckets).toHaveBeenCalledWith(
      expect.objectContaining({ bucketSize: TimeBucketSize.Month }),
      expect.anything(),
    );
    expect(sdkMock.getTimeBucket).not.toHaveBeenCalled();
    expect(timelineManager.grouping).toBe('year');
    expect(timelineManager.months).toEqual([]);
    expect(timelineManager.assetCount).toBe(450);
    expect(timelineManager.timelineBuckets.map(({ viewId, count, months }) => [viewId, count, months?.length])).toEqual(
      [
        ['year:2015-01-01', 438, 2],
        ['year:2007-01-01', 12, 1],
      ],
    );
  });

  it('lays the cards out again when the width or the chosen size changes, without another request', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue([
      { timeBucket: '2015-08-01', count: 4 },
      { timeBucket: '2015-01-01', count: 3 },
    ]);
    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'month' });
    await timelineManager.updateViewport({ width: 1200, height: 900 });
    const heights = [timelineManager.bodySectionHeight];
    const requests = sdkMock.getTimeBuckets.mock.calls.length;
    expect(timelineManager.timelineBuckets[1].top).toBeGreaterThan(timelineManager.timelineBuckets[0].top);

    overviewSize.width = 1200;
    overviewSize.set('month', 2);
    heights.push(timelineManager.bodySectionHeight);

    expect(timelineManager.timelineBuckets[1].top).toBe(timelineManager.timelineBuckets[0].top);
    expect(heights[1]).toBeLessThan(heights[0]);
    expect(sdkMock.getTimeBuckets).toHaveBeenCalledTimes(requests);
  });

  it('requests month buckets and exposes representative month buckets', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue([
      { timeBucket: '2011-08-01', count: 21 },
      { timeBucket: '2010-01-01', count: 23 },
    ]);

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'month' });

    expect(sdkMock.getTimeBuckets).toHaveBeenCalledWith(
      expect.objectContaining({ bucketSize: TimeBucketSize.Month }),
      expect.anything(),
    );
    expect(sdkMock.getTimeBucket).not.toHaveBeenCalled();
    expect(timelineManager.timelineBuckets.map((bucket) => bucket.date)).toEqual([
      { year: 2011, month: 8 },
      { year: 2010, month: 1 },
    ]);
  });

  it('forwards non-time and temporal filters to grouping bucket requests', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue([]);

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({
      grouping: 'year',
      personIds: ['person-1'],
      tagIds: ['tag-1'],
      isFavorite: true,
      takenAfter: '2024-01-01T00:00:00.000Z',
      takenBefore: '2025-01-01T00:00:00.000Z',
    });

    expect(sdkMock.getTimeBuckets).toHaveBeenCalledWith(
      expect.objectContaining({
        bucketSize: TimeBucketSize.Month,
        personIds: ['person-1'],
        tagIds: ['tag-1'],
        isFavorite: true,
        takenAfter: '2024-01-01T00:00:00.000Z',
        takenBefore: '2025-01-01T00:00:00.000Z',
      }),
      expect.anything(),
    );
  });

  it('reloads bucket metadata when non-time filters change', async () => {
    sdkMock.getTimeBuckets
      .mockResolvedValueOnce([{ timeBucket: '2024-01-01', count: 8 }])
      .mockResolvedValueOnce([{ timeBucket: '2023-01-01', count: 3 }]);

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'year', personIds: ['person-1'] });
    await timelineManager.updateOptions({ grouping: 'year', personIds: ['person-2'] });

    expect(sdkMock.getTimeBuckets).toHaveBeenNthCalledWith(
      1,
      expect.objectContaining({ bucketSize: TimeBucketSize.Month, personIds: ['person-1'] }),
      expect.anything(),
    );
    expect(sdkMock.getTimeBuckets).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({ bucketSize: TimeBucketSize.Month, personIds: ['person-2'] }),
      expect.anything(),
    );
    expect(timelineManager.timelineBuckets.map((bucket) => [bucket.timeBucket, bucket.count])).toEqual([
      ['2023-01-01', 3],
    ]);
  });

  it('clears temporal bounds without losing non-time filters', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue([]);

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({
      grouping: 'month',
      personIds: ['person-1'],
      tagIds: ['tag-1'],
      takenAfter: '2024-01-01T00:00:00.000Z',
      takenBefore: '2025-01-01T00:00:00.000Z',
    });
    await timelineManager.updateOptions({
      grouping: 'month',
      personIds: ['person-1'],
      tagIds: ['tag-1'],
    });

    const secondRequest = sdkMock.getTimeBuckets.mock.calls[1][0];
    expect(secondRequest).toEqual(
      expect.objectContaining({
        bucketSize: TimeBucketSize.Month,
        personIds: ['person-1'],
        tagIds: ['tag-1'],
      }),
    );
    expect(secondRequest).not.toHaveProperty('takenAfter');
    expect(secondRequest).not.toHaveProperty('takenBefore');
  });

  it('uses the same grouping bucket size for album-picker merge queries', async () => {
    sdkMock.getTimeBuckets
      .mockResolvedValueOnce([{ timeBucket: '2024-01-01', count: 2 }])
      .mockResolvedValueOnce([{ timeBucket: '2024-01-01', count: 3 }]);

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'year', timelineAlbumId: 'album-1' });

    expect(sdkMock.getTimeBuckets).toHaveBeenNthCalledWith(
      1,
      expect.objectContaining({ bucketSize: TimeBucketSize.Month }),
      expect.anything(),
    );
    expect(sdkMock.getTimeBuckets).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({ albumId: 'album-1', bucketSize: TimeBucketSize.Month }),
      expect.anything(),
    );
    expect(timelineManager.timelineBuckets).toHaveLength(1);
    expect(timelineManager.timelineBuckets[0]).toMatchObject({ count: 5 });
  });

  it('does not let representative modes create detailed month segments through asset upserts', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 3 }]);

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'year' });
    timelineManager.upsertAssets([buildTimelineAssetAt('new-asset', '2024-01-15T12:00:00.000Z')]);

    expect(timelineManager.grouping).toBe('year');
    expect(timelineManager.timelineBuckets.map((bucket) => bucket.viewId)).toEqual(['year:2024-01-01']);
    expect(timelineManager.months).toEqual([]);
    expect(timelineManager.assetCount).toBe(3);
  });

  it('loads detailed day-mode assets by month with an explicit month bucket size', async () => {
    const asset = buildTimelineAssetAt('asset-jan-1', '2024-01-15T12:00:00.000Z');
    sdkMock.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-15', count: 1 }]);
    sdkMock.getTimeBucket.mockResolvedValue(toResponseDto(asset));

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'day' });
    await timelineManager.loadTimelineMonth({ year: 2024, month: 1 });

    expect(sdkMock.getTimeBucket).toHaveBeenCalledWith(
      expect.objectContaining({
        bucketSize: TimeBucketSize.Month,
        timeBucket: '2024-01-01',
      }),
      expect.anything(),
    );
    expect(timelineManager.months[0].getAssets().map((loadedAsset) => loadedAsset.id)).toEqual(['asset-jan-1']);
  });

  it('loads detailed album-picker assets with an explicit month bucket size', async () => {
    const pickerAsset = buildTimelineAssetAt('picker-asset', '2024-01-15T12:00:00.000Z');
    const albumAsset = buildTimelineAssetAt('album-asset', '2024-01-16T12:00:00.000Z');
    sdkMock.getTimeBuckets
      .mockResolvedValueOnce([{ timeBucket: '2024-01-15', count: 1 }])
      .mockResolvedValueOnce([{ timeBucket: '2024-01-16', count: 1 }]);
    sdkMock.getTimeBucket
      .mockResolvedValueOnce(toResponseDto(pickerAsset))
      .mockResolvedValueOnce(toResponseDto(albumAsset));

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'day', timelineAlbumId: 'album-1' });
    await timelineManager.loadTimelineMonth({ year: 2024, month: 1 });

    expect(sdkMock.getTimeBucket).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({
        albumId: 'album-1',
        bucketSize: TimeBucketSize.Month,
        timeBucket: '2024-01-01',
      }),
      expect.anything(),
    );
  });

  it('loads detailed timeline-space assets with an explicit month bucket size', async () => {
    const libraryAsset = buildTimelineAssetAt('library-asset', '2024-01-15T12:00:00.000Z');
    const spaceAsset = buildTimelineAssetAt('space-asset', '2024-01-16T12:00:00.000Z');
    sdkMock.getTimeBuckets.mockResolvedValueOnce([{ timeBucket: '2024-01-15', count: 1 }]);
    sdkMock.getTimeBucket
      .mockResolvedValueOnce(toResponseDto(libraryAsset))
      .mockResolvedValueOnce(toResponseDto(spaceAsset));

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'day', timelineSpaceId: 'space-1' });
    await timelineManager.loadTimelineMonth({ year: 2024, month: 1 });

    expect(sdkMock.getTimeBucket).toHaveBeenNthCalledWith(
      2,
      expect.objectContaining({
        bucketSize: TimeBucketSize.Month,
        spaceId: 'space-1',
        timeBucket: '2024-01-01',
      }),
      expect.anything(),
    );
  });

  it('restores detailed day-mode APIs after visiting representative grouping', async () => {
    const asset = buildTimelineAssetAt('asset-detail', '2024-01-02T12:00:00.000Z');
    sdkMock.getTimeBuckets
      .mockResolvedValueOnce([{ timeBucket: '2024-01-01', count: 1 }])
      .mockResolvedValueOnce([{ timeBucket: '2024-01-01', count: 1 }])
      .mockResolvedValueOnce([{ timeBucket: '2024-01-02', count: 1 }]);
    sdkMock.getTimeBucket.mockResolvedValue(toResponseDto(asset));

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'year' });
    await timelineManager.updateOptions({ grouping: 'month' });
    await timelineManager.updateOptions({ grouping: 'day' });
    await timelineManager.loadTimelineMonth({ year: 2024, month: 1 });

    expect(timelineManager.grouping).toBe('day');
    expect(timelineManager.months).toHaveLength(1);
    expect(await timelineManager.getRandomAsset(0)).toMatchObject({ id: 'asset-detail' });
    const loadedAssetIds: string[] = [];
    for await (const loadedAsset of timelineManager.assetsIterator()) {
      loadedAssetIds.push(loadedAsset.id);
    }
    expect(loadedAssetIds).toEqual(['asset-detail']);
  });

  it('keeps day-mode range selection working after visiting representative grouping', async () => {
    const laterAsset = buildTimelineAssetAt('asset-later', '2024-01-02T12:00:00.000Z');
    const earlierAsset = buildTimelineAssetAt('asset-earlier', '2024-01-01T12:00:00.000Z');
    sdkMock.getTimeBuckets
      .mockResolvedValueOnce([{ timeBucket: '2024-01-01', count: 2 }])
      .mockResolvedValueOnce([{ timeBucket: '2024-01-01', count: 2 }])
      .mockResolvedValueOnce([
        { timeBucket: '2024-01-02', count: 1 },
        { timeBucket: '2024-01-01', count: 1 },
      ]);
    sdkMock.getTimeBucket.mockResolvedValue(toResponseDto(laterAsset, earlierAsset));

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'year' });
    await timelineManager.updateOptions({ grouping: 'month' });
    await timelineManager.updateOptions({ grouping: 'day' });
    await timelineManager.loadTimelineMonth({ year: 2024, month: 1 });

    const selectedRange = await timelineManager.retrieveRange({ id: laterAsset.id }, { id: earlierAsset.id });

    expect(selectedRange.map((asset) => asset.id)).toEqual([laterAsset.id, earlierAsset.id]);
  });

  it('does not let representative modes create detailed month segments through protected segment upserts', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 3 }]);

    const timelineManager = new TestTimelineManager();
    await timelineManager.updateOptions({ grouping: 'year' });
    timelineManager.addSegmentsForTest([buildTimelineAssetAt('new-asset', '2024-01-15T12:00:00.000Z')]);

    expect(timelineManager.grouping).toBe('year');
    expect(timelineManager.timelineBuckets.map((bucket) => bucket.viewId)).toEqual(['year:2024-01-01']);
    expect(timelineManager.months).toEqual([]);
    expect(timelineManager.assetCount).toBe(3);
  });

  it('does not let representative update and remove operations mutate detailed month state', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 3 }]);

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'year' });
    const updateResult = timelineManager.update(['asset-1'], () => undefined);
    const removeResult = timelineManager.removeAssets(['asset-1']);

    expect(updateResult).toEqual({
      updated: new Set(),
      notUpdated: new Set(['asset-1']),
      changedGeometry: false,
    });
    expect(removeResult).toEqual(['asset-1']);
    expect(timelineManager.timelineBuckets.map((bucket) => bucket.viewId)).toEqual(['year:2024-01-01']);
    expect(timelineManager.months).toEqual([]);
    expect(timelineManager.assetCount).toBe(3);
  });

  it('handles an empty representative bucket model without trailing representative gap', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue([]);

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'year' });

    expect(timelineManager.timelineBuckets).toEqual([]);
    expect(timelineManager.months).toEqual([]);
    expect(timelineManager.assetCount).toBe(0);
    expect(timelineManager.bodySectionHeight).toBe(0);
  });

  it('initializes thousands of representative buckets without loading bucket assets', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue(
      Array.from({ length: 2500 }, (_, index) => ({
        timeBucket: `${4524 - index}-01-01`,
        count: 1,
      })),
    );

    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions({ grouping: 'year' });

    expect(timelineManager.timelineBuckets).toHaveLength(2500);
    expect(timelineManager.assetCount).toBe(2500);
    expect(sdkMock.getTimeBucket).not.toHaveBeenCalled();
  });

  it('reinitializes consistently after destroy and remount with the same options', async () => {
    sdkMock.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 2 }]);

    const firstManager = new TimelineManager();
    await firstManager.updateOptions({ grouping: 'year' });
    const firstViewIds = firstManager.timelineBuckets.map((bucket) => bucket.viewId);
    firstManager.destroy();

    const secondManager = new TimelineManager();
    await secondManager.updateOptions({ grouping: 'year' });

    expect(secondManager.timelineBuckets.map((bucket) => bucket.viewId)).toEqual(firstViewIds);
    expect(secondManager.isInitialized).toBe(true);
  });

  it('ignores stale bucket responses from rapid grouping changes', async () => {
    const yearBuckets = createDeferred<Awaited<ReturnType<typeof sdkMock.getTimeBuckets>>>();
    const monthBuckets = createDeferred<Awaited<ReturnType<typeof sdkMock.getTimeBuckets>>>();
    sdkMock.getTimeBuckets.mockReturnValueOnce(yearBuckets.promise).mockReturnValueOnce(monthBuckets.promise);

    const timelineManager = new TimelineManager();
    const yearUpdate = timelineManager.updateOptions({ grouping: 'year' });
    const monthUpdate = timelineManager.updateOptions({ grouping: 'month' });
    await vi.waitFor(() => expect(sdkMock.getTimeBuckets).toHaveBeenCalledTimes(2));

    monthBuckets.resolve([{ timeBucket: '2024-05-01', count: 5 }]);
    await monthUpdate;

    yearBuckets.resolve([{ timeBucket: '2023-01-01', count: 99 }]);
    await yearUpdate;

    expect(timelineManager.grouping).toBe('month');
    expect(timelineManager.timelineBuckets.map((bucket) => [bucket.grouping, bucket.timeBucket, bucket.count])).toEqual(
      [['month', '2024-05-01', 5]],
    );
    expect(timelineManager.isInitialized).toBe(true);
  });

  it('ignores stale bucket responses from rapid filter changes', async () => {
    const staleBuckets = createDeferred<Awaited<ReturnType<typeof sdkMock.getTimeBuckets>>>();
    const currentBuckets = createDeferred<Awaited<ReturnType<typeof sdkMock.getTimeBuckets>>>();
    sdkMock.getTimeBuckets.mockReturnValueOnce(staleBuckets.promise).mockReturnValueOnce(currentBuckets.promise);

    const timelineManager = new TimelineManager();
    const staleUpdate = timelineManager.updateOptions({ grouping: 'year', personIds: ['person-1'] });
    const currentUpdate = timelineManager.updateOptions({ grouping: 'year', personIds: ['person-2'] });
    await vi.waitFor(() => expect(sdkMock.getTimeBuckets).toHaveBeenCalledTimes(2));

    currentBuckets.resolve([{ timeBucket: '2022-01-01', count: 7 }]);
    await currentUpdate;

    staleBuckets.resolve([{ timeBucket: '2021-01-01', count: 100 }]);
    await staleUpdate;

    expect(timelineManager.timelineBuckets.map((bucket) => [bucket.timeBucket, bucket.count])).toEqual([
      ['2022-01-01', 7],
    ]);
    expect(timelineManager.isInitialized).toBe(true);
  });

  it('ignores late bucket responses after destroy and leaves the manager uninitialized', async () => {
    const buckets = createDeferred<Awaited<ReturnType<typeof sdkMock.getTimeBuckets>>>();
    sdkMock.getTimeBuckets.mockReturnValueOnce(buckets.promise);

    const timelineManager = new TimelineManager();
    const update = timelineManager.updateOptions({ grouping: 'year' });
    timelineManager.destroy();

    buckets.resolve([{ timeBucket: '2024-01-01', count: 8 }]);
    await update;

    expect(timelineManager.isInitialized).toBe(false);
    expect(timelineManager.months).toEqual([]);
    expect(timelineManager.timelineBuckets).toEqual([]);
  });
});

describe('TimelineBucketLayout.loadHighlights', () => {
  const photo = (id: string, date = '2024-01-05') => ({ id, date, ratio: 1.5, thumbhash: null, isVideo: false });
  const january = { timeBucket: '2024-01-01' };

  const managerOf = async (options: TimelineManagerOptions) => {
    const timelineManager = new TimelineManager();
    await timelineManager.updateOptions(options);
    await timelineManager.updateViewport({ width: 1200, height: 900 });
    return timelineManager;
  };

  beforeEach(() => {
    vi.resetAllMocks();
    overviewSize.reset();
    sdkMock.getTimeBuckets.mockResolvedValue([
      { timeBucket: '2024-01-01', count: 3 },
      { timeBucket: '2023-05-01', count: 5 },
    ]);
    sdkMock.getTimeBucketHighlights.mockResolvedValue([
      { timeBucket: '2024-01-01', assets: [photo('a')], places: ['Berlin'] },
    ]);
  });

  it('asks once for the cards on screen, and fills them in', async () => {
    const timelineManager = await managerOf({ grouping: 'month' });

    await timelineManager.bucketLayout.loadHighlights([january]);
    await timelineManager.bucketLayout.loadHighlights([january]);

    expect(sdkMock.getTimeBucketHighlights).toHaveBeenCalledTimes(1);
    expect(sdkMock.getTimeBucketHighlights).toHaveBeenCalledWith(
      expect.objectContaining({ bucketSize: TimeBucketSize.Month, timeBuckets: ['2024-01-01'] }),
    );
    expect(timelineManager.timelineBuckets[0]).toMatchObject({ photos: [photo('a')], places: ['Berlin'] });
    expect(timelineManager.timelineBuckets[1].photos).toBeUndefined();
  });

  it('asks again for more photos when a full row needs more than a small card had', async () => {
    const timelineManager = await managerOf({ grouping: 'month' });
    overviewSize.width = 1200;
    overviewSize.set('month', 4);
    await timelineManager.bucketLayout.loadHighlights([january]);
    overviewSize.set('month', 1);
    await timelineManager.bucketLayout.loadHighlights([january]);

    const limits = sdkMock.getTimeBucketHighlights.mock.calls.map(([{ limit = 0 }]) => limit);
    expect(limits).toHaveLength(2);
    expect(limits[1]).toBeGreaterThan(limits[0]);
  });

  it('keeps the photos for a full row when the answer for a small card comes after them', async () => {
    const timelineManager = await managerOf({ grouping: 'month' });
    const answer = (...ids: string[]) => [
      { timeBucket: '2024-01-01', assets: ids.map((id) => photo(id)), places: ['Berlin'] },
    ];
    const small = createDeferred<TimeBucketHighlightsResponseDto[]>();
    sdkMock.getTimeBucketHighlights.mockReturnValueOnce(small.promise).mockResolvedValueOnce(answer('a', 'b', 'c'));
    overviewSize.width = 1200;
    overviewSize.set('month', 4);
    const first = timelineManager.bucketLayout.loadHighlights([january]);
    overviewSize.set('month', 1);
    await timelineManager.bucketLayout.loadHighlights([january]);
    small.resolve(answer('a'));
    await first;

    expect(timelineManager.timelineBuckets[0].photos).toHaveLength(3);
  });

  it('colors the bars of a year from its months, unless the cards are too small for bars', async () => {
    const timelineManager = await managerOf({ grouping: 'year' });
    await timelineManager.bucketLayout.loadHighlights([january]);

    expect(sdkMock.getTimeBucketHighlights.mock.calls.map(([{ bucketSize }]) => bucketSize)).toEqual([
      TimeBucketSize.Year,
      TimeBucketSize.Month,
    ]);
    // Finding the places is much of the work for the server, and a bar shows none.
    expect(sdkMock.getTimeBucketHighlights.mock.calls.map(([{ withPlaces }]) => withPlaces)).toEqual([
      undefined,
      false,
    ]);
    expect(timelineManager.timelineBuckets[0].months).toEqual([{ month: 1, count: 3, photos: [photo('a')] }]);

    sdkMock.getTimeBucketHighlights.mockClear();
    overviewSize.width = 1200;
    overviewSize.set('year', 6);
    const small = await managerOf({ grouping: 'year' });
    await small.bucketLayout.loadHighlights([january]);
    expect(sdkMock.getTimeBucketHighlights).toHaveBeenCalledTimes(1);
  });

  it('does nothing for day grouping', async () => {
    const timelineManager = await managerOf({ grouping: 'day' });
    await timelineManager.bucketLayout.loadHighlights([january]);
    expect(sdkMock.getTimeBucketHighlights).not.toHaveBeenCalled();
  });

  it('can ask again after a failed request', async () => {
    const timelineManager = await managerOf({ grouping: 'month' });
    sdkMock.getTimeBucketHighlights.mockRejectedValueOnce(new Error('network error'));

    await timelineManager.bucketLayout.loadHighlights([january]);
    expect(timelineManager.timelineBuckets[0].photos).toBeUndefined();
    expect(timelineManager.bucketLayout.isLoading).toBe(false);

    await timelineManager.bucketLayout.loadHighlights([january]);
    expect(timelineManager.timelineBuckets[0].photos).toEqual([photo('a')]);
  });

  it('drops an answer that arrives after a reload, and asks anew', async () => {
    const timelineManager = await managerOf({ grouping: 'month' });
    const late = createDeferred<TimeBucketHighlightsResponseDto[]>();
    sdkMock.getTimeBucketHighlights.mockReturnValueOnce(late.promise);
    const loading = timelineManager.bucketLayout.loadHighlights([january]);
    expect(timelineManager.bucketLayout.isLoading).toBe(true);

    await timelineManager.updateOptions({ grouping: 'month', personIds: ['person-1'] });
    late.resolve([{ timeBucket: '2024-01-01', assets: [photo('stale')], places: [] }]);
    await loading;

    expect(timelineManager.timelineBuckets[0].photos).toBeUndefined();
    expect(timelineManager.bucketLayout.isLoading).toBe(false);
    await timelineManager.bucketLayout.loadHighlights([january]);
    expect(timelineManager.timelineBuckets[0].photos).toEqual([photo('a')]);
  });

  it('merges the photos of the album being added to, by date and without doubles', async () => {
    sdkMock.getTimeBucketHighlights.mockImplementation(({ albumId }: { albumId?: string }) =>
      Promise.resolve([
        albumId
          ? { timeBucket: '2024-01-01', assets: [photo('album', '2024-01-02'), photo('both')], places: ['Rome'] }
          : { timeBucket: '2024-01-01', assets: [photo('both'), photo('own', '2024-01-09')], places: ['Berlin'] },
      ]),
    );
    const timelineManager = await managerOf({ grouping: 'month', timelineAlbumId: 'album-1' });

    await timelineManager.bucketLayout.loadHighlights([january]);

    const [bucket] = timelineManager.timelineBuckets;
    expect(bucket.photos?.map(({ id }) => id)).toEqual(['album', 'both', 'own']);
    expect(bucket.places).toEqual(['Berlin']);
  });
});
