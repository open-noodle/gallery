<script lang="ts">
  import { memoryCollages } from '#lib/gallery/stores/preferences.store.ts';
  import { Field, Switch } from '@immich/ui';
  import { t } from 'svelte-i18n';
</script>

<Field label={$t('memory_collage')} description={$t('memory_collage_description')}>
  <Switch bind:checked={$memoryCollages} />
</Field>
