<script lang="ts">
  import Callout from '#lib/gallery/storage-migration/Callout.svelte';
  import {
    fileTypes,
    getPlannedFiles,
    noFiles,
    type MigrationPlan,
    type StoredFiles,
  } from '#lib/gallery/storage-migration/storage-migration.ts';
  import { lang } from '#lib/stores/preferences.store.ts';
  import { StorageMigrationDirection } from '@immich/sdk';
  import { ConfirmModal } from '@immich/ui';
  import { mdiAlertOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  /** Asks before a migration that deletes each file from where it was. */
  type Props = {
    direction: StorageMigrationDirection;
    own: StoredFiles;
    external?: StoredFiles;
    plan: MigrationPlan;
    onClose: (confirmed: boolean) => void;
  };

  const { direction, own, external = noFiles, plan, onClose }: Props = $props();

  const toS3 = $derived(direction === StorageMigrationDirection.ToS3);
  const planned = $derived(getPlannedFiles(plan, own, external));

  const types = $derived.by(() => {
    const chosen = fileTypes.filter(({ type }) => plan.fileTypes[type]);
    const others = fileTypes.filter(({ type }) => !plan.fileTypes[type]);
    if (others.length === 0) {
      return $t('admin.storage_migration_confirm_types_all');
    }
    const format = (list: typeof fileTypes) => new Intl.ListFormat($lang).format(list.map(({ label }) => $t(label)));
    return others.length < chosen.length
      ? $t('admin.storage_migration_confirm_types_except', { values: { types: format(others) } })
      : format(chosen);
  });

  const warning = $derived.by(() => {
    if (!toS3) {
      return 'admin.storage_migration_confirm_warning_to_disk';
    }
    return planned.includesExternal
      ? 'admin.storage_migration_confirm_warning_to_s3_external'
      : 'admin.storage_migration_confirm_warning_to_s3';
  });
</script>

{#snippet row(label: string, value: string, danger = false)}
  <dt class="text-muted">{label}</dt>
  <dd class={['font-medium', danger && 'text-danger-700']}>{value}</dd>
{/snippet}

<ConfirmModal
  title={$t('admin.storage_migration_confirm')}
  icon={mdiAlertOutline}
  size="medium"
  confirmText={$t(toS3 ? 'admin.storage_migration_confirm_move_to_s3' : 'admin.storage_migration_confirm_move_to_disk')}
  {onClose}
>
  {#snippet prompt()}
    <dl class="mb-4 grid grid-cols-[minmax(110px,150px)_minmax(0,1fr)] gap-x-4 gap-y-2.5 text-sm/[21px]">
      {@render row(
        $t('admin.storage_migration_confirm_files'),
        $t(toS3 ? 'admin.storage_migration_confirm_files_to_s3' : 'admin.storage_migration_confirm_files_to_disk', {
          values: { count: planned.count },
        }),
      )}
      {@render row($t('admin.storage_migration_file_types'), types)}
      {#if toS3 && planned.external > 0}
        {@render row(
          $t('external_libraries'),
          planned.includesExternal
            ? $t('admin.storage_migration_confirm_external_included', { values: { count: planned.external } })
            : $t('admin.storage_migration_confirm_external_left_out'),
        )}
      {/if}
      {@render row(
        $t('admin.storage_migration_confirm_after'),
        $t(
          toS3 ? 'admin.storage_migration_confirm_delete_from_disk' : 'admin.storage_migration_confirm_delete_from_s3',
        ),
        true,
      )}
      {@render row(
        $t('admin.storage_migration_confirm_parallel'),
        $t('admin.storage_migration_confirm_parallel_value', { values: { count: plan.concurrency } }),
      )}
    </dl>
    <Callout color="danger" title={$t('admin.storage_migration_confirm_warning')}>{$t(warning)}</Callout>
  {/snippet}
</ConfirmModal>
