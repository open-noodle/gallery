<script lang="ts">
  import AdminCard from '#lib/components/AdminCard.svelte';
  import { handleError } from '#lib/utils/handle-error.ts';
  import {
    createLibraryLogin,
    deleteLibraryLogin,
    getLibraryLogins,
    getUserStatisticsAdmin,
    isHttpError,
    searchUsersAdmin,
    type LibraryLoginResponseDto,
    type UserAdminResponseDto,
  } from '@immich/sdk';
  import { Button, Select, Text, modalManager } from '@immich/ui';
  import { mdiAccountMultiplePlusOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  // Several logins in one library (specs/2026-12-27-library-logins-design.md): whose library this account works in,
  // and who else works in its own.

  type Props = {
    user: UserAdminResponseDto;
  };

  const { user }: Props = $props();

  let logins = $state.raw<LibraryLoginResponseDto[]>([]);
  let users = $state.raw<UserAdminResponseDto[]>([]);
  let selected = $state('');
  let isSaving = $state(false);
  // An account with photos cannot work elsewhere, because it could no longer reach them. The counts leave locked photos
  // out; the server looks at everything and has the last word.
  let hasPhotos = $state(false);

  const load = async () => {
    const { id } = user;
    try {
      const [allLogins, allUsers, active, trashed] = await Promise.all([
        getLibraryLogins(),
        searchUsersAdmin({}),
        getUserStatisticsAdmin({ id }),
        getUserStatisticsAdmin({ id, isTrashed: true }),
      ]);
      if (id !== user.id) {
        return;
      }
      logins = allLogins;
      users = allUsers;
      hasPhotos = active.total + trashed.total > 0;
    } catch (error) {
      handleError(error, $t('errors.unable_to_load_library_logins'));
    }
  };

  $effect(() => {
    void user.id;
    selected = '';
    void load();
  });

  const getName = (id: string) => users.find((other) => other.id === id)?.name ?? '';
  const own = $derived(logins.find(({ userId }) => userId === user.id));
  const others = $derived(logins.filter(({ ownerId }) => ownerId === user.id));
  const owners = $derived(users.filter(({ id }) => id !== user.id && logins.every(({ userId }) => userId !== id)));

  // An answer without a body of its own is not parsed, so its error arrives as text (see getServerErrorMessage).
  const isRefusedForPhotos = (error: unknown) => {
    if (!isHttpError(error)) {
      return false;
    }
    const data: unknown = error.data;
    return (typeof data === 'string' ? data : JSON.stringify(data ?? '')).includes('"reason":"has-photos"');
  };

  const save = async (change: () => Promise<unknown>) => {
    isSaving = true;
    try {
      await change();
      await load();
      selected = '';
    } catch (error) {
      if (isRefusedForPhotos(error)) {
        hasPhotos = true;
      } else {
        handleError(error, $t('errors.unable_to_change_library_login'));
      }
    } finally {
      isSaving = false;
    }
  };

  const handleAdd = async () => {
    const isConfirmed = await modalManager.showDialog({
      title: $t('admin.library_login_add'),
      prompt: $t('admin.library_login_add_prompt', { values: { user: user.name, owner: getName(selected) } }),
      confirmText: $t('admin.library_login_add'),
      confirmColor: 'primary',
    });
    if (isConfirmed) {
      await save(() => createLibraryLogin({ libraryLoginCreateDto: { userId: user.id, ownerId: selected } }));
    }
  };

  const handleRemove = async () => {
    const isConfirmed = await modalManager.showDialog({
      title: $t('admin.library_login_remove'),
      prompt: $t('admin.library_login_remove_prompt', {
        values: { user: user.name, owner: getName(own?.ownerId ?? '') },
      }),
      confirmText: $t('admin.library_login_remove'),
    });
    if (isConfirmed) {
      await save(() => deleteLibraryLogin({ id: user.id }));
    }
  };
</script>

<AdminCard icon={mdiAccountMultiplePlusOutline} title={$t('library')}>
  <div class="flex flex-col items-start gap-4" data-testid="library-login-card">
    {#if own}
      <Text>{$t('admin.library_login_works_in', { values: { owner: getName(own.ownerId) } })}</Text>
      <Button size="small" color="danger" variant="outline" disabled={isSaving} onclick={handleRemove}>
        {$t('admin.library_login_remove')}
      </Button>
    {:else if others.length > 0}
      <Text>
        {$t('admin.library_login_shared_with', {
          values: { users: others.map(({ userId }) => getName(userId)).join(', ') },
        })}
      </Text>
    {:else if hasPhotos}
      <Text>{$t('admin.library_login_has_photos')}</Text>
    {:else}
      <Text>{$t('admin.library_login_description')}</Text>
      {#if owners.length > 0}
        <div class="flex w-full flex-wrap items-center gap-2">
          <Select
            size="small"
            class="w-60"
            placeholder={$t('admin.library_login_owner')}
            options={owners.map(({ id, name }) => ({ value: id, label: name ?? '' }))}
            bind:value={selected}
          />
          <Button size="small" disabled={!selected || isSaving} onclick={handleAdd}>
            {$t('admin.library_login_add')}
          </Button>
        </div>
      {/if}
    {/if}
  </div>
</AdminCard>
