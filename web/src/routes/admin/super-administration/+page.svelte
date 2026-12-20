<script lang="ts">
  import AdminPageLayout from '#lib/components/layouts/AdminPageLayout.svelte';
  import SuperAdministration from '#lib/gallery/super-administration/SuperAdministration.svelte';
  import SuperAdministrationSetup from '#lib/gallery/super-administration/SuperAdministrationSetup.svelte';
  import { getSuperAdministrationStatusQuery } from '#lib/gallery/super-administration/super-administration.query.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { createQuery, useQueryClient } from '@tanstack/svelte-query';
  import { t } from 'svelte-i18n';

  const queryClient = useQueryClient();
  const status = createQuery(() => getSuperAdministrationStatusQuery(authManager.user.id));
  const recheck = () => queryClient.invalidateQueries({ queryKey: ['gallery', 'super-administration', 'status'] });
</script>

<AdminPageLayout breadcrumbs={[{ title: $t('super_administration.title') }]}>
  {#if status.data?.available}
    <SuperAdministration actorId={authManager.user.id} onExpire={recheck} />
  {:else if status.data?.unclaimed}
    <div class="max-w-3xl p-4">
      <SuperAdministrationSetup />
    </div>
  {:else}
    <p class="p-6 text-sm text-muted">{$t(status.isPending ? 'loading' : 'super_administration.unavailable')}</p>
  {/if}
</AdminPageLayout>
