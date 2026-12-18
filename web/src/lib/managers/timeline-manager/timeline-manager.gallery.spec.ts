import { getTimelineMonthByDate } from '#lib/managers/timeline-manager/internal/search-support.svelte.ts';
import { fromISODateTimeUTCToObject } from '#lib/utils/timeline-util.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { toResponseDto } from '#test/unit/gallery-time-bucket.ts';
import type { Mock } from '#test/unit/mocks/mock.ts';
import { beforeEach, describe, expect } from 'vitest';
import { TimelineManager } from './timeline-manager.svelte';
import type { TimelineAsset } from './types';

type Context = { api: Mock['api']; settle: Mock['settle'] };

const january = fromISODateTimeUTCToObject('2024-01-15T12:00:00.000Z');
const inJanuary = (asset: TimelineAsset): TimelineAsset => ({
  ...asset,
  fileCreatedAt: january,
  localDateTime: january,
});

// Shared favorites (specs/2026-12-05-shared-favorites-design.md): `asset.isFavorite` is the viewer's own heart, while
// the Shared favorites filter also returns photos a member shares. Only the server can tell which photos belong, so the
// manager keeps what the server returns and inserts nothing on its own (a new upload, an unstacked child).
describe('TimelineManager under shared favorites', () => {
  let timelineManager: TimelineManager;
  // The assets loaded into January, not the month's count the server announced.
  const loaded = () => getTimelineMonthByDate(timelineManager, { year: 2024, month: 1 })?.getAssets().length ?? 0;
  const shared = inJanuary(factory.timelineAsset({ isFavorite: false }));

  beforeEach<Context>(async ({ api }) => {
    timelineManager = new TimelineManager();
    api.on({
      getTimeBuckets: () => ({ json: [{ count: 1, timeBucket: '2024-01-01' }] }),
      getTimeBucket: () => ({ json: toResponseDto(shared) }),
    });
    await timelineManager.updateViewport({ width: 1588, height: 1000 });
  });

  test("keeps a member's shared favorite the server returns, though it is not the viewer's own", async () => {
    await timelineManager.updateOptions({ isFavorite: true, withSharedFavorites: true });

    await expect.poll(loaded).toEqual(1);
  });

  test('inserts nothing the server did not return, from a live event or a local change', async () => {
    await timelineManager.updateOptions({ isFavorite: true, withSharedFavorites: true });
    await expect.poll(loaded).toEqual(1);

    timelineManager.upsertAssetsFromLiveEvent([inJanuary(factory.timelineAsset({ isFavorite: true }))]);
    timelineManager.upsertAssets([inJanuary(factory.timelineAsset({ isFavorite: false }))]);

    expect(loaded()).toEqual(1);
  });

  test('the plain Favorites filter still drops a non-favorite, loaded or local', async ({ settle }) => {
    await timelineManager.updateOptions({ isFavorite: true });
    await expect.poll(() => getTimelineMonthByDate(timelineManager, { year: 2024, month: 1 })?.isLoaded).toBe(true);
    await settle();

    timelineManager.upsertAssets([inJanuary(factory.timelineAsset({ isFavorite: false }))]);

    expect(loaded()).toEqual(0);
  });
});
