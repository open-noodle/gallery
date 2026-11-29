<script lang="ts">
  import UserAvatar from '#lib/components/shared-components/UserAvatar.svelte';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import {
    FamilyTreeShareRole,
    SharedSpaceRole,
    getAllSpaces,
    getFamilyTree,
    linkFamilyTreeToSpace,
    searchUsers,
    shareFamilyTreeWithUser,
    unlinkFamilyTreeFromSpace,
    unshareFamilyTreeWithUser,
    type FamilyTreeResponseDto,
    type SharedSpaceResponseDto,
    type UserResponseDto,
  } from '@immich/sdk';
  import { Icon, IconButton, LoadingSpinner, Modal, ModalBody, Text } from '@immich/ui';
  import { mdiAccountGroupOutline, mdiClose, mdiPlus, mdiShareVariantOutline } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  type Props = { tree: FamilyTreeResponseDto; onClose: (tree?: FamilyTreeResponseDto) => void };
  let { tree, onClose }: Props = $props();

  // svelte-ignore state_referenced_locally
  let current = $state.raw(tree);
  let users = $state.raw<UserResponseDto[]>([]);
  let spaces = $state.raw<SharedSpaceResponseDto[]>([]);
  let isBusy = $state(false);
  let isLoading = $state(true);

  onMount(async () => {
    try {
      const [allUsers, allSpaces] = await Promise.all([searchUsers(), getAllSpaces()]);
      users = allUsers.filter((user) => user.id !== authManager.user.id);
      spaces = allSpaces.filter((space) => {
        const role = space.members?.find((member) => member.userId === authManager.user.id)?.role;
        return role === SharedSpaceRole.Owner || role === SharedSpaceRole.Editor;
      });
    } catch (error) {
      handleError(error, $t('family_unable_to_load'));
    } finally {
      isLoading = false;
    }
  });

  const otherUsers = $derived(users.filter((user) => !current.users?.some((shared) => shared.user.id === user.id)));
  const otherSpaces = $derived(spaces.filter((space) => current.spaces.every((linked) => linked.id !== space.id)));

  const run = async (call: () => Promise<unknown>) => {
    isBusy = true;
    try {
      await call();
      current = await getFamilyTree({ id: tree.id });
    } catch (error) {
      handleError(error, $t('family_unable_to_save'));
    } finally {
      isBusy = false;
    }
  };
  const setRole = (userId: string, role: string) =>
    run(() =>
      shareFamilyTreeWithUser({
        id: tree.id,
        userId,
        familyTreeUserShareDto: { role: role as FamilyTreeShareRole },
      }),
    );
</script>

<Modal
  title={$t('family_share_tree', { values: { name: tree.name } })}
  icon={mdiShareVariantOutline}
  size="small"
  onClose={() => onClose(current)}
>
  <ModalBody>
    <div class="flex flex-col gap-5" data-testid="family-share">
      <p class="text-sm text-gray-500 dark:text-gray-400">{$t('family_share_explainer')}</p>

      <!-- A fixed height, so the dialog does not grow when the lists arrive. -->
      <div class="immich-scrollbar flex h-96 max-h-[50vh] flex-col gap-5 overflow-y-auto">
        {#if isLoading}
          <div class="m-auto"><LoadingSpinner /></div>
        {:else}
          <section>
            <Text size="small" fontWeight="medium" class="mb-2">{$t('spaces')}</Text>
            {#each current.spaces as space (space.id)}
              <div class="flex items-center gap-3 py-1.5">
                <Icon icon={mdiAccountGroupOutline} size="1.4rem" class="text-gray-500" aria-hidden />
                <span class="min-w-0 flex-1 truncate text-sm font-medium">{space.name}</span>
                <IconButton
                  icon={mdiClose}
                  size="small"
                  shape="round"
                  variant="ghost"
                  color="secondary"
                  disabled={isBusy}
                  aria-label={$t('family_unlink_space', { values: { name: space.name } })}
                  onclick={() => void run(() => unlinkFamilyTreeFromSpace({ id: tree.id, spaceId: space.id }))}
                />
              </div>
            {/each}
            {#each otherSpaces as space (space.id)}
              <button
                type="button"
                class="flex w-full items-center gap-3 rounded-xl p-2 text-start text-sm hover:bg-subtle"
                disabled={isBusy}
                onclick={() => void run(() => linkFamilyTreeToSpace({ id: tree.id, spaceId: space.id }))}
              >
                <Icon icon={mdiPlus} size="1.25rem" class="text-primary" aria-hidden />
                <span class="truncate">{space.name}</span>
              </button>
            {/each}
            {#if current.spaces.length === 0 && otherSpaces.length === 0}
              <p class="text-sm text-gray-500 dark:text-gray-400">{$t('family_no_spaces')}</p>
            {/if}
          </section>

          <section>
            <Text size="small" fontWeight="medium" class="mb-2">{$t('people')}</Text>
            {#each current.users ?? [] as shared (shared.user.id)}
              <div class="flex items-center gap-3 py-1.5">
                <UserAvatar user={shared.user} size="sm" />
                <span class="min-w-0 flex-1 truncate text-sm font-medium">{shared.user.name}</span>
                <select
                  class="rounded-lg border border-gray-200 bg-light px-2 py-1 text-sm dark:border-gray-700"
                  aria-label={$t('role')}
                  value={shared.role}
                  disabled={isBusy}
                  onchange={(event) => void setRole(shared.user.id, event.currentTarget.value)}
                >
                  <option value={FamilyTreeShareRole.Viewer}>{$t('role_viewer')}</option>
                  <option value={FamilyTreeShareRole.Editor}>{$t('role_editor')}</option>
                </select>
                <IconButton
                  icon={mdiClose}
                  size="small"
                  shape="round"
                  variant="ghost"
                  color="secondary"
                  disabled={isBusy}
                  aria-label={$t('family_stop_sharing_with', { values: { name: shared.user.name } })}
                  onclick={() => void run(() => unshareFamilyTreeWithUser({ id: tree.id, userId: shared.user.id }))}
                />
              </div>
            {/each}
            {#each otherUsers as user (user.id)}
              <button
                type="button"
                class="flex w-full items-center gap-3 rounded-xl p-2 text-start text-sm hover:bg-subtle"
                disabled={isBusy}
                onclick={() => void setRole(user.id, FamilyTreeShareRole.Viewer)}
              >
                <Icon icon={mdiPlus} size="1.25rem" class="text-primary" aria-hidden />
                <UserAvatar {user} size="sm" />
                <span class="truncate">{user.name}</span>
              </button>
            {/each}
          </section>
        {/if}
      </div>
    </div>
  </ModalBody>
</Modal>
