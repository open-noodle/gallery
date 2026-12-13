<script lang="ts">
  import UserAvatar from '#lib/components/shared-components/UserAvatar.svelte';
  import FilterValue from '#lib/gallery/asset-viewer/FilterValue.svelte';
  import { ownerFilter, showsSpaceAlbumOwnerRow } from '#lib/gallery/asset-viewer/detail-panel-filters.ts';
  import type { AlbumResponseDto, AssetResponseDto } from '@immich/sdk';
  import { Text } from '@immich/ui';
  import { t } from 'svelte-i18n';

  /**
  #874: upstream's "Shared by" row for a space album, where upstream's own row stays hidden
  (see `showsSpaceAlbumOwnerRow`). Same markup as upstream's, so the two never show together.
  */
  type Props = {
    asset: AssetResponseDto;
    currentAlbum: AlbumResponseDto | null;
  };

  const { asset, currentAlbum }: Props = $props();
</script>

{#if asset.owner && showsSpaceAlbumOwnerRow(currentAlbum, asset)}
  <section class="mt-4 px-6 dark:text-immich-dark-fg" data-testid="space-album-shared-by">
    <Text size="small" color="muted">{$t('shared_by')}</Text>
    <div class="flex gap-4 pt-4">
      <div>
        <UserAvatar user={asset.owner} size="md" />
      </div>

      <div class="my-auto">
        <p>
          <FilterValue label={$t('filter_by_owner')} filter={ownerFilter(asset)}>
            {asset.owner.name}
          </FilterValue>
        </p>
      </div>
    </div>
  </section>
{/if}
