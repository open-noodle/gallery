<script lang="ts">
  import MenuOption from '#lib/components/shared-components/context-menu/MenuOption.svelte';
  import { getEditableAssetsWithWarning } from '#lib/gallery/utils/editable-assets.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import AssetUpdateDescriptionConfirmModal from '#lib/modals/AssetUpdateDescriptionConfirmModal.svelte';
  import { updateAssetsMutation } from '#lib/queries/asset.query.ts';
  import { executeMutation } from '#lib/queries/client.ts';
  import { getOwnedAssetsWithWarning } from '#lib/utils/asset-utils.ts';
  import { modalManager } from '@immich/ui';
  import { mdiText } from '@mdi/js';
  import { t } from 'svelte-i18n';

  interface Props {
    menuItem?: boolean;
    /**
    #734: which of the current selection the caller may edit — send only these. Omitted on
    surfaces that don't resolve it (every render site outside `SelectionToolbar.svelte`),
    where it falls back to the pre-#734 ownership-only filter.
    */
    editableSelectedAssetIds?: string[];
  }

  let { menuItem = false, editableSelectedAssetIds }: Props = $props();

  const handleUpdateDescription = async () => {
    const description = await modalManager.show(AssetUpdateDescriptionConfirmModal);
    if (description) {
      const ids =
        editableSelectedAssetIds === undefined
          ? getOwnedAssetsWithWarning(assetMultiSelectManager.assets, authManager.user)
          : getEditableAssetsWithWarning(assetMultiSelectManager.assets, editableSelectedAssetIds);
      await executeMutation(
        () => updateAssetsMutation({ error: { toast: 'errors.unable_to_change_description' } }),
        [{ assetBulkUpdateDto: { ids, description } }],
        { onSuccess: () => assetMultiSelectManager.clear() },
      );
    }
  };
</script>

{#if menuItem}
  <MenuOption text={$t('change_description')} icon={mdiText} onClick={() => handleUpdateDescription()} />
{/if}
