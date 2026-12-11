<script lang="ts">
  import { getSuperAdministrationStatusQuery } from '#lib/gallery/super-administration/super-administration.query.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { Route } from '#lib/route.ts';
  import { NavbarItem } from '@immich/ui';
  import { mdiShieldAccountOutline } from '@mdi/js';
  import { createQuery } from '@tanstack/svelte-query';
  import { t } from 'svelte-i18n';

  const status = createQuery(() => getSuperAdministrationStatusQuery(authManager.user.id));
</script>

{#if status.data === true}
  <NavbarItem
    title={$t('super_administration.title')}
    href={Route.superAdministration()}
    icon={mdiShieldAccountOutline}
  />
{/if}
