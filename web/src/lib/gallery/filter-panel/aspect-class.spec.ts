import { getSectionAvailability } from '#lib/components/filter-panel/filter-availability.ts';
import {
  ALL_FILTER_SECTIONS,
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
import { AssetAspectClass, AssetOrder, type SmartSearchFacetsResponseDto } from '@immich/sdk';
import { describe, expect, it } from 'vitest';
import { ASPECT_CLASSES, decodeAspectParam, hasAspectChoice, normalizeAspectClasses } from './aspect-class';

const { Landscape, Square, Portrait, PanoramaWide, PanoramaTall } = AssetAspectClass;

const withAspect = (aspectClasses: AssetAspectClass[]): FilterState => ({ ...createFilterState(), aspectClasses });

const facets = (aspectClasses?: AssetAspectClass[]): FilterSuggestionsResponse => ({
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
  ...(aspectClasses !== undefined && { aspectClasses }),
});

describe('aspect classes', () => {
  it('keeps the table order of the spec', () => {
    expect(ASPECT_CLASSES).toEqual([Landscape, Square, Portrait, PanoramaWide, PanoramaTall]);
  });

  it('normalizes to known classes, without duplicates, in table order', () => {
    expect(normalizeAspectClasses([PanoramaTall, 'bogus', Landscape, PanoramaTall])).toEqual([Landscape, PanoramaTall]);
    expect(normalizeAspectClasses(undefined)).toEqual([]);
  });

  it('needs at least two classes to offer a choice, and treats a missing field as none', () => {
    expect(hasAspectChoice(undefined)).toBe(false);
    expect(hasAspectChoice([Landscape])).toBe(false);
    expect(hasAspectChoice([Landscape, Portrait])).toBe(true);
  });
});

describe('aspect section in the filter panel', () => {
  it('sits between albums and text', () => {
    const index = ALL_FILTER_SECTIONS.indexOf('aspect');
    expect(ALL_FILTER_SECTIONS[index - 1]).toBe('albums');
    expect(ALL_FILTER_SECTIONS[index + 1]).toBe('text');
  });

  it('starts empty, clears to empty and counts once however many classes are selected', () => {
    expect(createFilterState().aspectClasses).toEqual([]);
    expect(clearFilters(withAspect([Landscape, Square])).aspectClasses).toEqual([]);
    expect(getActiveFilterCount(withAspect([]))).toBe(0);
    expect(getActiveFilterCount(withAspect([Landscape, Square, Portrait]))).toBe(1);
  });

  it('narrows the other sections through the filter context', () => {
    expect(buildFilterContext(withAspect([Square]))?.aspectClasses).toEqual([Square]);
    expect(buildFilterContext(withAspect([]))).toBeUndefined();
  });
});

// The truth table from the spec, "Web": baseline classes / current classes / own selection.
describe('aspect section availability', () => {
  const two = [Landscape, Portrait];
  const one = [Landscape];

  it.each([
    {
      name: 'fewer than two in scope and in the set',
      baseline: one,
      current: one,
      active: false,
      verdict: 'unavailable',
    },
    { name: 'two in scope, fewer than two in the set', baseline: two, current: one, active: false, verdict: 'empty' },
    {
      name: 'scope unknown, fewer than two in the set',
      baseline: undefined,
      current: one,
      active: false,
      verdict: 'empty',
    },
    { name: 'two or more in the set', baseline: one, current: two, active: false, verdict: 'available' },
    { name: 'own selection present', baseline: one, current: [], active: true, verdict: 'available' },
  ])('$name: $verdict', ({ baseline, current, active, verdict }) => {
    expect(
      getSectionAvailability('aspect', {
        current: facets(current),
        baseline: baseline === undefined ? undefined : facets(baseline),
        hasActiveFilter: active,
        timeBucketCount: 1,
      }),
    ).toBe(verdict);
  });

  it('hides the section when an older server sends no aspectClasses', () => {
    expect(
      getSectionAvailability('aspect', {
        current: facets(),
        baseline: facets(),
        hasActiveFilter: false,
        timeBucketCount: 1,
      }),
    ).toBe('unavailable');
  });
});

describe('aspect URL parameter', () => {
  const encode = (filters: FilterState) => {
    const params = new URLSearchParams();
    encodeFilterParams(params, filters);
    return params;
  };

  it('is a filter URL parameter', () => {
    expect(FILTER_URL_PARAMS).toContain('aspect');
  });

  it('encodes in table order and omits an empty selection', () => {
    expect(encode(withAspect([PanoramaTall, Landscape])).get('aspect')).toBe('landscape,panorama-tall');
    expect(encode(withAspect([])).has('aspect')).toBe(false);
  });

  it('decodes only the five values and drops duplicates', () => {
    expect(decodeFilterParams(new URL('http://x/photos?aspect=square,bogus,landscape,square')).aspectClasses).toEqual([
      Landscape,
      Square,
    ]);
    expect(decodeFilterParams(new URL('http://x/photos?aspect=bogus'))).not.toHaveProperty('aspectClasses');
    expect(decodeAspectParam(null)).toBeUndefined();
  });

  it('round-trips', () => {
    const params = encode(withAspect([Square, PanoramaWide]));
    expect(decodeFilterParams(new URL(`http://x/photos?${params.toString()}`)).aspectClasses).toEqual([
      Square,
      PanoramaWide,
    ]);
  });
});

describe('removing an aspect chip', () => {
  it('removes only that class', () => {
    expect(handleRemoveFilter(withAspect([Landscape, Square]), 'aspect', Landscape).aspectClasses).toEqual([Square]);
  });

  it('clears the section without an id', () => {
    expect(handleRemoveFilter(withAspect([Landscape, Square]), 'aspect').aspectClasses).toEqual([]);
  });
});

describe('every request builder forwards the selection', () => {
  const filters = withAspect([Portrait, Square]);
  const expected = [Square, Portrait];

  it.each([
    ['photos timeline', () => buildPhotosTimelineOptions(filters, 'user-1')],
    ['space timeline', () => buildSpaceTimelineOptions('space-1', filters)],
    ['map timeline', () => buildMapTimelineOptions(filters, '0,0,1,1', new Set())],
    ['album timeline', () => buildAlbumTimelineOptions('album-1', AssetOrder.Desc, filters)],
    ['album asset picker', () => buildAlbumAssetPickerOptions('album-1', filters)],
    ['map markers', () => buildMapMarkerOptions(filters)],
    ['recently added suggestions', () => buildRecentlyAddedSuggestionRequest(filters)],
    ['metadata search terms', () => filterStateToSearchTerms(filters)],
    ['smart search', () => buildSmartSearchParams({ query: 'beach', filters })],
  ])('%s', (_name, build) => {
    expect((build() as { aspectClasses?: unknown }).aspectClasses).toEqual(expected);
  });

  it.each([
    ['photos timeline', () => buildPhotosTimelineOptions(createFilterState(), 'user-1')],
    ['recently added suggestions', () => buildRecentlyAddedSuggestionRequest(createFilterState())],
    ['smart search', () => buildSmartSearchParams({ query: 'beach', filters: createFilterState() })],
  ])('%s leaves the field out when nothing is selected', (_name, build) => {
    expect((build() as { aspectClasses?: unknown }).aspectClasses).toBeUndefined();
  });

  it('is classified as sent in query mode', () => {
    expect(QUERY_MODE_FILTER_HANDLING.aspectClasses).toBe('sent');
  });

  it('maps the smart facets response field', () => {
    const response = {
      countries: [],
      cities: [],
      cameraMakes: [],
      cameraModels: [],
      tags: [],
      people: [],
      ratings: [],
      mediaTypes: [],
      hasUnnamedPeople: false,
      hasFavorites: false,
      hasAssetsInAlbum: false,
      hasAssetsNotInAlbum: false,
      aspectClasses: [Landscape, Square],
    } as unknown as SmartSearchFacetsResponseDto;
    expect(mapSmartSearchFacetsToFilterSuggestions(response).aspectClasses).toEqual([Landscape, Square]);
  });
});
