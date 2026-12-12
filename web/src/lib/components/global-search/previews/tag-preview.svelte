<script lang="ts">
  import type { PaletteTag } from '#lib/managers/global-search-manager.svelte.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { tagSubtitle } from '#lib/utils/palette-tag.ts';
  import { AssetMediaSize, searchAssets, type AssetResponseDto } from '@immich/sdk';
  import { t } from 'svelte-i18n';

  interface Props {
    tag: PaletteTag;
  }
  let { tag }: Props = $props();
  const subtitle = $derived(tagSubtitle(tag, $t('shared')));

  let photos = $state<AssetResponseDto[]>([]);
  let loaded = $state(false);
  let generation = 0;

  $effect(() => {
    const gen = ++generation;
    const tagId = tag.id;
    photos = [];
    loaded = false;
    const dwell = setTimeout(() => {
      void (async () => {
        const ctrl = new AbortController();
        try {
          const response = await searchAssets(
            { metadataSearchDto: { tagIds: [tagId], size: 6 } },
            { signal: ctrl.signal },
          );
          if (gen !== generation) {
            return;
          }
          photos = response.assets.items;
        } catch {
          // ignore
        } finally {
          if (gen === generation) {
            loaded = true;
          }
        }
      })();
    }, 300);
    return () => clearTimeout(dwell);
  });
</script>

<div data-cmdk-preview-tag class="p-5">
  <div class="text-base font-semibold">{tag.name}</div>
  {#if subtitle}
    <div class="text-xs text-gray-500 dark:text-gray-400" data-testid="tag-preview-subtitle">{subtitle}</div>
  {/if}
  {#if loaded && photos.length === 0}
    <div class="mt-3 text-xs text-gray-500 dark:text-gray-400">{$t('cmdk_no_tagged_photos')}</div>
  {:else if loaded}
    <div class="mt-3 grid grid-cols-3 gap-2">
      {#each photos as photo (photo.id)}
        <img
          src={getAssetMediaUrl({ id: photo.id, size: AssetMediaSize.Thumbnail })}
          alt=""
          class="size-[72px] rounded-md object-cover"
        />
      {/each}
    </div>
  {/if}
</div>
