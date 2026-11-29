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
  key="server.spaceEditorsCanAddMembers"
  title={$t('admin.server_space_editors_can_add_members')}
  subtitle={$t('admin.server_space_editors_can_add_members_description')}
  bind:checked={server.spaceEditorsCanAddMembers}
/>

<SettingSwitch
  key="server.spaceEditorsCanChangeRoles"
  title={$t('admin.server_space_editors_can_change_roles')}
  subtitle={$t('admin.server_space_editors_can_change_roles_description')}
  bind:checked={server.spaceEditorsCanChangeRoles}
/>

<SettingSwitch
  title={$t('admin.server_family_trees')}
  subtitle={$t('admin.server_family_trees_description')}
  {disabled}
  bind:checked={server.familyTrees}
/>
