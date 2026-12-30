<script lang="ts">
  import HeaderActionButton from '#lib/components/HeaderActionButton.svelte';
  import AlbumTagModal from '#lib/gallery/album/AlbumTagModal.svelte';
  import { createAlbumTags } from '#lib/gallery/album/album-tags.svelte.ts';
  import { updateAlbumTagsMutation } from '#lib/gallery/queries/tag.query.ts';
  import { executeMutation } from '#lib/queries/client.ts';
  import { Route } from '#lib/route.ts';
  import { Badge, Link, modalManager } from '@immich/ui';
  import { mdiTagPlusOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  // The photo panel's tags (DetailPanelTags.svelte), for an album. They are the viewer's own, so whoever can open the
  // album can change them, whatever their role in it.
  type Props = { albumId: string };

  const { albumId }: Props = $props();

  const albumTags = createAlbumTags();
  const tags = $derived(albumTags.on(albumId));

  const handleRemove = (tagId: string) =>
    executeMutation(updateAlbumTagsMutation, [{ albumIds: [albumId], tagIds: [], untagIds: [tagId] }]);
</script>

{#if albumTags.isReady}
  <!-- Alone, the button's icon stands under the album's text. -->
  <section class="my-2 flex flex-wrap items-center gap-1" class:-ms-4={tags.length === 0} data-testid="album-tags">
    {#each tags as tag (tag.id)}
      <Badge onClose={() => handleRemove(tag.id)} size="small" shape="round" translations={{ close: $t('remove_tag') }}>
        <Link href={Route.tags({ path: tag.value })} underline={false} class="px-2 font-light">
          {tag.value}
        </Link>
      </Badge>
    {/each}
    <HeaderActionButton
      action={{
        title: $t('add_tag'),
        icon: mdiTagPlusOutline,
        onAction: () => modalManager.show(AlbumTagModal, { albumId, assigned: tags.map(({ id }) => id) }),
      }}
    />
  </section>
{/if}
