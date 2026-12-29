<script lang="ts">
  import { Button, HStack, Heading } from '@immich/ui';
  import { mdiArrowRight } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    flowToDatabase: () => void;
    end: () => void;
  };

  const { flowToDatabase, end }: Props = $props();
</script>

<Heading size="large" color="primary" tag="h1">{$t('maintenance_restore_source_title')}</Heading>
<HStack>
  <Button onclick={end} variant="ghost">{$t('cancel')}</Button>
  <Button onclick={flowToDatabase} trailingIcon={mdiArrowRight}>
    {$t('maintenance_restore_source_database_backup')}
  </Button>
</HStack>
