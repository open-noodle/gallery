<script lang="ts">
  import SettingInputField from '#lib/components/shared-components/settings/SettingInputField.svelte';
  import SettingSwitch from '#lib/components/shared-components/settings/SettingSwitch.svelte';
  import SystemConfigButtonRow from '#lib/components/shared-components/settings/SystemConfigButtonRow.svelte';
  import { SettingInputFieldType } from '#lib/constants.ts';
  import FormatMessage from '#lib/elements/FormatMessage.svelte';
  import { createPreloadedQuery } from '#lib/queries/client.ts';
  import { createAdminConfigField, getAdminConfigQuery } from '#lib/queries/config-admin.query.ts';
  import { Button, Link, Text } from '@immich/ui';
  import { cloneDeep } from 'lodash-es';
  import { t } from 'svelte-i18n';
  import { fade } from 'svelte/transition';
  import SettingSelect from './SettingSelect.svelte';

  const query = createPreloadedQuery(getAdminConfigQuery);
  const config = $derived(query.data);

  let configToEdit = $state(cloneDeep(config));
  // Read from the server's copy: `bind:value` on a <select> writes its first option into an undefined binding,
  // so `configToEdit` can no longer tell us whether the server knows about the destination field.
  const destinationSupported = $derived(config.backup.database.destination !== undefined);

  const cronField = createAdminConfigField(() => 'backup.database.cronExpression');
  const destinationField = createAdminConfigField(() => 'backup.database.destination');

  let cronExpressionOptions = $derived([
    { text: $t('interval.night_at_midnight'), value: '0 0 * * *' },
    { text: $t('interval.night_at_twoam'), value: '0 02 * * *' },
    { text: $t('interval.day_at_onepm'), value: '0 13 * * *' },
    { text: $t('interval.hours', { values: { hours: 6 } }), value: '0 */6 * * *' },
  ]);

  const backupDestinationOptions = $derived([
    { text: $t('admin.backup_destination_local'), value: 'local' },
    { text: $t('admin.backup_destination_cloud'), value: 'cloud' },
    { text: $t('admin.backup_destination_both'), value: 'both' },
  ]);
</script>

<div>
  <div in:fade={{ duration: 500 }}>
    <form autocomplete="off" onsubmit={(event) => event.preventDefault()}>
      <div class="ms-4 mt-4 flex flex-col gap-4">
        <SettingSwitch
          title={$t('admin.backup_database_enable_description')}
          key="backup.database.enabled"
          bind:checked={configToEdit.backup.database.enabled}
        />

        <SettingSelect
          options={cronExpressionOptions}
          disabled={!configToEdit.backup.database.enabled || cronField.isLocked}
          name="expression"
          label={$t('admin.cron_expression_presets')}
          bind:value={configToEdit.backup.database.cronExpression}
        />

        <SettingInputField
          inputType={SettingInputFieldType.TEXT}
          required={true}
          disabled={!configToEdit.backup.database.enabled}
          label={$t('admin.cron_expression')}
          key="backup.database.cronExpression"
          bind:value={configToEdit.backup.database.cronExpression}
          isEdited={configToEdit.backup.database.cronExpression !== config.backup.database.cronExpression}
        >
          {#snippet descriptionSnippet()}
            <p class="text-sm dark:text-immich-dark-fg">
              <FormatMessage key="admin.cron_expression_description">
                {#snippet children({ message })}
                  <Link href="https://crontab.guru/#{configToEdit.backup.database.cronExpression.replaceAll(' ', '_')}">
                    {message}
                    <br />
                  </Link>
                {/snippet}
              </FormatMessage>
            </p>
          {/snippet}
        </SettingInputField>

        <SettingInputField
          inputType={SettingInputFieldType.NUMBER}
          required={true}
          label={$t('admin.backup_keep_last_amount')}
          key="backup.database.keepLastAmount"
          bind:value={configToEdit.backup.database.keepLastAmount}
          isEdited={configToEdit.backup.database.keepLastAmount !== config.backup.database.keepLastAmount}
        />

        <hr />

        <SettingSelect
          options={backupDestinationOptions}
          disabled={destinationField.isLocked || !configToEdit.backup.database.enabled || !destinationSupported}
          name="backup-destination"
          label={$t('admin.backup_destination')}
          desc={$t('admin.backup_destination_description')}
          isEdited={configToEdit.backup.database.destination !== config.backup.database.destination}
          bind:value={configToEdit.backup.database.destination}
          onSelect={() => (configToEdit.backup.database.s3.enabled = false)}
        />

        {#if configToEdit.backup.database.destination === 'cloud' && configToEdit.backup.database.s3.enabled}
          <Text size="small" color="muted">{$t('admin.backup_destination_legacy_hint')}</Text>
        {:else if destinationSupported && configToEdit.backup.database.destination !== 'local'}
          <Text size="small" color="muted">{$t('admin.backup_destination_cloud_hint')}</Text>
        {/if}

        {#if configToEdit.backup.database.destination === 'cloud' && configToEdit.backup.database.s3.enabled}
          <Button
            size="small"
            color="secondary"
            disabled={destinationField.isLocked || !configToEdit.backup.database.enabled}
            onclick={() => (configToEdit.backup.database.s3.enabled = false)}
          >
            {$t('admin.backup_destination_use_independent')}
          </Button>
        {/if}

        <SystemConfigButtonRow bind:configToEdit keys={['backup']} />
      </div>
    </form>
  </div>
</div>
