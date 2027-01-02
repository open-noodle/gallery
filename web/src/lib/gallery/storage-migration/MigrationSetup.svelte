<script lang="ts">
  import FormatMessage from '#lib/elements/FormatMessage.svelte';
  import {
    getStorageMigrationEstimateQuery,
    storageMigrationEstimateKey,
  } from '#lib/gallery/queries/storage-migration.query.ts';
  import Callout from '#lib/gallery/storage-migration/Callout.svelte';
  import ConfirmMigrationModal from '#lib/gallery/storage-migration/ConfirmMigrationModal.svelte';
  import DirectionHint from '#lib/gallery/storage-migration/DirectionHint.svelte';
  import FinishedCard from '#lib/gallery/storage-migration/FinishedCard.svelte';
  import IconNote from '#lib/gallery/storage-migration/IconNote.svelte';
  import LoadingPlaceholder from '#lib/gallery/storage-migration/LoadingPlaceholder.svelte';
  import MigrationFailedToLoad from '#lib/gallery/storage-migration/MigrationFailedToLoad.svelte';
  import PageLead from '#lib/gallery/storage-migration/PageLead.svelte';
  import PlanCard from '#lib/gallery/storage-migration/PlanCard.svelte';
  import StorageMap from '#lib/gallery/storage-migration/StorageMap.svelte';
  import type { SeenMigration } from '#lib/gallery/storage-migration/followed-migration.svelte.ts';
  import {
    countFiles,
    getDefaultPlan,
    getPlannedFiles,
    isRefusal,
    noFiles,
    subtractFiles,
    type MigrationPlan,
  } from '#lib/gallery/storage-migration/storage-migration.ts';
  import { createQuery, queryClient } from '#lib/queries/client.ts';
  import { getServerErrorMessage } from '#lib/utils/handle-error.ts';
  import { StorageMigrationDirection, type StorageMigrationRollbackResponseDto } from '@immich/sdk';
  import { Code, modalManager } from '@immich/ui';
  import { mdiShieldCheckOutline } from '@mdi/js';
  import { onDestroy } from 'svelte';
  import { t } from 'svelte-i18n';

  type Props = {
    direction: StorageMigrationDirection;
    /** A migration that ended while the page was open. */
    finished?: SeenMigration;
    failedJobs: number;
    rolledBack?: StorageMigrationRollbackResponseDto;
    rollingBack: boolean;
    starting: boolean;
    startError: unknown;
    onStart: (direction: StorageMigrationDirection, plan: MigrationPlan) => void;
  };

  const { direction, finished, failedJobs, rolledBack, rollingBack, starting, startError, onStart }: Props = $props();

  const { ToS3, ToDisk } = StorageMigrationDirection;

  // A count that is still running may have begun before a rollback, and then it tells where the files were. The queries
  // below would wait for its answer instead of asking again.
  void queryClient.cancelQueries({ queryKey: storageMigrationEstimateKey });

  // Files on disk count as movable to S3, files in S3 as movable to disk, so the three estimates say where every file is.
  const diskQuery = createQuery(() => getStorageMigrationEstimateQuery({ direction: ToS3 }));
  const diskWithExternalQuery = createQuery(() =>
    getStorageMigrationEstimateQuery({ direction: ToS3, includeExternalLibraries: true }),
  );
  const s3Query = createQuery(() => getStorageMigrationEstimateQuery({ direction: ToDisk }));
  const queries = [diskQuery, diskWithExternalQuery, s3Query];

  const openedAt = Date.now();
  // reads the same of each query every time, because a query tells only about changes of what was read from it
  const counts = $derived(
    queries.map(({ dataUpdatedAt, error, isFetchedAfterMount }) => ({
      isNew: dataUpdatedAt >= openedAt,
      // one from before says nothing about what is asked now
      error: isFetchedAfterMount ? error : null,
    })),
  );
  // A count from before would be wrong when a migration has just ended, so the page waits for new ones. When they are
  // asked for again later and that fails, it keeps the ones it has.
  const isCounted = $derived(counts.every(({ isNew }) => isNew));
  const countError = $derived(counts.find(({ error }) => error)?.error);
  const countAgain = () => Promise.all(queries.map(({ refetch }) => refetch()));

  const onDisk = $derived(diskQuery.data ?? noFiles);
  const externalOnDisk = $derived(subtractFiles(diskWithExternalQuery.data ?? noFiles, onDisk));
  const inS3 = $derived(s3Query.data ?? noFiles);

  /** To disk, the files of external libraries are among the files in S3, and there is nothing to choose. */
  const getMovable = (to: StorageMigrationDirection) =>
    to === ToS3 ? { own: onDisk, external: externalOnDisk } : { own: inS3, external: noFiles };

  const toS3 = $derived(direction === ToS3);
  const { own, external } = $derived(getMovable(direction));
  const ownCount = $derived(countFiles(own));
  const externalCount = $derived(countFiles(external));

  // after a rollback, files are left that the migration did move
  const result = $derived(finished?.endedBeforeRollback ? undefined : finished);

  let plan = $state(getDefaultPlan());

  const hasPlan = $derived(ownCount > 0 || (plan.includeExternalLibraries && externalCount > 0));

  const lead = $derived.by(() => {
    if (!toS3 && ownCount === 0) {
      return {
        title: $t('admin.storage_migration_on_disk'),
        text: $t('admin.storage_migration_on_disk_description'),
      };
    }
    if (ownCount === 0) {
      return externalCount > 0
        ? {
            title: $t('admin.storage_migration_done_without_external'),
            text: $t('admin.storage_migration_done_without_external_description'),
          }
        : { title: $t('admin.storage_migration_done'), text: $t('admin.storage_migration_done_description') };
    }
    const values = { count: ownCount };
    if (result?.direction === direction) {
      return {
        title: $t(toS3 ? 'admin.storage_migration_left_on_disk' : 'admin.storage_migration_left_in_s3', { values }),
        text: $t('admin.storage_migration_left_description', { values }),
      };
    }
    return toS3
      ? { title: $t('admin.storage_migration_to_s3'), text: $t('admin.storage_migration_to_s3_description') }
      : { title: $t('admin.storage_migration_to_disk'), text: $t('admin.storage_migration_to_disk_description') };
  });

  /**
  What the page can say about a migration that ended. The server does not report which files stayed or why, so this goes
  by what is left. Files of a type that was not chosen are left too, and the log has nothing to say about them.
  */
  const outcome = $derived.by(() => {
    if (!finished) {
      return;
    }
    const unknown = { text: $t('admin.storage_migration_finished_unknown'), isClean: false };
    if (!isCounted || !result) {
      return unknown;
    }
    // the server can have switched to the other storage since
    const rest = getMovable(result.direction);
    const left = result.plan && getPlannedFiles(result.plan, rest.own, rest.external).count;
    if (left) {
      return { text: $t('admin.storage_migration_finished_left', { values: { count: left } }), isClean: false };
    }
    if (countFiles(rest.own) === 0) {
      return {
        text: $t(
          result.direction === ToS3
            ? 'admin.storage_migration_finished_to_s3'
            : 'admin.storage_migration_finished_to_disk',
        ),
        isClean: true,
      };
    }
    return left === 0 ? { text: $t('admin.storage_migration_finished_types'), isClean: true } : unknown;
  });

  const startMessage = $derived(startError ? (getServerErrorMessage(startError) ?? String(startError)) : undefined);
  const isS3Unreachable = $derived(!!startMessage?.startsWith('S3 connection test failed'));
  const startTitle = $derived.by(() => {
    if (isS3Unreachable) {
      return 'admin.storage_migration_s3_unreachable';
    }
    return isRefusal(startError) ? 'admin.storage_migration_not_started' : 'admin.storage_migration_start_unconfirmed';
  });

  let dialog: { close: (isConfirmed: boolean) => Promise<void> } | undefined;
  // It asks about what is shown here. Once that is gone, for example because another migration runs, nobody can say yes.
  onDestroy(() => void dialog?.close(false));

  const isConfirmed = async (plan: MigrationPlan) => {
    const { onClose, close } = modalManager.open(ConfirmMigrationModal, { direction, own, external, plan });
    dialog = { close };
    const answer = await onClose;
    dialog = undefined;
    return answer;
  };

  const handleStart = async () => {
    // What was confirmed is what starts. The server can switch to the other storage before the dialog has closed, and
    // would then delete from there.
    const chosen = { direction, plan: $state.snapshot(plan) };
    if (!chosen.plan.deleteSource || (await isConfirmed(chosen.plan))) {
      onStart(chosen.direction, chosen.plan);
    }
  };
</script>

{#if isCounted}
  <PageLead title={lead.title} text={lead.text} />
  {@render answers()}
  <StorageMap
    {direction}
    {onDisk}
    {inS3}
    leavesOutExternal={countFiles(externalOnDisk) > 0 && (!toS3 || ownCount === 0 || !!result)}
  />

  {#if !toS3 && ownCount === 0}
    {@render finishedCard()}
    <Callout color="primary" title={$t('admin.storage_migration_switch_to_s3')}>
      <FormatMessage
        key="admin.storage_migration_switch_to_s3_description"
        values={{ setting: 'IMMICH_STORAGE_BACKEND=s3' }}
      >
        {#snippet children({ message })}
          <Code>{message}</Code>
        {/snippet}
      </FormatMessage>
    </Callout>
  {:else}
    <div class="-mt-2"><DirectionHint {direction} /></div>
    {@render finishedCard()}
    {#if ownCount > 0 || externalCount > 0}
      <PlanCard
        {direction}
        {own}
        {external}
        bind:plan
        {starting}
        disabled={rollingBack}
        onStart={() => void handleStart()}
      />
    {/if}
    {#if hasPlan}
      <IconNote icon={mdiShieldCheckOutline}>{$t('admin.storage_migration_backup_note')}</IconNote>
    {/if}
  {/if}
{:else if countError}
  <MigrationFailedToLoad error={countError} onRetry={() => void countAgain()} />
  {@render answers()}
  {@render finishedCard()}
{:else}
  <LoadingPlaceholder />
{/if}

<!-- what the server said to the last start or rollback -->
{#snippet answers()}
  {#if startMessage}
    <Callout color="danger" title={$t(startTitle)} serverMessage={startMessage} isAnswer>
      {#if isS3Unreachable}
        {$t('admin.storage_migration_s3_unreachable_description')}
      {/if}
    </Callout>
  {/if}

  {#if rolledBack && !result}
    {const values = $derived({ rolledBack: rolledBack.rolledBack, failed: rolledBack.failed })}
    {#if rolledBack.failed === 0}
      <Callout color="primary" title={$t('admin.storage_migration_rolled_back', { values })} isAnswer>
        {$t('admin.storage_migration_rolled_back_description')}
      </Callout>
    {:else}
      <Callout color="warning" title={$t('admin.storage_migration_rolled_back_partly', { values })} isAnswer>
        {$t('admin.storage_migration_rolled_back_partly_description', { values })}
      </Callout>
    {/if}
  {/if}
{/snippet}

{#snippet finishedCard()}
  {#if outcome}
    <!-- a text about files that stayed points to the server log already, so failed jobs add nothing to it -->
    <FinishedCard
      text={outcome.text}
      needsAttention={!outcome.isClean || failedJobs > 0}
      failedJobs={outcome.isClean ? failedJobs : 0}
      batchId={finished?.batchId}
    />
  {/if}
{/snippet}
