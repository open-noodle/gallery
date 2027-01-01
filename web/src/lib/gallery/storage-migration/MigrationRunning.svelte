<script lang="ts">
  import BatchIdRow from '#lib/gallery/storage-migration/BatchIdRow.svelte';
  import Callout from '#lib/gallery/storage-migration/Callout.svelte';
  import IconNote from '#lib/gallery/storage-migration/IconNote.svelte';
  import PageLead from '#lib/gallery/storage-migration/PageLead.svelte';
  import RunningTiles from '#lib/gallery/storage-migration/RunningTiles.svelte';
  import SectionCard from '#lib/gallery/storage-migration/SectionCard.svelte';
  import type { SeenMigration } from '#lib/gallery/storage-migration/followed-migration.svelte.ts';
  import { StorageMigrationDirection, type StorageMigrationStatusResponseDto } from '@immich/sdk';
  import { mdiInformationVariantCircleOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    migration: SeenMigration;
    /** Not there for a moment after the start, until the server was asked again. */
    status?: StorageMigrationStatusResponseDto;
    /** The server did not answer the last time it was asked. */
    isOutdated: boolean;
  };

  const { migration, status, isOutdated }: Props = $props();
</script>

<PageLead
  title={$t(
    migration.direction === StorageMigrationDirection.ToS3
      ? 'admin.storage_migration_running_to_s3'
      : 'admin.storage_migration_running_to_disk',
  )}
  text={$t('admin.storage_migration_running_description')}
/>
{#if isOutdated}
  <Callout color="warning" title={$t('admin.storage_migration_outdated')}>
    {$t('admin.storage_migration_outdated_description')}
  </Callout>
{/if}
<RunningTiles toGo={status && status.waiting + status.active} copying={status?.active} />
{#if migration.batchId && !migration.plan?.deleteSource}
  <SectionCard><BatchIdRow batchId={migration.batchId} /></SectionCard>
{/if}
<IconNote icon={mdiInformationVariantCircleOutline}>{$t('admin.storage_migration_running_note')}</IconNote>
