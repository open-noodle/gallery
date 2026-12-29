import { hydrateMapFilters } from '#lib/gallery/filtered-map/map-filter-controller.svelte.ts';
import { hydrateAlbumFilters } from '#lib/gallery/filtered-timeline/album-timeline.ts';
import { isSharedFavoritesFilter } from '#lib/gallery/shared-favorites.ts';
import { describe, expect, it } from 'vitest';

// Shared favorites are offered on the Photos and space timelines only (specs/2026-12-05-shared-favorites-design.md). A
// link that carries `favorite=shared` elsewhere, such as the map pin of an asset opened under that filter, reads as
// plain Favorites, which is what those surfaces show.
describe('favorite=shared outside the Photos and space timelines', () => {
  const url = (path: string) => new URL(`https://gallery.test${path}?favorite=shared`);

  it.each([
    ['the map', () => hydrateMapFilters(url('/map'))],
    ['an album', () => hydrateAlbumFilters(url('/albums/album-1'))],
  ])('%s reads it as plain Favorites', (_, hydrate) => {
    const filters = hydrate();

    expect(filters.isFavorite).toBe(true);
    expect(isSharedFavoritesFilter(filters)).toBe(false);
  });
});
