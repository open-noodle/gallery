<script lang="ts">
  import CountTile from '#lib/gallery/storage-migration/CountTile.svelte';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { mdiTrayArrowUp, mdiTrayFull } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    /** Files that were not moved yet, with those being copied. */
    toGo?: number;
    copying?: number;
  };

  const { toGo, copying }: Props = $props();

  const getCount = (count?: number) =>
    count === undefined
      ? { value: '…' }
      : {
          value: count.toLocaleString($locale),
          unit: $t('admin.storage_migration_map_unit', { values: { count } }),
        };
</script>

<section aria-label={$t('status')} class="flex flex-col gap-3 md:flex-row">
  <CountTile
    icon={mdiTrayFull}
    label={$t('admin.storage_migration_to_go')}
    {...getCount(toGo)}
    description={$t('admin.storage_migration_to_go_description')}
    chip={$t('admin.storage_migration_running')}
  />
  <CountTile
    icon={mdiTrayArrowUp}
    label={$t('admin.storage_migration_copying')}
    {...getCount(copying)}
    description={$t('admin.storage_migration_copying_description')}
  />
</section>
