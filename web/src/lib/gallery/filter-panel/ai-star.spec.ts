import FilterPanel from '#lib/components/filter-panel/filter-panel.svelte';
import {
  buildFilterContext,
  clearFilters,
  createFilterState,
  getActiveFilterCount,
  type FilterState,
  type FilterSuggestionsResponse,
} from '#lib/components/filter-panel/filter-panel.ts';
import AiStarBadge from '#lib/gallery/ai-star/AiStarBadge.svelte';
import { buildAlbumAssetPickerOptions, buildAlbumTimelineOptions } from '#lib/utils/album-filter-options.ts';
import { handleRemoveFilter } from '#lib/utils/filter-remove.ts';
import { filterStateToSearchTerms } from '#lib/utils/filter-search-terms.ts';
import { decodeFilterParams, encodeFilterParams } from '#lib/utils/filter-url.ts';
import { buildMapMarkerOptions, buildMapTimelineOptions } from '#lib/utils/map-filter-options.ts';
import { buildPhotosTimelineOptions } from '#lib/utils/photos-filter-options.ts';
import { buildRecentlyAddedSuggestionRequest } from '#lib/utils/recently-added-filter-options.ts';
import { buildSpaceTimelineOptions } from '#lib/utils/space-filter-options.ts';
import { buildSmartSearchParams } from '#lib/utils/space-search.ts';
import { AssetOrder } from '@immich/sdk';
import { describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import AiStarFilter from './ai-star-filter.svelte';
import { applyAiStar, decodeAiStarParam, encodeAiStarParam } from './ai-star.ts';

describe('the AI star filter', () => {
  it('goes to the request and the address, and back', () => {
    const request: Record<string, unknown> = {};
    applyAiStar(request, undefined);
    expect(request).toEqual({});
    applyAiStar(request, true);
    expect(request).toEqual({ isAiStarred: true });

    const url = new URL('https://gallery.test/photos');
    expect(decodeAiStarParam(url)).toBeUndefined();
    encodeAiStarParam(url.searchParams, true);
    expect(decodeAiStarParam(url)).toBe(true);
  });

  it.each([
    { available: true, selected: false, shown: true },
    { available: false, selected: true, shown: true },
    { available: false, selected: false, shown: false },
    { available: undefined, selected: false, shown: false },
  ])('is offered ($shown) when available is $available and selected $selected', async ({ shown, ...props }) => {
    const screen = await render(AiStarFilter, { ...props, onChange: vi.fn() });
    expect(screen.getByRole('button', { pressed: props.selected }).elements()).toHaveLength(shown ? 1 : 0);
  });

  it('narrows the panel’s other filters', async () => {
    const suggestions: FilterSuggestionsResponse = {
      countries: [],
      cameraMakes: [],
      tags: [],
      people: [],
      ratings: [],
      mediaTypes: [],
      hasUnnamedPeople: false,
      hasFavorites: false,
      hasAssetsInAlbum: false,
      hasAssetsNotInAlbum: false,
      hasAiStars: true,
    };
    const suggestionsProvider = vi.fn().mockResolvedValue(suggestions);
    const onFiltersChange = vi.fn();
    const screen = await render(FilterPanel, {
      config: { sections: ['favorites'], suggestionsProvider },
      timeBuckets: [{ timeBucket: '2024-01-01', count: 1 }],
      filters: createFilterState(),
      onFiltersChange,
      storageKey: 'ai-star-spec',
    });

    await screen.getByTestId('ai-star-filter').click();

    expect(onFiltersChange).toHaveBeenLastCalledWith(expect.objectContaining({ isAiStarred: true }));
    await expect
      .poll(() => suggestionsProvider.mock.lastCall?.[0])
      .toEqual(expect.objectContaining({ isAiStarred: true }));
  });
});

describe('AI stars together with unidentified people', () => {
  const both: FilterState = { ...createFilterState(), isAiStarred: true, hasUnidentifiedPeople: true };

  it('counts, narrows and keeps both in the address, and removes one at a time', () => {
    expect(getActiveFilterCount(both)).toBe(2);
    expect(buildFilterContext(both)).toEqual({ isAiStarred: true, hasUnidentifiedPeople: true });
    expect(getActiveFilterCount(clearFilters(both))).toBe(0);

    const url = new URL('https://gallery.test/photos');
    encodeFilterParams(url.searchParams, both);
    expect(decodeFilterParams(url)).toEqual({ isAiStarred: true, hasUnidentifiedPeople: true });

    const withoutStar = handleRemoveFilter(both, 'aiStar');
    expect(withoutStar.isAiStarred).toBeUndefined();
    expect(withoutStar.hasUnidentifiedPeople).toBe(true);
    const withoutPeople = handleRemoveFilter(both, 'unidentifiedPeople');
    expect(withoutPeople.isAiStarred).toBe(true);
    expect(withoutPeople.hasUnidentifiedPeople).toBeUndefined();
  });

  it.each<[string, (filters: FilterState) => object]>([
    ['photos', (filters) => buildPhotosTimelineOptions(filters, 'user-1')],
    ['space', (filters) => buildSpaceTimelineOptions('space-1', filters)],
    ['map', (filters) => buildMapTimelineOptions(filters, '0,0,1,1', new Set())],
    ['map markers', (filters) => buildMapMarkerOptions(filters)],
    ['album', (filters) => buildAlbumTimelineOptions('album-1', AssetOrder.Desc, filters)],
    ['album asset picker', (filters) => buildAlbumAssetPickerOptions('album-1', filters)],
    ['recently added', (filters) => buildRecentlyAddedSuggestionRequest(filters)],
    ['search terms', (filters) => filterStateToSearchTerms(filters)],
    ['smart search', (filters) => buildSmartSearchParams({ query: 'beach', filters })],
  ])('sends both: %s', (_name, build) => {
    expect(build(both)).toMatchObject({ isAiStarred: true, hasUnidentifiedPeople: true });
  });
});

describe('the AI star badge', () => {
  it('shows only on a starred photo, beside the heart and not instead of it', async () => {
    const screen = await render(AiStarBadge, { asset: { isAiStarred: false } });
    await expect.element(screen.getByTestId('ai-star-icon')).not.toBeInTheDocument();

    await screen.rerender({ asset: { isAiStarred: true }, shifted: true });
    await expect.element(screen.getByTestId('ai-star-icon')).toBeInTheDocument();
    expect(screen.container.querySelector('.inset-s-10')).not.toBeNull();

    await screen.rerender({ asset: { isAiStarred: true }, labelled: true });
    await expect.element(screen.getByTestId('ai-star-label')).toBeInTheDocument();
  });
});
