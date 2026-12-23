import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import type { Mock } from '#test/unit/mocks/mock.ts';
import type { TagResponseDto } from '@immich/sdk';
import { afterEach, beforeEach, describe, expect } from 'vitest';
import { TimelineManager } from './timeline-manager.svelte';
import type { TimelineAsset, TimelineManagerOptions } from './types';

type Context = { api: Mock['api'] };

// specs/2026-12-12-tag-explorer-same-value-design.md, "Timeline request": the tag explorer asks for `tagId`, the node's
// tag, and `tagIds`, every listed tag of the same name. A photo that carries any of them belongs to the view.
describe('TimelineManager tag filter (Gallery)', () => {
  const explorer: TimelineManagerOptions = { tagId: 'own-wedding', tagIds: ['other-wedding', 'own-wedding'] };
  let timelineManager: TimelineManager;

  beforeEach<Context>(async ({ api }) => {
    timelineManager = new TimelineManager();
    api.on({ getTimeBuckets: () => ({ json: [] }) });
    await timelineManager.updateViewport({ width: 1588, height: 1000 });
  });

  afterEach(() => {
    timelineManager.destroy();
  });

  /** A photo as the bucket response loads it, which carries no tags. */
  const load = () => {
    const asset = factory.timelineAsset({ isFavorite: false, tags: undefined });
    timelineManager.upsertAssets([asset]);
    expect(timelineManager.assetCount).toBe(1);
    return asset;
  };

  /** What the viewer emits when the photo is marked as a favorite: the full asset, tags included. */
  const favorite = ({ id, ownerId, isTrashed, visibility }: TimelineAsset, tagIds: string[]) =>
    eventManager.emit(
      'AssetUpdate',
      factory.asset({
        id,
        ownerId,
        isTrashed,
        visibility,
        isFavorite: true,
        tags: tagIds.map((id) => ({ id }) as TagResponseDto),
      }),
    );

  test.for([
    { carries: "only another user's tag of the name", tags: ['other-wedding'] },
    { carries: "only the node's tag", tags: ['own-wedding'] },
    { carries: 'both tags of the name', tags: ['other-wedding', 'own-wedding'] },
    { carries: 'a tag of the name and an unrelated one', tags: ['holiday', 'other-wedding'] },
  ])('keeps an updated photo that carries $carries', async ({ tags }) => {
    await timelineManager.updateOptions(explorer);
    const asset = load();

    favorite(asset, tags);

    expect(timelineManager.assetCount).toBe(1);
    expect(timelineManager.months[0].getFirstAsset()).toMatchObject({ id: asset.id, isFavorite: true });
  });

  test.for([
    { carries: 'only an unrelated tag', tags: ['holiday'] },
    { carries: 'no tag any more', tags: [] },
  ])('drops an updated photo that carries $carries', async ({ tags }) => {
    await timelineManager.updateOptions(explorer);
    const asset = load();

    favorite(asset, tags);

    expect(timelineManager.assetCount).toBe(0);
  });

  test('adds a new photo with any tag of the name and no other', async () => {
    await timelineManager.updateOptions(explorer);
    const matching = factory.timelineAsset({ tags: ['other-wedding'] });

    timelineManager.upsertAssets([matching, factory.timelineAsset({ tags: ['holiday'] })]);

    expect(timelineManager.assetCount).toBe(1);
    expect(timelineManager.months[0].getFirstAsset().id).toBe(matching.id);
  });

  test("with `tagId` alone, only that tag counts, as in upstream's timeline", async () => {
    await timelineManager.updateOptions({ tagId: 'own-wedding' });
    const asset = load();

    favorite(asset, ['other-wedding']);

    expect(timelineManager.assetCount).toBe(0);
  });

  test('with `tagIds` alone, the filter panel, an update never drops a photo by its tags', async () => {
    await timelineManager.updateOptions({ tagIds: ['own-wedding'] });
    const asset = load();

    favorite(asset, ['holiday']);

    expect(timelineManager.assetCount).toBe(1);
  });
});
