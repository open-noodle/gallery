import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { getTimelineMonthByDate } from '#lib/managers/timeline-manager/internal/search-support.svelte.ts';
import { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import type { AssetResponseDto } from '@immich/sdk';
import { isDescribed } from './description-badge';

const withDescription = (asset: AssetResponseDto, description: string | null): AssetResponseDto => ({
  ...asset,
  exifInfo: { ...asset.exifInfo, description },
});

describe('what a loaded asset says', () => {
  it('has a badge for a description with more than white space in it', () => {
    expect(toTimelineAsset(withDescription(factory.asset(), 'Lunch')).hasDescription).toBe(true);
    for (const description of ['', ' \n\t ', null]) {
      expect(toTimelineAsset(withDescription(factory.asset(), description)).hasDescription).toBe(false);
    }
  });

  it('says nothing when the metadata is hidden or was not asked for', () => {
    expect(toTimelineAsset({ ...factory.asset(), exifInfo: undefined })).not.toHaveProperty('hasDescription');
  });
});

describe('what a timeline bucket says', () => {
  for (const { server, column, hasDescription } of [
    { server: 'a server that says so', column: { hasDescription: [true] }, hasDescription: true },
    { server: 'an older server, or one that hides the metadata', column: {}, hasDescription: undefined },
  ]) {
    test(`is taken from ${server}`, async ({ api, data }) => {
      const asset = factory.asset({ fileCreatedAt: '2024-01-15T12:00:00.000Z' });
      data.addAssets(asset);
      api.on({
        getTimeBucket: ({ params }) => ({ json: { ...data.timeBucket(params.timeBucket, params), ...column } }),
      });
      const timeline = new TimelineManager();
      await timeline.updateViewport({ width: 1588, height: 1000 });
      await timeline.updateOptions({});
      const month = () => getTimelineMonthByDate(timeline, { year: 2024, month: 1 });
      await expect.poll(() => month()?.isLoaded).toBe(true);

      expect(month()!.findAssetById({ id: asset.id })?.hasDescription).toBe(hasDescription);
      timeline.destroy();
    });
  }
});

describe('a description changed since', () => {
  const loaded = (hasDescription?: boolean) => ({ id: factory.asset().id, hasDescription });
  const update = (id: string, description: string) =>
    eventManager.emit('AssetUpdate', { ...withDescription(factory.asset(), description), id });

  it('counts over what the grid loaded', () => {
    const asset = loaded(false);
    update(asset.id, 'Lunch');
    expect(isDescribed(asset)).toBe(true);

    update(asset.id, ' ');
    expect(isDescribed(asset)).toBe(false);
  });

  it('counts for a whole selection, and no other bulk change does', () => {
    const [first, second, other] = [loaded(false), loaded(true), loaded(false)];
    eventManager.emit('AssetsUpdate', { ids: [first.id, second.id], description: 'Lunch' });
    expect([first, second, other].map((asset) => isDescribed(asset))).toEqual([true, true, false]);

    eventManager.emit('AssetsUpdate', { ids: [first.id], rating: 3 });
    expect(isDescribed(first)).toBe(true);

    eventManager.emit('AssetsUpdate', { ids: [first.id, second.id], description: '' });
    expect([first, second].map((asset) => isDescribed(asset))).toEqual([false, false]);
  });

  it('is not read from an update without metadata', () => {
    const asset = loaded(true);
    eventManager.emit('AssetUpdate', { ...factory.asset(), id: asset.id, exifInfo: undefined });
    expect(isDescribed(asset)).toBe(true);
  });

  it('shows nothing where the server says nothing', () => {
    const asset = loaded();
    update(asset.id, 'Lunch');
    expect(isDescribed(asset)).toBe(false);
  });

  it('is forgotten when the user logs out', () => {
    const asset = loaded(false);
    update(asset.id, 'Lunch');
    eventManager.emit('AuthLogout');
    expect(isDescribed(asset)).toBe(false);
  });
});
