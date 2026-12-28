<script lang="ts">
  import OnEvents from '#lib/components/OnEvents.svelte';
  import ActiveFiltersBar from '#lib/components/filter-panel/active-filters-bar.svelte';
  import FilterDrawer from '#lib/components/filter-panel/filter-drawer.svelte';
  import FilterPanel from '#lib/components/filter-panel/filter-panel.svelte';
  import type { PinnedFilterChip } from '#lib/components/filter-panel/filter-panel.ts';
  import FilterToggleButton from '#lib/components/filter-panel/filter-toggle-button.svelte';
  import FilterToolbar from '#lib/components/filter-panel/filter-toolbar.svelte';
  import { PhoneBar, setPhoneBar } from '#lib/components/filter-panel/phone-bar.svelte.ts';
  import PhoneFloatingBar from '#lib/components/filter-panel/phone-floating-bar.svelte';
  import PhoneSearchField from '#lib/components/filter-panel/phone-search-field.svelte';
  import { usePhoneViewport } from '#lib/components/filter-panel/phone-viewport.svelte.ts';
  import SmartSearchResults from '#lib/components/search/smart-search-results.svelte';
  import FilteredEmptyState from '#lib/gallery/filtered-timeline/FilteredEmptyState.svelte';
  import LibraryViewFilter from '#lib/gallery/library-view/LibraryViewFilter.svelte';
  import { libraryViewChips } from '#lib/gallery/library-view/library-view.svelte.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { lang } from '#lib/stores/preferences.store.ts';
  import type { ComponentProps, Snippet } from 'svelte';
  import { t } from 'svelte-i18n';
  import TimelineHold from './TimelineHold.svelte';
  import type { AssetPickerFilters } from './asset-picker-filters.svelte';
  import type { FilteredTimelineController } from './filtered-timeline-controller.svelte';

  type ResultsProps = Pick<ComponentProps<typeof SmartSearchResults>, 'isShared' | 'space' | 'onScroll' | 'header'>;

  interface Props {
    controller: FilteredTimelineController;
    /** The route's upstream `<Timeline>`; unmounted while smart-search results show. */
    children: Snippet;
    searchResults: ResultsProps;
    /** Render the filter panel and toolbar (off while the route shows a selection mode). */
    chrome?: boolean;
    /** Print the result count in the active-filters bar. */
    resultCount?: boolean;
    /** The page-scoped "search here" button (#1051). */
    searchButton?: boolean;
    /** Name of the album or space the in-place search is limited to; omit on Photos (magnifier on a phone only). */
    searchScope?: string;
    /** Remount the timeline when assets go to a space hidden from my timeline (#1041). */
    reloadOnHiddenSpaceAdd?: boolean;
    testId?: string;
    /** Float the panel on its own rounded surface, for routes without UserPageLayout's card. */
    surface?: boolean;
    /** An "add photos" picker's filters, shown instead of the route's while `picking`. */
    picker?: AssetPickerFilters;
    picking?: boolean;
    /** The page shows the no-match screen in the timeline's `empty` snippet, under its leading content. */
    emptyInTimeline?: boolean;
    /** Render as the route's `<main>` with this class, so the upstream `<Timeline>` keeps its place. */
    mainClass?: string;
    /** Chips the page adds in front of the filters (Clear all leaves them). */
    pinned?: PinnedFilterChip[];
    /** Content after the timeline column inside `<main>` (absolutely positioned overlays). */
    overlay?: Snippet;
  }

  let {
    controller,
    children,
    searchResults,
    chrome = true,
    resultCount = true,
    searchButton = true,
    searchScope,
    reloadOnHiddenSpaceAdd = false,
    testId,
    surface = false,
    picker,
    picking = false,
    emptyInTimeline = false,
    mainClass,
    overlay,
    pinned = [],
  }: Props = $props();

  // On a phone the panel opens over the page, from the button in the toolbar. Whether it is open is kept
  // here, not in the saved "collapsed" preference of the desktop, so that preference cannot open it by itself.
  const phone = usePhoneViewport();
  let phoneOpen = $state(false);
  $effect(() => {
    if (!phone.current) {
      phoneOpen = false;
    }
  });
  // The drawer's own collapse control closes it; it never persists as "collapsed".
  const closeOnCollapse = (collapsed: boolean | undefined) => {
    if (collapsed) {
      phoneOpen = false;
    }
  };
  let pickerCollapsed = $state<boolean>();
  const selecting = $derived(assetMultiSelectManager.selectionActive);
  const pickerOpen = $derived(!!picker && picking);
  // Hidden, never unmounted, while the filters match nothing: leaving unmounts the `<Timeline>`, which resets
  // its manager, so the page would read as not loaded, mount the timeline again and loop on a blank screen.
  const filteredEmpty = $derived(
    controller.isLoadedEmpty && (pickerOpen ? (picker?.activeCount ?? 0) : controller.activeFilterCount) > 0,
  );
  const ownEmptyState = $derived(filteredEmpty && (!emptyInTimeline || pickerOpen));
  const pinnedChips = $derived([...pinned, ...(controller.libraryViewActive ? libraryViewChips() : [])]);
  const scopedSearch = $derived({
    placeholder: searchScope ? $t('search_in_scope', { values: { name: searchScope } }) : $t('search_in_photos'),
    query: controller.query,
    loadSuggestions: controller.loadScopedSuggestions,
    onSubmit: controller.submitSearch,
    onPick: controller.applyScopedSuggestion,
  });
  // The phone's floating bar takes the filter button and the magnifier (the toolbar keeps them from 640 px up).
  const phoneBar = new PhoneBar(() => ({
    filters:
      chrome && !picking && controller.isBrowse && (!controller.isTimelineEmpty || filteredEmpty) && !selecting
        ? { active: controller.activeFilterCount > 0 || controller.libraryViewActive, onOpen: () => (phoneOpen = true) }
        : undefined,
    search: searchButton && chrome && !picking && controller.isBrowse && !selecting ? scopedSearch : undefined,
  }));
  setPhoneBar(phoneBar);
</script>

{#snippet libraryViewSection()}
  <LibraryViewFilter />
{/snippet}

{#snippet panel(drawer: boolean)}
  {#if picker && picking}
    {#key `picker-${controller.config.entityKey?.() ?? ''}`}
      <FilterPanel
        config={picker.config}
        bind:filters={picker.filters}
        bind:collapsed={
          () => (drawer ? false : pickerCollapsed), (v) => (drawer ? closeOnCollapse(v) : (pickerCollapsed = v))
        }
        persistCollapsed={!drawer}
        timeBuckets={controller.loadedTimeBuckets()}
        storageKey={controller.storageKey}
        hidden={controller.isLoadedEmpty && picker.activeCount === 0}
      />
    {/key}
  {:else}
    <!-- A mode or query switch swaps the panel's whole suggestions provider: remount it. -->
    {#key controller.showSearchResults ? `${controller.panelKey}:${$lang}` : controller.panelKey}
      <FilterPanel
        bind:filters={controller.filters}
        bind:collapsed={
          () => !drawer && controller.filterCollapsed,
          (v) => (drawer ? closeOnCollapse(v) : (controller.filterCollapsed = v))
        }
        persistCollapsed={!drawer}
        externalToggle
        config={controller.panelConfig}
        timeBuckets={controller.panelTimeBuckets}
        storageKey={controller.storageKey}
        hidden={controller.isTimelineEmpty}
        personNames={controller.personNames}
        tagNames={controller.tagNames}
        onFiltersChange={controller.onFiltersChange}
        top={controller.showLibraryView ? libraryViewSection : undefined}
      />
    {/key}
  {/if}
{/snippet}

{#snippet filtersBar()}
  <ActiveFiltersBar
    embedded
    filters={controller.filters}
    searchQuery={controller.query}
    onClearSearch={controller.clearSearch}
    resultCount={resultCount ? controller.resultCount : undefined}
    personNames={controller.personNames}
    tagNames={controller.tagNames}
    albumNames={controller.albumNames}
    ownerNames={controller.ownerNames}
    onRemoveFilter={controller.onRemoveFilter}
    onClearAll={controller.onClearAll}
    onAddAllToCollection={controller.onAddAllToCollection}
    pinned={pinnedChips}
  />
{/snippet}

{#snippet content()}
  <div class="flex h-full" data-testid={testId}>
    <PhoneSearchField bar={phoneBar} />
    <!-- Text results, or the no-match screen, replace the timeline and with it its floating bar: the bar stays,
         without the pill for text results: they are sorted by relevance. -->
    {#if (controller.showSearchResults || ownEmptyState) && !pickerOpen && !selecting}
      <PhoneFloatingBar
        grouping={controller.isBrowse && !controller.showSearchResults ? controller.grouping : undefined}
        onGroupingChange={controller.onGroupingChange}
      />
    {/if}
    {#if phone.current}
      {#if chrome && phoneOpen}
        <FilterDrawer onClose={() => (phoneOpen = false)} testId="filter-drawer-overlay">
          {@render panel(true)}
        </FilterDrawer>
      {/if}
    {:else if chrome && surface}
      <!-- No UserPageLayout card to blend into here: give the panel the app's surface radius, an inset from the
           window edge below, and the toolbar's own py-2 above, so its top lines up with the top of the
           Years / Months / All pill. -->
      <div class="h-full shrink-0 pt-2 pb-4 max-md:pt-4">
        <div class="h-full overflow-hidden rounded-lg" data-testid="album-filter-panel-surface">
          {@render panel(false)}
        </div>
      </div>
    {:else if chrome}
      {@render panel(false)}
    {/if}
    <!-- pl-2 is the gutter every filter panel + timeline page shares. -->
    <div class="flex flex-1 flex-col overflow-hidden pl-2">
      {#if picker && picking}
        <!-- On a phone the picker's panel is the same drawer, opened from this button, in front of the chips. -->
        <div class={phone.current ? 'flex items-center gap-1 ps-2 pb-2' : 'contents'}>
          {#if phone.current && chrome && !(controller.isLoadedEmpty && picker.activeCount === 0)}
            <FilterToggleButton active={picker.activeCount > 0} onExpand={() => (phoneOpen = true)} />
          {/if}
          {#if picker.activeCount > 0}
            <div class={phone.current ? 'min-w-0 flex-1' : 'contents'}>
              <ActiveFiltersBar
                filters={picker.filters}
                resultCount={controller.totalAssetCount}
                personNames={picker.personNames}
                tagNames={picker.tagNames}
                onRemoveFilter={picker.onRemoveFilter}
                onClearAll={picker.onClearAll}
              />
            </div>
          {/if}
        </div>
      {:else if chrome}
        <FilterToolbar
          class={surface ? 'mb-2 max-md:pt-4 max-sm:pt-6' : 'mb-2'}
          grouping={controller.grouping}
          onGroupingChange={controller.onGroupingChange}
          showGrouping={controller.isBrowse && !controller.showSearchResults && !selecting}
          showFilters={controller.hasActiveFilters || pinnedChips.length > 0}
          filtersActive={controller.hasActiveFilters}
          filters={filtersBar}
          showFilterButton={!phone.current &&
            controller.filterCollapsed &&
            controller.isBrowse &&
            !controller.isTimelineEmpty &&
            !selecting}
          filterActive={controller.activeFilterCount > 0 || controller.libraryViewActive}
          onExpandFilters={() => (controller.filterCollapsed = false)}
          showSearchButton={searchButton &&
            searchScope !== undefined &&
            controller.isBrowse &&
            !selecting &&
            !phone.current}
          {scopedSearch}
        />
      {/if}
      <!-- A filter change rebuilds what is below: the old view stays up until the new one has loaded. -->
      <TimelineHold
        changeKey={controller.showSearchResults ? '' : JSON.stringify(controller.timelineQuery)}
        scope={controller.config.entityKey?.() ?? ''}
        loading={controller.isTimelineLoading}
      >
        {#if controller.showSearchResults && !pickerOpen}
          <SmartSearchResults
            bind:isLoading={controller.isLoading}
            bind:results={controller.searchResults}
            reloadToken={controller.searchReloadToken}
            searchQuery={controller.query}
            filters={controller.filters}
            language={$lang}
            {...controller.config.scope()}
            {...searchResults}
            total={controller.smartFacetTotal}
            onClear={controller.clearSearchAndFilters}
          />
        {:else}
          {#if ownEmptyState}
            <FilteredEmptyState
              message={$t('space_album_no_photos_match_filters')}
              description={$t('filtered_empty_clear_hint')}
              clearLabel={$t('timeline_empty_clear_filters')}
              onClear={pickerOpen ? picker?.onClearAll : controller.onClearAll}
            />
          {/if}
          <div class={ownEmptyState ? 'hidden' : 'contents'}>
            {#key controller.timelineReloadToken}
              {@render children()}
            {/key}
          </div>
        {/if}
      </TimelineHold>
    </div>
  </div>
{/snippet}

{#if mainClass}
  <main class={mainClass}>
    {@render content()}
    {@render overlay?.()}
  </main>
{:else}
  {@render content()}
{/if}

{#if reloadOnHiddenSpaceAdd}
  <OnEvents onSpaceAddAssets={controller.onSpaceAddAssets} />
{/if}
