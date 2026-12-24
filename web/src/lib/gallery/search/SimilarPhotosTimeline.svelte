<script lang="ts">
  import type { PinnedFilterChip } from '#lib/components/filter-panel/filter-panel.ts';
  import GalleryViewer from '#lib/components/shared-components/gallery-viewer/GalleryViewer.svelte';
  import TimelineGroupingControl from '#lib/components/timeline/TimelineGroupingControl.svelte';
  import FilteredEmptyState from '#lib/gallery/filtered-timeline/FilteredEmptyState.svelte';
  import FilteredTimeline from '#lib/gallery/filtered-timeline/FilteredTimeline.svelte';
  import { createSimilarPhotosTimeline } from '#lib/gallery/search/similar-photos.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
  import type { Viewport } from '#lib/managers/timeline-manager/types.ts';
  import type { SearchTerms } from '#lib/services/search.service.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { navigate } from '#lib/utils/navigation.ts';
  import { AssetMediaSize, type AssetResponseDto } from '@immich/sdk';
  import { LoadingSpinner } from '@immich/ui';
  import { mdiImageSearch } from '@mdi/js';
  import { t } from 'svelte-i18n';

  interface Props {
    /** The search without its filters. */
    terms: SearchTerms & { queryAssetId: string };
    assets: AssetResponseDto[];
    /** The first page is on its way. */
    isLoading: boolean;
    isLoadingMore: boolean;
    onEndReached: () => void;
    onReload: () => void;
    onAssetChange: (asset: AssetResponseDto) => void;
    onAssetRemove: (assetId: string) => void;
    onRemoveSource: () => void;
  }

  let {
    terms,
    assets,
    isLoading,
    isLoadingMore,
    onEndReached,
    onReload,
    onAssetChange,
    onAssetRemove,
    onRemoveSource,
  }: Props = $props();

  const isEmpty = $derived(!isLoading && assets.length === 0);
  const similar = createSimilarPhotosTimeline({ getTerms: () => terms, isEmpty: () => isEmpty });

  // The source photo is a chip of the filter bar, in front of the filters; Clear all keeps it.
  const sourceChips = $derived<PinnedFilterChip[]>([
    {
      type: 'similar-photos',
      icon: mdiImageSearch,
      labelKey: 'similar_photos',
      removeLabelKey: 'search_mode_remove_similar',
      thumbnail: {
        url: getAssetMediaUrl({ id: terms.queryAssetId, size: AssetMediaSize.Thumbnail }),
        labelKey: 'similar_photos_open_source',
        onOpen: () => void navigate({ targetRoute: 'current', assetId: terms.queryAssetId }),
      },
      onRemove: onRemoveSource,
    },
  ]);

  const viewport: Viewport = $state({ width: 0, height: 0 });
  let scrollElement = $state<HTMLElement>();
</script>

<!-- The album page's layout: the page's app bar floats over it. -->
<FilteredTimeline
  controller={similar}
  mainClass="relative h-dvh overflow-hidden px-2 pt-(--control-bar-height) max-md:pt-(--control-bar-height-md) md:px-6"
  testId="discovery-timeline"
  surface
  searchButton={false}
  searchResults={{ isShared: false }}
  pinned={sourceChips}
>
  <section
    class="flex-1 immich-scrollbar overflow-y-auto"
    data-testid="similar-photos-results"
    bind:this={scrollElement}
    bind:clientHeight={viewport.height}
  >
    <div bind:clientWidth={viewport.width}>
      <!-- The gallery hosts the viewer: keep it for the source photo when the filters leave no result. -->
      {#if assets.length > 0 || assetViewerManager.isViewing}
        <GalleryViewer
          {assets}
          assetInteraction={assetMultiSelectManager}
          showArchiveIcon
          {viewport}
          {scrollElement}
          {onEndReached}
          {onReload}
          {onAssetChange}
          {onAssetRemove}
          enableGrouping
          externalGroupingBar
          bind:grouping={similar.grouping}
        />
      {/if}
    </div>
    {#if isEmpty}
      {#if similar.activeFilterCount > 0}
        <FilteredEmptyState
          message={$t('space_album_no_photos_match_filters')}
          description={$t('filtered_empty_clear_hint')}
          clearLabel={$t('timeline_empty_clear_filters')}
          onClear={similar.onClearAll}
        />
      {:else}
        <FilteredEmptyState message={$t('no_results')} />
      {/if}
    {:else if isLoading || isLoadingMore}
      <div class="flex items-center justify-center py-16">
        <LoadingSpinner size="giant" />
      </div>
    {/if}
  </section>
</FilteredTimeline>

<!-- Same place as on the timeline pages; the toolbar's control is for `md` and up. -->
{#if assets.length > 0 && !assetMultiSelectManager.selectionActive && !assetViewerManager.isViewing}
  <div
    class="pointer-events-none fixed inset-x-0 bottom-[calc(env(safe-area-inset-bottom)+1rem)] z-20 flex justify-center px-4 md:hidden"
    data-testid="timeline-mobile-grouping-control-shell"
  >
    <TimelineGroupingControl
      class="pointer-events-auto"
      variant="floating"
      grouping={similar.grouping}
      onGroupingChange={similar.onGroupingChange}
    />
  </div>
{/if}
