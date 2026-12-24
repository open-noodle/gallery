import {
  ALL_FILTER_SECTIONS,
  createFilterState,
  type FilterState,
  type FilterSuggestionsResponse,
} from '#lib/components/filter-panel/filter-panel.ts';
import { FilteredTimelineController } from '#lib/gallery/filtered-timeline/filtered-timeline-controller.svelte.ts';
import { isVisibleSearchKey } from '#lib/gallery/search/search-page.ts';
import { createQuery, queryClient } from '#lib/queries/client.ts';
import { QueryKeys } from '#lib/queries/query-keys.ts';
import type { SearchTerms } from '#lib/services/search.service.ts';
import { filterStateToSearchTerms } from '#lib/utils/filter-search-terms.ts';
import { decodeFilterParams } from '#lib/utils/filter-url.ts';
import { getPhotosPersonFilterThumbnailUrl } from '#lib/utils/photos-filter-options.ts';
import { SearchOptionsDimension, getSearchOptions, type SearchOptionsResponseDto } from '@immich/sdk';
import { keepPreviousData, queryOptions } from '@tanstack/svelte-query';

/*
"Similar photos": `/search` with nothing but a `queryAssetId`. The source photo stays in the page's `query` parameter;
the filters use the same URL parameters as every other page. See specs/2026-12-23-similar-photos-filters-design.md.
*/

/** A link that carries other search terms keeps the search page's own chips instead. */
export const isSimilarPhotosSearch = (terms: SearchTerms) =>
  !!terms.queryAssetId && Object.keys(terms).every((key) => !isVisibleSearchKey(key));

export const SIMILAR_PHOTOS_FILTER_SECTIONS = [...ALL_FILTER_SECTIONS];

/**
No `albumId`: the server refuses one next to `withSharedSpaces`, and the panel never sets it. No
`hasUnidentifiedPeople`: `POST /search/options` does not take it, so the counts would not match the results.
*/
const hydrateFilters = (url: URL): FilterState => ({
  ...createFilterState(),
  ...decodeFilterParams(url),
  albumId: undefined,
  hasUnidentifiedPeople: undefined,
});

/** The search terms of the filters in the URL. */
export const similarPhotosFilterTerms = (url: URL) => filterStateToSearchTerms(hydrateFilters(url));

export const searchOptionsToSuggestions = (options: SearchOptionsResponseDto): FilterSuggestionsResponse => ({
  countries: (options.countries ?? []).map(({ country }) => country),
  cameraMakes: (options.cameraMakes ?? []).map(({ make }) => make),
  tags: (options.tags ?? []).map(({ id, value }) => ({ id, name: value })),
  people: (options.people ?? []).map((person) => ({
    id: person.filterId,
    name: person.name,
    thumbnailUrl: getPhotosPersonFilterThumbnailUrl(person),
  })),
  ratings: (options.ratings ?? []).map(({ rating }) => rating),
  mediaTypes: (options.mediaTypes ?? []).map(({ type }) => type),
  hasUnnamedPeople: options.hasUnnamedPeople ?? false,
  hasFavorites: options.availability?.hasFavorites ?? false,
  hasAssetsInAlbum: options.availability?.hasAssetsInAlbum ?? false,
  hasAssetsNotInAlbum: options.availability?.hasAssetsNotInAlbum ?? false,
  aspectClasses: options.aspectClasses?.map(({ aspectClass }) => aspectClass),
});

/** Every option list, counted over the results of the same search. */
const optionsQuery = (terms: SearchTerms, filters: FilterState) => {
  const dto = { ...terms, ...filterStateToSearchTerms(filters), dimensions: Object.values(SearchOptionsDimension) };
  return queryOptions({
    queryKey: QueryKeys.searchOptions(dto),
    queryFn: () => getSearchOptions({ searchOptionsRequestDto: dto }),
  });
};

/** The results changed (a photo was deleted, archived, restored): count them again. */
export const refreshSimilarPhotosOptions = () =>
  void queryClient.invalidateQueries({ queryKey: QueryKeys.searchOptions() });

type SimilarPhotosOptions = {
  /** The search without its filters: source photo, visibility and shared spaces. */
  getTerms: () => SearchTerms;
  /** The search answered and found nothing. */
  isEmpty: () => boolean;
};

/** Construct it during component init, like every filtered timeline. */
export const createSimilarPhotosTimeline = ({ getTerms, isEmpty }: SimilarPhotosOptions) => {
  const load = (filters: FilterState) => queryClient.query(optionsQuery(getTerms(), filters));
  // The panel leaves the text filters out of the state it asks with.
  const withTextFilters = (filters: FilterState): FilterState => {
    const { description, originalFileName, ocr } = controller.filters;
    return { ...filters, description, originalFileName, ocr };
  };

  const controller: FilteredTimelineController = new FilteredTimelineController({
    name: 'similar-photos',
    getTimelineManager: () => undefined,
    urlMode: 'filter-state',
    hydrate: hydrateFilters,
    scope: () => ({}),
    timelineOptions: () => ({}),
    browseConfig: () => ({
      sections: SIMILAR_PHOTOS_FILTER_SECTIONS,
      suggestionsProvider: async (filters) => searchOptionsToSuggestions(await load(withTextFilters(filters))),
      baselineProvider: async () => searchOptionsToSuggestions(await load(createFilterState())),
      providers: {
        cities: async (country) => {
          const { countries } = await load(controller.filters);
          return countries?.find((option) => option.country === country)?.cities.map(({ city }) => city) ?? [];
        },
        cameraModels: async (make) => {
          const { cameraMakes } = await load(controller.filters);
          return cameraMakes?.find((option) => option.make === make)?.models.map(({ model }) => model) ?? [];
        },
      },
    }),
    browseTimeBuckets: () => options.data?.timeBuckets ?? [],
    totalCount: () => options.data?.total ?? 0,
    isTimelineEmpty: (controller) => isEmpty() && controller.activeFilterCount === 0,
    collectTerms: (filters) => ({ ...getTerms(), ...filterStateToSearchTerms(filters) }),
  });
  const options = createQuery(() => ({
    ...optionsQuery(getTerms(), controller.filters),
    placeholderData: keepPreviousData,
  }));
  return controller;
};
