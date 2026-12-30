<script lang="ts">
  import AlbumCard from '#lib/components/album-page/AlbumCard.svelte';
  import { createAlbumTags } from '#lib/gallery/album/album-tags.svelte.ts';
  import { getAllAlbumsQuery } from '#lib/queries/album.query.ts';
  import { createQuery } from '#lib/queries/client.ts';
  import { Route } from '#lib/route.ts';
  import { AlbumSortBy, SortOrder } from '#lib/stores/preferences.store.ts';
  import { sortAlbums } from '#lib/utils/album-utils.ts';
  import { Text } from '@immich/ui';
  import { t } from 'svelte-i18n';

  // The albums under a tag, newest first in one row, so the tag's photos stay in view below them.
  type Props = { tagId?: string };

  const { tagId }: Props = $props();

  const albumTags = createAlbumTags();
  const albumsQuery = createQuery(() => getAllAlbumsQuery());
  const albums = $derived(
    sortAlbums(
      (albumsQuery.data ?? []).filter(({ id }) => albumTags.has(tagId, id)),
      { sortBy: AlbumSortBy.MostRecentPhoto, orderBy: SortOrder.Desc },
    ),
  );
</script>

{#if albums.length > 0}
  <section class="mb-4" data-testid="tagged-albums">
    <Text color="muted" size="small" class="px-5 pt-2">{$t('albums')}</Text>
    <div class="flex immich-scrollbar overflow-x-auto">
      {#each albums as album (album.id)}
        <a href={Route.viewAlbum(album)} class="w-48 shrink-0 sm:w-56">
          <AlbumCard {album} showDateRange showItemCount />
        </a>
      {/each}
    </div>
  </section>
{/if}
