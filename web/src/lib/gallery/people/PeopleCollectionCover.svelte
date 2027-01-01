<script lang="ts">
  import { libraryViewOptions } from '#lib/gallery/library-view/library-view.svelte.ts';
  import { createInfiniteQuery } from '#lib/queries/client.ts';
  import { searchAssetsQuery } from '#lib/queries/search.query.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { getGlobalPersonThumbnailUrl } from '#lib/utils/global-person-route.ts';
  import { AssetMediaSize, AssetOrder, AssetVisibility, type PersonResponseDto } from '@immich/sdk';
  import { Icon } from '@immich/ui';
  import { mdiAccountOutline } from '@mdi/js';

  const { personIds, byId }: { personIds: string[]; byId: ReadonlyMap<string, PersonResponseDto> } = $props();
  let visible = $state(false);
  let failedId = $state<string>();

  const observe = (node: HTMLElement): (() => void) => {
    const observer = new IntersectionObserver(([entry]) => {
      if (entry.isIntersecting) {
        visible = true;
        observer.disconnect();
      }
    });
    observer.observe(node);
    return () => observer.disconnect();
  };

  const cover = createInfiniteQuery(() => ({
    ...searchAssetsQuery({
      personIds,
      size: 1,
      order: AssetOrder.Desc,
      visibility: AssetVisibility.Timeline,
      withSharedSpaces: true,
      ...libraryViewOptions(),
    }),
    enabled: visible,
    meta: {},
    select: (data) => data.pages[0].assets.items[0],
  }));
</script>

<div aria-hidden="true" class="flex size-full items-center justify-center bg-primary/10" {@attach observe}>
  {#if cover.data && cover.data.id !== failedId}
    {const asset = $derived(cover.data)}
    <img
      alt=""
      class="size-full object-cover motion-safe:transition-transform motion-safe:group-hover:scale-105"
      src={getAssetMediaUrl({ id: asset.id, size: AssetMediaSize.Thumbnail, cacheKey: asset.thumbhash })}
      onerror={() => (failedId = asset.id)}
    />
  {:else if visible && !cover.isPending}
    <div class="flex w-4/5 justify-center -space-x-3">
      {#each personIds.slice(0, 3) as id (id)}
        {const person = $derived(byId.get(id))}
        <span
          class="grid aspect-square w-1/3 place-items-center overflow-hidden rounded-full bg-subtle text-muted ring-2 ring-white/80"
        >
          {#if person}
            <img class="size-full object-cover" alt="" src={getGlobalPersonThumbnailUrl(person)} />
          {:else}
            <Icon icon={mdiAccountOutline} size="40" />
          {/if}
        </span>
      {/each}
    </div>
  {/if}
</div>
