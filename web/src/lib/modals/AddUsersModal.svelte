<script lang="ts">
  import { initInput } from '#lib/actions/focus.ts';
  import UserAvatar from '#lib/components/shared-components/UserAvatar.svelte';
  import PrivateShareNotice from '#lib/gallery/private-mode/PrivateShareNotice.svelte';
  import { createQuery } from '#lib/queries/client.ts';
  import { searchUsersQuery } from '#lib/queries/user.query.ts';
  import { normalizeSearchString } from '#lib/utils/string-utils.ts';
  import { getAllGroups, type UserGroupResponseDto, type UserResponseDto } from '@immich/sdk';
  import { FormModal, ListButton, LoadingSpinner, Stack, Text } from '@immich/ui';
  import { sortBy } from 'lodash-es';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';
  import { SvelteMap, SvelteSet } from 'svelte/reactivity';

  type Props = {
    excludedUserIds: string[];
    emptyMessage?: string;
    onAddUsers: (users: UserResponseDto[]) => Promise<boolean | undefined>;
    usersQuery?: typeof searchUsersQuery;
    onClose: () => void;
    /** Gallery private mode: the album being shared, for the notice of the private photos it leaves out. */
    albumId?: string;
  };

  let search = $state('');

  const {
    excludedUserIds,
    emptyMessage = $t('album_share_no_users'),
    onAddUsers,
    usersQuery = searchUsersQuery,
    onClose,
    albumId,
  }: Props = $props();

  const query = createQuery(usersQuery);
  let groups: UserGroupResponseDto[] = $state([]);
  const filteredUsers = $derived(
    sortBy(
      (query.data ?? []).filter(
        (user) =>
          !excludedUserIds.includes(user.id) &&
          normalizeSearchString(user.name).includes(normalizeSearchString(search)),
      ),
      ['name'],
    ),
  );
  const selectedUsers = new SvelteMap<string, UserResponseDto>();
  const activeGroupIds = new SvelteSet<string>();

  const colorClasses: Record<string, string> = {
    primary: 'bg-immich-primary text-white',
    pink: 'bg-pink-500 text-white',
    red: 'bg-red-500 text-white',
    yellow: 'bg-yellow-500 text-white',
    blue: 'bg-blue-500 text-white',
    green: 'bg-green-500 text-white',
    purple: 'bg-purple-500 text-white',
    orange: 'bg-orange-500 text-white',
    gray: 'bg-gray-500 text-white',
    amber: 'bg-amber-500 text-white',
  };

  const filteredGroups = $derived(
    groups.filter((group) => group.members.some((m) => !excludedUserIds.includes(m.userId))),
  );

  const handleGroupToggle = (group: UserGroupResponseDto) => {
    if (activeGroupIds.has(group.id)) {
      activeGroupIds.delete(group.id);
      for (const member of group.members) {
        if (excludedUserIds.includes(member.userId)) {
          continue;
        }

        const coveredByOtherGroup = groups.some(
          (g) => g.id !== group.id && activeGroupIds.has(g.id) && g.members.some((m) => m.userId === member.userId),
        );
        if (!coveredByOtherGroup) {
          selectedUsers.delete(member.userId);
        }
      }
    } else {
      activeGroupIds.add(group.id);
      for (const member of group.members) {
        if (excludedUserIds.includes(member.userId)) {
          continue;
        }

        const user = (query.data ?? []).find((u) => u.id === member.userId);
        if (user) {
          selectedUsers.set(user.id, user);
        }
      }
    }
  };

  const handleToggle = (user: UserResponseDto) => {
    if (selectedUsers.has(user.id)) {
      selectedUsers.delete(user.id);
    } else {
      selectedUsers.set(user.id, user);
    }
  };

  const onSubmit = async () => {
    const success = await onAddUsers([...selectedUsers.values()]);
    if (success) {
      onClose();
    }
  };

  onMount(async () => {
    groups = await getAllGroups();
  });
</script>

<FormModal
  title={$t('users')}
  submitText={$t('add')}
  cancelText={$t('back')}
  {onSubmit}
  disabled={selectedUsers.size === 0}
  {onClose}
>
  {#if albumId}<PrivateShareNotice {albumId} kind="users" />{/if}
  {#if query.isPending}
    <div class="flex w-full place-content-center place-items-center">
      <LoadingSpinner />
    </div>
  {:else}
    {#if filteredGroups.length > 0}
      <div class="mb-3 flex flex-wrap gap-2">
        {#each filteredGroups as group (group.id)}
          {const eligibleCount = $derived(group.members.filter((m) => !excludedUserIds.includes(m.userId)).length)}
          <button
            type="button"
            class="rounded-full border px-3 py-1 text-xs font-medium transition-all {activeGroupIds.has(group.id)
              ? group.color
                ? (colorClasses[group.color] ?? 'bg-gray-700 text-white')
                : 'bg-gray-700 text-white dark:bg-gray-200 dark:text-gray-800'
              : 'border-gray-300 bg-transparent text-gray-600 hover:bg-gray-100 dark:border-gray-600 dark:text-gray-400 dark:hover:bg-gray-800'}"
            onclick={() => handleGroupToggle(group)}
          >
            {group.name}
            <span class="ml-1 opacity-75">{eligibleCount}</span>
          </button>
        {/each}
      </div>
    {/if}
    <Stack>
      <input
        class="border-b-4 border-immich-bg px-6 py-2 text-2xl focus:border-immich-primary dark:border-immich-dark-gray dark:focus:border-immich-dark-primary"
        placeholder={$t('search')}
        bind:value={search}
        {@attach initInput}
      />
      {#each filteredUsers as user (user.id)}
        <ListButton selected={selectedUsers.has(user.id)} onclick={() => handleToggle(user)}>
          <UserAvatar {user} size="md" />
          <div class="grow text-start">
            <Text fontWeight="medium">{user.name}</Text>
            <Text size="tiny" color="muted">{user.email}</Text>
          </div>
        </ListButton>
      {:else}
        <Text class="py-6">{emptyMessage}</Text>
      {/each}
    </Stack>
  {/if}
</FormModal>
