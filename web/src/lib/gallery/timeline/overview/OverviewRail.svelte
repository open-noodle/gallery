<script lang="ts">
  import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
  import { mediaQueryManager } from '#lib/stores/media-query-manager.svelte.ts';
  import { lang } from '#lib/stores/preferences.store.ts';
  import { clamp } from 'lodash-es';
  import { t } from 'svelte-i18n';
  import { HEADING_HEIGHT, type OverviewGrouping } from './overview-layout';
  import { periodName } from './overview-text';

  interface Props {
    timelineManager: TimelineManager;
    grouping: OverviewGrouping;
    /** The room the timeline leaves for it, as for the scrubber of All. */
    scrubberWidth?: number;
  }

  let { timelineManager, grouping, scrubberWidth = $bindable() }: Props = $props();

  const WIDTH = 60;
  const PADDING = 20;
  const MIN_LABEL_DISTANCE = 22;

  let rail: HTMLElement | undefined = $state();
  let dragging = $state(false);

  const height = $derived(timelineManager.viewportHeight);
  const track = $derived(Math.max(1, height - 2 * PADDING));
  const scrollMax = $derived(timelineManager.logicalScrollMax);
  const toRail = (top: number) => PADDING + clamp(top / Math.max(1, scrollMax), 0, 1) * track;

  const position = $derived(clamp(timelineManager.visibleWindow.top / Math.max(1, scrollMax), 0, 1));
  const labels = $derived.by(() => {
    const result: { year: number; at: number }[] = [];
    let seen: number | undefined;
    for (const { date, top } of timelineManager.timelineBuckets) {
      if (date.year === seen) {
        continue;
      }
      seen = date.year;
      const at = toRail(top);
      if (at - (result.at(-1)?.at ?? -MIN_LABEL_DISTANCE) >= MIN_LABEL_DISTANCE) {
        result.push({ year: date.year, at });
      }
    }
    return result;
  });
  const current = $derived.by(() => {
    const top = timelineManager.visibleWindow.top + (grouping === 'month' ? HEADING_HEIGHT : 0);
    const buckets = timelineManager.timelineBuckets;
    const bucket = buckets.find((bucket) => bucket.top + bucket.height / 2 > top) ?? buckets.at(-1);
    return bucket ? periodName($lang, grouping, bucket.date) : '';
  });

  $effect(() => {
    scrubberWidth = WIDTH;
  });

  const scrollTo = (share: number) => timelineManager.scrollTo(clamp(share, 0, 1) * scrollMax);

  const drag = (event: PointerEvent) => {
    if (rail && dragging) {
      scrollTo((event.clientY - rail.getBoundingClientRect().top - PADDING) / track);
    }
  };

  const onkeydown = (event: KeyboardEvent) => {
    const page = height / Math.max(1, scrollMax);
    const step = new Map([
      ['ArrowUp', -0.2],
      ['ArrowDown', 0.2],
      ['PageUp', -1],
      ['PageDown', 1],
    ]).get(event.key);
    if (event.key === 'Home' || event.key === 'End') {
      event.preventDefault();
      scrollTo(event.key === 'Home' ? 0 : 1);
    } else if (step !== undefined) {
      event.preventDefault();
      scrollTo(position + step * page);
    }
  };
</script>

{#if scrollMax > 0 && !mediaQueryManager.pointerCoarse}
  <div
    bind:this={rail}
    class="group absolute inset-e-0 z-1 cursor-row-resize touch-none text-xs text-gray-500 select-none dark:text-gray-400"
    style:width="{WIDTH}px"
    style:height="{height}px"
    role="slider"
    tabindex="0"
    aria-orientation="vertical"
    aria-label={$t('timeline_scrubber')}
    aria-valuemin={0}
    aria-valuemax={100}
    aria-valuenow={Math.round(position * 100)}
    aria-valuetext={current}
    data-testid="overview-rail"
    onpointerdown={(event) => {
      rail?.setPointerCapture(event.pointerId);
      dragging = true;
      drag(event);
    }}
    onpointermove={drag}
    onpointerup={() => (dragging = false)}
    onpointercancel={() => (dragging = false)}
    {onkeydown}
  >
    {#each labels as { year, at } (year)}
      <span class="absolute inset-e-3 -translate-y-1/2" style:top="{at}px">{year}</span>
    {/each}
    <span
      class="absolute inset-e-0 h-[3px] w-2.5 -translate-y-1/2 rounded-s-full bg-primary"
      style:top="{PADDING + position * track}px"
    ></span>
    <span
      class={[
        'pointer-events-none absolute inset-e-12 -translate-y-1/2 rounded-full bg-light px-3 py-1 font-semibold whitespace-nowrap text-dark shadow-lg ring-1 ring-black/10 transition-opacity group-hover:opacity-100 group-focus-visible:opacity-100 dark:ring-white/10',
        dragging ? 'opacity-100' : 'opacity-0',
      ]}
      style:top="{PADDING + position * track}px"
      aria-hidden="true"
    >
      {current}
    </span>
  </div>
{/if}
