<script lang="ts">
  import { MIN_PHOTOS } from '#lib/gallery/create/collage.ts';
  import { START_COUNT, rememberPhotos } from '#lib/gallery/create/create-photos.ts';
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import { MIN_FILM_PHOTOS } from '#lib/gallery/create/film.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { DescribePartKind, describePhotos, type DescribePartDto, type DescribeResponseDto } from '@immich/sdk';
  import { Button, Icon, Input } from '@immich/ui';
  import {
    mdiAccountOutline,
    mdiCalendarOutline,
    mdiHeartOutline,
    mdiMagnify,
    mdiMapMarkerOutline,
    mdiMovieOpenOutline,
    mdiViewDashboardOutline,
  } from '@mdi/js';
  import { onMount } from 'svelte';
  import { locale, t } from 'svelte-i18n';
  import { goto } from '$app/navigation';

  type Props = {
    /** The sentence in the URL, so that coming back from the collage maker shows its photos again. */
    initial?: string;
  };

  let { initial = '' }: Props = $props();

  const icons: Record<DescribePartKind, string> = {
    [DescribePartKind.Person]: mdiAccountOutline,
    [DescribePartKind.Place]: mdiMapMarkerOutline,
    [DescribePartKind.Time]: mdiCalendarOutline,
    [DescribePartKind.Favorite]: mdiHeartOutline,
    [DescribePartKind.Search]: mdiMagnify,
  };

  // svelte-ignore state_referenced_locally
  let text = $state(initial);
  let result = $state<DescribeResponseDto>();
  let isLoading = $state(false);
  let latest = 0;

  const unclear = $derived(result?.parts.filter(({ options }) => options && options.length > 0) ?? []);

  const find = async () => {
    const wanted = text.trim();
    if (!wanted) {
      return;
    }
    const request = ++latest;
    isLoading = true;
    try {
      const found = await describePhotos({
        describeRequestDto: { text: wanted, language: $locale ?? undefined, size: 24 },
      });
      if (request === latest) {
        result = found;
        await goto(CreateRoute.create({ describe: wanted }), { replace: true, reset: false });
      }
    } catch (error) {
      if (request === latest) {
        result = undefined;
        handleError(error, $t('errors.failed_to_load_assets'));
      }
    } finally {
      if (request === latest) {
        isLoading = false;
      }
    }
  };

  const choosePerson = (part: DescribePartDto, name: string) => {
    text = text.replace(part.text, () => name);
    return find();
  };

  const makeCollage = ({ assets, title }: DescribeResponseDto) => {
    rememberPhotos(assets);
    return goto(CreateRoute.collage({ ids: assets.map(({ id }) => id), title, count: START_COUNT }));
  };

  const makeFilm = ({ assets, title }: DescribeResponseDto) => {
    rememberPhotos(assets);
    return goto(CreateRoute.film({ ids: assets.map(({ id }) => id), title }));
  };

  onMount(() => {
    void find();
  });
</script>

<section class="rounded-3xl bg-subtle p-5" aria-labelledby="describe-title">
  <h2 id="describe-title" class="text-lg font-medium">{$t('create_describe')}</h2>
  <p class="mb-3 text-sm text-gray-600 dark:text-gray-300">{$t('create_describe_hint')}</p>
  <form
    class="flex flex-col gap-2 sm:flex-row"
    onsubmit={(event) => {
      event.preventDefault();
      void find();
    }}
  >
    <Input
      bind:value={text}
      maxlength={300}
      placeholder={$t('create_describe_example')}
      aria-label={$t('create_describe')}
      class="grow"
    />
    <Button type="submit" shape="round" loading={isLoading} disabled={!text.trim()} class="shrink-0">
      {$t('create_describe_find')}
    </Button>
  </form>

  <div aria-live="polite">
    {#if result}
      <ul class="mt-4 flex flex-wrap gap-2" data-testid="describe-parts">
        {#each result.parts as part, index (index)}
          <li
            class="flex items-center gap-1.5 rounded-full bg-white px-3 py-1 text-sm dark:bg-gray-700"
            class:opacity-60={!part.isUsed}
          >
            <Icon icon={icons[part.kind]} size="16" aria-hidden />
            {part.isUsed ? part.label : $t('create_describe_unused', { values: { text: part.label } })}
          </li>
        {/each}
      </ul>

      {#each unclear as part (part.text)}
        <div class="mt-3 flex flex-wrap items-center gap-2 text-sm">
          <span>{$t('create_describe_which', { values: { name: part.text } })}</span>
          {#each new Set(part.options) as name (name)}
            <Button size="tiny" shape="round" variant="outline" onclick={() => choosePerson(part, name)}>{name}</Button>
          {/each}
        </div>
      {/each}

      {#if result.assets.length > 0}
        <div class="mt-4 grid grid-cols-6 gap-1 sm:grid-cols-8 lg:grid-cols-12" data-testid="describe-photos">
          {#each result.assets as asset (asset.id)}
            <img
              src={getAssetMediaUrl({ id: asset.id, cacheKey: asset.thumbhash })}
              alt=""
              loading="lazy"
              class="aspect-square w-full rounded-md object-cover"
            />
          {/each}
        </div>
      {/if}

      {#if result.assets.length >= MIN_PHOTOS}
        <div class="mt-4 flex flex-wrap gap-2">
          <Button shape="round" leadingIcon={mdiViewDashboardOutline} onclick={() => result && makeCollage(result)}>
            {$t('create_collage')}
          </Button>
          {#if result.assets.length >= MIN_FILM_PHOTOS}
            <Button
              shape="round"
              variant="outline"
              leadingIcon={mdiMovieOpenOutline}
              onclick={() => result && makeFilm(result)}
            >
              {$t('create_film')}
            </Button>
          {/if}
        </div>
      {:else}
        <p class="mt-4 text-sm">
          {result.assets.length === 0 ? $t('create_describe_nothing') : $t('create_describe_only_one')}
        </p>
      {/if}
    {/if}
  </div>
</section>
