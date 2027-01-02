<script lang="ts">
  import ButtonContextMenu from '#lib/components/shared-components/context-menu/ButtonContextMenu.svelte';
  import MenuOption from '#lib/components/shared-components/context-menu/MenuOption.svelte';
  import FolderAddToCollectionModal from '#lib/gallery/folders/FolderAddToCollectionModal.svelte';
  import type { TreeNode } from '#lib/utils/tree-utils.ts';
  import { IconButton, modalManager } from '@immich/ui';
  import { mdiDotsVertical, mdiImagePlusOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    folder: TreeNode;
    /** On a folder card: the action sits in a "⋮" menu. Otherwise it is a button for the open folder. */
    menu?: boolean;
  };

  const { folder, menu = false }: Props = $props();

  // A collapsed node is named after several levels ("a/b/c"); an album is named after the last one.
  const name = $derived(folder.value.split('/').findLast((part) => part !== '') ?? folder.value);

  const handleAdd = () => void modalManager.show(FolderAddToCollectionModal, { path: folder.path, name });
</script>

{#if menu}
  <ButtonContextMenu
    icon={mdiDotsVertical}
    title={$t('folder_add_menu', { values: { name: folder.value } })}
    size="small"
    align="top-right"
    direction="left"
    hideContent
  >
    <MenuOption icon={mdiImagePlusOutline} text={$t('folder_add_to_album_or_space')} onClick={handleAdd} />
  </ButtonContextMenu>
{:else}
  <IconButton
    shape="round"
    color="secondary"
    variant="ghost"
    icon={mdiImagePlusOutline}
    aria-label={$t('folder_add_to_album_or_space')}
    title={$t('folder_add_to_album_or_space')}
    onclick={handleAdd}
  />
{/if}
