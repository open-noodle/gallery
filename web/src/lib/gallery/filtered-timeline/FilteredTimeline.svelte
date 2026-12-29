<script lang="ts">
  import OnEvents from '#lib/components/OnEvents.svelte';
  import ActiveFiltersBar from '#lib/components/filter-panel/active-filters-bar.svelte';
  import FilterPanel from '#lib/components/filter-panel/filter-panel.svelte';
  import type { PinnedFilterChip } from '#lib/components/filter-panel/filter-panel.ts';
  import FilterToolbar from '#lib/components/filter-panel/filter-toolbar.svelte';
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
    /** Name of the album or space the in-place search is limited to; without one (Photos) there is no magnifier. */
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

  const selecting = $derived(assetMultiSelectManager.selectionActive);
  const pickerOpen = $derived(!!picker && picking);
  // Hidden, never unmounted, while the filters match nothing: leaving unmounts the `<Timeline>`, which resets
  // its manager, so the page would read as not loaded, mount the timeline again and loop on a blank screen.
  const filteredEmpty = $derived(
    controller.isLoadedEmpty && (pickerOpen ? (picker?.activeCount ?? 0) : controller.activeFilterCount) > 0,
  );
  const ownEmptyState = $derived(filteredEmpty && (!emptyInTimeline || pickerOpen));
  const pinnedChips = $derived([...pinned, ...(controller.libraryViewActive ? libraryViewChips() : [])]);
  const scopedSearch = $derived(
    searchScope === undefined
      ? undefined
      : {
          placeholder: $t('search_in_scope', { values: { name: searchScope } }),
          query: controller.query,
          loadSuggestions: controller.loadScopedSuggestions,
          onSubmit: controller.submitSearch,
          onPick: controller.applyScopedSuggestion,
        },
  );
</script>

{#snippet libraryViewSection()}
  <LibraryViewFilter />
{/snippet}

{#snippet panel()}
  {#if picker && picking}
    {#key `picker-${controller.config.entityKey?.() ?? ''}`}
      <FilterPanel
        config={picker.config}
        bind:filters={picker.filters}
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
        bind:collapsed={controller.filterCollapsed}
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
    {#if chrome && surface}
      <!-- No UserPageLayout card to blend into here: give the panel the app's surface radius and an
           inset from the window edge, so it reads as a floating panel. Its top lines up with the Years / Months / All pill. -->
      <div class="h-full shrink-0 pt-2 pb-4 max-md:pt-4">
        <div class="h-full overflow-hidden rounded-lg" data-testid="album-filter-panel-surface">
          {@render panel()}
        </div>
      </div>
    {:else if chrome}
      {@render panel()}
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
          class={surface ? 'mb-2 max-md:pt-4' : 'mb-2'}
          grouping={controller.grouping}
          onGroupingChange={controller.onGroupingChange}
          showGrouping={controller.isBrowse && !controller.showSearchResults && !selecting}
          showFilters={controller.hasActiveFilters || pinnedChips.length > 0}
          filtersActive={controller.hasActiveFilters}
          filters={filtersBar}
          showFilterButton={controller.filterCollapsed &&
            controller.isBrowse &&
            !controller.isTimelineEmpty &&
            !selecting}
          filterActive={controller.activeFilterCount > 0 || controller.libraryViewActive}
          onExpandFilters={() => (controller.filterCollapsed = false)}
          showSearchButton={searchButton && controller.isBrowse && !selecting}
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
