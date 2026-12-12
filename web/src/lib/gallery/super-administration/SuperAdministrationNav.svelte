<script lang="ts">
  import { getSuperAdministrationStatusQuery } from '#lib/gallery/super-administration/super-administration.query.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { Route } from '#lib/route.ts';
  import { NavbarItem } from '@immich/ui';
  import { mdiShieldAccountOutline } from '@mdi/js';
  import { createQuery } from '@tanstack/svelte-query';
  import { t } from 'svelte-i18n';

  // Shown to role holders, and to every administrator while nobody holds the role, so they can read how to set it up.
  const status = createQuery(() => getSuperAdministrationStatusQuery(authManager.user.id));
  const visible = $derived(status.data?.available || status.data?.unclaimed);
</script>

{#if visible}
  <NavbarItem
    title={$t('super_administration.title')}
    href={Route.superAdministration()}
    icon={mdiShieldAccountOutline}
  />
{/if}
