import AssetViewer from '#lib/components/asset-viewer/AssetViewer.svelte';
import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
import { factory } from '#test/unit/factories.ts';
import { resetAuth } from '#test/unit/gallery-auth.ts';
import { renderWithTooltips } from '#test/unit/helpers.ts';
import { AssetVisibility, type AssetResponseDto } from '@immich/sdk';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { withStoredAiStar } from './stored-ai-star.ts';

vi.mock('@immich/sdk', async (original) => ({
  ...(await original<typeof import('@immich/sdk')>()),
  getTimeBuckets: vi.fn().mockResolvedValue([]),
}));

vi.mock(import('#lib/managers/feature-flags-manager.svelte.js'), function () {
  return {
    featureFlagsManager: {
      init: vi.fn(),
      loadFeatureFlags: vi.fn(),
      value: { smartSearch: true, trash: true },
    } as never,
  };
});

/** What the server sends when the photo is archived or marked as a favorite elsewhere: no star, set or not. */
const liveEvent = (asset: AssetResponseDto, changes: Partial<AssetResponseDto>) => {
  const { isAiStarred: _, ...event } = { ...asset, ...changes };
  return event as AssetResponseDto;
};

describe('withStoredAiStar', () => {
  it('fills in the star only when it is not mentioned', () => {
    expect(withStoredAiStar({}, { isAiStarred: true })).toEqual({ isAiStarred: true });
    expect(withStoredAiStar({ isAiStarred: false }, { isAiStarred: true })).toEqual({ isAiStarred: false });
    expect(withStoredAiStar({}, {})).toEqual({});
  });
});

describe('a live event that does not mention the star', () => {
  afterEach(() => resetAuth());

  it.each([
    ['the timeline', {}],
    ['an album', { albumId: 'album-1' }],
  ])('leaves it in %s, and one that does changes it', async (_name, options) => {
    const timeline = new TimelineManager();
    await timeline.updateViewport({ width: 1588, height: 1000 });
    await timeline.updateOptions(options);
    const asset = factory.asset({ isAiStarred: true, isFavorite: false, isTrashed: false });
    timeline.upsertAssets([toTimelineAsset(asset)]);
    const stored = () => timeline.months[0].getFirstAsset();
    expect(stored().isAiStarred).toBe(true);

    eventManager.emit('AssetUpdate', liveEvent(asset, { isFavorite: true, visibility: AssetVisibility.Archive }));
    expect(stored()).toMatchObject({ isAiStarred: true, isFavorite: true, visibility: AssetVisibility.Archive });

    eventManager.emit('AssetUpdate', { ...asset, isAiStarred: false });
    expect(stored().isAiStarred).toBe(false);
    timeline.destroy();
  });

  it('leaves the label in the viewer', async () => {
    authManager.setUser(factory.user());
    authManager.setPreferences(factory.preferences({ cast: { gCastEnabled: false } }));
    const asset = factory.asset({ isAiStarred: true, isFavorite: false, isTrashed: false, stack: null });
    assetViewerManager.setAsset(asset);
    const screen = await renderWithTooltips(AssetViewer, { cursor: { current: asset } });
    await expect.element(screen.getByTestId('ai-star-label')).toBeInTheDocument();

    eventManager.emit('AssetUpdate', liveEvent(asset, { isFavorite: true }));
    await expect.poll(() => assetViewerManager.asset?.isFavorite).toBe(true);
    await expect.element(screen.getByTestId('ai-star-label')).toBeInTheDocument();

    eventManager.emit('AssetUpdate', { ...asset, isAiStarred: false });
    await expect.element(screen.getByTestId('ai-star-label')).not.toBeInTheDocument();
  });
});
