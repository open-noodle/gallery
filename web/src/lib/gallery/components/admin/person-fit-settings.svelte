<script lang="ts">
  import SettingInputField from '#lib/components/shared-components/settings/SettingInputField.svelte';
  import { SettingInputFieldType } from '#lib/constants.ts';
  import type { AdminConfigDto } from '@immich/sdk';
  import { t } from 'svelte-i18n';

  // Which faces recognition may give to a person, inside the facial recognition section of the machine learning settings:
  // whether a face must fit the whole person (specs/2026-12-22-person-fit-recognition-design.md), and how small it may be
  // (specs/2026-12-22-min-face-size-recognition-design.md).

  type Props = {
    configToEdit: AdminConfigDto;
    config: AdminConfigDto;
  };

  let { configToEdit = $bindable(), config }: Props = $props();
</script>

<!-- An older server does not send these settings; a field is then hidden rather than shown with nothing to bind. -->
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

{#if configToEdit.machineLearning.facialRecognition.minFaceSize !== undefined}
  <SettingInputField
    key="machineLearning.facialRecognition.minFaceSize"
    inputType={SettingInputFieldType.NUMBER}
    label={$t('admin.machine_learning_min_face_size')}
    description={$t('admin.machine_learning_min_face_size_description')}
    bind:value={configToEdit.machineLearning.facialRecognition.minFaceSize}
    step="1"
    min={0}
    max={1000}
    disabled={!configToEdit.machineLearning.enabled || !configToEdit.machineLearning.facialRecognition.enabled}
    isEdited={configToEdit.machineLearning.facialRecognition.minFaceSize !==
      config.machineLearning.facialRecognition.minFaceSize}
  />
{/if}
