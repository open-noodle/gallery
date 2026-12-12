<script lang="ts">
  import SuperAdministrationSetup from '#lib/gallery/super-administration/SuperAdministrationSetup.svelte';
  import {
    loadSuperAdministrationStatus,
    type SuperAdministrationStatus,
  } from '#lib/gallery/super-administration/super-administration.query.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { Icon } from '@immich/ui';
  import { mdiShieldAccountOutline } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  // The first administrator's onboarding step. The operator may have granted the role before this administrator first
  // signed in, so the step says so instead of asking for a grant that already happened.
  let status = $state<SuperAdministrationStatus>();

  onMount(async () => {
    status = await loadSuperAdministrationStatus(authManager.user.isAdmin);
  });
</script>

<div class="flex flex-col py-6">
  {#if status?.available}
    <div
      class="flex items-start gap-3 rounded-xl bg-primary/10 p-4 text-sm"
      data-testid="onboarding-super-admin-holder"
    >
      <Icon icon={mdiShieldAccountOutline} size="1.5em" class="shrink-0 text-primary" />
      <p class="leading-relaxed">{$t('super_administration.onboarding_holder')}</p>
    </div>
  {:else if status && !status.unclaimed}
    <p class="text-sm/relaxed" data-testid="onboarding-super-admin-claimed">
      {$t('super_administration.onboarding_claimed')}
    </p>
  {:else if status}
    <SuperAdministrationSetup compact />
  {/if}
</div>
