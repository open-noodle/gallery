<script lang="ts">
  import { Icon } from '@immich/ui';
  import { mdiConsoleLine, mdiShieldAccountOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  // How the server operator grants the first super-administrator. Shown on the admin page while nobody holds the role,
  // and as an optional step of the first administrator's onboarding. The role is opt-in: nothing changes until then.
  const { compact = false }: { compact?: boolean } = $props();

  const command = 'docker exec -it immich_server immich-admin grant-super-admin';
</script>

<section class="grid gap-4 text-sm" aria-label={$t('super_administration.setup_title')}>
  {#if !compact}
    <div class="flex items-start gap-3 rounded-xl bg-primary/10 p-4">
      <Icon icon={mdiShieldAccountOutline} size="1.5em" class="shrink-0 text-primary" />
      <p class="font-semibold">{$t('super_administration.setup_title')}</p>
    </div>
  {/if}
  <p class="leading-relaxed">{$t('super_administration.setup_description')}</p>
  <ul class="ms-5 grid list-disc gap-1 leading-relaxed">
    <li>{$t('super_administration.setup_point_powers')}</li>
    <li>{$t('super_administration.setup_point_limits')}</li>
    <li>{$t('super_administration.setup_point_log')}</li>
  </ul>
  <div class="grid gap-2">
    <p class="flex items-center gap-2 font-medium">
      <Icon icon={mdiConsoleLine} size="1.25em" class="shrink-0 text-muted" />
      {$t('super_administration.setup_command')}
    </p>
    <code class="block overflow-x-auto rounded-lg bg-subtle px-3 py-2 font-mono text-xs">{command}</code>
    <p class="text-muted">{$t('super_administration.setup_after')}</p>
  </div>
</section>
