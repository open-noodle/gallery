<script lang="ts">
  import { arc, fitMap, landPath, placeLabels } from '#lib/gallery/recap/recap.ts';
  import type { RecapPlaceDto } from '@immich/sdk';

  type Props = { places: RecapPlaceDto[]; home: RecapPlaceDto | null };
  const { places, home }: Props = $props();

  const LABELS = 5;

  let width = $state(0);
  let height = $state(0);

  // 48 KB, wanted by this page only
  let land = $state.raw<number[][]>();
  void import('./land.json').then((module) => (land = module.default));

  const isHome = (place: RecapPlaceDto) => home?.city === place.city && home?.country === place.country;
  const map = $derived(fitMap(home ? [home, ...places] : places, width || 1, height || 1));
  const away = $derived(
    places
      .filter((place) => !isHome(place))
      .map((place) => ({ place, at: map.toBox(place.latitude, place.longitude) })),
  );
  const start = $derived(home && map.toBox(home.latitude, home.longitude));
  const named = $derived(away.slice(0, LABELS).filter(({ place }) => place.city));
  const labels = $derived(
    placeLabels(
      named.map(({ place, at }) => ({ name: place.city!, at })),
      start,
      width,
    ),
  );
</script>

<div class="size-full" bind:clientWidth={width} bind:clientHeight={height}>
  <!-- the coast goes on under the text below the map -->
  <svg {width} {height} class="overflow-visible" aria-hidden="true">
    {#if land}
      <path d={landPath(land, map)} fill="#2b5876" />
    {/if}
    {#each away as { place, at }, index (`${place.country}/${place.city}`)}
      {#if start}
        <path class="way" pathLength="1" d={arc(start, at)} style:animation-delay="{0.3 + index * 0.12}s" />
      {/if}
      <circle cx={at.x} cy={at.y} r="4.5" fill="#f6c945" />
    {/each}
    {#each named as { place, at }, index (`${place.country}/${place.city}`)}
      {const side = $derived(labels[index])}
      {#if side}
        {const isLeft = $derived(side === 'left')}
        <text x={at.x + (isLeft ? -9 : 9)} y={at.y + 4} text-anchor={isLeft ? 'end' : 'start'} class="label">
          {place.city}
        </text>
      {/if}
    {/each}
    {#if start}
      <circle cx={start.x} cy={start.y} r="6" fill="#fff" />
    {/if}
  </svg>
</div>

<style>
  .way {
    fill: none;
    stroke: #f6c945;
    stroke-width: 2;
    stroke-linecap: round;
    stroke-dasharray: 1;
    animation: way 0.9s ease-out both;
  }
  .label {
    fill: #fff;
    font-size: 13px;
    font-weight: 700;
    paint-order: stroke;
    stroke: #12324a;
    stroke-width: 3px;
  }
  @keyframes way {
    from {
      stroke-dashoffset: 1;
    }
    to {
      stroke-dashoffset: 0;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .way {
      animation: none;
    }
  }
</style>
