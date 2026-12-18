<script lang="ts">
  import FamilyLinkTreeModal from '#lib/gallery/family/FamilyLinkTreeModal.svelte';
  import FamilyTreeModal from '#lib/gallery/family/FamilyTreeModal.svelte';
  import FamilyTreesGrid from '#lib/gallery/family/FamilyTreesGrid.svelte';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { Route } from '#lib/route.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import {
    FamilyTreeRole,
    SharedSpaceRole,
    unlinkFamilyTreeFromSpace,
    type FamilyTreeSummaryResponseDto,
  } from '@immich/sdk';
  import { Button, IconButton, modalManager } from '@immich/ui';
  import { mdiLinkVariantOff, mdiLinkVariantPlus, mdiPlus } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import { goto, invalidateAll } from '$app/navigation';
  import type { PageData } from './$types';

  type Props = { data: PageData };
  let { data }: Props = $props();

  const space = $derived(data.space);
  const role = $derived(data.members.find((member) => member.userId === authManager.user.id)?.role);
  const canEdit = $derived(role === SharedSpaceRole.Owner || role === SharedSpaceRole.Editor);

  const create = async () => {
    const tree = await modalManager.show(FamilyTreeModal, { space: { id: space.id, name: space.name } });
    if (tree) {
      await goto(Route.viewSpaceFamilyTree({ spaceId: space.id, id: tree.id }));
    }
  };
  const link = async () => {
    const isLinked = await modalManager.show(FamilyLinkTreeModal, {
      spaceId: space.id,
      linkedIds: data.trees.map((tree) => tree.id),
    });
    if (isLinked) {
      await invalidateAll();
    }
  };
  const unlink = async (tree: FamilyTreeSummaryResponseDto) => {
    const isConfirmed = await modalManager.showDialog({
      title: $t('family_unlink_tree'),
      prompt: $t('family_unlink_tree_confirmation', { values: { tree: tree.name, space: space.name } }),
      confirmText: $t('family_unlink'),
    });
    if (!isConfirmed) {
      return;
    }
    try {
      await unlinkFamilyTreeFromSpace({ id: tree.id, spaceId: space.id });
      await invalidateAll();
    } catch (error) {
      handleError(error, $t('family_unable_to_save'));
    }
  };
</script>

<div class="p-4" data-testid="space-family">
  {#if canEdit && data.trees.length > 0}
    <div class="mb-2 flex justify-end gap-2">
      <Button
        leadingIcon={mdiLinkVariantPlus}
        size="small"
        variant="ghost"
        color="secondary"
        onclick={() => void link()}
      >
        {$t('family_link_tree')}
      </Button>
      <Button leadingIcon={mdiPlus} size="small" shape="round" onclick={() => void create()}>
        {$t('family_new_tree')}
      </Button>
    </div>
  {/if}
  <FamilyTreesGrid
    trees={data.trees}
    hrefOf={(id) => Route.viewSpaceFamilyTree({ spaceId: space.id, id })}
    canCreate={canEdit}
    onCreate={() => void create()}
    description={$t('family_no_trees_space_description')}
  >
    {#snippet actions()}
      <Button shape="round" variant="outline" color="secondary" onclick={() => void link()}>
        {$t('family_link_tree')}
      </Button>
    {/snippet}
    {#snippet footer(tree)}
      {#if canEdit || tree.role === FamilyTreeRole.Owner}
        <span class="absolute inset-e-6 top-6">
          <IconButton
            icon={mdiLinkVariantOff}
            size="small"
            shape="round"
            color="secondary"
            variant="filled"
            aria-label={$t('family_unlink_tree_named', { values: { name: tree.name } })}
            onclick={() => void unlink(tree)}
          />
        </span>
      {/if}
    {/snippet}
  </FamilyTreesGrid>
</div>
