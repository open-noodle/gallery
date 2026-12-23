<script lang="ts">
  import { handleError } from '#lib/utils/handle-error.ts';
  import { createFamilyTree, updateFamilyTree, type FamilyTreeResponseDto } from '@immich/sdk';
  import { Field, FormModal, Input } from '@immich/ui';
  import { mdiFamilyTree } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    /** Renames it; without one, a new tree is made. */
    tree?: FamilyTreeResponseDto;
    /** The space the new tree is made in. Sharing is otherwise a step of its own, on the tree's page. */
    space?: { id: string; name: string };
    onClose: (tree?: FamilyTreeResponseDto) => void;
  };
  let { tree, space, onClose }: Props = $props();

  // svelte-ignore state_referenced_locally
  let name = $state(tree?.name ?? '');

  const onSubmit = async () => {
    try {
      onClose(
        await (tree
          ? updateFamilyTree({ id: tree.id, familyTreeUpdateDto: { name: name.trim() } })
          : createFamilyTree({ familyTreeCreateDto: { name: name.trim(), spaceId: space?.id } })),
      );
    } catch (error) {
      handleError(error, $t('family_unable_to_save'));
    }
  };
</script>

<FormModal
  title={tree ? $t('family_rename_tree') : $t('family_new_tree')}
  icon={mdiFamilyTree}
  size="small"
  submitText={tree ? $t('save') : $t('create')}
  disabled={!name.trim()}
  onClose={() => onClose()}
  {onSubmit}
>
  <Field label={$t('name')}><Input bind:value={name} maxlength={200} autofocus /></Field>
  {#if space && !tree}
    <p class="mt-2 text-sm text-gray-500 dark:text-gray-400">
      {$t('family_new_tree_in_space', { values: { space: space.name } })}
    </p>
  {/if}
</FormModal>
