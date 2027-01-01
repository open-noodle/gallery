<script lang="ts">
  import type { AssetCursor } from '#lib/components/asset-viewer/AssetViewer.svelte';
  import LoadingSpinner from '#lib/components/shared-components/LoadingSpinner.svelte';
  import GalleryViewer from '#lib/components/shared-components/gallery-viewer/GalleryViewer.svelte';
  import Portal from '#lib/elements/Portal.svelte';
  import FilteredEmptyState from '#lib/gallery/filtered-timeline/FilteredEmptyState.svelte';
  import { photoSize, sizePhotos } from '#lib/gallery/timeline/photo-size.svelte.ts';
  import { pinchSteps } from '#lib/gallery/timeline/pinch-steps.ts';
  import { setViewerSpace } from '#lib/gallery/viewer-space.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import type { Viewport } from '#lib/managers/timeline-manager/types.ts';
  import { mediaQueryManager } from '#lib/stores/media-query-manager.svelte.ts';
  import { handlePromiseError } from '#lib/utils.ts';
  import { lazyComponent } from '#lib/utils/lazy-component.svelte.ts';
  import { navigate } from '#lib/utils/navigation.ts';
  import { getAssetInfo, type AssetResponseDto } from '@immich/sdk';
  import { onDestroy, tick } from 'svelte';
  import { t } from 'svelte-i18n';
  import { afterNavigate } from '$app/navigation';
  import { page } from '$app/state';

  interface Props {
    results: AssetResponseDto[];
    isLoading: boolean;
    hasMore: boolean;
    totalLoaded: number;
    onLoadMore: () => void;
    spaceId?: string;
    /** Shared-space surface + the caller's write capability on it — see `Timeline` (#889). */
    space?: { id: string; canWrite: boolean };
    isShared: boolean;
    sortMode: 'relevance' | 'asc' | 'desc';
    total?: number;
    /** Re-runs the current search — used to restore results after an undone delete. */
    onReload?: () => void;
    /** Clears the text and the filters, offered when nothing matches. */
    onClear?: () => void;
    /**
    Reports the scroll offset of the results grid. This section is the only scrolling element on
    the surface, so a host that shrinks its chrome as the reader scrolls — the space shell
    collapsing its cover — has no other way to hear about it (#1028). Mirrors `Timeline`'s prop.
    */
    onScroll?: (scrollTop: number) => void;
  }

  let {
    results = $bindable(),
    isLoading,
    hasMore,
    totalLoaded,
    onLoadMore,
    spaceId,
    space,
    isShared,
    sortMode,
    total,
    onReload,
    onClear,
    onScroll,
  }: Props = $props();
  setViewerSpace(() => ({ spaceId, space }));
  sizePhotos();

  let isViewerOpen = $state(false);
  let sentinelElement: HTMLElement | undefined = $state();
  let scrollContainer: HTMLElement | undefined = $state();
  let observer: IntersectionObserver | undefined;
  const viewport: Viewport = $state({ width: 0, height: 0 });

  // The photos have the size chosen in Photos, and pinching changes it here as it does there.
  $effect.pre(() => photoSize.fit(viewport.width, mediaQueryManager.maxMd));
  $effect(() => {
    if (scrollContainer) {
      return pinchSteps((step, at) => photoSize.set(photoSize.size + step, at))(scrollContainer);
    }
  });

  $effect(() => {
    if (!(sentinelElement && scrollContainer)) {
      return;
    }

    observer?.disconnect();
    observer = new IntersectionObserver(
      (entries) => {
        if (entries[0]?.isIntersecting && hasMore && !isLoading) {
          onLoadMore();
        }
      },
      { root: scrollContainer },
    );
    observer.observe(sentinelElement);
    return () => observer?.disconnect();
  });

  const getFullAsset = (id: string): Promise<AssetResponseDto> => {
    return getAssetInfo({ ...authManager.params, id, ...(spaceId && { spaceId }) });
  };

  let cursor = $state<AssetCursor | undefined>();

  // Bumped on every request, on close and on destroy: an answer that arrives late is dropped.
  let cursorRequest = 0;

  const buildCursor = async (assetId: string) => {
    const request = ++cursorRequest;
    const idx = results.findIndex((a) => a.id === assetId);
    if (idx === -1) {
      return;
    }
    const [current, prev, next] = await Promise.all([
      getFullAsset(assetId),
      idx > 0 ? getFullAsset(results[idx - 1].id) : Promise.resolve(undefined),
      idx < results.length - 1 ? getFullAsset(results[idx + 1].id) : Promise.resolve(undefined),
    ]);
    if (request !== cursorRequest || !isViewerOpen) {
      return;
    }
    cursor = { current, previousAsset: prev, nextAsset: next };
    // The route layout hides the page and the page's Escape action stands down only while the manager
    // says a photo is open. Results open without a route change, so tell it here.
    assetViewerManager.setAsset(current);
  };

  // `display: none` on the page (see the route layout) forgets the scroll offset of this grid.
  let scrollTopBeforeViewer = 0;

  const openAsset = async (asset: AssetResponseDto) => {
    scrollTopBeforeViewer = scrollContainer?.scrollTop ?? 0;
    isViewerOpen = true;
    await buildCursor(asset.id);
  };

  // React to URL changes from AssetViewer's next/prev navigation
  $effect(() => {
    const assetId = page.params?.assetId;
    if (isViewerOpen && assetId) {
      handlePromiseError(buildCursor(assetId));
    }
  });

  const closeViewer = () => {
    isViewerOpen = false;
    cursorRequest++;
    cursor = undefined;
    assetViewerManager.showAssetViewer(false);
  };

  // The photo opens over the results without a page of its own: a link followed from it ("View similar photos") can
  // land on this same page with another search, and must not leave the photo on top.
  afterNavigate(({ to, shallow }) => {
    if (isViewerOpen && to && !shallow && !to.params?.assetId) {
      closeViewer();
    }
  });

  const handleClose = async () => {
    closeViewer();
    await navigate({ targetRoute: 'current', assetId: null });
    await tick();
    scrollContainer?.scrollTo({ top: scrollTopBeforeViewer });
  };

  // Leaving while a photo is open (the search was cleared) must not leave the page hidden.
  onDestroy(() => {
    cursorRequest++;
    if (isViewerOpen) {
      isViewerOpen = false;
      assetViewerManager.showAssetViewer(false);
    }
  });

  const resultCount = $derived(total ?? totalLoaded);
  const hasExactTotal = $derived(total !== undefined);

  // Mounting the viewer through `{#await}` leaves it permanently unreactive on reopen.
  // See lazyComponent().
  const LazyAssetViewer = lazyComponent(() => import('#lib/components/asset-viewer/AssetViewer.svelte'));
</script>

<!-- `viewport.height` is the *visible* height of the scroll container (what GalleryViewer
     virtualizes against), while `viewport.width` is measured on the inner content div so it
     excludes this section's padding. -->
<section
  id={space ? `space-results-${space.id}` : undefined}
  bind:this={scrollContainer}
  bind:clientHeight={viewport.height}
  class="flex-1 immich-scrollbar overflow-y-auto p-4"
  data-testid="search-results-scroller"
  onscroll={() => onScroll?.(scrollContainer?.scrollTop ?? 0)}
>
  {#if isLoading && results.length === 0}
    <div class="flex justify-center py-8" data-testid="search-loading">
      <LoadingSpinner />
    </div>
  {:else if results.length === 0}
    <div data-testid="search-empty">
      <FilteredEmptyState
        message={$t('space_album_no_photos_match_filters')}
        description={onClear && $t('filtered_empty_clear_hint')}
        clearLabel={$t('timeline_empty_clear_filters')}
        {onClear}
      />
    </div>
  {:else}
    <div class="mb-4 flex items-center gap-2">
      <span class="text-sm text-gray-500 dark:text-gray-400" data-testid="result-count">
        {#if hasExactTotal}
          {$t('spaces_search_result_count', { values: { count: resultCount } })}
        {:else if sortMode === 'relevance'}
          {#if hasMore}
            {$t('spaces_search_result_count_more', { values: { count: totalLoaded } })}
          {:else}
            {$t('spaces_search_result_count', { values: { count: totalLoaded } })}
          {/if}
        {:else if hasMore}
          {$t('spaces_search_result_count_capped', { values: { count: totalLoaded, total: 500 } })}
        {:else}
          {$t('spaces_search_result_count', { values: { count: totalLoaded } })}
        {/if}
      </span>
      {#if isLoading}
        <LoadingSpinner size="small" />
      {/if}
    </div>

    <!-- Justified (aspect-ratio preserving) layout with hover selection, matching the
         timeline and the legacy /search page. See discussion #908. -->
    <div bind:clientWidth={viewport.width}>
      <GalleryViewer
        bind:assets={results}
        assetInteraction={assetMultiSelectManager}
        scrollElement={scrollContainer}
        rowHeight={photoSize.rowHeight}
        resizedAt={() => photoSize.at}
        onAssetOpen={(asset) => handlePromiseError(openAsset(asset))}
        withAssetViewer={false}
        showArchiveIcon={true}
        {viewport}
        {onReload}
      />
    </div>

    {#if hasMore}
      <div bind:this={sentinelElement} data-testid="scroll-sentinel" class="flex justify-center py-4">
        {#if isLoading}
          <LoadingSpinner size="small" />
        {/if}
      </div>
    {/if}
  {/if}
</section>

<Portal target="body">
  {#if isViewerOpen && cursor}
    {#if LazyAssetViewer.current}
      {const AssetViewer = $derived(LazyAssetViewer.current)}
      <AssetViewer {cursor} {isShared} onClose={() => handlePromiseError(handleClose())} />
    {/if}
  {/if}
</Portal>
