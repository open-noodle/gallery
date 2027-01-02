<script lang="ts">
  import AdminPageLayout from '#lib/components/layouts/AdminPageLayout.svelte';
  import { Route } from '#lib/route.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { getAdminFaceThumbnailUrl } from '#lib/utils/people-utils.ts';
  import { getScatteredPeople, type ScatteredPeopleResponseDto } from '@immich/sdk';
  import { Button, Icon } from '@immich/ui';
  import { mdiAccountCircleOutline, mdiChevronRight } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';
  import { faceCleanupBreadcrumbs, scatteredCrumb } from '../breadcrumbs';
  import type { PageData } from './$types';

  // People who are probably a mix of different faces (specs/2026-12-22-scattered-people-design.md). Read-only: each
  // row opens the manual review of that person, where the admin decides.

  type Props = { data: PageData };
  const { data }: Props = $props();

  let result = $state<ScatteredPeopleResponseDto>();
  let failed = $state(false);

  const ownerNames = $derived(new Map(data.users.map((user) => [user.id, user.name])));
  const showOwner = $derived(data.users.length > 1);
  const decimal = $derived(
    new Intl.NumberFormat($locale ?? undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 }),
  );

  const load = async () => {
    failed = false;
    try {
      result = await getScatteredPeople();
    } catch {
      failed = true;
    }
  };

  onMount(load);
</script>

<AdminPageLayout breadcrumbs={faceCleanupBreadcrumbs($t, scatteredCrumb($t))}>
  <div class="mx-auto max-w-screen-xl p-6">
    <div class="mb-6">
      <h1 class="text-2xl font-semibold tracking-tight">{$t('admin.face_cleanup_scattered')}</h1>
      <p class="mt-2 max-w-3xl text-sm text-gray-500 dark:text-gray-400">{$t('admin.face_cleanup_scattered_sub')}</p>
      {#if result}
        <p class="mt-2 max-w-3xl text-sm text-gray-500 dark:text-gray-400" data-testid="scattered-explainer">
          {$t('admin.face_cleanup_scattered_explainer', {
            values: { minFaces: result.minFaces, distance: decimal.format(result.minAverageDistance) },
          })}
        </p>
      {/if}
    </div>

    {#if failed}
      <div
        class="mb-4 flex items-center gap-3 rounded-xl border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-700 dark:border-red-900/30 dark:bg-red-900/10 dark:text-red-400"
        data-testid="scattered-error"
      >
        <span class="flex-1">{$t('admin.face_cleanup_people_load_error')}</span>
        <Button color="secondary" size="small" onclick={load} data-testid="scattered-retry">{$t('retry')}</Button>
      </div>
    {:else if !result}
      <div class="flex items-center justify-center py-20 text-gray-400" data-testid="scattered-loading">
        <span>{$t('loading')}</span>
      </div>
    {:else if result.people.length === 0}
      <div
        class="rounded-2xl border border-dashed border-gray-200 py-20 text-center dark:border-gray-700"
        data-testid="scattered-empty"
      >
        <div class="text-lg font-medium text-gray-500">{$t('admin.face_cleanup_scattered_empty')}</div>
      </div>
    {:else}
      <ul class="flex flex-col gap-2" data-testid="scattered-list">
        {#each result.people as person (person.id)}
          <li>
            <a
              href={Route.viewFaceCleanupManualPerson({ id: person.id })}
              class="flex items-center gap-4 rounded-2xl border border-gray-200 bg-white p-3 transition hover:border-primary/50 dark:border-gray-700 dark:bg-gray-800"
              data-testid={`scattered-person-${person.id}`}
            >
              <div class="size-14 flex-none overflow-hidden rounded-xl bg-gray-100 dark:bg-gray-700">
                {#if person.thumbnailFaceId}
                  <img
                    src={getAdminFaceThumbnailUrl(person.thumbnailFaceId)}
                    alt=""
                    class="size-full object-cover"
                    loading="lazy"
                  />
                {:else}
                  <div class="flex size-full items-center justify-center text-gray-300 dark:text-gray-600">
                    <Icon icon={mdiAccountCircleOutline} size="28" />
                  </div>
                {/if}
              </div>
              <div class="min-w-0 flex-1">
                <div class="truncate text-sm font-semibold text-gray-900 dark:text-white">
                  {person.name.trim() || $t('admin.face_cleanup_unnamed')}
                </div>
                <div class="mt-0.5 flex flex-wrap gap-x-4 text-xs text-gray-500 tabular-nums dark:text-gray-400">
                  <span>{person.faceCount.toLocaleString($locale)} {$t('admin.face_cleanup_faces')}</span>
                  <span>
                    {$t('admin.face_cleanup_scattered_distance', {
                      values: { distance: decimal.format(person.averageDistance) },
                    })}
                  </span>
                  <span>
                    {$t('admin.face_cleanup_scattered_face_size', { values: { pixels: person.medianFaceSize } })}
                  </span>
                  {#if showOwner && ownerNames.has(person.ownerId)}
                    <span>{ownerNames.get(person.ownerId)}</span>
                  {/if}
                </div>
              </div>
              <Icon icon={mdiChevronRight} size="20" class="flex-none text-gray-400" />
            </a>
          </li>
        {/each}
      </ul>
    {/if}
  </div>
</AdminPageLayout>
