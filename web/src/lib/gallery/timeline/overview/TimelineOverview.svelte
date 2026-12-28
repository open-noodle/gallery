<script lang="ts">
  import { duration, prefersReducedMotion, spring, springEasing } from '#lib/gallery/motion/tokens.ts';
  import type { ActivatableTimelineBucket } from '#lib/utils/timeline-zoom-navigation.ts';
  import { themeManager } from '@immich/ui';
  import { tick, untrack } from 'svelte';
  import { t } from 'svelte-i18n';
  import MonthCard from './MonthCard.svelte';
  import YearCard from './YearCard.svelte';
  import { HEADING_HEIGHT, type Box, type OverviewGrouping, type OverviewLayout } from './overview-layout';
  import type { OverviewPeriod } from './overview-period';
  import { overviewSize } from './overview-size.svelte';
  import { colorBehind, scrollParentOf } from './surroundings';

  interface Props {
    grouping: OverviewGrouping;
    periods: readonly OverviewPeriod[];
    layout: OverviewLayout;
    /** The width the layout was made for. */
    width: number;
    /** Where the overview starts, in the coordinates of its container. */
    top?: number;
    /** The part on screen, in the coordinates of the layout. Without it the overview keeps track of that itself. */
    window?: { top: number; bottom: number };
    /** For a container that keeps track of its own scrolling. */
    onScrollBy?: (delta: number) => void;
    disabled?: boolean;
    onActivate?: (bucket: ActivatableTimelineBucket) => void;
    onVisible?: (periods: OverviewPeriod[]) => void;
  }

  let {
    grouping,
    periods,
    layout,
    width,
    top = 0,
    window: givenWindow,
    onScrollBy,
    disabled = false,
    onActivate,
    onVisible,
  }: Props = $props();

  const OVERSCAN_PX = 900;
  /** Pinch distance that adds or removes a card per row. */
  const PINCH_STEP = 1.25;

  /** Dragging along the rail passes hundreds of cards. */
  const ASK_EVERY_MS = 150;

  /** The bar fixed over the pages that scroll as a whole. */
  const PAGE_BAR_HEIGHT = 72;

  let root: HTMLElement | undefined = $state();
  const scroller = $derived(root && scrollParentOf(root));
  const pinnedAt = $derived(scroller ? 0 : PAGE_BAR_HEIGHT);
  const background = $derived.by(() => {
    void themeManager.value;
    return root && colorBehind(root);
  });

  /** How far a scroll may go before the cards are looked at again. Well inside the overscan. */
  const SCROLL_STEP_PX = 200;

  let ownWindow = $state.raw({ top: 0, bottom: innerHeight });
  const visibleWindow = $derived(givenWindow ?? ownWindow);

  const measureWindow = () => {
    if (!root || givenWindow) {
      return;
    }
    const top = -root.getBoundingClientRect().top;
    const bottom = top + innerHeight;
    if (Math.abs(top - ownWindow.top) > SCROLL_STEP_PX || Math.abs(bottom - ownWindow.bottom) > SCROLL_STEP_PX) {
      ownWindow = { top, bottom };
    }
  };

  $effect(() => {
    // Whatever moves the overview: its size, and what is above it with new results.
    void layout;
    untrack(measureWindow);
  });

  const isDrawn = (place: Pick<Box, 'top' | 'height'>) =>
    place.top + place.height >= visibleWindow.top - OVERSCAN_PX && place.top <= visibleWindow.bottom + OVERSCAN_PX;
  const drawn = $derived(
    periods
      .map((period, index) => ({ period, place: layout.places[index] }))
      .filter(({ place }) => place && isDrawn(place)),
  );

  // Without a window of its own, the page around looks for the card to scroll to: every place is there, the card in it
  // only near the screen.
  const shells = $derived(
    givenWindow
      ? drawn
      : periods.map((period, index) => ({ period, place: layout.places[index] })).filter(({ place }) => place),
  );

  $effect(() => {
    overviewSize.width = width;
  });

  let askedAt = -Infinity;
  $effect(() => {
    const visible = drawn.map(({ period }) => period);
    // Also when a size with more photos per card is chosen.
    void layout.columns;
    if (visible.length === 0) {
      return;
    }
    const ask = () => {
      askedAt = performance.now();
      untrack(() => onVisible?.(visible));
    };
    const wait = askedAt + ASK_EVERY_MS - performance.now();
    if (wait <= 0) {
      ask();
      return;
    }
    const timeout = setTimeout(ask, wait);
    return () => clearTimeout(timeout);
  });

  const activate = (bucket: ActivatableTimelineBucket) => {
    if (!disabled) {
      onActivate?.(bucket);
    }
  };

  // --- a new size or width: the card at the top stays where it is, the others glide to their new places ---

  const scrollerTop = () => scroller?.getBoundingClientRect().top ?? 0;
  /** How far the top of the viewport is into the overview. */
  const viewTop = () => (root ? scrollerTop() - root.getBoundingClientRect().top : 0);

  const glide = (before: OverviewLayout, from: number) => {
    const to = viewTop();
    for (const element of root?.querySelectorAll<HTMLElement>('[data-period-index]') ?? []) {
      const index = Number(element.dataset.periodIndex);
      const [old, place] = [before.places[index], layout.places[index]];
      element.animate(
        [
          {
            transformOrigin: '0 0',
            transform: `translate(${old.left - place.left}px, ${old.top - from - (place.top - to)}px) scale(${old.width / place.width}, ${old.height / place.height})`,
          },
          { transformOrigin: '0 0', transform: 'none' },
        ],
        { duration: duration.slow, easing: springEasing(spring.gentle) },
      );
    }
  };

  let followedId: string | undefined;

  const settle = async (before: OverviewLayout) => {
    const from = viewTop();
    const covered = pinnedAt + (before.headings.length > 0 ? HEADING_HEIGHT : 0);
    let index = before.places.findIndex((place) => place.top + place.height > from + covered + 20);
    // One size change after another follows the same card, as long as its row is still the top one.
    const followed = periods.findIndex(({ viewId }) => viewId === followedId);
    if (followed !== -1 && before.places[followed]?.top === before.places[index]?.top) {
      index = followed;
    }
    followedId = periods[index]?.viewId;
    await tick();
    if (index !== -1 && from > 4) {
      const offset = Math.max(covered, before.places[index].top - from);
      const delta = layout.places[index].top - offset - viewTop();
      if (onScrollBy) {
        onScrollBy(delta);
      } else {
        (scroller ?? document.scrollingElement)?.scrollBy({ top: delta });
      }
      measureWindow();
      await tick();
    }
    if (before.columns !== layout.columns && !prefersReducedMotion()) {
      glide(before, from);
    }
  };

  let settled: { layout: OverviewLayout; periods: readonly OverviewPeriod[] } | undefined;
  // Before the DOM updates, while the old places can still be measured.
  $effect.pre(() => {
    const next = { layout, periods };
    untrack(() => {
      const before = settled;
      settled = next;
      if (
        root &&
        before &&
        before.layout !== next.layout &&
        before.periods === next.periods &&
        before.layout.places.length === next.layout.places.length &&
        before.layout.places[0]?.width > 0 &&
        before.layout.places[0].width !== next.layout.places[0].width
      ) {
        void settle(before.layout);
      }
    });
  });

  // --- pinch, and Ctrl + wheel, which is also what a trackpad pinch sends ---

  const resizeByPinch = (element: HTMLElement) => {
    let scale = 1;
    let distance = 0;
    let rest: ReturnType<typeof setTimeout> | undefined;

    const pinch = (factor: number) => {
      scale *= factor;
      if (scale > PINCH_STEP || scale < 1 / PINCH_STEP) {
        overviewSize.set(grouping, layout.columns + (scale > 1 ? -1 : 1));
        scale = 1;
      }
    };
    const onWheel = (event: WheelEvent) => {
      if (!event.ctrlKey) {
        return;
      }
      event.preventDefault();
      pinch(Math.exp(-event.deltaY * 0.01));
      clearTimeout(rest);
      rest = setTimeout(() => (scale = 1), 180);
    };
    // Touch events exist wherever there is a touchscreen, which is all they are needed for.
    /* eslint-disable tscompat/tscompat */
    const onTouch = (event: TouchEvent) => {
      if (event.touches.length !== 2) {
        distance = 0;
        scale = 1;
        return;
      }
      event.preventDefault();
      const [a, b] = event.touches;
      const next = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY);
      if (distance > 0) {
        pinch(next / distance);
      }
      distance = next;
    };
    /* eslint-enable tscompat/tscompat */

    // Safari on a Mac reports a trackpad pinch in its own way, and has no touch events that would count it twice.
    let gestureScale = 1;
    const onGesture = (event: Event) => {
      if ('ontouchstart' in globalThis || !('scale' in event) || typeof event.scale !== 'number') {
        return;
      }
      event.preventDefault();
      if (event.type === 'gesturestart') {
        scale = 1;
      } else {
        pinch(event.scale / gestureScale);
      }
      gestureScale = event.scale;
    };

    element.addEventListener('wheel', onWheel, { passive: false });
    element.addEventListener('touchstart', onTouch, { passive: false });
    element.addEventListener('touchmove', onTouch, { passive: false });
    element.addEventListener('touchend', onTouch);
    element.addEventListener('gesturestart', onGesture);
    element.addEventListener('gesturechange', onGesture);
    return () => {
      clearTimeout(rest);
      element.removeEventListener('wheel', onWheel);
      element.removeEventListener('touchstart', onTouch);
      element.removeEventListener('touchmove', onTouch);
      element.removeEventListener('touchend', onTouch);
      element.removeEventListener('gesturestart', onGesture);
      element.removeEventListener('gesturechange', onGesture);
    };
  };
</script>

<svelte:window onresize={measureWindow} />
<!-- Scrolling does not bubble, and the overview may scroll with the page or in a container. -->
<svelte:document onscrollcapture={measureWindow} />

<!-- Placed by `top`, not by a transform: the pinned years would be off by it. -->
<div
  bind:this={root}
  {@attach resizeByPinch}
  class="absolute inset-x-0 isolate"
  style:top="{top}px"
  style:height="{layout.height}px"
  data-testid="timeline-representative-buckets"
  data-grouping={grouping}
  data-columns={layout.columns}
>
  {#each layout.headings as { year, count, top: headingTop, height } (year)}
    {#if isDrawn({ top: headingTop, height })}
      <!-- As long as its months, so that it stays pinned until the next year arrives. -->
      <div class="pointer-events-none absolute inset-x-0 z-5" style:top="{headingTop}px" style:height="{height}px">
        <div
          class="sticky flex items-baseline gap-3 px-4 pt-2 whitespace-nowrap"
          style:top="{pinnedAt}px"
          style:height="{HEADING_HEIGHT - 8}px"
          style:background
          data-testid="overview-heading"
        >
          <h2 class="text-[38px]/[1.15] font-bold tracking-tight">{year}</h2>
          <span class="text-gray-500 dark:text-gray-400">
            {$t('timeline_overview_photo_count', { values: { count } })}
          </span>
        </div>
      </div>
    {/if}
  {/each}

  {#each shells as { period, place } (period.viewId)}
    <div
      class="absolute"
      style:inset-inline-start="{place.left}px"
      style:top="{place.top}px"
      style:width="{place.width}px"
      style:height="{place.height}px"
      style:scroll-margin-top="{pinnedAt + HEADING_HEIGHT}px"
      data-testid={`timeline-bucket-shell-${period.timeBucket}`}
      data-period-index={periods.indexOf(period)}
      data-period-year={period.date.year}
      data-period-month={period.date.month ?? null}
    >
      {#if !isDrawn(place)}
        <!-- Off screen. -->
      {:else if grouping === 'year'}
        <YearCard
          {period}
          width={place.width}
          {disabled}
          onOpen={(month) => activate({ grouping: 'year', date: { year: period.date.year, month } })}
        />
      {:else}
        <MonthCard
          {period}
          width={place.width}
          height={place.height}
          row={layout.rows}
          {disabled}
          onOpen={(photo) => activate({ grouping: 'month', date: period.date, assetId: photo?.id })}
        />
      {/if}
    </div>
  {/each}
</div>
