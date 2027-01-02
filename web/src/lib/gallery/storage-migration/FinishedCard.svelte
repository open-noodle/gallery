<script lang="ts">
  import BatchIdRow from '#lib/gallery/storage-migration/BatchIdRow.svelte';
  import SectionCard from '#lib/gallery/storage-migration/SectionCard.svelte';
  import StatusChip from '#lib/gallery/storage-migration/StatusChip.svelte';
  import { t } from 'svelte-i18n';

  type Props = {
    text: string;
    /** Something was left that should have moved, or a job stopped. */
    needsAttention?: boolean;
    /** Jobs that stopped with an error since the migration started. */
    failedJobs?: number;
    /** Only for a migration that can be rolled back. */
    batchId?: string;
  };

  const { text, needsAttention = false, failedJobs = 0, batchId }: Props = $props();
</script>

<SectionCard>
  <div class="flex flex-wrap items-center gap-x-3 gap-y-2 px-6 py-4.5 text-sm/[21px]" role="status">
    <StatusChip tone={needsAttention ? 'amber' : 'green'} label={$t('admin.storage_migration_finished')} />
    <span class="min-w-0">
      {text}
      {#if failedJobs > 0}
        {$t('admin.storage_migration_finished_failed_jobs', { values: { count: failedJobs } })}
      {/if}
    </span>
  </div>
  {#if batchId}
    <BatchIdRow {batchId} />
  {/if}
</SectionCard>
