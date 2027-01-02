<script lang="ts">
  import SectionRow from '#lib/gallery/storage-migration/SectionRow.svelte';
  import { copyToClipboard } from '#lib/utils.ts';
  import { IconButton } from '@immich/ui';
  import { mdiContentCopy } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    batchId: string;
  };

  const { batchId }: Props = $props();

  const id = $props.id();
</script>

<SectionRow
  {id}
  title={$t('admin.storage_migration_batch_id')}
  description={$t('admin.storage_migration_batch_id_description')}
>
  <div class="flex min-w-0 items-center gap-1">
    <span class="font-mono text-[13px]/[19px] wrap-anywhere">{batchId}</span>
    <IconButton
      icon={mdiContentCopy}
      shape="round"
      size="small"
      color="secondary"
      variant="ghost"
      aria-label={$t('admin.storage_migration_batch_id_copy')}
      onclick={() => void copyToClipboard(batchId)}
    />
  </div>
</SectionRow>
