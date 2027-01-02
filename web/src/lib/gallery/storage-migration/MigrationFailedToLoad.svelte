<script lang="ts">
  import Callout from '#lib/gallery/storage-migration/Callout.svelte';
  import PageLead from '#lib/gallery/storage-migration/PageLead.svelte';
  import { getServerErrorMessage } from '#lib/utils/handle-error.ts';
  import { Button } from '@immich/ui';
  import { t } from 'svelte-i18n';

  type Props = {
    error: unknown;
    onRetry: () => void;
  };

  const { error, onRetry }: Props = $props();
</script>

<PageLead
  title={$t('admin.storage_migration_not_counted')}
  text={$t('admin.storage_migration_not_counted_description')}
/>
<Callout
  color="danger"
  title={$t('admin.storage_migration_server_error')}
  serverMessage={getServerErrorMessage(error) ?? String(error)}
>
  <!-- not a reload, which would take the batch ID of a migration that just ended off the page -->
  {#snippet action()}
    <Button size="small" color="secondary" variant="outline" onclick={onRetry}>{$t('retry')}</Button>
  {/snippet}
</Callout>
