import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import type { Mock } from '#test/unit/mocks/mock.ts';
import { beforeEach, describe, expect } from 'vitest';
import { TimelineManager } from './timeline-manager.svelte';
import type { TimelineAsset } from './types';

type Context = { api: Mock['api'] };

const atCreation = (asset: TimelineAsset): TimelineAsset => ({ ...asset, localDateTime: asset.fileCreatedAt });

// Shared favorites (specs/2026-12-05-shared-favorites-design.md): `asset.isFavorite` is the viewer's own heart, while
// the Shared favorites filter also returns photos a member shares. The server filtered them; the manager must keep them.
describe('TimelineManager.isExcluded with shared favorites', () => {
  let timelineManager: TimelineManager;

  beforeEach<Context>(async ({ api }) => {
    timelineManager = new TimelineManager();
    api.on({ getTimeBuckets: () => ({ json: [] }) });
    await timelineManager.updateViewport({ width: 1588, height: 1000 });
  });

  test("keeps a member's shared favorite that is not the viewer's own", async () => {
    await timelineManager.updateOptions({ isFavorite: true, withSharedFavorites: true });
    timelineManager.upsertAssets([atCreation(factory.timelineAsset({ isFavorite: false }))]);
    expect(timelineManager.assetCount).toEqual(1);
  });

  test('still drops a non-favorite under the plain Favorites filter', async () => {
    await timelineManager.updateOptions({ isFavorite: true });
    timelineManager.upsertAssets([atCreation(factory.timelineAsset({ isFavorite: false }))]);
    expect(timelineManager.assetCount).toEqual(0);
  });
});
