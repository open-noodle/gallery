<script lang="ts">
  import SettingSwitch from '#lib/components/shared-components/settings/SettingSwitch.svelte';
  import type { AdminConfigServerDto } from '@immich/sdk';
  import { t } from 'svelte-i18n';

  interface Props {
    server: AdminConfigServerDto;
  }

  let { server = $bindable() }: Props = $props();
</script>

<SettingSwitch
  key="server.familyTrees"
  title={$t('admin.server_family_trees')}
  subtitle={$t('admin.server_family_trees_description')}
  bind:checked={server.familyTrees}
/>
