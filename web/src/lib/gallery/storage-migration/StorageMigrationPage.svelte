<script lang="ts">
  import {
    getStorageMigrationStatusQuery,
    rollbackStorageMigrationMutation,
    startStorageMigrationMutation,
    storageMigrationEstimateKey,
  } from '#lib/gallery/queries/storage-migration.query.ts';
  import LoadingPlaceholder from '#lib/gallery/storage-migration/LoadingPlaceholder.svelte';
  import MigrationFailedToLoad from '#lib/gallery/storage-migration/MigrationFailedToLoad.svelte';
  import MigrationRunning from '#lib/gallery/storage-migration/MigrationRunning.svelte';
  import MigrationSetup from '#lib/gallery/storage-migration/MigrationSetup.svelte';
  import RollbackCard from '#lib/gallery/storage-migration/RollbackCard.svelte';
  import { FollowedMigration } from '#lib/gallery/storage-migration/followed-migration.svelte.ts';
  import { isRefusal, type MigrationPlan } from '#lib/gallery/storage-migration/storage-migration.ts';
  import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
  import { createMutation, createQuery, queryClient } from '#lib/queries/client.ts';
  import { getServerFeaturesQuery } from '#lib/queries/server-info.query.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { StorageMigrationDirection, type StorageMigrationStatusResponseDto } from '@immich/sdk';
  import { onDestroy, tick, untrack } from 'svelte';
  import { t, type Translations } from 'svelte-i18n';

  // See specs/2026-12-31-storage-migration-page-design.md for what the page shows when, and why.

  // The server moves files only towards the storage it saves new uploads to, so the direction is not a choice. The
  // query notices when the server comes back with the other setting, the feature flags of the app do not.
  const features = createQuery(getServerFeaturesQuery);
  const direction = $derived(
    (features.data ?? featureFlagsManager.value).s3Storage
      ? StorageMigrationDirection.ToS3
      : StorageMigrationDirection.ToDisk,
  );

  const migration = new FollowedMigration();

  const status = createQuery(getStorageMigrationStatusQuery);
  const start = createMutation(startStorageMigrationMutation);
  const rollback = createMutation(() => ({
    ...rollbackStorageMigrationMutation(),
    onSettled: async (answer, error, [{ batchId }]) => {
      if (isRefusal(error)) {
        return;
      }
      migration.afterRollback(batchId, answer);
      // The server can have rolled back files although its answer got lost, and then finds none at the next try. The new
      // counts are part of the rollback: the page grows with them, which would push what it says about it off the screen.
      if (!answer?.total) {
        await queryClient.invalidateQueries({ queryKey: storageMigrationEstimateKey });
      }
    },
  }));

  // what went wrong as long as there is no status: the query forgets it each time it asks again
  let statusError = $state.raw<unknown>();
  let rollbacks = $state(0);
  // those after which nobody needs the batch ID again
  let completeRollbacks = $state(0);

  // changes when the files have to be counted again and the choices start over
  const visit = $derived(`${direction} ${rollbacks}`);

  // a refusal to move files in one direction says nothing about the other
  const startError = $derived(
    start.variables?.[0].storageMigrationStartDto.direction === direction ? start.error : undefined,
  );

  // before the page updates: it would count the files for nothing when it opens while a migration runs
  $effect.pre(() => {
    const { data, dataUpdatedAt, error } = status;
    untrack(() => {
      if (data) {
        handleStatus(data, dataUpdatedAt);
      } else if (error) {
        statusError = error;
      }
    });
  });

  const handleStatus = (data: StorageMigrationStatusResponseDto, receivedAt: number) => {
    const wasRunning = migration.isRunning;
    migration.update(data, receivedAt, direction);
    if (wasRunning && !migration.isRunning) {
      // a start that failed because this migration was running
      start.reset();
    }
  };

  let content = $state<HTMLElement>();

  const handleStart = async (direction: StorageMigrationDirection, plan: MigrationPlan) => {
    rollback.reset();
    try {
      const { batchId } = await start.mutateAsync([{ storageMigrationStartDto: { direction, ...plan } }]);
      migration.start(direction, batchId, plan);
      void status.refetch();
      // the button that had the focus is gone, and a screen reader would not say what the page shows now
      await tick();
      if (document.activeElement === document.body) {
        content?.querySelector('h1')?.focus();
      }
    } catch (error) {
      toastWhenLeft(error, 'admin.storage_migration_start_unconfirmed');
    }
  };

  const handleRollback = async (batchId: string) => {
    start.reset();
    try {
      const { total, failed } = await rollback.mutateAsync([{ batchId }]);
      // without any file, there is nothing to start over for, and the card says so beside the ID
      if (total > 0) {
        rollbacks++;
        if (failed === 0) {
          completeRollbacks++;
        }
      }
    } catch (error) {
      toastWhenLeft(error, 'admin.storage_migration_roll_back_unconfirmed');
    }
  };

  let isLeft = false;
  onDestroy(() => (isLeft = true));

  // The page says what went wrong. It can take minutes until S3 or a proxy gives up, and the admin may be elsewhere.
  const toastWhenLeft = (error: unknown, message: Translations) => {
    if (isLeft) {
      handleError(error, $t(message));
    }
  };
</script>

<div bind:this={content} class="mx-auto flex max-w-[952px] flex-col gap-6 px-4 pt-6">
  {#if migration.isRunning && migration.last}
    <MigrationRunning
      migration={migration.last}
      status={status.data?.isActive ? status.data : undefined}
      isOutdated={status.isError}
    />
  {:else if status.data || statusError}
    {#if status.data}
      {#key visit}
        <MigrationSetup
          {direction}
          finished={migration.last}
          failedJobs={migration.failedJobs}
          rolledBack={rollback.data?.total ? rollback.data : undefined}
          rollingBack={rollback.isPending}
          starting={start.isPending}
          {startError}
          onStart={(...chosen) => void handleStart(...chosen)}
        />
      {/key}
    {:else}
      <MigrationFailedToLoad error={statusError} onRetry={() => void status.refetch()} />
    {/if}
    <!-- a rollback needs none of the above, so what was typed here stays while that comes and goes -->
    {#key completeRollbacks}
      <RollbackCard
        rollingBack={rollback.isPending}
        disabled={start.isPending}
        isUnknown={rollback.data?.total === 0}
        error={rollback.error}
        onRollback={(batchId) => void handleRollback(batchId)}
      />
    {/key}
  {:else}
    <LoadingPlaceholder />
  {/if}
</div>
