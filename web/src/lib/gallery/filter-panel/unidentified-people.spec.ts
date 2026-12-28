import { getSectionAvailability } from '#lib/components/filter-panel/filter-availability.ts';
import {
  buildFilterContext,
  clearFilters,
  createFilterState,
  getActiveFilterCount,
  type FilterState,
  type FilterSuggestionsResponse,
} from '#lib/components/filter-panel/filter-panel.ts';
import { buildAlbumAssetPickerOptions, buildAlbumTimelineOptions } from '#lib/utils/album-filter-options.ts';
import { handleRemoveFilter } from '#lib/utils/filter-remove.ts';
import { filterStateToSearchTerms } from '#lib/utils/filter-search-terms.ts';
import { FILTER_URL_PARAMS, decodeFilterParams, encodeFilterParams } from '#lib/utils/filter-url.ts';
import { buildMapMarkerOptions, buildMapTimelineOptions } from '#lib/utils/map-filter-options.ts';
import { buildPhotosTimelineOptions } from '#lib/utils/photos-filter-options.ts';
import { buildRecentlyAddedSuggestionRequest } from '#lib/utils/recently-added-filter-options.ts';
import { buildSpaceTimelineOptions } from '#lib/utils/space-filter-options.ts';
import {
  QUERY_MODE_FILTER_HANDLING,
  buildSmartSearchParams,
  mapSmartSearchFacetsToFilterSuggestions,
} from '#lib/utils/space-search.ts';
import { AssetOrder, type SmartSearchFacetsResponseDto } from '@immich/sdk';
import { describe, expect, it } from 'vitest';
import { unidentifiedPeoplePhotosHref } from './unidentified-people';

const none = createFilterState();
const selected: FilterState = { ...none, hasUnidentifiedPeople: true };

const facets = (overrides: Partial<FilterSuggestionsResponse> = {}): FilterSuggestionsResponse => ({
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
  ...overrides,
});

describe('unidentified people filter state', () => {
  it('counts once, narrows the other lists and is cleared with the rest', () => {
    expect(getActiveFilterCount(none)).toBe(0);
    expect(getActiveFilterCount(selected)).toBe(1);
    expect(getActiveFilterCount({ ...selected, personIds: ['person:1'] })).toBe(2);
    expect(buildFilterContext(selected)).toEqual({ hasUnidentifiedPeople: true });
    expect(buildFilterContext(selected, ['hasUnidentifiedPeople'])).toBeUndefined();
    expect(getActiveFilterCount(clearFilters(selected))).toBe(0);
  });

  it('is removed by its own chip only', () => {
    expect(handleRemoveFilter(selected, 'unidentifiedPeople').hasUnidentifiedPeople).toBeUndefined();
    expect(handleRemoveFilter(selected, 'person', 'person:1').hasUnidentifiedPeople).toBe(true);
  });
});

describe('unidentified people and the People section', () => {
  const availability = (current: FilterSuggestionsResponse) =>
    getSectionAvailability('people', { current, baseline: current, hasActiveFilter: false, timeBucketCount: 1 });

  it('keeps the section when only faces of no person are left to list', () => {
    expect(availability(facets({ hasUnidentifiedPeople: true }))).toBe('available');
    expect(availability(facets({ hasUnidentifiedPeople: false }))).toBe('unavailable');
    expect(availability(facets())).toBe('unavailable');
  });
});

describe('unidentified people URL parameter', () => {
  const decode = (query: string) => decodeFilterParams(new URL(`http://x/photos?${query}`)).hasUnidentifiedPeople;

  it('round-trips, so a reload and a shared address keep the filter', () => {
    const params = new URLSearchParams();
    encodeFilterParams(params, selected);
    expect(params.toString()).toBe('unidentified=true');
    expect(FILTER_URL_PARAMS).toContain('unidentified');
    expect(decode(params.toString())).toBe(true);
  });

  it('is left out when not selected, and ignores other values', () => {
    const params = new URLSearchParams();
    encodeFilterParams(params, none);
    expect(params.has('unidentified')).toBe(false);
    expect(decode('')).toBeUndefined();
    expect(decode('unidentified=false')).toBeUndefined();
    expect(decode('unidentified=1')).toBeUndefined();
  });

  it('is what the link from the People page opens', () => {
    const url = new URL(unidentifiedPeoplePhotosHref(), 'http://x');
    expect(url.pathname).toBe('/photos');
    expect(decodeFilterParams(url)).toEqual({ hasUnidentifiedPeople: true });
  });
});

describe('every request builder forwards the choice', () => {
  const builders: Array<[string, (filters: FilterState) => object]> = [
    ['photos timeline', (filters) => buildPhotosTimelineOptions(filters, 'user-1')],
    ['space timeline', (filters) => buildSpaceTimelineOptions('space-1', filters)],
    ['map timeline', (filters) => buildMapTimelineOptions(filters, '0,0,1,1', new Set())],
    ['album timeline', (filters) => buildAlbumTimelineOptions('album-1', AssetOrder.Desc, filters)],
    ['album asset picker', (filters) => buildAlbumAssetPickerOptions('album-1', filters)],
    ['map markers', (filters) => buildMapMarkerOptions(filters)],
    ['recently added suggestions', (filters) => buildRecentlyAddedSuggestionRequest(filters)],
    ['metadata search terms', (filters) => filterStateToSearchTerms(filters)],
    ['smart search', (filters) => buildSmartSearchParams({ query: 'beach', filters })],
  ];

  it.each(builders)('%s', (_name, build) => {
    expect(build(selected)).toHaveProperty('hasUnidentifiedPeople', true);
    expect((build(none) as { hasUnidentifiedPeople?: boolean }).hasUnidentifiedPeople).toBeUndefined();
  });

  it('is sent in query mode, and read back from the smart facets', () => {
    expect(QUERY_MODE_FILTER_HANDLING.hasUnidentifiedPeople).toBe('sent');
    const response = { ...facets({ hasUnidentifiedPeople: true }), cities: [], cameraModels: [] };
    expect(
      mapSmartSearchFacetsToFilterSuggestions(response as unknown as SmartSearchFacetsResponseDto)
        .hasUnidentifiedPeople,
    ).toBe(true);
  });
});
