<script lang="ts">
  import type { PickerCollection } from '#lib/components/shared-components/collection-selection/collection-selection-utils.ts';
  import { addFolderToCollections, type FolderAddOutcome } from '#lib/gallery/folders/folder-add.ts';
  import { resolveSpaceShareableAssetIds } from '#lib/gallery/spaces/space-shareable-assets.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import CollectionPickerModal from '#lib/modals/CollectionPickerModal.svelte';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { AssetVisibility, getFolderAssetIds } from '@immich/sdk';
  import { Button, LoadingSpinner, Modal, ModalBody, ModalFooter, toastManager } from '@immich/ui';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  type Props = {
    path: string;
    name: string;
    onClose: () => void;
  };

  const { path, name, onClose }: Props = $props();

  let step = $state<'loading' | 'pick' | 'adding' | 'result'>('loading');
  let assetIds = $state.raw<string[]>([]);
  let spaceAssetIds = $state.raw<string[]>([]);
  let outcomes = $state.raw<FolderAddOutcome[]>([]);

  onMount(async () => {
    try {
      const assets = await getFolderAssetIds({ path });
      if (assets.length === 0) {
        toastManager.info($t('folder_add_empty'));
        onClose();
        return;
      }
      assetIds = assets.map(({ id }) => id);
      // The folder view only lists timeline assets.
      spaceAssetIds = await resolveSpaceShareableAssetIds(
        assets.map((asset) => ({ ...asset, visibility: AssetVisibility.Timeline })),
        authManager.user?.id,
      );
      step = 'pick';
    } catch (error) {
      handleError(error, $t('folder_add_load_failed'));
      onClose();
    }
  });

  const handlePick = async (collections?: PickerCollection[]) => {
    if (!collections || collections.length === 0) {
      onClose();
      return;
    }
    if (step !== 'pick') {
      return;
    }
    step = 'adding';
    outcomes = await addFolderToCollections(collections, assetIds, spaceAssetIds);
    if (outcomes.some(({ refused, failed }) => refused + failed > 0)) {
      step = 'result';
      return;
    }
    toastManager.primary(
      outcomes.map((outcome) => `${outcome.collection.name}: ${describe(outcome).join(', ')}`).join(' · '),
    );
    onClose();
  };

  const describe = ({ added, alreadyThere, refused, failed }: FolderAddOutcome) =>
    [
      (added > 0 || alreadyThere === 0) && $t('folder_add_result_added', { values: { count: added } }),
      alreadyThere > 0 && $t('folder_add_result_already_there', { values: { count: alreadyThere } }),
      refused > 0 && $t('folder_add_result_refused', { values: { count: refused } }),
      failed > 0 && $t('folder_add_result_failed', { values: { count: failed } }),
    ].filter((line) => line !== false);
</script>

{#if step === 'pick'}
  <CollectionPickerModal
    assetCount={assetIds.length}
    {assetIds}
    everyDestination={{ newAlbumName: name }}
    onClose={handlePick}
  />
{:else if step === 'result'}
  <Modal title={$t('folder_add_result_title')} {onClose} size="small">
    <ModalBody>
      <ul class="flex flex-col gap-4" data-testid="folder-add-result">
        {#each outcomes as outcome (outcome.collection.kind + outcome.collection.id)}
          <li>
            <p class="font-medium">{outcome.collection.name}</p>
            {#each describe(outcome) as line (line)}
              <p class="text-sm">{line}</p>
            {/each}
          </li>
        {/each}
      </ul>
      {#if outcomes.some(({ refused }) => refused > 0)}
        <p class="mt-4 text-sm text-gray-500 dark:text-gray-400">{$t('folder_add_refused_reason')}</p>
      {/if}
    </ModalBody>
    <ModalFooter>
      <Button shape="round" fullWidth onclick={onClose}>{$t('ok')}</Button>
    </ModalFooter>
  </Modal>
{:else}
  <Modal title={$t('folder_add_to_album_or_space')} onClose={step === 'loading' ? onClose : () => {}} size="medium">
    <ModalBody>
      <div class="flex items-center justify-center gap-3 py-16" data-testid="preparing-indicator">
        <LoadingSpinner />
        <span>{$t('preparing_assets')}</span>
      </div>
    </ModalBody>
  </Modal>
{/if}
