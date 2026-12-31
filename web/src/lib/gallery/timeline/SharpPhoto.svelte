<script lang="ts">
  import Image from '#lib/components/Image.svelte';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { AssetMediaSize } from '@immich/sdk';
  import { hasSizedPhotos, photoSize } from './photo-size.svelte';

  // Over the thumbnail, once it has arrived: a large photo is never blank while the sharper one loads.

  interface Props {
    id: string;
    cacheKey: string | null;
    width: number;
    height: number;
    curve?: boolean;
  }

  let { id, cacheKey, width, height, curve = false }: Props = $props();

  /** The short side of a thumbnail. */
  const THUMBNAIL_PX = 250;
  /** Photos that only pass by in a fast scroll are not worth it. */
  const REST_MS = 200;

  const isSized = hasSizedPhotos();
  const isWanted = $derived(isSized && photoSize.isLarge && Math.min(width, height) > THUMBNAIL_PX);
  let isResting = $state(false);
  let loaded = $state(false);

  $effect(() => {
    if (!isWanted) {
      return;
    }
    const timeout = setTimeout(() => (isResting = true), REST_MS);
    return () => clearTimeout(timeout);
  });
</script>

{#if isWanted && isResting}
  <Image
    src={getAssetMediaUrl({ id, size: AssetMediaSize.Preview, cacheKey })}
    alt=""
    draggable="false"
    data-testid="sharp-photo"
    class={['pointer-events-none absolute size-full object-cover', { 'opacity-0': !loaded, 'rounded-xl': curve }]}
    onLoad={() => (loaded = true)}
  />
{/if}
