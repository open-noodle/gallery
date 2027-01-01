<script lang="ts">
  import FormatMessage from '#lib/elements/FormatMessage.svelte';
  import Callout from '#lib/gallery/storage-migration/Callout.svelte';
  import ChoiceCard from '#lib/gallery/storage-migration/ChoiceCard.svelte';
  import ConcurrencyInput from '#lib/gallery/storage-migration/ConcurrencyInput.svelte';
  import FileTypeList from '#lib/gallery/storage-migration/FileTypeList.svelte';
  import SectionCard from '#lib/gallery/storage-migration/SectionCard.svelte';
  import SectionRow from '#lib/gallery/storage-migration/SectionRow.svelte';
  import {
    countFiles,
    fileTypes,
    getPlannedFiles,
    noFiles,
    type MigrationPlan,
    type StoredFiles,
  } from '#lib/gallery/storage-migration/storage-migration.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { getByteUnitString } from '#lib/utils/byte-units.ts';
  import { StorageMigrationDirection } from '@immich/sdk';
  import { Button, Icon, Switch } from '@immich/ui';
  import { mdiChevronDown, mdiChevronUp, mdiFolderOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    direction: StorageMigrationDirection;
    /** Gallery's own files in the place they leave. To disk, the files of external libraries are among them. */
    own: StoredFiles;
    /** Files in the folders of external libraries. They only have a choice on the way to S3. */
    external?: StoredFiles;
    plan: MigrationPlan;
    starting?: boolean;
    /** Something else is going on that a migration would get in the way of. */
    disabled?: boolean;
    onStart: () => void;
  };

  let {
    direction,
    own,
    external = noFiles,
    plan = $bindable(),
    starting = false,
    disabled = false,
    onStart,
  }: Props = $props();

  const id = $props.id();

  let showTypes = $state(false);

  const toS3 = $derived(direction === StorageMigrationDirection.ToS3);
  const planned = $derived(getPlannedFiles(plan, own, external));
  const chosenTypes = $derived(fileTypes.filter(({ type }) => plan.fileTypes[type]).length);
  // Gallery's own files have all moved. There is nothing to choose until external libraries are included.
  const isOnlyExternal = $derived(toS3 && countFiles(own) === 0 && !plan.includeExternalLibraries);

  const externalDescription = $derived.by(() => {
    if (isOnlyExternal) {
      return $t('admin.storage_migration_external_remaining', {
        values: { count: countFiles(external), size: getByteUnitString(external.estimatedSizeBytes, $locale) },
      });
    }
    const values = {
      count: planned.external,
      size: getByteUnitString(plan.fileTypes.originals ? external.estimatedSizeBytes : 0, $locale),
    };
    return plan.includeExternalLibraries
      ? $t('admin.storage_migration_external_included', { values })
      : $t('admin.storage_migration_external_left_out', { values });
  });

  const summary = $derived.by(() => {
    if (!plan.deleteSource) {
      return toS3 ? 'admin.storage_migration_summary_copy_to_s3' : 'admin.storage_migration_summary_copy_to_disk';
    }
    if (!toS3) {
      return 'admin.storage_migration_summary_move_to_disk';
    }
    return planned.includesExternal
      ? 'admin.storage_migration_summary_move_to_s3_external'
      : 'admin.storage_migration_summary_move_to_s3';
  });
</script>

<SectionCard>
  {#if !isOnlyExternal}
    <div class="flex flex-col gap-4 px-6 py-5">
      <div class="flex flex-wrap items-center justify-between gap-x-6 gap-y-3">
        <div class="flex min-w-0 flex-[1_1_320px] flex-col gap-1">
          <h2 class="text-[17px]/6 font-semibold">{$t('admin.storage_migration_files')}</h2>
          <p class="text-sm/[21px] text-pretty text-muted">
            <strong class="font-semibold text-dark">
              {chosenTypes === fileTypes.length
                ? $t('admin.storage_migration_files_all', { values: { count: planned.count } })
                : $t('admin.storage_migration_files_some', {
                    values: { chosen: chosenTypes, total: fileTypes.length, count: planned.count },
                  })}
            </strong>
            {#if plan.fileTypes.originals}
              {$t('admin.storage_migration_files_size', {
                values: { size: getByteUnitString(planned.moves.estimatedSizeBytes, $locale) },
              })}
            {/if}
          </p>
        </div>
        <Button
          size="small"
          color="secondary"
          variant="outline"
          trailingIcon={showTypes ? mdiChevronUp : mdiChevronDown}
          aria-expanded={showTypes}
          aria-controls="{id}-types"
          onclick={() => (showTypes = !showTypes)}
        >
          {showTypes ? $t('admin.storage_migration_types_hide') : $t('admin.storage_migration_types_choose')}
        </Button>
      </div>
      <div id="{id}-types" class="contents">
        {#if showTypes}
          <FileTypeList bind:chosen={plan.fileTypes} files={planned.moves} />
        {/if}
      </div>
    </div>
  {/if}

  {#if !toS3}
    <div class="flex items-start gap-3 px-6 py-5">
      <Icon icon={mdiFolderOutline} size="22" class="mt-px flex-none text-muted" aria-hidden />
      <div class="flex min-w-0 flex-col gap-1">
        <h2 class="text-[17px]/6 font-semibold">{$t('admin.storage_migration_external_to_disk')}</h2>
        <p class="text-[13px]/[19px] text-pretty text-muted">
          {$t('admin.storage_migration_external_to_disk_description')}
        </p>
      </div>
    </div>
  {:else if isOnlyExternal || planned.external > 0}
    <!-- one row for both, so that the switch keeps the focus when the rest of the card comes and goes -->
    <SectionRow
      id="{id}-external"
      title={$t('admin.storage_migration_external_libraries')}
      description={externalDescription}
    >
      <Switch
        bind:checked={plan.includeExternalLibraries}
        aria-labelledby="{id}-external"
        aria-describedby="{id}-external-description"
      />
    </SectionRow>
  {/if}

  {#if !isOnlyExternal}
    <div class="flex flex-col gap-3.5 px-6 py-5">
      <h2 id="{id}-after" class="text-[17px]/6 font-semibold">{$t('admin.storage_migration_after')}</h2>
      <div role="radiogroup" aria-labelledby="{id}-after" class="flex flex-wrap gap-2.5">
        <ChoiceCard
          name="{id}-after"
          title={$t(toS3 ? 'admin.storage_migration_keep_on_disk' : 'admin.storage_migration_keep_in_s3')}
          description={$t('admin.storage_migration_keep_description')}
          checked={!plan.deleteSource}
          onSelect={() => (plan.deleteSource = false)}
        />
        <ChoiceCard
          name="{id}-after"
          title={$t(toS3 ? 'admin.storage_migration_delete_from_disk' : 'admin.storage_migration_delete_from_s3')}
          description={$t(
            toS3
              ? 'admin.storage_migration_delete_from_disk_description'
              : 'admin.storage_migration_delete_from_s3_description',
          )}
          checked={plan.deleteSource}
          danger
          onSelect={() => (plan.deleteSource = true)}
        />
      </div>
      {#if plan.deleteSource && planned.includesExternal}
        <Callout color="danger" title={$t('admin.storage_migration_delete_external')}>
          {$t('admin.storage_migration_delete_external_description')}
        </Callout>
      {/if}
    </div>

    <SectionRow
      id="{id}-parallel"
      title={$t('admin.storage_migration_parallel')}
      description={$t('admin.storage_migration_parallel_description')}
    >
      <ConcurrencyInput bind:value={plan.concurrency} labelId="{id}-parallel" />
    </SectionRow>

    <div class="flex flex-wrap items-center justify-between gap-x-6 gap-y-3 bg-gray-50 px-6 py-4 dark:bg-gray-800/50">
      <p aria-live="polite" class="min-w-0 flex-[1_1_320px] text-sm/[21px] text-pretty">
        {#if planned.count === 0}
          {$t('admin.storage_migration_summary_nothing')}
        {:else}
          <FormatMessage key={summary} values={{ count: planned.count, external: planned.external }}>
            {#snippet children({ message })}
              <strong class="font-semibold">{message}</strong>
            {/snippet}
          </FormatMessage>
        {/if}
      </p>
      <Button
        color={plan.deleteSource ? 'danger' : 'primary'}
        loading={starting}
        disabled={disabled || planned.count === 0}
        onclick={onStart}
      >
        {$t('admin.storage_migration_start_heading')}
      </Button>
    </div>
  {/if}
</SectionCard>
