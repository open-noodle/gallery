<script lang="ts">
  import { galleryShowsFutoBackups } from '#lib/gallery/futo-backups.ts';
  import { Button, HStack, Heading } from '@immich/ui';
  import { mdiArrowRight } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    flowToFutoBackups: () => void;
    flowToDatabase: () => void;
    end: () => void;
  };

  const { flowToFutoBackups, flowToDatabase, end }: Props = $props();
</script>

<Heading size="large" color="primary" tag="h1">{$t('maintenance_restore_source_title')}</Heading>
<HStack>
  <Button onclick={end} variant="ghost">{$t('cancel')}</Button>
  {#if galleryShowsFutoBackups}
    <Button onclick={flowToFutoBackups} trailingIcon={mdiArrowRight}>
      {$t('maintenance_restore_source_futo_backups')}
    </Button>
  {/if}
  <Button onclick={flowToDatabase} trailingIcon={mdiArrowRight}>
    {$t('maintenance_restore_source_database_backup')}
  </Button>
</HStack>
