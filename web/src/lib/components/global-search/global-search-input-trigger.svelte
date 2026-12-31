<script lang="ts">
  import SearchSortDropdown from '#lib/components/filter-panel/search-sort-dropdown.svelte';
  import GlobalSearch from '#lib/components/global-search/global-search.svelte';
  import { globalSearchManager } from '#lib/managers/global-search-manager.svelte.ts';
  import { mediaQueryManager } from '#lib/stores/media-query-manager.svelte.ts';
  import { getSearchablePageState } from '#lib/utils/searchable-page-search.ts';
  import { page } from '$app/state';

  const searchablePageState = $derived(getSearchablePageState(new URL(page.url.href)));
  const showSearchSortControl = $derived(searchablePageState.isSearchable);
</script>

<div class="flex items-center gap-2">
  <GlobalSearch manager={globalSearchManager} variant="dropdown" />

  {#if showSearchSortControl}
    <div class="shrink-0">
      <SearchSortDropdown
        sortOrder={searchablePageState.sortOrder}
        compact={!mediaQueryManager.minLg}
        showRelevance={!!(searchablePageState.query || searchablePageState.similarTo)}
        onSelect={(mode) => {
          void globalSearchManager.applySearchSort(mode, searchablePageState.query);
        }}
      />
    </div>
  {/if}
</div>
