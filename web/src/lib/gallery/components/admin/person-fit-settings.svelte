<script lang="ts">
  import SettingInputField from '#lib/components/shared-components/settings/SettingInputField.svelte';
  import { SettingInputFieldType } from '#lib/constants.ts';
  import type { AdminConfigDto } from '@immich/sdk';
  import { t } from 'svelte-i18n';

  // Whether a face must fit the whole person to join it, inside the facial recognition section of the machine learning
  // settings (specs/2026-12-22-person-fit-recognition-design.md).

  type Props = {
    configToEdit: AdminConfigDto;
    config: AdminConfigDto;
  };

  let { configToEdit = $bindable(), config }: Props = $props();
</script>

<!-- An older server does not send this setting; the field is then hidden rather than shown with nothing to bind. -->
{#if configToEdit.machineLearning.facialRecognition.maxPersonDistance !== undefined}
  <SettingInputField
    key="machineLearning.facialRecognition.maxPersonDistance"
    inputType={SettingInputFieldType.NUMBER}
    label={$t('admin.machine_learning_max_person_distance')}
    description={$t('admin.machine_learning_max_person_distance_description')}
    bind:value={configToEdit.machineLearning.facialRecognition.maxPersonDistance}
    step="0.05"
    min={0}
    max={2}
    disabled={!configToEdit.machineLearning.enabled || !configToEdit.machineLearning.facialRecognition.enabled}
    isEdited={configToEdit.machineLearning.facialRecognition.maxPersonDistance !==
      config.machineLearning.facialRecognition.maxPersonDistance}
  />
{/if}
