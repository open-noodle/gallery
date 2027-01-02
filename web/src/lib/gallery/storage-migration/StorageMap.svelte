<script lang="ts">
  import CountTile from '#lib/gallery/storage-migration/CountTile.svelte';
  import { countFiles, type StoredFiles } from '#lib/gallery/storage-migration/storage-migration.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { getByteUnitString } from '#lib/utils/byte-units.ts';
  import { StorageMigrationDirection } from '@immich/sdk';
  import { Icon } from '@immich/ui';
  import { mdiArrowRight, mdiCheck, mdiCloudOutline, mdiHarddisk } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    /** The one direction the server accepts. New uploads go to its target. */
    direction: StorageMigrationDirection;
    /** Gallery's own files on disk. */
    onDisk: StoredFiles;
    inS3: StoredFiles;
    /** Says at the disk that the files of external libraries are not in its count. */
    leavesOutExternal?: boolean;
  };

  const { direction, onDisk, inS3, leavesOutExternal = false }: Props = $props();

  const toS3 = $derived(direction === StorageMigrationDirection.ToS3);
  const diskCount = $derived(countFiles(onDisk));
  const s3Count = $derived(countFiles(inS3));
  // the server saves to disk and has nothing in S3, so there is no S3 to speak of
  const isS3Off = $derived(!toS3 && s3Count === 0);
  const isDone = $derived(toS3 && diskCount === 0);

  const describeOriginals = (size: number) =>
    $t('admin.storage_migration_map_originals', { values: { size: getByteUnitString(size, $locale) } });

  const diskDescription = $derived.by(() => {
    if (!leavesOutExternal) {
      return describeOriginals(onDisk.estimatedSizeBytes);
    }
    if (diskCount === 0) {
      return $t('admin.storage_migration_map_without_external');
    }
    return $t('admin.storage_migration_map_originals_without_external', {
      values: { size: getByteUnitString(onDisk.estimatedSizeBytes, $locale) },
    });
  });
</script>

<section aria-label={$t('admin.storage_migration_map')} class="flex flex-col gap-3 md:flex-row">
  <CountTile
    icon={mdiHarddisk}
    label={$t('admin.storage_migration_map_disk')}
    value={diskCount.toLocaleString($locale)}
    unit={$t('admin.storage_migration_map_unit', { values: { count: diskCount } })}
    description={diskDescription}
    chip={toS3 ? undefined : $t('admin.storage_migration_map_uploads')}
    look={diskCount === 0 ? 'quiet' : 'normal'}
  />
  <div
    class={[
      'flex size-10 flex-none items-center justify-center self-center rounded-full',
      isS3Off
        ? 'bg-gray-100 text-gray-400 dark:bg-gray-800 dark:text-gray-500'
        : 'bg-primary-50 text-primary dark:bg-primary/15',
      // the tiles are below each other on a narrow screen
      !isDone && 'max-md:rotate-90 max-md:rtl:-rotate-90',
    ]}
  >
    {#if isDone}
      <Icon icon={mdiCheck} size="22" aria-hidden />
    {:else}
      <Icon icon={mdiArrowRight} size="22" directional flopped={!toS3 && !isS3Off} aria-hidden />
    {/if}
  </div>
  {#if isS3Off}
    <CountTile
      icon={mdiCloudOutline}
      label={$t('admin.storage_migration_map_s3')}
      value={$t('admin.storage_migration_map_s3_unused')}
      description={$t('admin.storage_migration_map_s3_off')}
      look="off"
    />
  {:else}
    <CountTile
      icon={mdiCloudOutline}
      label={$t('admin.storage_migration_map_s3')}
      value={s3Count.toLocaleString($locale)}
      unit={$t('admin.storage_migration_map_unit', { values: { count: s3Count } })}
      description={describeOriginals(inS3.estimatedSizeBytes)}
      chip={toS3 ? $t('admin.storage_migration_map_uploads') : undefined}
    />
  {/if}
</section>
