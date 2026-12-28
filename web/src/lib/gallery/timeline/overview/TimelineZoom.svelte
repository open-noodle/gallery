<script lang="ts">
  import { holdView } from '#lib/gallery/motion/held-view.ts';
  import { duration, ease, prefersReducedMotion } from '#lib/gallery/motion/tokens.ts';
  import type { TimelineGrouping } from '#lib/managers/timeline-manager/types.ts';
  import { onDestroy, untrack } from 'svelte';
  import { colorBehind } from './surroundings';

  // Zooms between Years, Months and All from the point that was clicked, as `Sink` does in the native apps. A still
  // copy of the old view stays up until the new one is in place. Filter changes are TimelineHold's.

  interface Props {
    grouping: TimelineGrouping;
    /** The scrolling element, whose first child is what zooms. */
    view?: HTMLElement;
    /** The new view is loaded and scrolled to its place. */
    ready: boolean;
  }

  let { grouping, view, ready }: Props = $props();

  const DEPTH: Record<TimelineGrouping, number> = { year: 0, month: 1, day: 2 };
  const MAX_HOLD_MS = 1500;
  /** A click this recent is what asked for the change. */
  const CLICK_AGE_MS = 1000;
  const NEARER = 1.7;
  const FARTHER = 0.88;

  let copy: HTMLElement | undefined = $state.raw();
  let shown = untrack(() => grouping);
  let deeper = false;
  let heldScrollTop = 0;
  let click: { x: number; y: number; at: number } | undefined;

  const drop = () => {
    copy?.remove();
    copy = undefined;
  };
  onDestroy(drop);

  // Before the DOM updates, so the copy is of what was on screen.
  $effect.pre(() => {
    const next = grouping;
    untrack(() => {
      if (next === shown) {
        return;
      }
      deeper = DEPTH[next] > DEPTH[shown];
      shown = next;
      drop();
      if (!view?.isConnected || view.clientHeight === 0 || prefersReducedMotion()) {
        return;
      }
      heldScrollTop = view.scrollTop;
      const { offsetLeft, offsetTop, offsetWidth, offsetHeight } = view;
      copy = holdView(view);
      Object.assign(copy.style, {
        inset: 'auto',
        left: `${offsetLeft}px`,
        top: `${offsetTop}px`,
        width: `${offsetWidth}px`,
        height: `${offsetHeight}px`,
        margin: '0',
        pointerEvents: 'none',
        background: colorBehind(view),
      });
    });
  });

  const play = (held: HTMLElement) => {
    copy = undefined;
    const old = held.firstElementChild;
    const live = view?.firstElementChild;
    if (!view || !old || !live) {
      held.remove();
      return;
    }
    const { left, top, width, height } = view.getBoundingClientRect();
    const recent = click && performance.now() - click.at < CLICK_AGE_MS + MAX_HOLD_MS;
    const inside = recent && click && click.y > top && click.y < top + height && click.x > left;
    const [x, y] = inside && click ? [click.x - left, click.y - top] : [width / 2, height / 2];
    const timing = { duration: duration.slow, easing: ease.settle };
    const zoom = (element: Element, scrollTop: number, from: number, to: number) =>
      element.animate(
        [from, to].map((scale) => ({
          transformOrigin: `${x}px ${scrollTop + y}px`,
          transform: scale === 1 ? 'none' : `scale(${scale})`,
        })),
        timing,
      );
    zoom(old, heldScrollTop, 1, deeper ? NEARER : FARTHER);
    zoom(live, view.scrollTop, deeper ? FARTHER : NEARER, 1);
    const remove = () => held.remove();
    void held
      .animate({ opacity: [1, 0] }, timing)
      .finished.catch(() => {})
      .then(remove);
  };

  $effect(() => {
    const held = copy;
    if (!held || !ready) {
      return;
    }
    // The reload starts a tick after the change, so `ready` may still speak of the old view.
    let frame = requestAnimationFrame(() => {
      frame = requestAnimationFrame(() => play(held));
    });
    return () => cancelAnimationFrame(frame);
  });

  $effect(() => {
    const held = copy;
    if (!held) {
      return;
    }
    const timeout = setTimeout(() => play(held), MAX_HOLD_MS);
    return () => clearTimeout(timeout);
  });
</script>

<svelte:window
  onpointerdowncapture={({ clientX, clientY }) => (click = { x: clientX, y: clientY, at: performance.now() })}
/>
