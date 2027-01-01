import type { FilterPanelConfig, FilterState } from '#lib/components/filter-panel/filter-panel.ts';
import { reactivePageMock as mockPage } from '#lib/gallery/__mocks__/reactive-page.mock.svelte.ts';
import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { albumStackPreferences } from '#lib/gallery/stack/album-stack-preferences.svelte.ts';
import { filterPanelStartsClosed } from '#lib/gallery/stores/preferences.store.ts';
import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import type { TimelineManagerOptions } from '#lib/managers/timeline-manager/types.ts';
import { storeTypedSearchNames } from '#lib/utils/typed-search/typed-search-name-cache.ts';
import { factory } from '#test/unit/factories.ts';
import { resetAuth } from '#test/unit/gallery-auth.ts';
import { LibraryView, type SmartSearchFacetsResponseDto } from '@immich/sdk';
import type { ActionItem } from '@immich/ui';
import { flushSync } from 'svelte';
import { createAlbumTimeline, hydrateAlbumFilters } from './album-timeline';
import { FilteredTimelineController, type FilteredTimelineConfig } from './filtered-timeline-controller.svelte';
import { createPhotosTimeline } from './photos-timeline';
import { createRecentlyAddedTimeline } from './recently-added-timeline.svelte';
import { createSpaceTimeline } from './space-timeline';

// Loaded after sdk.mock.ts: browser mode links static imports in order, and filter-panel.ts imports
// @immich/sdk, so importing it statically ahead of sdk.mock.ts would bind the real SDK for the whole file.
const { createFilterState } = await import('#lib/components/filter-panel/filter-panel.ts');

const { gotoMock, registerSelectionContextMock, topVisibleAnchorMock } = vi.hoisted(() => ({
  gotoMock: vi.fn(),
  registerSelectionContextMock: vi.fn(),
  topVisibleAnchorMock: vi.fn(),
}));

vi.mock('$app/navigation', async () => ({
  ...(await import('#test/unit/mocks/app-navigation.ts')),
  goto: gotoMock,
}));
vi.mock('$app/state', async () => {
  const { reactivePageMock } = await import('#lib/gallery/__mocks__/reactive-page.mock.svelte.ts');
  return { page: reactivePageMock };
});
vi.mock('#lib/managers/global-search-manager.svelte.js', () => ({
  globalSearchManager: { registerSearchablePageFilters: vi.fn(() => vi.fn()) },
}));
vi.mock('#lib/managers/command-context-manager.svelte.js', () => ({
  registerSelectionContext: registerSelectionContextMock,
}));
vi.mock('#lib/utils/filter-name-resolution.js', () => ({ resolveFilterNames: vi.fn(() => Promise.resolve()) }));
vi.mock('#lib/gallery/timeline/timeline-anchor.js', () => ({
  getTimelineTopVisibleAnchor: topVisibleAnchorMock,
}));

const emptySuggestions = () => ({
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
  aspectClasses: [],
  hasUnidentifiedPeople: false,
});

const facets = (total: number) =>
  ({ ...emptySuggestions(), total, timeBuckets: [] }) as unknown as SmartSearchFacetsResponseDto;

const stubTimeline = () => ({
  assetCount: 3,
  isInitialized: true,
  months: [{}],
  isEmptyForOptions: vi.fn(() => false),
  update: vi.fn(),
  removeAssets: vi.fn(),
  upsertAssets: vi.fn(),
});

let timeline: ReturnType<typeof stubTimeline>;
let browseConfig: FilterPanelConfig;
const roots: Array<() => void> = [];

const baseConfig = (overrides: Partial<FilteredTimelineConfig> = {}): FilteredTimelineConfig => ({
  name: 'test',
  getTimelineManager: () => timeline as unknown as TimelineManager,
  scope: () => ({ withSharedSpaces: true }),
  timelineOptions: (filters: FilterState) => ({ isFavorite: filters.isFavorite }) as TimelineManagerOptions,
  browseConfig: () => browseConfig,
  ...overrides,
});

/** Builds inside an effect root (the controller registers effects) and flushes its first run. */
const create = (build: () => FilteredTimelineController, after?: (controller: FilteredTimelineController) => void) => {
  let controller!: FilteredTimelineController;
  roots.push(
    $effect.root(() => {
      controller = build();
      after?.(controller);
    }),
  );
  flushSync();
  return controller;
};

const createController = (overrides: Partial<FilteredTimelineConfig> = {}) =>
  create(() => new FilteredTimelineController(baseConfig(overrides)));

const navigate = (url: string) => {
  mockPage.url = new URL(url, 'https://gallery.test');
  flushSync();
};

/** A facet fetch that only settles when the test says so, exposing its abort signal. */
const pendingFacets = () => {
  let resolve!: (value: SmartSearchFacetsResponseDto) => void;
  let reject!: (error: unknown) => void;
  let signal: AbortSignal | undefined;
  sdkMock.searchSmartFacets.mockImplementationOnce((_dto, options) => {
    signal = options?.signal ?? undefined;
    return new Promise((res, rej) => {
      resolve = res;
      reject = rej;
    });
  });
  return {
    resolve: (v: SmartSearchFacetsResponseDto) => resolve(v),
    reject: (e: unknown) => reject(e),
    signal: () => signal,
  };
};

describe('FilteredTimelineController', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    sessionStorage.clear();
    timeline = stubTimeline();
    browseConfig = {
      sections: [],
      suggestionsProvider: vi.fn(() => Promise.resolve(emptySuggestions())),
      baselineProvider: vi.fn(() =>
        Promise.resolve({ ...emptySuggestions(), people: [{ id: 'p9', name: 'Bob' }], tags: [] }),
      ),
    };
    authManager.setUser(factory.user({ id: 'me' }));
    authManager.setPreferences(factory.preferences());
    mockPage.reset('https://gallery.test/photos');
  });

  afterEach(() => {
    for (const cleanup of roots.splice(0)) {
      cleanup();
    }
    assetMultiSelectManager.clear();
    resetAuth();
  });

  // 1
  describe('searchable URL sync', () => {
    it('does not stamp sort=desc on a browse URL and replaces state without scrolling', () => {
      const sut = createController();
      sut.onFiltersChange({ ...sut.filters, isFavorite: true });
      expect(gotoMock).toHaveBeenCalledTimes(1);
      const [url, options] = gotoMock.mock.calls[0];
      expect(url).toContain('favorite=true');
      expect(url).not.toContain('sort=');
      expect(options).toEqual({ replace: true, reset: false });
    });

    it('keeps sort=desc when a query is committed or the sort is explicit', () => {
      navigate('/photos?q=cat');
      const sut = createController();
      sut.onFiltersChange({ ...sut.filters, sortOrder: 'desc' });
      expect(gotoMock.mock.calls[0][0]).toContain('sort=desc');

      gotoMock.mockClear();
      navigate('/photos?sort=desc');
      const explicit = createController();
      explicit.onFiltersChange({ ...explicit.filters, isFavorite: true });
      expect(gotoMock.mock.calls[0][0]).toContain('sort=desc');
    });

    // #1386: the URL effect writing the filters during a flush left the timeline's months uncommitted.
    it('applies a filter change in the handler, so the URL effect has nothing to write', () => {
      const sut = createController();
      sut.onFiltersChange({ ...sut.filters, isFavorite: true });
      expect(sut.filters.isFavorite).toBe(true);
      const applied = sut.filters;

      navigate(gotoMock.mock.calls[0][0]);
      expect(sut.filters).toBe(applied);
    });

    it('still re-hydrates the filters from a URL it did not write', () => {
      const sut = createController();
      sut.onFiltersChange({ ...sut.filters, isFavorite: true });
      navigate(gotoMock.mock.calls[0][0]);

      navigate('/photos?type=video');
      expect(sut.filters.isFavorite).toBeUndefined();
      expect(sut.filters.mediaType).toBe('video');
    });

    it('does not navigate when the URL would not change', () => {
      navigate('/photos?favorite=true');
      const sut = createController();
      sut.onFiltersChange(sut.filters);
      expect(gotoMock).not.toHaveBeenCalled();
    });
  });

  // 2
  describe('filter-state URL mode', () => {
    it('ignores ?at= churn and does not rewrite a reordered but equivalent URL', () => {
      navigate('/albums/a1?favorite=true&type=image');
      const sut = createController({ urlMode: 'filter-state', hydrate: () => ({ ...createFilterState() }) });
      const before = sut.filters;

      navigate('/albums/a1?favorite=true&type=image&at=asset-1');
      expect(sut.filters).toBe(before);

      navigate('/albums/a1?type=image&favorite=true');
      sut.onFiltersChange({ ...createFilterState(), isFavorite: true, mediaType: 'image' });
      expect(gotoMock).not.toHaveBeenCalled();
    });
  });

  // 3
  describe('query change', () => {
    it('aborts in-flight facets, fires onQueryChange once and keeps searchable results', async () => {
      navigate('/photos?q=cat');
      const onQueryChange = vi.fn();
      const sut = createController({ onQueryChange });
      // Facets for the old query are loaded, so the "cleared" assertion below can fail.
      sdkMock.searchSmartFacets.mockResolvedValueOnce(facets(3));
      await sut.loadSmartFacets(sut.filters);
      expect(sut.smartFacets?.total).toBe(3);
      const fetch = pendingFacets();
      void sut.loadSmartFacets({ ...sut.filters, isFavorite: true });
      sut.searchResults = [factory.asset()];

      navigate('/photos?q=dog');
      expect(fetch.signal()?.aborted).toBe(true);
      expect(sut.smartFacets).toBeUndefined();
      expect(sut.searchResults).toHaveLength(1);
      expect(onQueryChange).toHaveBeenCalledTimes(1);

      navigate('/photos?q=dog&favorite=true');
      expect(sut.filters.isFavorite).toBe(true);
      expect(onQueryChange).toHaveBeenCalledTimes(1);
      fetch.reject(new DOMException('aborted', 'AbortError'));
      await Promise.resolve();
    });

    it('clears the results in filter-state mode', () => {
      navigate('/albums/a1?q=cat');
      const sut = createController({ urlMode: 'filter-state', hydrate: () => createFilterState() });
      sut.searchResults = [factory.asset()];
      navigate('/albums/a1?q=dog');
      expect(sut.searchResults).toEqual([]);
    });
  });

  describe('similar photos', () => {
    it('searches by the photo in the URL, by relevance, and keeps it when a filter changes', async () => {
      navigate('/photos?similar=asset-1');
      const sut = createController();
      expect(sut.showSearchResults).toBe(true);
      expect(sut.filters.sortOrder).toBe('relevance');

      sdkMock.searchSmartFacets.mockResolvedValueOnce(facets(2));
      await sut.loadSmartFacets(sut.filters);
      const [{ smartSearchFacetsDto }] = sdkMock.searchSmartFacets.mock.calls.at(-1)!;
      expect(smartSearchFacetsDto).toMatchObject({ queryAssetId: 'asset-1', withSharedSpaces: true });
      expect(smartSearchFacetsDto).not.toHaveProperty('query');

      sut.onFiltersChange({ ...sut.filters, isFavorite: true });
      const url = new URL(gotoMock.mock.calls[0][0], 'https://gallery.test');
      expect(Object.fromEntries(url.searchParams)).toEqual({ similar: 'asset-1', favorite: 'true' });
    });

    it('closing the search keeps the filters and returns to the timeline', () => {
      navigate('/photos?similar=asset-1&favorite=true');
      const sut = createController();
      sut.clearSearch();
      navigate(gotoMock.mock.calls[0][0]);
      expect(sut.showSearchResults).toBe(false);
      expect(sut.filters).toMatchObject({ isFavorite: true, sortOrder: 'desc' });
      expect(mockPage.url.searchParams.has('similar')).toBe(false);
    });

    it('a typed search replaces the photo', () => {
      navigate('/photos?similar=asset-1');
      const sut = createController();
      navigate('/photos?q=dog');
      expect(sut.similarTo).toBeUndefined();
      expect(sut.query).toBe('dog');
    });
  });

  // 4
  describe('loadSmartFacets', () => {
    beforeEach(() => navigate('/photos?q=cat'));

    it('memoises on the request shape; a sortOrder change does not refetch', async () => {
      sdkMock.searchSmartFacets.mockResolvedValue(facets(5));
      const sut = createController();
      await sut.loadSmartFacets(sut.filters);
      await sut.loadSmartFacets({ ...sut.filters, sortOrder: 'asc' });
      expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(1);
      expect(sut.smartFacets?.total).toBe(5);
    });

    it('reuses the in-flight promise for the same key', async () => {
      const fetch = pendingFacets();
      const sut = createController();
      const first = sut.loadSmartFacets(sut.filters);
      const second = sut.loadSmartFacets(sut.filters);
      expect(second).toBe(first);
      expect(sdkMock.searchSmartFacets).toHaveBeenCalledTimes(1);
      fetch.resolve(facets(2));
      expect(await first).toEqual(facets(2));
      expect(sut.smartFacets?.total).toBe(2);
    });

    it('resolves a failed fetch to the previous facets and logs only when not aborted', async () => {
      const error = vi.spyOn(console, 'error').mockImplementation(() => {});
      sdkMock.searchSmartFacets.mockResolvedValueOnce(facets(7)).mockRejectedValueOnce(new Error('boom'));
      const sut = createController();
      await sut.loadSmartFacets(sut.filters);
      expect(await sut.loadSmartFacets({ ...sut.filters, isFavorite: true })).toEqual(facets(7));
      expect(error).toHaveBeenCalledTimes(1);

      error.mockClear();
      const fetch = pendingFacets();
      const aborted = sut.loadSmartFacets({ ...sut.filters, mediaType: 'video' });
      // An explicit second fetch: the superseding request must not fall through to another test's mock.
      const superseding = pendingFacets();
      const latest = sut.loadSmartFacets({ ...sut.filters, mediaType: 'image' });
      expect(fetch.signal()?.aborted).toBe(true);
      expect(superseding.signal()?.aborted).toBe(false);
      fetch.reject(new DOMException('aborted', 'AbortError'));
      await aborted;
      expect(error).not.toHaveBeenCalled();
      superseding.resolve(facets(1));
      expect(await latest).toEqual(facets(1));
      error.mockRestore();
    });
  });

  // 5
  describe('panel config in query mode', () => {
    beforeEach(() => navigate('/photos?q=cat'));

    it('rejects suggestions with facetFailure=throw and resolves empty with facetFailure=empty', async () => {
      vi.spyOn(console, 'error').mockImplementation(() => {});
      sdkMock.searchSmartFacets.mockRejectedValue(new Error('down'));
      const thrower = createController();
      await expect(thrower.panelConfig.suggestionsProvider!(thrower.filters)).rejects.toThrow();

      const empty = createController({ facetFailure: 'empty' });
      await expect(empty.panelConfig.suggestionsProvider!(empty.filters)).resolves.toEqual(emptySuggestions());
    });

    it('has no baseline in query mode unless queryModeProviders is false', async () => {
      const sut = createController();
      await expect(sut.panelConfig.baselineProvider!()).resolves.toBeUndefined();
      expect(browseConfig.baselineProvider).not.toHaveBeenCalled();

      const album = createController({ queryModeProviders: false });
      const baseline = await album.panelConfig.baselineProvider!();
      expect(baseline?.people).toEqual([{ id: 'p9', name: 'Bob' }]);
      expect(album.personNames.get('p9')).toBe('Bob');
    });
  });

  // 6
  describe('grouping and zoom', () => {
    it('is inert outside the browse timeline', () => {
      const sut = createController({ isBrowse: () => false });
      expect(sut.timelineProps).toEqual({
        onTimelineBucketActivate: undefined,
        temporalAnchor: undefined,
        onTemporalAnchorResolved: undefined,
        grouping: 'day',
        onGroupingChange: undefined,
      });
      expect(sut.options).not.toHaveProperty('grouping');
    });

    it('ignores a bucket click when zoom is off or a selection is active', () => {
      const bucket = { grouping: 'year' as const, date: { year: 2020 } };
      const noZoom = createController({ canZoom: () => false });
      noZoom.onTimelineBucketActivate(bucket);
      expect(noZoom.grouping).toBe('day');

      const sut = createController();
      assetMultiSelectManager.selectAsset(factory.timelineAsset());
      sut.onTimelineBucketActivate(bucket);
      expect(sut.grouping).toBe('day');

      assetMultiSelectManager.clear();
      sut.onTimelineBucketActivate(bucket);
      expect(sut.grouping).toBe('month');
      expect(sut.temporalAnchor).toEqual({ year: 2020 });
    });

    it('anchors a grouping change at the top visible bucket', () => {
      topVisibleAnchorMock.mockReturnValue({ year: 2019, month: 4 });
      const sut = createController();
      sut.onGroupingChange('month');
      expect(sut.grouping).toBe('month');
      expect(sut.temporalAnchor).toEqual({ year: 2019, month: 4 });
      expect(sut.options).toMatchObject({ grouping: 'month' });
    });
  });

  // 7
  describe('filter edits', () => {
    it('resets the anchor only for temporal edits in searchable mode', () => {
      const sut = createController();
      sut.temporalAnchor = { year: 2020 };
      sut.onFiltersChange({ ...sut.filters, isFavorite: true });
      expect(sut.temporalAnchor).toEqual({ year: 2020 });
      sut.onFiltersChange({ ...sut.filters, selectedYear: 2021 });
      expect(sut.temporalAnchor).not.toEqual({ year: 2020 });

      const album = createController({ urlMode: 'filter-state', hydrate: () => createFilterState() });
      album.temporalAnchor = { year: 2020 };
      album.onFiltersChange({ ...album.filters, selectedYear: 2021 });
      expect(album.temporalAnchor).toEqual({ year: 2020 });
    });

    it('clears the temporal filter on a timeline chip removal in filter-state mode', () => {
      const sut = createController({ urlMode: 'filter-state', hydrate: hydrateAlbumFilters });
      sut.filters = { ...sut.filters, selectedYear: 2020, selectedMonth: 3, isFavorite: true };
      sut.onRemoveFilter('timeline');
      expect(sut.filters.selectedYear).toBeUndefined();
      expect(sut.filters.selectedMonth).toBeUndefined();
      expect(sut.filters.isFavorite).toBe(true);
    });

    it('does not write the URL on clear-all while a query is committed', () => {
      navigate('/photos?q=cat&favorite=true');
      const sut = createController();
      sut.onClearAll();
      expect(sut.filters.isFavorite).toBeUndefined();
      expect(gotoMock).not.toHaveBeenCalled();
    });
  });

  describe('the place in the timeline', () => {
    const nearest = { year: 2019, month: 4, nearest: {} };

    beforeEach(() => {
      topVisibleAnchorMock.mockReturnValue({ year: 2019, month: 4 });
      timeline = { ...stubTimeline(), scrollTop: 500, grouping: 'month' } as unknown as typeof timeline;
    });

    it.each<[string, (sut: FilteredTimelineController) => void]>([
      ['a filter', (sut) => sut.onFiltersChange({ ...sut.filters, mediaType: 'video' })],
      ['a removed chip', (sut) => sut.onRemoveFilter('favorites')],
      ['clear all', (sut) => sut.onClearAll()],
    ])('is kept by %s', (_, change) => {
      navigate('/photos?favorite=true');
      const sut = createController();
      change(sut);
      expect(gotoMock).toHaveBeenCalledTimes(1);
      expect(sut.temporalAnchor).toEqual(nearest);
      expect(sut.isReturning).toBe(true);
    });

    it('is not kept at the top', () => {
      (timeline as unknown as { scrollTop: number }).scrollTop = 0;
      const sut = createController();
      sut.onFiltersChange({ ...sut.filters, isFavorite: true });
      expect(sut.temporalAnchor).toBeUndefined();
    });

    it('is left by a link or Back to other filters', () => {
      const sut = createController();
      sut.onFiltersChange({ ...sut.filters, isFavorite: true });
      navigate(gotoMock.mock.calls[0][0]);
      expect(sut.temporalAnchor).toEqual(nearest);

      navigate('/photos?type=video');
      expect(sut.temporalAnchor).toBeUndefined();
    });
  });

  // 8
  describe('bulk handlers', () => {
    it('act on the search results in query mode and the timeline in browse mode', () => {
      navigate('/photos?q=cat');
      const sut = createController();
      const asset = factory.asset({ isFavorite: false });
      sut.searchResults = [asset];
      sut.onFavorite([asset.id], true);
      expect(sut.searchResults[0].isFavorite).toBe(true);
      expect(timeline.update).not.toHaveBeenCalled();
      sut.onUndoDelete([]);
      expect(sut.searchReloadToken).toBe(1);
      sut.onSpaceAddAssets({ hiddenFromMyTimeline: true });
      expect(sut.timelineReloadToken).toBe(0);

      navigate('/photos');
      sut.onFavorite(['a'], true);
      expect(timeline.update).toHaveBeenCalledWith(['a'], expect.any(Function));
      sut.onAssetDelete(['a']);
      expect(timeline.removeAssets).toHaveBeenCalledWith(['a']);
      sut.onSpaceAddAssets({ hiddenFromMyTimeline: true });
      expect(sut.timelineReloadToken).toBe(1);
      sut.onSpaceAddAssets({});
      expect(sut.timelineReloadToken).toBe(1);
    });

    it('hides browse-only actions while search results show, keeping their own condition', () => {
      const onAction = vi.fn();
      const actions: Record<'Stack' | 'Unstack', ActionItem> = {
        Stack: { title: 'stack', onAction },
        Unstack: { title: 'unstack', onAction, $if: () => false },
      };

      navigate('/photos?q=cat');
      const sut = createController();
      const guarded = sut.browseOnly(actions);
      expect(guarded.Stack.$if?.()).toBe(false);

      navigate('/photos');
      expect(guarded.Stack.$if?.()).toBe(true);
      expect(guarded.Unstack.$if?.()).toBe(false);
      expect(guarded.Stack.onAction).toBe(onAction);
    });

    it('registers no handlers while the route cannot act', () => {
      const sut = createController();
      sut.registerSelectionContext({ canAct: () => false });
      const options = registerSelectionContextMock.mock.calls[0][0];
      expect(options.getOnFavorite()).toBeUndefined();
      expect(options.getOnDelete()).toBeUndefined();

      sut.registerSelectionContext();
      expect(registerSelectionContextMock.mock.calls[1][0].getOnFavorite()).toBe(sut.onFavorite);
    });
  });

  // 9: a persistent route switching entity must keep the typed-search names for the new URL,
  // whichever of its entity effect and the controller's URL effect runs first.
  describe('entity switch', () => {
    it.each([
      { alwaysClosed: false, collapsedOnNextAlbum: false },
      { alwaysClosed: true, collapsedOnNextAlbum: true },
    ])('with "always closed" $alwaysClosed, closes the panel on the next album: $collapsedOnNextAlbum', (row) => {
      localStorage.clear();
      filterPanelStartsClosed.set(row.alwaysClosed);
      let entity = $state('album-1');
      const sut = createController({ entityKey: () => entity });
      expect(sut.filterCollapsed).toBe(row.alwaysClosed);

      sut.filterCollapsed = false;
      flushSync();
      entity = 'album-2';
      flushSync();
      expect(sut.filterCollapsed).toBe(row.collapsedOnNextAlbum);
      filterPanelStartsClosed.set(false);
    });

    // eslint-disable-next-line unicorn/no-unnecessary-parameters
    const switchTo = (url: string, setEntity: (id: string) => void, id: string) => {
      storeTypedSearchNames(url, { personNames: new Map([['p1', 'Ann']]), tagNames: new Map() });
      mockPage.url = new URL(url, 'https://gallery.test');
      setEntity(id);
      flushSync();
    };

    it('keeps the consumed names when reset() runs after the URL effect', () => {
      navigate('/spaces/a');
      let entity = $state('a');
      let seen = 'a';
      const sut = create(
        () => new FilteredTimelineController(baseConfig()),
        (controller) => {
          $effect(() => {
            if (entity !== seen) {
              seen = entity;
              controller.reset();
            }
          });
        },
      );

      switchTo('/spaces/b?people=p1', (id) => (entity = id), 'b');
      expect(sut.filters.personIds).toEqual(['p1']);
      expect(sut.personNames.get('p1')).toBe('Ann');
    });

    it('does not report a query change when the entity effect is a pre-effect (route pattern)', () => {
      navigate('/spaces/a?q=cat');
      const onQueryChange = vi.fn();
      let entity = $state('a');
      let seen = 'a';
      const sut = create(
        () => new FilteredTimelineController(baseConfig({ onQueryChange })),
        (controller) => {
          $effect.pre(() => {
            if (entity !== seen) {
              seen = entity;
              controller.reset();
            }
          });
        },
      );

      switchTo('/spaces/b?people=p1', (id) => (entity = id), 'b');
      expect(onQueryChange).not.toHaveBeenCalled();
      expect(sut.query).toBe('');
      expect(sut.personNames.get('p1')).toBe('Ann');
    });
  });

  // 10
  describe('keys and per-route scope', () => {
    it('derives storage and panel keys', () => {
      const sut = createController({ entityKey: () => 'e1' });
      expect(sut.storageKey).toBe('gallery-filter-visible-sections-test');
      expect(sut.panelKey).toBe('e1:test-browse');
      expect(createController({ storageKey: 'custom' }).storageKey).toBe('custom');

      navigate('/photos?q=cat');
      expect(createController().panelKey).toBe(':test-search-cat');
    });

    it.each([
      ['photos', '/photos?q=cat', () => createPhotosTimeline(() => undefined), { withSharedSpaces: true }],
      [
        'recently-added',
        '/recently-added?q=cat',
        () => createRecentlyAddedTimeline(() => undefined),
        { withSharedSpaces: undefined, spaceId: undefined, albumIds: undefined },
      ],
      [
        'space',
        '/spaces/s1?q=cat',
        () =>
          createSpaceTimeline({
            getSpace: () => ({ id: 's1' }) as never,
            getMembers: () => [],
            getTimelineManager: () => undefined,
            canZoom: () => true,
            onQueryChange: () => {},
          }),
        { spaceId: 's1', withSharedSpaces: undefined },
      ],
      [
        'album',
        '/albums/a1?q=cat',
        () =>
          createAlbumTimeline({
            name: 'album',
            getAlbum: () => ({ id: 'a1', albumUsers: [] }) as never,
            getTimelineManager: () => undefined,
            isBrowse: () => true,
          }),
        { albumIds: ['a1'], spaceId: undefined, withSharedSpaces: undefined },
      ],
    ])('%s scopes its facet request', async (_name, url, build, expected) => {
      navigate(url);
      sdkMock.searchSmartFacets.mockResolvedValue(facets(1));
      const sut = create(build);
      await sut.loadSmartFacets(sut.filters);
      const dto = sdkMock.searchSmartFacets.mock.calls[0][0].smartSearchFacetsDto;
      expect(dto).toMatchObject({ query: 'cat' });
      for (const [key, value] of Object.entries(expected)) {
        expect(dto[key as keyof typeof dto]).toEqual(value);
      }
    });
  });

  it('hides the library view during a text search, which spans every photo', () => {
    const sut = createController({ showLibraryView: () => true });
    expect(sut.showLibraryView).toBe(true);

    sut.query = 'beach';
    flushSync();

    expect(sut.showLibraryView).toBe(false);
    expect(createController().showLibraryView).toBe(false);
  });

  it('counts a library view as active only while it is offered and applied', () => {
    const personal = () => ({ libraryView: LibraryView.Personal }) as TimelineManagerOptions;
    const sut = createController({ showLibraryView: () => true, timelineOptions: personal });
    expect(sut.libraryViewActive).toBe(true);
    expect(sut.activeFilterCount).toBe(0);

    sut.query = 'beach';
    flushSync();
    expect(sut.libraryViewActive).toBe(false);

    expect(createController({ showLibraryView: () => true }).libraryViewActive).toBe(false);
    expect(createController({ showLibraryView: () => false, timelineOptions: personal }).libraryViewActive).toBe(false);
  });

  it('treats a library view as narrowing, and reloads on a space add under it', () => {
    const sut = createController({
      timelineOptions: () => ({ libraryView: LibraryView.Personal }) as TimelineManagerOptions,
    });
    expect(sut.isNarrowed).toBe(true);
    expect(createController().isNarrowed).toBe(false);

    sut.onSpaceAddAssets({});
    expect(sut.timelineReloadToken).toBe(1);
  });

  describe('album stack count setting', () => {
    afterEach(() => {
      albumStackPreferences.countInAlbum = false;
    });

    it('collapses stacks and asks for album-only counts only when the setting is on', () => {
      navigate('/albums/a1');
      const sut = create(() =>
        createAlbumTimeline({
          name: 'album',
          getAlbum: () => ({ id: 'a1', albumUsers: [] }) as never,
          getTimelineManager: () => undefined,
          isBrowse: () => true,
        }),
      );
      expect(sut.options).toMatchObject({ albumId: 'a1', withStacked: true });
      expect(sut.options).not.toHaveProperty('stackCountInAlbum');

      albumStackPreferences.countInAlbum = true;
      flushSync();
      expect(sut.options).toMatchObject({ albumId: 'a1', withStacked: true, stackCountInAlbum: true });
    });
  });
});

describe('temporal picker buckets while the timeline reloads', () => {
  const june = { timeBucket: '2024-06-01', count: 3 };
  const july = { timeBucket: '2024-07-01', count: 1 };

  /** What TimelineManager does on a filter change: empty its buckets, then fill them again. */
  const reloadingTimeline = () => {
    const state = $state({ isInitialized: true, timelineBuckets: [june], assetCount: 3, months: [] });
    return state;
  };

  it('keeps the last loaded buckets until the reload finishes', () => {
    const manager = reloadingTimeline();
    const controller = createController({ getTimelineManager: () => manager as unknown as TimelineManager });
    expect(controller.panelTimeBuckets).toEqual([june]);

    manager.isInitialized = false;
    manager.timelineBuckets = [];
    expect(controller.panelTimeBuckets).toEqual([june]);

    manager.timelineBuckets = [july];
    manager.isInitialized = true;
    expect(controller.panelTimeBuckets).toEqual([july]);
  });

  it('never carries buckets over to another entity', () => {
    const manager = reloadingTimeline();
    let entity = $state('album-1');
    const controller = createController({
      getTimelineManager: () => manager as unknown as TimelineManager,
      entityKey: () => entity,
    });
    expect(controller.panelTimeBuckets).toEqual([june]);

    manager.isInitialized = false;
    manager.timelineBuckets = [];
    entity = 'album-2';

    expect(controller.panelTimeBuckets).toEqual([]);
  });
});

describe('the photo grid across a reload', () => {
  const month = (isLoaded: boolean) => ({ isInOrNearViewport: true, isLoaded });
  const reactiveTimeline = () => {
    const state = $state({ isInitialized: true, assetCount: 3, months: [month(true)], timelineBuckets: [] });
    return state;
  };

  it('keeps the result count instead of saying 0 while reloading', () => {
    const manager = reactiveTimeline();
    const controller = createController({ getTimelineManager: () => manager as unknown as TimelineManager });
    expect(controller.resultCount).toBe(3);

    manager.isInitialized = false;
    manager.assetCount = 0;
    expect(controller.resultCount).toBe(3);

    manager.assetCount = 7;
    manager.isInitialized = true;
    expect(controller.resultCount).toBe(7);
  });

  it('is loading until the months in view have their photos', () => {
    const manager = reactiveTimeline();
    const controller = createController({ getTimelineManager: () => manager as unknown as TimelineManager });
    expect(controller.isTimelineLoading).toBe(false);

    manager.isInitialized = false;
    expect(controller.isTimelineLoading).toBe(true);

    manager.months = [month(false)];
    manager.isInitialized = true;
    expect(controller.isTimelineLoading).toBe(true);

    manager.months = [month(true)];
    expect(controller.isTimelineLoading).toBe(false);
  });
});
