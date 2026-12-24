<script lang="ts">
  import SuperAdministrationActivity from '#lib/gallery/super-administration/SuperAdministrationActivity.svelte';
  import SuperAdministrationRoles from '#lib/gallery/super-administration/SuperAdministrationRoles.svelte';
  import SuperAdministrationSpaces from '#lib/gallery/super-administration/SuperAdministrationSpaces.svelte';
  import { searchUsersAdminQuery } from '#lib/queries/user-admin.query.ts';
  import { Route } from '#lib/route.ts';
  import { UserStatus } from '@immich/sdk';
  import { Icon } from '@immich/ui';
  import { mdiImageMultipleOutline, mdiShieldAccountOutline } from '@mdi/js';
  import { createQuery } from '@tanstack/svelte-query';
  import { t } from 'svelte-i18n';

  const { actorId, onExpire }: { actorId: string; onExpire: () => void } = $props();

  const users = createQuery(() => searchUsersAdminQuery());
  const libraries = $derived(
    [...(users.data ?? [])]
      .filter((user) => user.id !== actorId && user.status === UserStatus.Active)
      .sort((a, b) => (a.name ?? '').localeCompare(b.name ?? '')),
  );
</script>

<div class="grid max-w-4xl gap-6 p-4">
  <section class="flex items-start gap-3 rounded-xl bg-primary/10 p-4 text-sm" aria-live="polite">
    <Icon icon={mdiShieldAccountOutline} size="1.5em" class="shrink-0 text-primary" />
    <div class="grid gap-1">
      <p class="font-semibold">{$t('super_administration.active')}</p>
      <p class="text-muted">{$t('super_administration.description')}</p>
    </div>
  </section>

  <section class="border-secondary/30 rounded-xl border p-4" aria-label={$t('super_administration.libraries')}>
    <h2 class="font-semibold">{$t('super_administration.libraries')}</h2>
    <p class="mt-1 text-sm text-muted">{$t('super_administration.libraries_description')}</p>
    {#if users.isPending}
      <p class="mt-4 text-sm text-muted">{$t('loading')}</p>
    {:else if libraries.length === 0}
      <p class="mt-4 text-sm text-muted">{$t('super_administration.no_libraries')}</p>
    {:else}
      <ul class="mt-4 grid gap-2">
        {#each libraries as user (user.id)}
          <li>
            <a
              class="flex items-center gap-3 rounded-lg px-3 py-2 text-sm hover:bg-subtle"
              href={Route.superAdministrationLibrary({ id: user.id })}
              aria-label={$t('super_administration.browse_library', { values: { name: user.name } })}
            >
              <Icon icon={mdiImageMultipleOutline} size="1.25em" class="shrink-0 text-muted" />
              <span class="grid min-w-0">
                <span class="truncate font-medium">{user.name}</span>
                <span class="truncate text-xs text-muted">{user.email}</span>
              </span>
            </a>
          </li>
        {/each}
      </ul>
    {/if}
  </section>

  <SuperAdministrationSpaces />

  <SuperAdministrationActivity />

  <SuperAdministrationRoles {actorId} {onExpire} />
</div>
