<script lang="ts">
  import DelayedLoadingSpinner from '#lib/components/DelayedLoadingSpinner.svelte';
  import Thumbhash from '#lib/components/Thumbhash.svelte';
  import { assetViewerFadeDuration } from '#lib/constants.ts';
  import { collagePlaces } from '#lib/gallery/memory-collage/collage.ts';
  import type { MemoryPages } from '#lib/gallery/memory-collage/memory-pages.svelte.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { getAltText } from '#lib/utils/thumbnail-util.ts';
  import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
  import { AssetMediaSize } from '@immich/sdk';
  import { tick, untrack } from 'svelte';
  import { SvelteSet } from 'svelte/reactivity';
  import { fade } from 'svelte/transition';

  type Props = { collage: MemoryPages; onImageLoad: () => void };
  const { collage, onImageLoad }: Props = $props();

  // The page this was made for. While it fades out, the next one is already the current one.
  const { key, page, assets, photos } = untrack(() => ({
    key: collage.key,
    page: collage.page,
    assets: collage.assets,
    photos: collage.photos,
  }));
  const isMine = $derived(collage.key === key);
  let at = $state(untrack(() => collage.at));
  $effect.pre(() => {
    if (isMine) {
      at = collage.at;
    }
  });

  let width = $state(0);
  let height = $state(0);
  const places = $derived(width && height ? collagePlaces(page.kind, photos, width / height) : []);

  const loaded = new SvelteSet<number>();
  $effect(() => {
    // each photo's time begins when it can be seen
    if (isMine && loaded.has(at)) {
      // after the player has set up the time of this photo
      void tick().then(onImageLoad);
    }
  });
</script>

<div
  class="{page.kind} absolute inset-0 overflow-hidden rounded-2xl"
  data-testid="memory-collage"
  data-kind={page.kind}
  bind:clientWidth={width}
  bind:clientHeight={height}
  transition:fade={{ duration: assetViewerFadeDuration }}
>
  {#each assets as asset, index (asset.id)}
    {const place = $derived(places[index])}
    {#if place}
      <div
        class="place absolute"
        class:arrived={index <= at && loaded.has(index)}
        class:current={index === at}
        style:inset-inline-start="{place.x * 100}%"
        style:top="{place.y * 100}%"
        style:width="{place.width * 100}%"
        style:height="{place.height * 100}%"
        style:--turn="{place.turn}deg"
      >
        {#if page.kind === 'collage' && asset.thumbhash}
          <Thumbhash base64ThumbHash={asset.thumbhash} class="absolute inset-0 size-full opacity-50" />
        {/if}
        <img
          class="photo size-full {page.kind === 'single' ? 'object-contain' : 'object-cover'}"
          src={getAssetMediaUrl({ id: asset.id, size: AssetMediaSize.Preview, cacheKey: asset.thumbhash })}
          alt={$getAltText(toTimelineAsset(asset))}
          aria-hidden={index > at}
          draggable="false"
          onload={() => loaded.add(index)}
        />
      </div>
    {/if}
  {/each}
  {#if !loaded.has(at)}
    <DelayedLoadingSpinner />
  {/if}
</div>

<style>
  .collage .place {
    overflow: hidden;
    border: 2px solid black;
  }
  .photo {
    opacity: 0;
    transition:
      opacity 0.4s ease,
      transform 0.6s cubic-bezier(0.2, 0.8, 0.2, 1),
      filter 0.6s ease;
  }
  .arrived .photo {
    opacity: 1;
  }
  .collage .photo {
    transform: scale(1.12);
  }
  .collage .arrived .photo {
    transform: none;
  }
  .pile .photo {
    transform: translateY(12%) rotate(0deg) scale(1.08);
    border-radius: 0.5rem;
    box-shadow: 0 8px 28px rgb(0 0 0 / 0.55);
  }
  .pile .arrived .photo {
    transform: rotate(var(--turn));
  }
  .arrived:not(.current) .photo {
    filter: brightness(0.72);
  }

  @media (prefers-reduced-motion: reduce) {
    .collage .photo,
    .pile .photo,
    .pile .arrived .photo {
      transform: none;
      transition: opacity 0.4s ease;
    }
  }
</style>
