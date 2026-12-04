<script lang="ts">
  import SettingSwitch from '#lib/components/shared-components/settings/SettingSwitch.svelte';
  import SettingButtonsRow from '#lib/components/shared-components/settings/SystemConfigButtonRow.svelte';
  import { createPreloadedQuery } from '#lib/queries/client.ts';
  import { getAdminConfigQuery } from '#lib/queries/config-admin.query.ts';
  import { Icon } from '@immich/ui';
  import { mdiHelpCircleOutline } from '@mdi/js';
  import { cloneDeep } from 'lodash-es';
  import { t } from 'svelte-i18n';
  import { fade } from 'svelte/transition';

  const query = createPreloadedQuery(getAdminConfigQuery);

  let configToEdit = $state(cloneDeep(query.data));
</script>

<div class="mt-2">
  <div in:fade={{ duration: 500 }}>
    <form autocomplete="off" class="mx-4 mt-4" onsubmit={(event) => event.preventDefault()}>
      <div class="ms-4 mt-4 flex flex-col gap-4">
        <SettingSwitch
          key="storageUsage.includeDerivatives"
          title={$t('admin.storage_usage_include_derivatives_setting')}
          subtitle={$t('admin.storage_usage_include_derivatives_setting_description')}
          bind:checked={configToEdit.storageUsage.includeDerivatives}
        />

        <p class="text-sm dark:text-immich-dark-fg">
          <Icon icon={mdiHelpCircleOutline} class="inline" size="15" />
          {$t('admin.storage_usage_derivatives_refresh_hint')}
        </p>
      </div>

      <SettingButtonsRow bind:configToEdit keys={['storageUsage']} />
    </form>
  </div>
</div>
