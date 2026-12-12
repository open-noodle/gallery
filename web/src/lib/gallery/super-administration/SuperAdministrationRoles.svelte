<script lang="ts">
  import {
    SuperAdministrationError,
    grantRole,
    listRoles,
    revokeRole,
    type RoleCandidate,
    type RoleHolder,
  } from '#lib/gallery/super-administration/super-administration.query.ts';
  import { Button } from '@immich/ui';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  type Props = { actorId: string; onExpire: () => void };
  const { actorId, onExpire }: Props = $props();

  let holders = $state<RoleHolder[]>([]);
  let candidates = $state<RoleCandidate[]>([]);
  let candidate = $state('');
  let busy = $state(false);
  let failed = $state(false);

  const run = async (action: () => Promise<unknown>) => {
    busy = true;
    failed = false;
    try {
      await action();
      const roles = await listRoles();
      holders = roles.holders;
      candidates = roles.candidates;
      candidate = '';
    } catch (error) {
      if (error instanceof SuperAdministrationError && [401, 403].includes(error.status)) {
        onExpire();
      } else {
        failed = true;
      }
    } finally {
      busy = false;
    }
  };

  onMount(() => void run(async () => {}));

  const grant = (event: SubmitEvent) => {
    event.preventDefault();
    if (candidate) {
      void run(() => grantRole(candidate));
    }
  };
</script>

<section class="border-secondary/30 rounded-xl border p-4" aria-label={$t('super_administration.roles')}>
  <h2 class="font-semibold">{$t('super_administration.roles')}</h2>
  <p class="mt-1 text-sm text-muted">{$t('super_administration.roles_description')}</p>
  <p class="mt-1 text-sm text-muted">{$t('super_administration.revoke_rule')}</p>
  {#if failed}
    <p role="alert" class="mt-3 text-sm text-danger">{$t('super_administration.roles_error')}</p>
  {/if}

  <ul class="mt-4 grid gap-2">
    {#each holders as holder (holder.id)}
      <li class="flex flex-wrap items-center justify-between gap-2 text-sm">
        <div class="grid min-w-0">
          <span class="truncate font-medium">
            {holder.name}
            {#if holder.id === actorId}<span class="text-muted">({$t('super_administration.you')})</span>{/if}
            {#if !holder.active}<span class="text-muted">· {$t('super_administration.role_inactive')}</span>{/if}
          </span>
          <span class="truncate text-xs text-muted">
            {holder.email} ·
            {holder.grantedByOperator
              ? $t('super_administration.granted_by_operator')
              : $t('super_administration.granted_by', {
                  values: { name: holder.grantedByName ?? $t('super_administration.removed_account') },
                })}
          </span>
        </div>
        {#if holder.canRevoke}
          <Button
            size="small"
            color="secondary"
            disabled={busy}
            aria-label={$t('super_administration.revoke_from', { values: { name: holder.name } })}
            onclick={() => void run(() => revokeRole(holder.id))}
          >
            {$t('super_administration.revoke')}
          </Button>
        {/if}
      </li>
    {/each}
  </ul>

  <form class="mt-4 flex flex-wrap items-end gap-2" onsubmit={grant}>
    <label class="grid min-w-0 grow gap-1.5 text-sm font-medium">
      {$t('super_administration.grant_label')}
      <select
        class="border-secondary/40 min-w-0 rounded-lg border bg-transparent px-3 py-2"
        bind:value={candidate}
        disabled={busy || candidates.length === 0}
      >
        <option value="">
          {$t(
            candidates.length > 0 ? 'super_administration.choose_administrator' : 'super_administration.no_candidates',
          )}
        </option>
        {#each candidates as option (option.id)}
          <option value={option.id}>{option.name} ({option.email})</option>
        {/each}
      </select>
    </label>
    <Button type="submit" disabled={busy || !candidate}>{$t('super_administration.grant')}</Button>
  </form>
</section>
