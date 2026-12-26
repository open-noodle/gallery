<script lang="ts">
  import { filmsQuery } from '#lib/gallery/create/film.query.ts';
  import { createQuery } from '#lib/queries/client.ts';
  import { Route } from '#lib/route.ts';
  import { FilmStatus } from '@immich/sdk';
  import { Alert } from '@immich/ui';
  import { mdiAlertCircleOutline, mdiMovieOpenCheckOutline, mdiMovieOpenOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    /** Only these: the page they were made on. */
    ids?: string[];
  };

  const { ids }: Props = $props();

  const query = createQuery(() => filmsQuery());
  const films = $derived((query.data ?? []).filter((film) => !ids || ids.includes(film.id)));
</script>

<div class="flex flex-col gap-2" aria-live="polite" data-testid="films">
  {#each films as film (film.id)}
    {const name = $derived(film.title || $t('film'))}
    {#if film.status === FilmStatus.Making}
      <Alert color="secondary" size="small" icon={mdiMovieOpenOutline} title={name}>
        <p>{$t('film_making')}</p>
        <div class="mt-2 h-1 w-full overflow-hidden rounded-full bg-gray-300 dark:bg-gray-600">
          <div class="h-full w-1/3 animate-pulse rounded-full bg-primary"></div>
        </div>
      </Alert>
    {:else if film.status === FilmStatus.Failed}
      <Alert color="danger" size="small" icon={mdiAlertCircleOutline} title={name}>{$t('film_failed')}</Alert>
    {:else if film.assetId}
      <Alert color="success" size="small" icon={mdiMovieOpenCheckOutline} title={name}>
        <a class="underline" href={Route.viewAsset({ id: film.assetId })}>{$t('film_view')}</a>
      </Alert>
    {/if}
  {/each}
</div>
