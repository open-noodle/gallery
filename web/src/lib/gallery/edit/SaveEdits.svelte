<script lang="ts">
  import { saveEditCopy } from '#lib/gallery/edit/save-copy.ts';
  import { editManager } from '#lib/managers/edit/edit-manager.svelte.ts';
  import { AssetTypeEnum, type AssetResponseDto } from '@immich/sdk';
  import { Button, ContextMenuButton } from '@immich/ui';
  import { mdiChevronDown, mdiContentDuplicate } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    asset: AssetResponseDto;
    onSave: () => void;
    onClose: () => void;
  };

  let { asset, onSave, onClose }: Props = $props();

  let isSavingCopy = $state(false);

  const saveCopy = async () => {
    isSavingCopy = true;
    try {
      if (await saveEditCopy(asset)) {
        onClose();
      }
    } finally {
      isSavingCopy = false;
    }
  };

  /**
  Enter anywhere in the editor saves the photo (EditorPanel, on the window). On these buttons and in their menu, which is
  drawn elsewhere on the page, it only does what the button or the item says.
  */
  let buttons = $state<HTMLElement>();
  const keepEnter = (event: KeyboardEvent) => {
    const target = event.target as HTMLElement;
    if (event.key === 'Enter' && (buttons?.contains(target) || target.closest?.('[role="menu"]'))) {
      event.stopPropagation();
    }
  };
</script>

<svelte:document onkeydown={keepEnter} />

<div class="flex items-center" bind:this={buttons}>
  <Button shape="round" size="small" onclick={onSave} loading={editManager.isApplyingEdits || isSavingCopy}>
    {$t('save')}
  </Button>
  {#if asset.type === AssetTypeEnum.Image}
    <ContextMenuButton
      aria-label={$t('editor_save_more')}
      icon={mdiChevronDown}
      position="top-right"
      size="small"
      disabled={editManager.isApplyingEdits || isSavingCopy}
      items={[{ title: $t('editor_save_copy'), icon: mdiContentDuplicate, onAction: saveCopy }]}
    />
  {/if}
</div>
