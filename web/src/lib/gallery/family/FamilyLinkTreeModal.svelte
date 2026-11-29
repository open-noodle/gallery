<script lang="ts">
  import { handleError } from '#lib/utils/handle-error.ts';
  import {
    FamilyTreeRole,
    getFamilyTrees,
    linkFamilyTreeToSpace,
    type FamilyTreeSummaryResponseDto,
  } from '@immich/sdk';
  import { Icon, Modal, ModalBody } from '@immich/ui';
  import { mdiFamilyTree, mdiPlus } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  type Props = { spaceId: string; linkedIds: string[]; onClose: (isLinked?: boolean) => void };
  let { spaceId, linkedIds, onClose }: Props = $props();

  let trees = $state.raw<FamilyTreeSummaryResponseDto[]>();
  onMount(async () => {
    try {
      const all = await getFamilyTrees({});
      // Only their owner can share a tree into a space.
      trees = all.filter((tree) => tree.role === FamilyTreeRole.Owner && !linkedIds.includes(tree.id));
    } catch (error) {
      handleError(error, $t('family_unable_to_load'));
    }
  });
  const link = async (id: string) => {
    try {
      await linkFamilyTreeToSpace({ id, spaceId });
      onClose(true);
    } catch (error) {
      handleError(error, $t('family_unable_to_save'));
    }
  };
</script>

<Modal title={$t('family_link_tree')} icon={mdiFamilyTree} size="small" onClose={() => onClose()}>
  <ModalBody>
    <p class="mb-3 text-sm text-gray-500 dark:text-gray-400">{$t('family_share_explainer')}</p>
    {#each trees ?? [] as tree (tree.id)}
      <button
        type="button"
        class="flex w-full items-center gap-3 rounded-xl p-2 text-start text-sm font-medium hover:bg-subtle"
        onclick={() => void link(tree.id)}
      >
        <Icon icon={mdiPlus} size="1.25rem" class="text-primary" aria-hidden />
        <span class="min-w-0">
          <span class="block truncate">{tree.name}</span>
          <span class="block text-xs font-normal text-gray-500 dark:text-gray-400">
            {$t('family_people_count', { values: { count: tree.peopleCount } })}
          </span>
        </span>
      </button>
    {:else}
      {#if trees}
        <p class="text-sm text-gray-500 dark:text-gray-400">{$t('family_no_trees_to_link')}</p>
      {/if}
    {/each}
  </ModalBody>
</Modal>
