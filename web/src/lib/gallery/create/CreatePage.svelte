<script lang="ts">
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import DescribeBox from '#lib/gallery/create/DescribeBox.svelte';
  import FilmList from '#lib/gallery/create/FilmList.svelte';
  import { MIN_PHOTOS } from '#lib/gallery/create/collage.ts';
  import { START_COUNT, photosAndVideos, photosOnly, rememberPhotos } from '#lib/gallery/create/create-photos.ts';
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import { MIN_FILM_PHOTOS } from '#lib/gallery/create/film.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { createQuery } from '#lib/queries/client.ts';
  import { searchMemoriesQuery } from '#lib/queries/memory.query.ts';
  import { Route } from '#lib/route.ts';
  import { getAssetMediaUrl, memoryLaneTitle } from '#lib/utils.ts';
  import { Button, IconButton } from '@immich/ui';
  import { mdiCreation, mdiImageMultipleOutline, mdiMovieOpenOutline } from '@mdi/js';
  import { DateTime } from 'luxon';
  import { t } from 'svelte-i18n';
  import { page } from '$app/state';

  type Props = {
    title: string;
  };

  let { title }: Props = $props();

  const memories = createQuery(() => ({
    ...searchMemoriesQuery({ $for: DateTime.now().toISODate() }),
    enabled: authManager.preferences.memories.enabled,
  }));
  const moments = $derived(
    (memories.data ?? [])
      .map((memory) => ({
        id: memory.id,
        title: $memoryLaneTitle(memory),
        photos: photosOnly(memory.assets),
        items: photosAndVideos(memory.assets),
      }))
      .filter(({ photos }) => photos.length >= MIN_PHOTOS),
  );
</script>

<UserPageLayout {title}>
  <div class="mx-auto flex max-w-5xl flex-col gap-8 p-2 sm:p-4">
    <FilmList />

    <DescribeBox initial={page.url.searchParams.get('describe') ?? ''} />

    {#if moments.length > 0}
      <section aria-labelledby="moments-title">
        <h2 id="moments-title" class="mb-3 text-lg font-medium">{$t('create_moments')}</h2>
        <div class="grid grid-cols-2 gap-4 sm:grid-cols-3 lg:grid-cols-4">
          {#each moments as moment (moment.id)}
            <div class="relative">
              <a
                href={CreateRoute.collage({
                  ids: moment.photos.map(({ id }) => id),
                  title: moment.title,
                  count: START_COUNT,
                })}
                onclick={() => rememberPhotos(moment.photos)}
                class="group block rounded-2xl focus-visible:outline-2"
              >
                <span class="grid aspect-4/3 grid-cols-2 gap-0.5 overflow-hidden rounded-2xl">
                  {#each moment.photos.slice(0, 2) as photo (photo.id)}
                    <img
                      src={getAssetMediaUrl({ id: photo.id, cacheKey: photo.thumbhash })}
                      alt=""
                      class="size-full object-cover transition-transform duration-300 group-hover:scale-105"
                    />
                  {/each}
                </span>
                <span class="mt-2 block text-sm font-medium">{moment.title}</span>
              </a>
              {#if moment.items.length >= MIN_FILM_PHOTOS}
                <span class="absolute inset-e-2 top-2 rounded-full bg-white/90 text-black">
                  <IconButton
                    icon={mdiMovieOpenOutline}
                    aria-label={$t('film_of', { values: { title: moment.title } })}
                    title={$t('create_film')}
                    shape="round"
                    size="small"
                    variant="ghost"
                    href={CreateRoute.film({ ids: moment.items.map(({ id }) => id), title: moment.title })}
                    onclick={() => rememberPhotos(moment.items)}
                  />
                </span>
              {/if}
            </div>
          {/each}
        </div>
      </section>
    {/if}

    <section aria-labelledby="creations-title">
      <h2 id="creations-title" class="text-lg font-medium">{$t('creations')}</h2>
      <p class="mb-3 text-sm text-gray-600 dark:text-gray-300">{$t('creations_hint')}</p>
      <div class="flex flex-wrap gap-2">
        <Button href={CreateRoute.creations()} shape="round" variant="outline" leadingIcon={mdiCreation}>
          {$t('creations')}
        </Button>
        <Button href={CreateRoute.creationRules()} shape="round" variant="ghost" color="secondary">
          {$t('creation_rules')}
        </Button>
      </div>
    </section>

    <section aria-labelledby="own-title">
      <h2 id="own-title" class="text-lg font-medium">{$t('create_pick')}</h2>
      <p class="mb-3 text-sm text-gray-600 dark:text-gray-300">{$t('create_pick_hint_film')}</p>
      <Button href={Route.photos()} shape="round" variant="outline" class="w-fit" leadingIcon={mdiImageMultipleOutline}>
        {$t('photos')}
      </Button>
    </section>
  </div>
</UserPageLayout>
