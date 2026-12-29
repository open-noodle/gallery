<script lang="ts">
  import { filterPanelStartsClosed } from '#lib/gallery/stores/preferences.store.ts';
  import { Field, Switch } from '@immich/ui';
  import { t } from 'svelte-i18n';
</script>

<Field label={$t('filter_panel_starts_closed')} description={$t('filter_panel_starts_closed_description')}>
  <Switch bind:checked={$filterPanelStartsClosed} />
</Field>
