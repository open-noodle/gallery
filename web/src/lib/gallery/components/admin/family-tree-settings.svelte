<script lang="ts">
  import SettingSwitch from '#lib/components/shared-components/settings/SettingSwitch.svelte';
  import type { AdminConfigServerDto } from '@immich/sdk';
  import { t } from 'svelte-i18n';

  interface Props {
    server: AdminConfigServerDto;
    disabled: boolean;
  }

  let { server = $bindable(), disabled }: Props = $props();
</script>

<SettingSwitch
  title={$t('admin.server_family_trees')}
  subtitle={$t('admin.server_family_trees_description')}
  {disabled}
  bind:checked={server.familyTrees}
/>
