import {
  clearFilters,
  createFilterState,
  getActiveFilterCount,
  loadFilterCollapsed,
  type FilterPanelConfig,
  type FilterState,
  type FilterSuggestionsResponse,
} from '#lib/components/filter-panel/filter-panel.ts';
import { filterPanelStartsClosed } from '#lib/gallery/stores/preferences.store.ts';
import { KeptPlace } from '#lib/gallery/timeline/kept-place.ts';
import { getTimelineTopVisibleAnchor } from '#lib/gallery/timeline/timeline-anchor.ts';
import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
import {
  registerSelectionContext,
  type RegisterSelectionContextOptions,
} from '#lib/managers/command-context-manager.svelte.ts';
import { globalSearchManager } from '#lib/managers/global-search-manager.svelte.ts';
import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import type {
  TimelineAsset,
  TimelineGrouping,
  TimelineManagerOptions,
  TimelineTemporalAnchor,
} from '#lib/managers/timeline-manager/types.ts';
import SearchAddAllToCollectionModal from '#lib/modals/SearchAddAllToCollectionModal.svelte';
import type { SearchTerms } from '#lib/services/search.service.ts';
import { lang } from '#lib/stores/preferences.store.ts';
import { isEnabled } from '#lib/utils.ts';
import { withNameCapture } from '#lib/utils/filter-name-capture.ts';
import { resolveFilterNames } from '#lib/utils/filter-name-resolution.ts';
import { buildFilterStateUrl, isFilterStateUrlUnchanged, withoutAtParam } from '#lib/utils/filter-target.ts';
import { handlePhotosRemoveFilter } from '#lib/utils/photos-filter-options.ts';
import {
  removeSearchResults,
  selectAllSearchResults,
  updateSearchResults,
} from '#lib/utils/search-result-selection.ts';
import {
  buildSearchablePageUrl,
  clearSearchablePageSearch,
  getSearchablePageBasePath,
  getSearchablePageFilterState,
  getSearchablePageState,
} from '#lib/utils/searchable-page-search.ts';
import {
  buildSmartSearchFacetKey,
  buildSmartSearchFacetsParams,
  mapSmartSearchFacetsToFilterSuggestions,
} from '#lib/utils/space-search.ts';
import { clearTimelineTemporalFilter } from '#lib/utils/timeline-temporal-filters.ts';
import { getTimelineBucketZoomTarget, type ActivatableTimelineBucket } from '#lib/utils/timeline-zoom-navigation.ts';
import { consumeTypedSearchNamesInto } from '#lib/utils/typed-search/typed-search-name-cache.ts';
import {
  searchSmartFacets,
  type AssetResponseDto,
  type AssetVisibility,
  type SmartSearchFacetsResponseDto,
} from '@immich/sdk';
import { modalManager, type ActionItem } from '@immich/ui';
import { isEqual, mapValues } from 'lodash-es';
import { untrack } from 'svelte';
import { SvelteMap } from 'svelte/reactivity';
import { get } from 'svelte/store';
import { beforeNavigate, goto } from '$app/navigation';
import { page } from '$app/state';
import { HeldTimeBuckets } from './held-time-buckets';

// SvelteKit 3's page.url is read-only; the URL helpers take a URL. This is a throwaway copy, not reactive state.
const currentPageUrl = () => new URL(page.url.href);
const resolvePageUrl = (href: string) => new URL(href, page.url.href);

/** The route's smart-search scope; the keys match `SmartSearchResults`' props. */
export type SmartSearchScope = { withSharedSpaces?: boolean; spaceId?: string; albumIds?: string[] };

type TimeBucket = { timeBucket: string; count: number };

export type FilteredTimelineConfig = {
  /** Panel key prefix and the `gallery-filter-visible-sections-<name>` storage key. */
  name: string;
  /** Overrides the panel's section-visibility storage key. */
  storageKey?: string;
  /** Id of the entity a persistent route component shows (space, album); remounts the panel. */
  entityKey?: () => string;
  getTimelineManager: () => TimelineManager | undefined;
  /** Live smart-search scope, also part of the facet cache key. */
  scope: () => SmartSearchScope;
  /** Browse-mode timeline query for the current filters; the controller adds `grouping`. */
  timelineOptions: (filters: FilterState) => TimelineManagerOptions;
  /**
  Browse-mode panel config. In query mode the controller answers suggestions, baseline and the
  city/camera-model providers from the smart-search facets instead.
  */
  browseConfig: () => FilterPanelConfig;
  /**
  `searchable` (photos style) writes `q`/`sort` with the filters and re-hydrates on any URL
  change. `filter-state` (album style) writes only filter params and ignores `?at=` churn.
  */
  urlMode?: 'searchable' | 'filter-state';
  /** `filter-state` only: URL to FilterState (e.g. dropping a route-implied `albumId`). */
  hydrate?: (url: URL) => FilterState;
  /** Query mode with no facets: `throw` keeps the panel's last good facets (#910), `empty` does not. */
  facetFailure?: 'throw' | 'empty';
  /** Query-mode city/camera-model providers and baseline come from the facets (photos style). */
  queryModeProviders?: boolean;
  removeFilter?: (filters: FilterState, type: string, id?: string) => FilterState;
  /** Owner chip names already in scope (album users, space members), so no lookup is needed. */
  ownerNameSeed?: () => Iterable<{ id: string; name: string }>;
  /** Resolve album/owner chip names by id. */
  resolveNames?: boolean;
  /** Whether the library view control (#1038) applies; its view must reach the query through `timelineOptions`. */
  showLibraryView?: () => boolean;
  /** Search terms replayed by "add all to collection"; omit to hide the action. */
  collectTerms?: (filters: FilterState, query: string, similarTo?: string) => SearchTerms;
  /** Panel temporal-picker buckets in browse mode; defaults to the timeline's own buckets. */
  browseTimeBuckets?: () => TimeBucket[];
  /** False while the route shows something other than its browse timeline: grouping goes inert. */
  isBrowse?: () => boolean;
  /** Whether a bucket click may zoom; defaults to `isBrowse`. */
  canZoom?: () => boolean;
  /** Overrides the default "timeline loaded empty and nothing filters it" test. */
  isTimelineEmpty?: (controller: FilteredTimelineController) => boolean;
  onQueryChange?: () => void;
};

type FacetRequest = {
  key: string;
  controller: AbortController;
  promise: Promise<SmartSearchFacetsResponseDto | undefined>;
};

const emptyFilterSuggestions = (): FilterSuggestionsResponse => ({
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

const replaceUrl = (url: string) => goto(url, { replace: true, reset: false });

const readAtParam = () => new URLSearchParams(location.search).get('at');

const openPhoto = () => (assetViewerManager.isViewing ? assetViewerManager.asset : undefined);

/**
Names the photo the timeline shows in the address, for a reload and for coming back to the page. Not a navigation, and
`page.url` does not get it: that would make the timeline focus the photo, away from the filter being typed in.
*/
const writeAtParam = (assetId: string | undefined) => {
  const url = new URL(location.href);
  if ((url.searchParams.get('at') ?? undefined) === assetId) {
    return;
  }
  if (assetId) {
    url.searchParams.set('at', assetId);
  } else {
    url.searchParams.delete('at');
  }
  history.replaceState(history.state, '', url);
};

/**
Fork-only state behind every filtered timeline route: filter state and its URL round trip, the
committed smart-search query and its facets, grouping/zoom, chip names and the bulk-action
handlers that must act on search results while the timeline is unmounted (#908).

Construct it during component init (it registers effects). Render it with `FilteredTimeline`.
*/
export class FilteredTimelineController {
  readonly config: FilteredTimelineConfig;

  filters = $state<FilterState>(createFilterState());
  query = $state('');
  /** "View similar photos": the results are the photos that resemble this one. Never set with a `query`. */
  similarTo = $state<string>();
  readonly #heldTimeBuckets = new HeldTimeBuckets();
  #heldAssetCount?: number;
  isLoading = $state(false);
  /** Loaded smart-search results; the multi-select toolbar acts on these in query mode (#908). */
  searchResults = $state<AssetResponseDto[]>([]);
  /** Bumped to re-run the search (undo-delete restores the removed assets). */
  searchReloadToken = $state(0);
  /** Bumped to remount the timeline with a fresh manager (#1041). */
  timelineReloadToken = $state(0);
  grouping = $state<TimelineGrouping>('day');
  temporalAnchor = $state<TimelineTemporalAnchor | undefined>();
  filterCollapsed = $state(loadFilterCollapsed());
  smartFacets = $state<SmartSearchFacetsResponseDto>();

  readonly personNames = new SvelteMap<string, string>();
  readonly tagNames = new SvelteMap<string, string>();
  readonly albumNames = new SvelteMap<string, string>();
  readonly ownerNames = new SvelteMap<string, string>();

  #smartFacetKey = '';
  #facetRequest: FacetRequest | undefined;
  #filtersBeforePanelChange: FilterState;
  // Plain, not $state: the URL effect must depend on the page URL alone, so recording a URL as handled
  // from a click handler never re-runs it (#1386).
  #lastHandledUrl = '';
  readonly #keptPlace = new KeptPlace();
  /** The navigation a filter change started. Its end scrolls the timeline to the top unless an anchor is pending. */
  #navigation?: Promise<unknown>;
  #navigationType?: string;
  /** The photo that was open in the viewer when the last navigation started. */
  #leftPhoto?: AssetResponseDto;

  readonly showSearchResults = $derived(this.query.trim().length > 0 || !!this.similarTo);
  readonly activeFilterCount = $derived(getActiveFilterCount(this.filters));
  readonly hasActiveFilters = $derived(this.activeFilterCount > 0 || this.showSearchResults);
  readonly isBrowse = $derived(this.#isBrowse());
  /** The route's timeline query without grouping. */
  readonly timelineQuery = $derived(this.#timelineOptions());
  /** The browse timeline's options: the grouping must live here, it is what re-buckets. */
  readonly options = $derived(this.isBrowse ? { ...this.timelineQuery, grouping: this.grouping } : this.timelineQuery);
  readonly smartFacetTotal = $derived(this.showSearchResults ? this.smartFacets?.total : undefined);
  readonly totalAssetCount = $derived(this.#timeline()?.assetCount ?? 0);
  readonly resultCount = $derived(this.showSearchResults ? this.smartFacetTotal : this.#settledAssetCount());
  /** The browse timeline is rebuilding: its month list, or the photos of the months in view. */
  readonly isTimelineLoading = $derived.by(() => {
    const timeline = this.showSearchResults ? undefined : this.#timeline();
    if (!timeline) {
      return false;
    }
    return (
      timeline.isInitialized === false ||
      (timeline.months?.some((month) => month.isInOrNearViewport && !month.isLoaded) ?? false)
    );
  });
  /** The reloaded timeline has yet to go to where the user was. */
  readonly isReturning = $derived(
    this.isBrowse && !this.showSearchResults && !!this.temporalAnchor?.nearest && this.totalAssetCount > 0,
  );
  readonly panelTimeBuckets = $derived(
    this.showSearchResults ? (this.smartFacets?.timeBuckets ?? []) : this.#browseTimeBuckets(),
  );
  // The timeline's *loaded* result for the current options rather than a bare `assetCount === 0`:
  // clearing a filter that had 0 results would otherwise flip this true for a tick, unmounting the
  // filter panel and dropping focus.
  readonly isTimelineEmpty = $derived(this.#isTimelineEmpty());
  /** Rebuilt when the route's browse config changes (another album), since the panel keys on it. */
  readonly panelConfig = $derived.by(() => this.#buildPanelConfig());

  constructor(config: FilteredTimelineConfig) {
    this.config = config;
    this.#hydrateFromUrl();
    this.#filtersBeforePanelChange = this.filters;

    $effect(() => {
      this.#filtersBeforePanelChange = this.filters;
    });
    // A person's page has filters but shows no search results, so a search from it opens Photos. Its filters stay
    // behind: in a space they hold the ids of space people, which Photos does not know.
    $effect(() =>
      globalSearchManager.registerSearchablePageFilters(() =>
        getSearchablePageBasePath(page.url.pathname) ? this.filters : undefined,
      ),
    );
    if (config.resolveNames !== false) {
      $effect(() => {
        for (const { id, name } of config.ownerNameSeed?.() ?? []) {
          this.ownerNames.set(id, name);
        }
        void resolveFilterNames(this.filters, { albumNames: this.albumNames, ownerNames: this.ownerNames });
      });
    }
    $effect(() => this.#onUrlChange());

    // The library view (#1038) is the one filter that is not in the URL.
    let libraryView = untrack(() => this.timelineQuery.libraryView);
    $effect.pre(() => {
      const next = this.timelineQuery.libraryView;
      if (next !== libraryView) {
        libraryView = next;
        untrack(() => this.#keepPlace());
      }
    });
    // The panel narrows the timeline: the place stays on screen while the rows are laid out anew.
    $effect.pre(() => {
      void this.filterCollapsed;
      untrack(() => {
        const timeline = this.#timeline();
        if (timeline) {
          this.#keptPlace.hold(timeline);
        }
      });
    });
    $effect(() => {
      const timeline = this.#timeline();
      if (timeline?.viewportWidth) {
        untrack(() => void this.#keptPlace.relayout(timeline));
      }
    });
    beforeNavigate(({ type, shallow }) => {
      if (shallow) {
        return;
      }
      this.#navigationType = type;
      const timeline = this.#timeline();
      this.#leftPhoto = openPhoto();
      if (type !== 'popstate' && timeline?.isInitialized && this.#keptPlace.hasMoved(timeline)) {
        writeAtParam(undefined);
      }
    });
    // Another album or space in the same route component is a new arrival for "start closed" too.
    let entity = config.entityKey?.();
    $effect(() => {
      const next = config.entityKey?.();
      if (next !== entity) {
        entity = next;
        if (get(filterPanelStartsClosed)) {
          this.filterCollapsed = true;
        }
      }
    });
  }

  /** Remount key for the panel: a mode or query switch swaps its whole suggestions provider. */
  get panelKey() {
    const entity = this.config.entityKey?.() ?? '';
    return this.showSearchResults
      ? `${entity}:${this.config.name}-search-${this.similarTo ?? this.query.trim()}`
      : `${entity}:${this.config.name}-browse`;
  }

  get storageKey() {
    return this.config.storageKey ?? `gallery-filter-visible-sections-${this.config.name}`;
  }

  /** The timeline finished loading and holds nothing (album-style emptiness test). */
  get isLoadedEmpty() {
    const timeline = this.#timeline();
    return !!timeline?.isInitialized && !((timeline.months?.length ?? 0) > 0) && this.totalAssetCount === 0;
  }

  /** Grouping/zoom props for `<Timeline>`; inert outside the browse timeline. */
  get timelineProps() {
    const browse = this.isBrowse;
    return {
      onTimelineBucketActivate: browse ? this.onTimelineBucketActivate : undefined,
      temporalAnchor: browse ? this.temporalAnchor : undefined,
      onTemporalAnchorResolved: browse ? this.onTemporalAnchorResolved : undefined,
      grouping: browse ? this.grouping : ('day' as TimelineGrouping),
      onGroupingChange: browse ? this.onGroupingChange : undefined,
    };
  }

  /** Select-all over the loaded results in query mode; undefined lets the timeline select. */
  get onSelectAll() {
    return this.showSearchResults
      ? () => selectAllSearchResults(this.searchResults, assetMultiSelectManager)
      : undefined;
  }

  /** Filters, a search or a library view (#1038) narrow the timeline: empty then means no results, not an empty library. */
  get isNarrowed() {
    return this.hasActiveFilters || !!this.timelineQuery.libraryView;
  }

  /** A text search spans every photo, so the library view (#1038) is hidden while one runs. */
  get showLibraryView() {
    return !!this.config.showLibraryView?.() && this.isBrowse && !this.showSearchResults;
  }

  /** A library view (#1038) other than Both narrows the timeline: its chip shows and the filter button is marked. */
  get libraryViewActive() {
    return this.showLibraryView && !!this.timelineQuery.libraryView;
  }

  get onAddAllToCollection() {
    return this.config.collectTerms ? this.#addAllToCollection : undefined;
  }

  // --- filter panel, chips and URL -------------------------------------------------------------

  onFiltersChange = (nextFilters: FilterState) => {
    if (this.config.urlMode === 'filter-state') {
      this.#syncUrl(nextFilters);
      return;
    }
    const before = this.#filtersBeforePanelChange;
    if (
      nextFilters.dateAfter !== before.dateAfter ||
      nextFilters.dateBefore !== before.dateBefore ||
      nextFilters.selectedYear !== before.selectedYear ||
      nextFilters.selectedMonth !== before.selectedMonth
    ) {
      this.temporalAnchor = undefined;
    }
    this.#syncUrl(nextFilters);
  };

  onRemoveFilter = (type: string, id?: string) => {
    if (type === 'timeline') {
      this.temporalAnchor = undefined;
    }
    if (this.config.urlMode === 'filter-state' && type === 'timeline') {
      this.filters = clearTimelineTemporalFilter(this.filters);
    } else {
      this.filters = (this.config.removeFilter ?? handlePhotosRemoveFilter)(this.filters, type, id);
    }
    this.#syncUrl(this.filters);
  };

  onClearAll = () => {
    this.filters = clearFilters(this.filters);
    this.temporalAnchor = undefined;
    if (this.config.urlMode === 'filter-state' || !this.showSearchResults) {
      this.#syncUrl(this.filters);
    }
  };

  /** The no-match screen's button: the text goes too, or nothing would come back. */
  clearSearchAndFilters = () => {
    this.onClearAll();
    this.clearSearch();
  };

  clearSearch = () => {
    this.isLoading = false;
    const nextUrl = clearSearchablePageSearch(currentPageUrl(), this.filters.sortOrder, this.filters);
    if (nextUrl) {
      void replaceUrl(nextUrl);
    }
  };

  /** Re-seeds everything from the URL, for a route whose component persists across entities. */
  reset() {
    this.#abortFacets();
    this.#heldTimeBuckets.clear();
    this.#heldAssetCount = undefined;
    // Person/tag names are kept: they are keyed by id, and the typed-search names for the new URL
    // may already have been consumed (destructively) by the URL effect.
    this.albumNames.clear();
    this.ownerNames.clear();
    this.#hydrateFromUrl();
    this.isLoading = false;
    this.grouping = 'day';
    this.#forgetPlace();
  }

  // --- grouping and zoom -----------------------------------------------------------------------

  onTimelineBucketActivate = (bucket: ActivatableTimelineBucket) => {
    if (!(this.config.canZoom?.() ?? this.isBrowse) || assetMultiSelectManager.selectionActive) {
      return;
    }
    const result = getTimelineBucketZoomTarget(bucket);
    if (!result) {
      return;
    }
    this.grouping = result.grouping;
    this.temporalAnchor = result.anchor;
  };

  onGroupingChange = (grouping: TimelineGrouping) => {
    const anchor = getTimelineTopVisibleAnchor(this.#timeline() as TimelineManager);
    this.grouping = grouping;
    this.temporalAnchor = anchor;
  };

  onTemporalAnchorResolved = () => {
    const anchor = this.temporalAnchor;
    if (!anchor?.nearest || !this.#navigation) {
      this.#arrive();
      return;
    }
    void this.#navigation.finally(() =>
      // After the timeline has handled the end of the navigation.
      setTimeout(() => {
        if (this.temporalAnchor === anchor) {
          this.#arrive();
        }
      }, 0),
    );
  };

  // --- bulk actions: the timeline is unmounted while results show (#908) ------------------------

  /** Stack/unstack act on the browse timeline only: hidden while search results show. */
  browseOnly = <T extends Record<string, ActionItem>>(actions: T) =>
    mapValues(actions, (action) => ({ ...action, $if: () => !this.showSearchResults && isEnabled(action) })) as T;

  onFavorite = (ids: string[], isFavorite: boolean) => {
    if (this.showSearchResults) {
      updateSearchResults(this.searchResults, ids, (asset) => (asset.isFavorite = isFavorite));
      return;
    }
    this.#timeline()?.update(ids, (asset) => (asset.isFavorite = isFavorite));
  };

  onArchive = (ids: string[], visibility: AssetVisibility) => {
    if (this.showSearchResults) {
      updateSearchResults(this.searchResults, ids, (asset) => (asset.visibility = visibility));
      return;
    }
    this.#timeline()?.update(ids, (asset) => (asset.visibility = visibility));
  };

  /** View-only removal (delete, remove-from-collection, visibility moves). */
  onAssetDelete = (assetIds: string[]) => {
    if (this.showSearchResults) {
      removeSearchResults(this.searchResults, assetIds);
      return;
    }
    this.#timeline()?.removeAssets(assetIds);
  };

  onUndoDelete = (assets: TimelineAsset[]) => {
    if (this.showSearchResults) {
      // Undo hands back TimelineAssets; the results hold AssetResponseDtos, so re-run the search.
      this.searchReloadToken++;
      return;
    }
    this.#timeline()?.upsertAssets(assets);
  };

  onSetVisibility = (assetIds: string[]) => {
    this.onAssetDelete(assetIds);
    assetMultiSelectManager.clear();
  };

  /**
  #1041: adding photos to a space the caller hides from their own timeline changes what the
  server returns, but the mounted manager has cached its buckets. Remount rather than
  `removeAssets`: an asset that also reaches a still-visible space must stay, and deciding that
  client-side is the simulation the hide-from-timeline design abandoned.
  */
  onSpaceAddAssets = ({ hiddenFromMyTimeline }: { hiddenFromMyTimeline?: boolean }) => {
    if ((hiddenFromMyTimeline || this.timelineQuery.libraryView) && !this.showSearchResults) {
      this.timelineReloadToken++;
    }
  };

  /** Registers the cmdk selection context with this route's bulk handlers. */
  registerSelectionContext(options: Partial<RegisterSelectionContextOptions> & { canAct?: () => boolean } = {}) {
    const { canAct = () => true, ...overrides } = options;
    const available = () => canAct() && (this.showSearchResults || !!this.#timeline());
    registerSelectionContext({
      getAssets: () => assetMultiSelectManager.assets,
      clearSelection: () => assetMultiSelectManager.clear(),
      getOnFavorite: () => (available() ? this.onFavorite : undefined),
      getOnArchive: () => (available() ? this.onArchive : undefined),
      getOnDelete: () => (available() ? this.onAssetDelete : undefined),
      getOnUndoDelete: () => (available() ? this.onUndoDelete : undefined),
      ...overrides,
    });
  }

  // --- internals -------------------------------------------------------------------------------

  /** Call before a change to the filters reloads the timeline: it opens where the user is, not at the top. */
  #keepPlace(viewed = openPhoto()) {
    if (this.temporalAnchor && !this.temporalAnchor.nearest) {
      // Still on its way to a year or month the user asked for.
      return;
    }
    this.temporalAnchor = this.#keptPlace.keep(this.#timeline(), { viewed, atAssetId: readAtParam() });
  }

  #forgetPlace() {
    this.#keptPlace.forget();
    this.temporalAnchor = undefined;
  }

  #arrive() {
    const isKept = !!this.temporalAnchor?.nearest;
    this.temporalAnchor = undefined;
    if (isKept) {
      writeAtParam(this.#keptPlace.arrive(this.#timeline()));
    } else {
      this.#keptPlace.forget();
    }
  }

  #timeline() {
    return this.config.getTimelineManager();
  }

  #isTimelineEmpty() {
    const custom = this.config.isTimelineEmpty;
    return custom ? custom(this) : !!this.#timeline()?.isEmptyForOptions(this.options) && !this.isNarrowed;
  }

  #isBrowse() {
    return this.config.isBrowse?.() ?? true;
  }

  #timelineOptions() {
    return this.config.timelineOptions(this.filters);
  }

  #browseTimeBuckets() {
    return this.config.browseTimeBuckets?.() ?? this.loadedTimeBuckets();
  }

  /** The browse or picker timeline's buckets, held over a reload. */
  loadedTimeBuckets(): TimeBucket[] {
    return this.#heldTimeBuckets.read(this.#timeline(), this.config.entityKey?.() ?? '');
  }

  /** A reload empties the timeline first; its last count stands in, so the bar never reads "0 results" meanwhile. */
  #settledAssetCount() {
    if (this.#timeline()?.isInitialized === false && this.#heldAssetCount !== undefined) {
      return this.#heldAssetCount;
    }
    const count = this.totalAssetCount;
    this.#heldAssetCount = count;
    return count;
  }

  #urlToken(url = currentPageUrl()) {
    if (this.config.urlMode === 'filter-state') {
      return withoutAtParam(url.search);
    }
    const { query, sortOrder } = getSearchablePageState(url);
    return `${query}:${sortOrder}:${url.search}`;
  }

  #readFilters(url = currentPageUrl()): FilterState {
    if (this.config.urlMode === 'filter-state') {
      return { ...createFilterState(), ...this.config.hydrate?.(url) };
    }
    const { sortOrder } = getSearchablePageState(url);
    return { ...createFilterState(), ...getSearchablePageFilterState(url), sortOrder };
  }

  /**
  Applies a URL this controller is about to navigate to, from the event handler that caused it. The URL
  effect then finds it handled and writes nothing: Svelte >= 5.58.1 can leave the timeline's keyed months
  `{#each}` uncommitted when an effect writes the state it depends on during a flush, which emptied the
  timeline after a filter click (#1386, sveltejs/svelte 19506). Back/forward and links still go through
  the effect.
  */
  #navigate(nextUrl: string) {
    const url = resolvePageUrl(nextUrl);
    this.#keepPlace();
    this.filters = this.#readFilters(url);
    this.#lastHandledUrl = this.#urlToken(url);
    const navigation = replaceUrl(nextUrl);
    this.#navigation = navigation;
    void navigation?.finally(() => {
      if (this.#navigation === navigation) {
        this.#navigation = undefined;
      }
    });
  }

  #hydrateFromUrl() {
    // The explicit temporal keys are part of the searchable pages' initial shape.
    const temporal = { dateAfter: undefined, dateBefore: undefined, selectedYear: undefined, selectedMonth: undefined };
    const filters = this.#readFilters();
    this.filters = this.config.urlMode === 'filter-state' ? filters : { ...temporal, ...filters };
    const { query, similarTo } = getSearchablePageState(currentPageUrl());
    this.query = query;
    this.similarTo = similarTo;
    this.#lastHandledUrl = this.#urlToken();
    consumeTypedSearchNamesInto(page.url.pathname + page.url.search, this.personNames, this.tagNames);
  }

  // Every filter, the temporal picker's year/month included, round-trips through the URL, so
  // rebuilding FilterState from the URL alone is lossless: back/forward, a shared link and the
  // `?at=` write from closing the asset viewer all re-hydrate the same state.
  #onUrlChange() {
    const token = this.#urlToken();
    if (token === this.#lastHandledUrl) {
      return;
    }
    const { query: nextQuery, similarTo: nextSimilarTo } = getSearchablePageState(currentPageUrl());
    untrack(() => {
      const queryChanged = nextQuery !== this.query || nextSimilarTo !== this.similarTo;
      const timelineQuery = this.timelineQuery;
      if (queryChanged) {
        // A new query invalidates the facets outright; a failed fetch would otherwise keep
        // annotating the new results with the previous query's total and buckets.
        this.#abortFacets();
        if (this.config.urlMode === 'filter-state') {
          this.searchResults = [];
        }
      }
      this.filters = this.#readFilters();
      this.query = nextQuery;
      this.similarTo = nextSimilarTo;
      if (queryChanged || !isEqual(timelineQuery, this.timelineQuery)) {
        // A link or Back opens the page where its address says, or at the top.
        if (this.#navigationType === 'goto' && !page.url.searchParams.has('at')) {
          this.#keepPlace(this.#leftPhoto);
        } else {
          this.#forgetPlace();
        }
      }
      this.isLoading = false;
      this.#lastHandledUrl = token;
      consumeTypedSearchNamesInto(page.url.pathname + page.url.search, this.personNames, this.tagNames);
      if (queryChanged) {
        this.config.onQueryChange?.();
      }
    });
  }

  #syncUrl(nextFilters: FilterState) {
    if (this.config.urlMode === 'filter-state') {
      const nextUrl = buildFilterStateUrl(currentPageUrl(), nextFilters);
      // Not a string compare: buildFilterStateUrl re-appends the filter params last.
      if (!isFilterStateUrlUnchanged(currentPageUrl(), nextUrl)) {
        this.#navigate(nextUrl);
      }
      return;
    }
    // `createFilterState()` defaults sortOrder to 'desc'; passing that through would stamp
    // `sort=desc` on every filter URL. With a query committed, 'desc' is a deliberate choice.
    const sortOrder =
      !this.showSearchResults &&
      nextFilters.sortOrder === 'desc' &&
      !getSearchablePageState(currentPageUrl()).hasExplicitSort
        ? 'relevance'
        : nextFilters.sortOrder;
    const nextUrl = buildSearchablePageUrl(currentPageUrl(), this.query, sortOrder, nextFilters);
    if (nextUrl && nextUrl !== page.url.pathname + page.url.search) {
      this.#navigate(nextUrl);
    }
  }

  #abortFacets() {
    this.#facetRequest?.controller.abort();
    this.#facetRequest = undefined;
    this.smartFacets = undefined;
    this.#smartFacetKey = '';
  }

  #facetArgs(filters: FilterState) {
    return {
      query: this.query.trim(),
      queryAssetId: this.similarTo,
      filters,
      ...this.config.scope(),
      language: get(lang),
    };
  }

  /** Facets for the committed query, memoised on the request shape (sortOrder does not refetch). */
  loadSmartFacets(filters: FilterState): Promise<SmartSearchFacetsResponseDto | undefined> {
    const args = this.#facetArgs(filters);
    if (!args.query && !args.queryAssetId) {
      return Promise.resolve(undefined);
    }
    const key = buildSmartSearchFacetKey(args);
    if (this.smartFacets && this.#smartFacetKey === key) {
      return Promise.resolve(this.smartFacets);
    }
    if (this.#facetRequest?.key === key) {
      return this.#facetRequest.promise;
    }

    this.#facetRequest?.controller.abort();
    const controller = new AbortController();
    const promise = searchSmartFacets(
      { smartSearchFacetsDto: buildSmartSearchFacetsParams(args) },
      { signal: controller.signal },
    )
      .then((result) => {
        if (this.#facetRequest?.key === key && !controller.signal.aborted) {
          this.smartFacets = result;
          this.#smartFacetKey = key;
        }
        return result;
      })
      .catch((error: unknown) => {
        if (!controller.signal.aborted) {
          console.error('Failed to fetch smart search facets:', error);
        }
        return this.smartFacets;
      })
      .finally(() => {
        if (this.#facetRequest?.key === key) {
          this.#facetRequest = undefined;
        }
      });

    this.#facetRequest = { key, controller, promise };
    return promise;
  }

  #buildPanelConfig(): FilterPanelConfig {
    const config = this.config;
    // Read once per rebuild: an in-flight provider keeps the entity it was built for.
    const browse = config.browseConfig();
    const facetSuggestions = async (filters: FilterState) => {
      const facets = await this.loadSmartFacets(filters);
      if (!facets) {
        if (config.facetFailure === 'empty') {
          return emptyFilterSuggestions();
        }
        // #910: never resolve with a fabricated empty response; the panel cannot tell it from an
        // empty library and would hide every section. Rejecting keeps the last good facets.
        throw new Error('smart-search facets unavailable');
      }
      return mapSmartSearchFacetsToFilterSuggestions(facets, { spaceId: config.scope().spaceId });
    };
    // Uncached on purpose: a second facet request would abort the page's in-flight one.
    const facetList = async (patch: Partial<FilterState>, list: 'cities' | 'cameraModels') => {
      const args = this.#facetArgs({ ...this.filters, ...patch });
      if (!args.query && !args.queryAssetId) {
        return [];
      }
      const facets = await searchSmartFacets({ smartSearchFacetsDto: buildSmartSearchFacetsParams(args) });
      return facets[list];
    };
    const browseList = async (list: Promise<string[]> | undefined) => (await list) ?? [];

    const panelConfig: FilterPanelConfig = {
      ...browse,
      suggestionsProvider: (filters) =>
        this.showSearchResults ? facetSuggestions(filters) : browse.suggestionsProvider!(filters),
    };
    if (config.queryModeProviders !== false) {
      // #910: no baseline in query mode; `undefined` means "don't hide anything".
      panelConfig.baselineProvider = async () => (this.showSearchResults ? undefined : browse.baselineProvider?.());
      panelConfig.providers = {
        ...browse.providers,
        cities: (country, context) =>
          this.showSearchResults
            ? facetList({ country }, 'cities')
            : browseList(browse.providers?.cities?.(country, context)),
        cameraModels: (make, context) =>
          this.showSearchResults
            ? facetList({ make }, 'cameraModels')
            : browseList(browse.providers?.cameraModels?.(make, context)),
      };
    }
    const captured = withNameCapture(panelConfig, this.personNames, this.tagNames);
    const baseline = captured.baselineProvider;
    if (baseline) {
      captured.baselineProvider = async () => {
        const result = await baseline();
        for (const person of result?.people ?? []) {
          this.personNames.set(person.id, person.name);
        }
        for (const tag of result?.tags ?? []) {
          this.tagNames.set(tag.id, tag.name);
        }
        return result;
      };
    }
    return captured;
  }

  #addAllToCollection = () => {
    const query = this.query.trim();
    void modalManager.show(SearchAddAllToCollectionModal, {
      terms: this.config.collectTerms!(this.filters, query, this.similarTo),
      total: this.showSearchResults ? (this.smartFacetTotal ?? 0) : this.totalAssetCount,
      smartSearchEnabled: this.showSearchResults,
      language: get(lang),
    });
  };
}
