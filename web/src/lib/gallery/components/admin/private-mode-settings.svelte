<script lang="ts">
  import type { AdminConfigServerDto } from '@immich/sdk';
  import { t } from 'svelte-i18n';
  // the select lives beside the settings page it was written for; nothing in $lib exports one
  import SettingSelect from '../../../../routes/admin/system-settings/SettingSelect.svelte';

  /**
  The cap on how long users may unlock private mode (`server.privateModeMaxUnlockMinutes`; null allows every choice,
  "until I lock" included). Hidden on a server without the field (rule 6).
  */
  interface Props {
    server: AdminConfigServerDto;
  }

  let { server = $bindable() }: Props = $props();

  const NO_LIMIT = 'none';

  const options = $derived([
    { value: NO_LIMIT, text: $t('admin.server_private_mode_max_unlock_none') },
    { value: '60', text: $t('private_mode_one_hour') },
    { value: '15', text: $t('private_mode_minutes_short', { values: { minutes: 15 } }) },
    { value: '5', text: $t('private_mode_minutes_short', { values: { minutes: 5 } }) },
  ]);

  const toOption = (minutes: number | null) => (minutes === null ? NO_LIMIT : String(minutes));
  const fromOption = (value: string | number | undefined) =>
    value === undefined || value === NO_LIMIT ? null : Number(value);
</script>

{#if server.privateModeMaxUnlockMinutes !== undefined}
  <SettingSelect
    key="server.privateModeMaxUnlockMinutes"
    label={$t('admin.server_private_mode_max_unlock')}
    desc={$t('admin.server_private_mode_max_unlock_description')}
    name="private-mode-max-unlock"
    bind:value={
      () => toOption(server.privateModeMaxUnlockMinutes),
      (value) => (server.privateModeMaxUnlockMinutes = fromOption(value))
    }
    {options}
  />
{/if}
