<script lang="ts">
  import FormatMessage from '#lib/elements/FormatMessage.svelte';
  import IconNote from '#lib/gallery/storage-migration/IconNote.svelte';
  import { StorageMigrationDirection } from '@immich/sdk';
  import { Code } from '@immich/ui';
  import { mdiSwapHorizontal } from '@mdi/js';

  type Props = {
    /** The one direction the server accepts. The hint is about the other one. */
    direction: StorageMigrationDirection;
  };

  const { direction }: Props = $props();

  const other = $derived(
    direction === StorageMigrationDirection.ToS3
      ? ({ key: 'admin.storage_migration_hint_to_disk', setting: 'IMMICH_STORAGE_BACKEND=disk' } as const)
      : ({ key: 'admin.storage_migration_hint_to_s3', setting: 'IMMICH_STORAGE_BACKEND=s3' } as const),
  );
</script>

<IconNote icon={mdiSwapHorizontal}>
  <FormatMessage key={other.key} values={{ setting: other.setting }}>
    {#snippet children({ message })}
      <Code>{message}</Code>
    {/snippet}
  </FormatMessage>
</IconNote>
