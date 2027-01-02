<script lang="ts">
  import OnEvents from '#lib/components/OnEvents.svelte';
  import ActiveFiltersBar from '#lib/components/filter-panel/active-filters-bar.svelte';
  import FilterDrawer from '#lib/components/filter-panel/filter-drawer.svelte';
  import FilterPanel from '#lib/components/filter-panel/filter-panel.svelte';
  import FilterToolbar from '#lib/components/filter-panel/filter-toolbar.svelte';
  import { PhoneBar, setPhoneBar } from '#lib/components/filter-panel/phone-bar.svelte.ts';
  import PhoneFloatingBar from '#lib/components/filter-panel/phone-floating-bar.svelte';
  import { usePhoneViewport } from '#lib/components/filter-panel/phone-viewport.svelte.ts';
  import SearchAddAllButton from '#lib/components/search/SearchAddAllButton.svelte';
  import SmartSearchResults from '#lib/components/search/smart-search-results.svelte';
  import FilteredEmptyState from '#lib/gallery/filtered-timeline/FilteredEmptyState.svelte';
  import LibraryViewFilter from '#lib/gallery/library-view/LibraryViewFilter.svelte';
  import { libraryViewChips } from '#lib/gallery/library-view/library-view.svelte.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { globalSearchManager } from '#lib/managers/global-search-manager.svelte.ts';
  import { lang } from '#lib/stores/preferences.store.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { AssetMediaSize } from '@immich/sdk';
  import type { ComponentProps, Snippet } from 'svelte';
  import { t } from 'svelte-i18n';
  import TimelineHold from './TimelineHold.svelte';
  import type { AssetPickerFilters } from './asset-picker-filters.svelte';
  import type { FilteredTimelineController } from './filtered-timeline-controller.svelte';

  type ResultsProps = Pick<ComponentProps<typeof SmartSearchResults>, 'isShared' | 'space' | 'onScroll'>;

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
    /** The route is itself a filter (a person): "Add all N to…" shows without any active filter too. */
    implicitFilter?: boolean;
    /** A page with a title: on a phone, the place of the chosen filters is kept while none is chosen. */
    reserveFilters?: boolean;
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
    implicitFilter = false,
    reserveFilters = false,
    reloadOnHiddenSpaceAdd = false,
    testId,
    surface = false,
    picker,
    picking = false,
    emptyInTimeline = false,
    mainClass,
    overlay,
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
  const pinnedChips = $derived(controller.libraryViewActive ? libraryViewChips() : []);
  // Hidden, never unmounted, while the filters match nothing: leaving unmounts the `<Timeline>`, which resets
  // its manager, so the page would read as not loaded, mount the timeline again and loop on a blank screen.
  const filteredEmpty = $derived(
    controller.isLoadedEmpty && (pickerOpen ? (picker?.activeCount ?? 0) : controller.activeFilterCount) > 0,
  );
  const ownEmptyState = $derived(filteredEmpty && (!emptyInTimeline || pickerOpen));
  const showFiltersBar = $derived(controller.hasActiveFilters || pinnedChips.length > 0);
  const showAddAll = $derived(
    implicitFilter && !selecting && !!controller.onAddAllToCollection && controller.totalAssetCount > 0,
  );
  const showFilterButton = $derived(
    !phone.current && controller.filterCollapsed && controller.isBrowse && !controller.isTimelineEmpty && !selecting,
  );
  // The phone's floating bar takes the filter button (the toolbar keeps it from 640 px up).
  // While an "add photos" picker is up, the button opens the picker's filters: at the top, its own bar would hide it.
  const phoneFilters = $derived.by(() => {
    const onOpen = () => (phoneOpen = true);
    if (!chrome) {
      return;
    }
    if (picker && picking) {
      const active = picker.activeCount > 0;
      return active || !controller.isLoadedEmpty ? { active, onOpen } : undefined;
    }
    if (controller.isBrowse && (!controller.isTimelineEmpty || filteredEmpty) && !selecting) {
      return { active: controller.activeFilterCount > 0 || controller.libraryViewActive, onOpen };
    }
  });
  setPhoneBar(new PhoneBar(() => ({ filters: phoneFilters })));

  // The count of text results comes with the panel's facets. On a phone the closed panel is not there to ask.
  $effect(() => {
    void $lang;
    if (phone.current && controller.showSearchResults) {
      void controller.loadSmartFacets(controller.filters);
    }
  });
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

{#snippet addAllButton()}
  <!-- Desktop only, like the grouping pill it sits beside: the label wraps beside an open panel on a phone. Alone
       with the pill, the whole toolbar is desktop only: an empty row would push the page down on a phone. -->
  <div class="hidden md:block">
    <SearchAddAllButton total={controller.resultCount ?? 0} onclick={() => controller.onAddAllToCollection?.()} />
  </div>
{/snippet}

{#snippet filtersBar()}
  <ActiveFiltersBar
    embedded
    filters={controller.filters}
    searchQuery={controller.similarTo ? $t('search_mode_similar_to') : controller.query}
    searchThumbnailUrl={controller.similarTo &&
      getAssetMediaUrl({ id: controller.similarTo, size: AssetMediaSize.Thumbnail })}
    onClearSearch={controller.clearSearch}
    resultCount={resultCount ? controller.resultCount : undefined}
    showCount={!controller.showSearchResults}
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
    <!-- Text results, or the no-match screen, replace the timeline and with it its floating bar: the bar stays,
         without the pill for text results: they are sorted by relevance. -->
    {#if pickerOpen}
      <!-- The picker's timeline has no floating bar of its own. -->
      <PhoneFloatingBar />
    {:else if (controller.showSearchResults || ownEmptyState) && !selecting}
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
      <!-- No UserPageLayout card to blend into here: give the panel the app's surface radius and an
           inset from the window edge, so it reads as a floating panel. Its top lines up with the Years / Months / All pill.
           The panel's own two boxes are rounded: clipping them here leaves see-through corners in Chrome on a 2x screen. -->
      <div class="h-full shrink-0 pt-2 pb-4 max-md:pt-4">
        <div class="h-full *:*:rounded-lg *:rounded-lg" data-testid="album-filter-panel-surface">
          {@render panel(false)}
        </div>
      </div>
    {:else if chrome}
      {@render panel(false)}
    {/if}
    <!-- pl-2 is the gutter every filter panel + timeline page shares. -->
    <div class="flex flex-1 flex-col overflow-hidden pl-2">
      {#if picker && picking}
        {#if picker.activeCount > 0}
          <ActiveFiltersBar
            filters={picker.filters}
            resultCount={controller.totalAssetCount}
            personNames={picker.personNames}
            tagNames={picker.tagNames}
            onRemoveFilter={picker.onRemoveFilter}
            onClearAll={picker.onClearAll}
          />
        {/if}
      {:else if chrome}
        <FilterToolbar
          class={`${surface ? 'mb-2 max-md:pt-4 max-sm:pt-6' : 'mb-2'} ${showFiltersBar || showFilterButton || reserveFilters ? '' : 'hidden md:flex'}`}
          grouping={controller.grouping}
          onGroupingChange={controller.onGroupingChange}
          showGrouping={controller.isBrowse && !controller.showSearchResults && !selecting}
          showFilters={showFiltersBar || showAddAll}
          filtersActive={controller.hasActiveFilters}
          filters={showFiltersBar ? filtersBar : showAddAll ? addAllButton : undefined}
          {reserveFilters}
          {showFilterButton}
          filterActive={controller.activeFilterCount > 0 || controller.libraryViewActive}
          onExpandFilters={() => (controller.filterCollapsed = false)}
          showPhotoSize={controller.showSearchResults && !selecting}
          showSearchButton={searchButton && controller.isBrowse && !selecting}
          onSearch={searchButton ? () => globalSearchManager.open() : undefined}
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
            queryAssetId={controller.similarTo}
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
