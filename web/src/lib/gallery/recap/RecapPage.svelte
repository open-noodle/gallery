<script lang="ts">
  import RecapMap from '#lib/gallery/recap/RecapMap.svelte';
  import {
    busiestIndex,
    changeFromBefore,
    formatDay,
    formatDistance,
    formatHour,
    formatHours,
    formatMonth,
    formatPercent,
    placeName,
    recapPhotoUrl,
    spreadPhotos,
    yearDots,
    type RecapPageName,
  } from '#lib/gallery/recap/recap.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { createUrl } from '#lib/utils.ts';
  import {
    AssetMediaSize,
    getPeopleThumbnailPath,
    type RecapAssetDto,
    type RecapPersonDto,
    type RecapPlaceDto,
    type RecapResponseDto,
  } from '@immich/sdk';
  import { t } from 'svelte-i18n';

  type Props = { recap: RecapResponseDto; page: RecapPageName };
  const { recap, page }: Props = $props();

  const isYear = $derived(recap.year !== null);
  const number = (value: number) => value.toLocaleString($locale);
  const day = (value: string) => formatDay(value, $locale, !isYear);
  const period = (value: number, style: 'long' | 'short' | 'narrow' = 'long') =>
    isYear ? formatMonth(value, $locale, style) : String(value);
  const join = (...parts: (string | null | undefined | false)[]) => parts.filter(Boolean).join(' · ');
  const photos = (count: number) => $t('memory_assets_count', { values: { count } });
  const face = (person: RecapPersonDto) => createUrl(getPeopleThumbnailPath(person.id));

  const change = $derived(changeFromBefore(recap));
  const counts = $derived(recap.periods.map(({ count }) => count));
  const busiest = $derived(busiestIndex(counts));
  const peakHour = $derived(busiestIndex(recap.hours));
  const title = $derived(isYear ? $t('recap_cover_year', { values: { year: recap.year } }) : $t('recap_all_time'));
  const labelEvery = $derived(isYear ? 1 : Math.ceil(recap.periods.length / 6));

  const personPage = $derived(
    {
      people: { title: $t('recap_people'), people: recap.people, note: '' },
      pets: { title: $t('recap_pets'), people: recap.pets, note: '' },
      new_people: {
        title: $t('recap_new_people'),
        people: recap.newPeople,
        note: $t('recap_new_people_count', { values: { count: recap.newPeopleCount } }),
      },
    }[page as string],
  );
  const placePage = $derived(
    {
      new_places: {
        title: $t('recap_new_places'),
        places: recap.newPlaces,
        note: $t('recap_new_places_count', { values: { count: recap.newPlaceCount } }),
      },
      returned_places: { title: $t('recap_returned_places'), places: recap.returnedPlaces, note: '' },
    }[page as string],
  );
  const records = $derived(
    [
      recap.busiestDay && {
        value: photos(recap.busiestDay.count),
        label: $t('recap_record_day', { values: { date: day(recap.busiestDay.date) } }),
      },
      recap.longestStreak && {
        value: $t('recap_day_count', { values: { count: recap.longestStreak.days } }),
        label: $t('recap_record_streak'),
      },
      recap.longestBreak && {
        value: $t('recap_day_count', { values: { count: recap.longestBreak.days } }),
        label: $t('recap_record_break'),
      },
      recap.videoSeconds > 0 && {
        value: formatHours(recap.videoSeconds, $locale),
        label: $t('recap_record_video'),
      },
    ].filter((record) => !!record),
  );
</script>

{#snippet photoPage(asset: RecapAssetDto, heading: string, big: string, small: string)}
  <img class="zoom absolute inset-0 size-full object-cover" src={recapPhotoUrl(asset)} alt="" />
  <div class="absolute inset-0 bg-linear-to-b from-black/50 via-transparent to-black/75"></div>
  <h2 class="heading relative">{heading}</h2>
  <div class="rise relative mt-auto">
    <p class="big">{big}</p>
    <p class="mt-3 font-semibold">{small}</p>
  </div>
{/snippet}

{#snippet round(src: string, name: string, value: string, index: number)}
  <li class="rise flex items-center gap-3" style:animation-delay="{index * 0.09}s">
    <img class="size-14 shrink-0 rounded-full object-cover" {src} alt="" />
    <span class="min-w-0 flex-1 truncate text-xl font-bold">{name}</span>
    <span class="shrink-0 text-sm font-semibold">{value}</span>
  </li>
{/snippet}

{#snippet place(item: RecapPlaceDto, index: number)}
  {const value = $derived(
    page === 'new_places'
      ? formatMonth(Number(item.firstDate.slice(5, 7)), $locale)
      : $t('recap_years', { values: { count: item.years.length } }),
  )}
  {#if item.asset}
    {@render round(recapPhotoUrl(item.asset, AssetMediaSize.Thumbnail), item.city ?? '', value, index)}
  {/if}
{/snippet}

<section class="page" data-page={page} data-testid="recap-page-{page}" aria-label={title}>
  {#if page === 'cover'}
    {#each spreadPhotos(recap, 4) as asset, index (asset.id)}
      <img
        class="drop cover-photo"
        data-at={index}
        src={recapPhotoUrl(asset)}
        alt=""
        style:animation-delay="{index * 0.14}s"
      />
    {/each}
    <h2 class="big relative mt-auto text-6xl">{title}</h2>
    {#if !isYear && recap.firstAsset}
      <p class="mt-3 font-semibold">{$t('recap_since', { values: { date: day(recap.firstAsset.date) } })}</p>
    {/if}
  {:else if page === 'count'}
    <p class="text-7xl font-extrabold tracking-tighter">{number(recap.count)}</p>
    <div class="mt-1 text-xl/snug font-bold">
      <p>{$t('recap_count', { values: { count: recap.count } })}</p>
      <p>{$t('recap_busiest_period', { values: { period: period(recap.periods[busiest].period) } })}</p>
      {#if change !== undefined}
        <p>
          {$t(change > 0 ? 'recap_more_than_before' : 'recap_less_than_before', {
            values: { percent: formatPercent(Math.abs(change), $locale) },
          })}
        </p>
      {/if}
    </div>
    <div class="mt-auto mb-16 flex h-2/5 items-end gap-1" aria-hidden="true">
      {#each recap.periods as item, index (item.period)}
        <div class="flex h-full min-w-0 flex-1 flex-col justify-end text-center text-xs font-bold">
          <div
            class="grow-up rounded-t-md {index === busiest ? 'bg-[#eb5440]' : 'bg-current'}"
            style:height="{(item.count / Math.max(...counts)) * 88}%"
            style:animation-delay="{index * 0.04}s"
          ></div>
          <span class="mt-1 h-4 whitespace-nowrap">
            {index % labelEvery === 0
              ? isYear
                ? period(item.period, 'narrow')
                : `’${String(item.period).slice(2)}`
              : ''}
          </span>
        </div>
      {/each}
    </div>
  {:else if page === 'first' && recap.firstAsset}
    {@render photoPage(recap.firstAsset, $t('recap_first'), day(recap.firstAsset.date), '')}
  {:else if page === 'days' && recap.year !== null}
    <h2 class="heading">
      {$t('recap_days', { values: { count: recap.dayCount } })}
      {#if recap.longestStreak && recap.longestStreak.days > 1}
        <br />{$t('recap_streak', { values: { count: recap.longestStreak.days } })}
      {/if}
    </h2>
    <div class="mt-8 grid grid-cols-19 gap-1.5" aria-hidden="true">
      {#each yearDots(recap.year, recap.days) as isTaken, index (index)}
        <i class="aspect-square rounded-full {isTaken ? 'bg-current' : 'bg-black/10'}"></i>
      {/each}
    </div>
    <p class="mt-auto text-sm font-semibold">{$t('recap_days_hint')}</p>
  {:else if page === 'busiest_day' && recap.busiestDay?.asset}
    {@render photoPage(
      recap.busiestDay.asset,
      $t('recap_busiest_day'),
      day(recap.busiestDay.date),
      join(photos(recap.busiestDay.count), recap.busiestDay.city),
    )}
  {:else if page === 'map'}
    <div class="absolute inset-0 bottom-40"><RecapMap places={recap.places} home={recap.home} /></div>
    <div class="relative mt-auto">
      <p class="big">
        {recap.countries.length > 1
          ? $t('recap_countries', { values: { count: recap.countries.length } })
          : $t('recap_cities', { values: { count: recap.cityCount } })}
      </p>
      <p class="mt-3 font-semibold">
        {join(
          recap.countries.length > 1 && $t('recap_cities', { values: { count: recap.cityCount } }),
          recap.tripCount > 0 && $t('recap_trips', { values: { count: recap.tripCount } }),
          recap.distanceKm > 0 &&
            $t('recap_distance', { values: { distance: formatDistance(recap.distanceKm, $locale) } }),
        )}
      </p>
    </div>
  {:else if page === 'furthest' && recap.furthest?.asset}
    {@render photoPage(
      recap.furthest.asset,
      $t('recap_furthest'),
      placeName(recap.furthest),
      join(
        photos(recap.furthest.count),
        recap.furthest.distanceKm !== null &&
          $t('recap_from_home', { values: { distance: formatDistance(recap.furthest.distanceKm, $locale) } }),
      ),
    )}
  {:else if placePage}
    <h2 class="heading">{placePage.title}</h2>
    <ul class="mt-8 flex flex-col gap-4">
      {#each placePage.places as item, index (`${item.country}/${item.city}`)}
        {@render place(item, index)}
      {/each}
    </ul>
    <p class="mt-auto text-sm font-semibold">{placePage.note}</p>
  {:else if personPage}
    {const [top] = $derived(personPage.people)}
    <h2 class="heading">{personPage.title}</h2>
    {#if personPage.people.length === 1 || (isYear && page === 'people')}
      <img class="drop mx-auto mt-10 aspect-square w-3/4 rounded-full object-cover" src={face(top)} alt="" />
      <div class="rise mt-auto text-center">
        <p class="big">{top.name}</p>
        <p class="mt-3 font-semibold">
          {join(photos(top.count), $t('recap_day_count', { values: { count: top.days } }))}
        </p>
      </div>
    {:else}
      <ul class="mt-8 flex flex-col gap-4">
        {#each personPage.people.slice(0, 6) as person, index (person.id)}
          {@render round(
            face(person),
            person.name,
            page === 'new_people' ? formatMonth(Number(person.firstDate.slice(5, 7)), $locale) : photos(person.count),
            index,
          )}
        {/each}
      </ul>
      <p class="mt-auto text-sm font-semibold">{personPage.note}</p>
    {/if}
  {:else if page === 'pair' && recap.pair?.asset}
    {@render photoPage(
      recap.pair.asset,
      $t('recap_pair'),
      $t('memory_people_together_title', {
        values: { nameA: recap.pair.people[0].name, nameB: recap.pair.people[1].name },
      }),
      $t('recap_together', { values: { count: recap.pair.count } }),
    )}
  {:else if page === 'group' && recap.biggestGroup}
    {@render photoPage(
      recap.biggestGroup.asset,
      $t('recap_group'),
      $t('recap_people_count', { values: { count: recap.biggestGroup.people } }),
      day(recap.biggestGroup.asset.date),
    )}
  {:else if page === 'hours'}
    <h2 class="heading">{$t('recap_hours')}</h2>
    <svg viewBox="-110 -110 220 220" class="my-auto w-full" aria-hidden="true">
      {#each recap.hours as count, hour (hour)}
        {const size = $derived(6 + (count / Math.max(...recap.hours)) * 50)}
        <line
          x1="0"
          x2="0"
          y1="-46"
          y2={-46 - size}
          stroke={hour === peakHour ? '#f6c945' : '#d8d3ee'}
          stroke-width="8"
          stroke-linecap="round"
          transform="rotate({hour * 15})"
        />
      {/each}
      <text class="fill-white text-xl font-extrabold" text-anchor="middle" dominant-baseline="central">
        {formatHour(peakHour, $locale)}
      </text>
    </svg>
    <p class="font-semibold">{$t('recap_hours_hint', { values: { time: formatHour(peakHour, $locale) } })}</p>
  {:else if page === 'records'}
    <h2 class="big">{$t('recap_records')}</h2>
    <ul class="mt-10 flex flex-col gap-7">
      {#each records as { value, label }, index (label)}
        <li class="rise" style:animation-delay="{index * 0.12}s">
          <p class="text-4xl font-extrabold tracking-tight">{value}</p>
          <p class="mt-1 font-semibold">{label}</p>
        </li>
      {/each}
    </ul>
  {:else if page === 'cameras'}
    <h2 class="heading">{$t('recap_cameras')}</h2>
    <ul class="mt-10 flex flex-col gap-6">
      {#each recap.cameras as { name, count }, index (name)}
        <li>
          <div class="mb-2 flex justify-between gap-3 text-lg font-bold">
            <span class="min-w-0 truncate">{name}</span><span>{number(count)}</span>
          </div>
          <div
            class="grow-right h-4 min-w-4 rounded-full {index === 0 ? 'bg-[#eb5440]' : 'bg-current'}"
            style:width="{(count / recap.cameras[0].count) * 100}%"
          ></div>
        </li>
      {/each}
    </ul>
  {:else if page === 'milestones'}
    <h2 class="big">{$t('recap_milestones')}</h2>
    <ul class="mt-8 flex min-h-0 flex-1 flex-col gap-3">
      {#each recap.milestones.slice(-5) as milestone, index (milestone.number)}
        <li class="rise relative min-h-0 flex-1 overflow-hidden rounded-2xl" style:animation-delay="{index * 0.12}s">
          <img class="absolute size-full object-cover" src={recapPhotoUrl(milestone.asset)} alt="" />
          <div class="absolute inset-0 bg-linear-to-r from-black/70 to-transparent"></div>
          <div class="relative flex h-full flex-col justify-end p-4">
            <p class="text-3xl font-extrabold tracking-tight">
              {$t('recap_milestone', { values: { number: number(milestone.number) } })}
            </p>
            <p class="text-sm font-semibold">{day(milestone.asset.date)}</p>
          </div>
        </li>
      {/each}
    </ul>
  {:else if page === 'ends' && recap.firstAsset && recap.lastAsset}
    <h2 class="heading">{$t('recap_ends')}</h2>
    <div class="mt-8 flex min-h-0 flex-1 flex-col gap-3">
      {#each [recap.firstAsset, recap.lastAsset] as asset, index (index)}
        <figure class="rise relative min-h-0 flex-1 overflow-hidden rounded-2xl" style:animation-delay="{index * 0.2}s">
          <img class="absolute size-full object-cover" src={recapPhotoUrl(asset)} alt="" />
          <figcaption class="absolute inset-x-0 bottom-0 bg-linear-to-t from-black/70 to-transparent p-4 font-bold">
            {day(asset.date)}
          </figcaption>
        </figure>
      {/each}
    </div>
  {:else if page === 'periods'}
    <h2 class="heading">{$t(isYear ? 'recap_periods_year' : 'recap_periods_all_time')}</h2>
    <div
      class="mt-6 grid min-h-0 flex-1 auto-rows-fr gap-2 {recap.periods.length > 12 ? 'grid-cols-4' : 'grid-cols-3'}"
    >
      {#each recap.periods.slice(-28) as item, index (item.period)}
        <div
          class="rise relative min-h-0 overflow-hidden rounded-xl bg-white/10"
          style:animation-delay="{index * 0.04}s"
        >
          {#if item.asset}
            <img
              class="absolute size-full object-cover"
              src={recapPhotoUrl(item.asset, AssetMediaSize.Thumbnail)}
              alt=""
            />
          {/if}
          <span class="absolute inset-x-0 bottom-0 bg-linear-to-t from-black/70 to-transparent p-1.5 text-xs font-bold">
            {period(item.period, 'short')}
          </span>
        </div>
      {/each}
    </div>
  {:else if page === 'colors'}
    <h2 class="big">{$t('recap_colors')}</h2>
    <div class="absolute inset-0 top-1/3 flex items-end" aria-hidden="true">
      {#each recap.colors as color, index (index)}
        <div
          class="grow-up flex-1"
          style:background={color}
          style:height="{58 + ((index * 29) % 42)}%"
          style:animation-delay="{index * 0.06}s"
        ></div>
      {/each}
    </div>
  {:else if page === 'poster'}
    {const tiles = $derived(spreadPhotos(recap, 6))}
    <div class="drop m-auto w-full rotate-2 rounded-2xl bg-white p-3 text-neutral-900 shadow-2xl">
      <div class="grid aspect-square grid-cols-3 grid-rows-3 gap-2">
        {#each tiles as asset, index (asset.id)}
          <img
            class="size-full min-h-0 rounded-lg object-cover {index === 0 ? 'col-span-2 row-span-2' : ''}"
            src={recapPhotoUrl(asset, AssetMediaSize.Preview)}
            alt=""
          />
        {/each}
      </div>
      <div class="flex items-end justify-between gap-3 px-1 pt-6 pb-1">
        <p class="text-3xl leading-none font-extrabold tracking-tight">{recap.year ?? $t('recap_all_time')}</p>
        <p class="text-end text-sm font-bold">
          {photos(recap.count)}
          {#if recap.countries.length > 0}
            <br />{$t('recap_countries', { values: { count: recap.countries.length } })}
          {/if}
        </p>
      </div>
    </div>
  {/if}
</section>

<style>
  .page {
    position: absolute;
    inset: 0;
    display: flex;
    flex-direction: column;
    padding: 6rem 1.5rem 5.5rem;
    overflow: hidden;
    color: #fff;
    background: #111214;
  }
  [data-page='cover'],
  [data-page='poster'],
  [data-page='records'] {
    background: #eb5440;
  }
  [data-page='count'] {
    background: #f6c945;
    color: #1d1a10;
  }
  [data-page='days'],
  [data-page='cameras'] {
    background: #f3eee3;
    color: #1d1a16;
  }
  [data-page='map'] {
    background: #12324a;
  }
  [data-page='new_places'],
  [data-page='returned_places'] {
    background: #2f7f69;
  }
  [data-page='people'],
  [data-page='pets'] {
    background: #274b92;
  }
  [data-page='new_people'] {
    background: #8a3f6d;
  }
  [data-page='hours'] {
    background: #3d2a66;
  }
  .heading {
    font-size: 1.25rem;
    line-height: 1.3;
    font-weight: 700;
  }
  .big {
    font-size: 3rem;
    line-height: 1;
    font-weight: 800;
    letter-spacing: -0.03em;
    overflow-wrap: anywhere;
  }
  .cover-photo {
    position: absolute;
    width: 56%;
    aspect-ratio: 1;
    object-fit: cover;
    border-radius: 1rem;
    box-shadow: 0 6px 18px #0005;
  }
  .cover-photo[data-at='0'] {
    top: 9%;
    left: -6%;
    rotate: -6deg;
  }
  .cover-photo[data-at='1'] {
    top: 14%;
    right: -6%;
    rotate: 5deg;
  }
  .cover-photo[data-at='2'] {
    top: 33%;
    left: 4%;
    rotate: 4deg;
  }
  .cover-photo[data-at='3'] {
    top: 42%;
    right: -4%;
    rotate: -4deg;
  }
  .zoom {
    animation: zoom 6s linear both;
  }
  .rise {
    animation: rise 0.6s cubic-bezier(0.2, 0.8, 0.2, 1) backwards;
  }
  .drop {
    animation: drop 0.6s cubic-bezier(0.2, 1.3, 0.4, 1) backwards;
  }
  .grow-up {
    transform-origin: bottom;
    animation: grow-up 0.8s cubic-bezier(0.2, 0.8, 0.2, 1) backwards;
  }
  .grow-right {
    transform-origin: left;
    animation: grow-right 0.8s cubic-bezier(0.2, 0.8, 0.2, 1) backwards;
  }
  @keyframes zoom {
    from {
      transform: scale(1.02);
    }
    to {
      transform: scale(1.14);
    }
  }
  @keyframes rise {
    from {
      opacity: 0;
      transform: translateY(24px);
    }
  }
  @keyframes drop {
    from {
      opacity: 0;
      transform: translateY(-40px) scale(1.1);
    }
  }
  @keyframes grow-up {
    from {
      transform: scaleY(0);
    }
  }
  @keyframes grow-right {
    from {
      transform: scaleX(0);
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .zoom,
    .rise,
    .drop,
    .grow-up,
    .grow-right {
      animation: none;
    }
  }
</style>
