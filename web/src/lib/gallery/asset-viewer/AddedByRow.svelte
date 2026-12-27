<script lang="ts">
  import UserAvatar from '#lib/components/shared-components/UserAvatar.svelte';
  import FilterValue from '#lib/gallery/asset-viewer/FilterValue.svelte';
  import type { AssetResponseDto } from '@immich/sdk';
  import { Text } from '@immich/ui';
  import { t } from 'svelte-i18n';

  type Props = {
    asset: AssetResponseDto;
  };

  const { asset }: Props = $props();
</script>

{#if asset.addedBy}
  <section class="mt-4 px-6 dark:text-immich-dark-fg" data-testid="detail-panel-added-by">
    <Text size="small" color="muted">{$t('added_by')}</Text>
    <div class="flex items-center gap-4 pt-4">
      <UserAvatar user={asset.addedBy} size="md" />
      <FilterValue
        label={$t('filter_by_added_by')}
        filter={{ value: asset.addedBy.name ?? '', patch: { addedById: asset.addedBy.id } }}
      >
        {asset.addedBy.name}
      </FilterValue>
    </div>
  </section>
{/if}
