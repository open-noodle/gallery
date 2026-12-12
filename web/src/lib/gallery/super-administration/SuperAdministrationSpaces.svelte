<script lang="ts">
  import {
    listSpaces,
    type SuperAdministrationSpace,
  } from '#lib/gallery/super-administration/super-administration.query.ts';
  import { Route } from '#lib/route.ts';
  import { Icon } from '@immich/ui';
  import { mdiAccountMultipleOutline } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  // Every Space on the server. Opening one shows the ordinary Space pages with the owner's controls.
  let spaces = $state<SuperAdministrationSpace[]>();
  let failed = $state(false);

  onMount(async () => {
    try {
      spaces = await listSpaces();
    } catch {
      failed = true;
    }
  });
</script>

<section class="border-secondary/30 rounded-xl border p-4" aria-label={$t('super_administration.spaces')}>
  <h2 class="font-semibold">{$t('super_administration.spaces')}</h2>
  <p class="mt-1 text-sm text-muted">{$t('super_administration.spaces_description')}</p>
  {#if failed}
    <p role="alert" class="mt-4 text-sm text-danger">{$t('super_administration.load_error')}</p>
  {:else if !spaces}
    <p class="mt-4 text-sm text-muted">{$t('loading')}</p>
  {:else if spaces.length === 0}
    <p class="mt-4 text-sm text-muted">{$t('super_administration.no_spaces')}</p>
  {:else}
    <ul class="mt-4 grid gap-2">
      {#each spaces as space (space.id)}
        <li>
          <a
            class="flex items-center gap-3 rounded-lg px-3 py-2 text-sm hover:bg-subtle"
            href={Route.viewSpace({ id: space.id })}
            aria-label={$t('super_administration.open_space', { values: { name: space.name } })}
          >
            <Icon icon={mdiAccountMultipleOutline} size="1.25em" class="shrink-0 text-muted" />
            <span class="grid min-w-0">
              <span class="truncate font-medium">{space.name}</span>
              <span class="truncate text-xs text-muted">
                {$t('super_administration.space_summary', {
                  values: {
                    owner: space.ownerName ?? $t('super_administration.removed_account'),
                    count: Number(space.memberCount),
                  },
                })}
                {#if space.isMember}
                  · {$t('super_administration.space_member')}
                {/if}
              </span>
            </span>
          </a>
        </li>
      {/each}
    </ul>
  {/if}
</section>
