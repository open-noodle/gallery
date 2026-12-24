<script lang="ts">
  import { EditToolType, editManager, type EditActions } from '#lib/managers/edit/edit-manager.svelte.ts';
  import { editAssetMutation, getAssetEditsQuery, removeAssetEditsMutation } from '#lib/queries/asset.query.ts';
  import { createMutation, queryClient } from '#lib/queries/client.ts';
  import { websocketEvents } from '#lib/stores/websocket.ts';
  import { AssetTypeEnum, type AssetResponseDto } from '@immich/sdk';
  import { Button, HStack, IconButton, shortcuts } from '@immich/ui';
  import { mdiClose } from '@mdi/js';
  import { onDestroy, onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  onMount(() => {
    return websocketEvents.on('on_asset_update', (assetUpdate) => {
      if (assetUpdate.id === asset.id) {
        asset = assetUpdate;
      }
    });
  });

  interface Props {
    asset: AssetResponseDto;
    onClose: () => void;
  }

  onMount(async () => {
    const edits = await queryClient.query(getAssetEditsQuery(asset.id));
    const toolType = asset.type === AssetTypeEnum.Video ? EditToolType.Trim : EditToolType.Transform;
    await editManager.activateTool(toolType, asset, edits);
  });

  onDestroy(() => {
    editManager.cleanup();
  });

  const editAsset = createMutation(editAssetMutation);
  const removeAssetEdits = createMutation(removeAssetEditsMutation);

  const saveEdits = (id: string, edits: EditActions) =>
    edits.length === 0
      ? removeAssetEdits.mutateAsync([{ id }])
      : editAsset.mutateAsync([{ id, assetEditsCreateDto: { edits } }]);

  async function applyEdits() {
    const success = await editManager.applyEdits(saveEdits);

    if (success) {
      onClose();
    }
  }

  async function closeEditor() {
    if (await editManager.closeConfirm()) {
      onClose();
    }
  }

  let { asset = $bindable(), onClose }: Props = $props();
</script>

<svelte:window
  {@attach shortcuts([
    { shortcut: { key: 'Escape' }, onShortcut: closeEditor },
    { shortcut: { key: 'Enter' }, onShortcut: applyEdits },
  ])}
/>

<!-- Gallery: the panel can be longer than the screen, so its background grows with it and Save stays in reach. -->
<section class="dark relative flex min-h-full flex-col p-2 pt-0 dark:bg-immich-dark-bg dark:text-immich-dark-fg">
  <HStack class="sticky top-0 z-10 justify-between bg-immich-dark-bg pe-4 pt-3 pb-1">
    <HStack>
      <IconButton
        shape="round"
        variant="ghost"
        color="secondary"
        icon={mdiClose}
        aria-label={$t('close')}
        onclick={closeEditor}
      />
      <p class="text-lg text-immich-fg capitalize dark:text-immich-dark-fg">{$t('editor')}</p>
    </HStack>
    <Button shape="round" size="small" onclick={applyEdits} loading={editManager.isApplyingEdits}>{$t('save')}</Button>
  </HStack>

  <section>
    {#if editManager.selectedTool}
      <editManager.selectedTool.component />
    {/if}
  </section>
  <div class="flex-1"></div>
  <section class="p-4">
    <Button
      variant="outline"
      onclick={() => editManager.resetAllChanges()}
      disabled={!editManager.canReset}
      class="self-start"
      shape="round"
      size="small"
    >
      {$t('editor_reset_all_changes')}
    </Button>
  </section>
</section>
