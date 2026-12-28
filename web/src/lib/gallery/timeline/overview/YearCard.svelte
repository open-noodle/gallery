<script lang="ts">
  import { lang } from '#lib/stores/preferences.store.ts';
  import { t } from 'svelte-i18n';
  import OverviewPhotoTile from './OverviewPhotoTile.svelte';
  import { SMALL_CARD } from './overview-layout';
  import type { OverviewPeriod } from './overview-period';
  import { pickPhotos, shadeColor, vividColor } from './overview-picks';
  import { fits, monthNames } from './overview-text';

  interface Props {
    period: OverviewPeriod;
    width: number;
    disabled?: boolean;
    onOpen: (month?: number) => void;
  }

  let { period, width, disabled = false, onOpen }: Props = $props();

  const BAR_HEIGHT = 46;

  const small = $derived(width < SMALL_CARD);
  /** Beside an open filter panel on a phone. */
  const tiny = $derived(width < 140);
  const cover = $derived(period.photos && pickPhotos(period.photos, 1)[0]);
  const shade = $derived(shadeColor(cover));
  const months = $derived(period.months ?? []);
  const busiest = $derived(Math.max(1, ...months.map(({ count }) => count)));
  const countLabel = $derived($t('timeline_overview_photo_count', { values: { count: period.count } }));
  /** Both places where they fit, else the main one. */
  const details = $derived.by(() => {
    if (small) {
      return countLabel;
    }
    const both = [countLabel, ...period.places].join(' · ');
    return fits(both, '500 16px', width - 44) ? both : [countLabel, ...period.places.slice(0, 1)].join(' · ');
  });
  const initials = $derived(monthNames($lang, 'narrow'));
  const names = $derived(monthNames($lang, 'long'));

  const bars = $derived(
    initials.map((initial, index) => {
      const found = months.find(({ month }) => month === index + 1);
      return {
        initial,
        name: names[index],
        month: index + 1,
        count: found?.count ?? 0,
        // By area rather than height: a holiday does not flatten the rest of its year.
        height: found ? Math.max(4, BAR_HEIGHT * Math.sqrt(found.count / busiest)) : 4,
        color: found ? vividColor(found.photos && pickPhotos(found.photos, 1)[0]) : undefined,
      };
    }),
  );
</script>

<div
  class="overview-card absolute inset-0 isolate overflow-hidden rounded-[22px] text-white"
  style:background={shade}
  data-testid="timeline-bucket-card"
>
  {#if cover}
    <div class="overview-drift absolute inset-x-0 inset-y-[-11%]">
      <OverviewPhotoTile photo={cover} large />
    </div>
  {/if}
  <div
    class="absolute inset-0"
    style:background={`linear-gradient(transparent 25%, color-mix(in srgb, ${shade} 72%, transparent) 68%, ${shade})`}
  ></div>

  <div
    class={[
      'pointer-events-none absolute',
      tiny ? 'inset-x-2.5' : 'inset-x-[22px]',
      small ? 'bottom-3.5' : 'bottom-[86px]',
    ]}
  >
    <div
      class={[
        'truncate font-bold tracking-tight',
        tiny ? 'text-2xl' : small ? 'text-4xl' : 'text-[58px] leading-[1.1]',
      ]}
      data-testid="timeline-bucket-card-title"
    >
      {period.date.year}
    </div>
    <div
      class={['truncate font-medium text-white/85', small ? 'text-[13px]' : 'text-base']}
      data-testid="timeline-bucket-card-count"
    >
      {details}
    </div>
  </div>

  <button
    type="button"
    class="absolute inset-0 z-2 rounded-[22px] -outline-offset-4 outline-white focus-visible:outline-2 disabled:cursor-default"
    aria-label={$t('timeline_overview_card_semantics', {
      values: { period: String(period.date.year), countLabel, action: $t('timeline_overview_show_months') },
    })}
    data-testid="timeline-bucket-card-open"
    {disabled}
    onclick={() => onOpen()}
  ></button>

  {#if !small && months.length > 0}
    <div class="absolute inset-x-[22px] bottom-3.5 z-3 grid h-16 grid-cols-12" data-testid="overview-bars">
      {#each bars as { initial, name, month, count, height, color } (month)}
        {#snippet bar()}
          <span
            class={[
              'overview-bar absolute bottom-[18px] left-1/2 w-[min(100%-4px,22px)] -translate-x-1/2 rounded-[7px]',
              count > 0
                ? 'group-hover/bar:shadow-[0_0_0_2px_#fff] group-hover/bar:brightness-125 group-focus-visible/bar:shadow-[0_0_0_2px_#fff]'
                : 'bg-white/20',
            ]}
            style:height="{height}px"
            style:background={color}
          ></span>
          <span
            class={[
              'absolute inset-x-0 bottom-0 text-center text-[11px]/[14px] font-semibold',
              count > 0 ? 'text-white/85' : 'text-white/40',
            ]}
          >
            {initial}
          </span>
        {/snippet}
        {#if count > 0}
          <button
            type="button"
            class="group/bar relative outline-none disabled:cursor-default"
            aria-label={`${name} ${period.date.year}, ${$t('timeline_overview_photo_count', { values: { count } })}`}
            data-testid={`overview-bar-${month}`}
            {disabled}
            onclick={() => onOpen(month)}
          >
            {@render bar()}
            <span
              class={[
                'pointer-events-none absolute z-1 rounded-lg bg-[#111d] px-2.5 py-1 text-[13px] font-medium whitespace-nowrap opacity-0 transition-opacity duration-100 group-hover/bar:opacity-100 group-focus-visible/bar:opacity-100',
                // Kept on the card at either end.
                month <= 3 ? 'left-0' : month >= 10 ? 'right-0' : 'left-1/2 -translate-x-1/2',
              ]}
              style:bottom="{height + 26}px"
              aria-hidden="true"
            >
              {name} · {$t('timeline_overview_photo_count', { values: { count } })}
            </span>
          </button>
        {:else}
          <span class="relative" aria-hidden="true">{@render bar()}</span>
        {/if}
      {/each}
    </div>
  {/if}
</div>

<style>
  .overview-bar {
    transform-origin: bottom;
    animation: overview-bar 700ms cubic-bezier(0.25, 1.4, 0.45, 1) backwards;
  }
  @keyframes overview-bar {
    from {
      transform: scaleY(0);
    }
  }
  /* The cover drifts against the scroll, where the browser can tie an animation to it. */
  @supports (animation-timeline: view()) {
    .overview-drift {
      animation: overview-drift linear both;
      animation-timeline: view();
    }
  }
  @keyframes overview-drift {
    from {
      transform: translateY(-8%);
    }
    to {
      transform: translateY(8%);
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .overview-bar,
    .overview-drift {
      animation: none;
    }
  }
</style>
