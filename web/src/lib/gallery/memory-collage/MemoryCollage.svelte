<script lang="ts">
  import DelayedLoadingSpinner from '#lib/components/DelayedLoadingSpinner.svelte';
  import { assetViewerFadeDuration } from '#lib/constants.ts';
  import CollagePhotoButtons from '#lib/gallery/memory-collage/CollagePhotoButtons.svelte';
  import { collagePlaces } from '#lib/gallery/memory-collage/collage.ts';
  import type { MemoryPages } from '#lib/gallery/memory-collage/memory-pages.svelte.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { getAltText } from '#lib/utils/thumbnail-util.ts';
  import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
  import { AssetMediaSize, type AssetResponseDto } from '@immich/sdk';
  import { untrack } from 'svelte';
  import { SvelteSet } from 'svelte/reactivity';
  import { fade } from 'svelte/transition';

  type Props = {
    pages: MemoryPages;
    timelineHref: (asset: AssetResponseDto) => string;
    onLoad: () => void;
    onMenu: () => void;
    onRemove: (id: string) => void;
  };
  const { pages, timelineHref, onLoad, onMenu, onRemove }: Props = $props();

  // The slide this was made for. While it fades out, the next one is already the current one.
  const { assets, photos } = untrack(() => ({ assets: pages.assets, photos: pages.photos }));
  const places = $derived(collagePlaces(photos, pages.shape));

  // They are seen together. One that cannot be had does not keep the others waiting.
  const settled = new SvelteSet<string>();
  const isLoaded = $derived(settled.size === assets.length);
  const settle = (id: string) => {
    settled.add(id);
    if (settled.size === assets.length) {
      onLoad();
    }
  };
</script>

<div
  class="absolute inset-0 overflow-hidden rounded-2xl"
  data-testid="memory-collage"
  transition:fade={{ duration: assetViewerFadeDuration }}
>
  {#each assets as asset, index (asset.id)}
    {const place = $derived(places[index])}
    {#if place}
      <div
        class="group absolute border border-black transition-opacity"
        class:opacity-0={!isLoaded}
        style:inset-inline-start="{place.x * 100}%"
        style:top="{place.y * 100}%"
        style:width="{place.width * 100}%"
        style:height="{place.height * 100}%"
      >
        <img
          class="size-full object-cover"
          src={getAssetMediaUrl({ id: asset.id, size: AssetMediaSize.Preview, cacheKey: asset.thumbhash })}
          alt={$getAltText(toTimelineAsset(asset))}
          draggable="false"
          onload={() => settle(asset.id)}
          onerror={() => settle(asset.id)}
        />
        <CollagePhotoButtons {asset} {timelineHref} {onMenu} onRemove={() => onRemove(asset.id)} />
      </div>
    {/if}
  {/each}
  {#if !isLoaded}
    <DelayedLoadingSpinner />
  {/if}
</div>
