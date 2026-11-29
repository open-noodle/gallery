<script lang="ts">
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import {
    SharedSpaceRole,
    createFamilyTree,
    getAllSpaces,
    updateFamilyTree,
    type FamilyTreeResponseDto,
    type SharedSpaceResponseDto,
  } from '@immich/sdk';
  import { Field, FormModal, Icon, Input, Text } from '@immich/ui';
  import { mdiAccountGroupOutline, mdiFamilyTree, mdiLockOutline } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  type Props = {
    /** Renames it; without one, a new tree is made. */
    tree?: FamilyTreeResponseDto;
    /** Made inside this space. */
    spaceId?: string;
    onClose: (tree?: FamilyTreeResponseDto) => void;
  };
  let { tree, spaceId, onClose }: Props = $props();

  // svelte-ignore state_referenced_locally
  let name = $state(tree?.name ?? '');
  // svelte-ignore state_referenced_locally
  let chosen = $state<string | undefined>(spaceId);
  let spaces = $state.raw<SharedSpaceResponseDto[]>([]);

  onMount(async () => {
    if (tree) {
      return;
    }
    try {
      const all = await getAllSpaces();
      spaces = all.filter((space) => {
        const role = space.members?.find((member) => member.userId === authManager.user.id)?.role;
        return role === SharedSpaceRole.Owner || role === SharedSpaceRole.Editor;
      });
    } catch (error) {
      handleError(error, $t('family_unable_to_load'));
    }
  });

  const onSubmit = async () => {
    try {
      onClose(
        await (tree
          ? updateFamilyTree({ id: tree.id, familyTreeUpdateDto: { name: name.trim() } })
          : createFamilyTree({ familyTreeCreateDto: { name: name.trim(), spaceId: chosen } })),
      );
    } catch (error) {
      handleError(error, $t('family_unable_to_save'));
    }
  };
</script>

<FormModal
  title={tree ? $t('family_rename_tree') : $t('family_new_tree')}
  icon={mdiFamilyTree}
  submitText={tree ? $t('save') : $t('create')}
  disabled={!name.trim()}
  onClose={() => onClose()}
  {onSubmit}
>
  <div class="flex flex-col gap-5">
    <Field label={$t('name')}><Input bind:value={name} maxlength={200} autofocus /></Field>
    {#if !tree}
      <div>
        <Text size="small" fontWeight="medium" class="mb-2">{$t('family_who_can_see')}</Text>
        <div class="flex flex-col gap-2" role="radiogroup" aria-label={$t('family_who_can_see')}>
          {#each [undefined, ...spaces] as space (space?.id ?? 'me')}
            {const isOn = $derived(chosen === space?.id)}
            <button
              type="button"
              role="radio"
              aria-checked={isOn}
              class="flex items-center gap-3 rounded-2xl border p-3 text-start transition-colors {isOn
                ? 'border-primary bg-primary/10'
                : 'border-gray-200 hover:bg-subtle dark:border-gray-700'}"
              onclick={() => (chosen = space?.id)}
            >
              <Icon
                icon={space ? mdiAccountGroupOutline : mdiLockOutline}
                size="1.4rem"
                class={isOn ? 'text-primary' : 'text-gray-500'}
                aria-hidden
              />
              <span class="min-w-0">
                <span class="block truncate text-sm font-medium">{space ? space.name : $t('family_only_you')}</span>
                {#if !space}
                  <span class="block text-xs text-gray-500 dark:text-gray-400">{$t('family_share_later')}</span>
                {/if}
              </span>
            </button>
          {/each}
        </div>
        {#if chosen}
          <p class="mt-2 text-xs text-gray-500 dark:text-gray-400">{$t('family_share_explainer')}</p>
        {/if}
      </div>
    {/if}
  </div>
</FormModal>
