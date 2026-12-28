<script lang="ts">
  import { holdView } from '#lib/gallery/motion/held-view.ts';
  import { duration, ease, prefersReducedMotion } from '#lib/gallery/motion/tokens.ts';
  import type { TimelineGrouping } from '#lib/managers/timeline-manager/types.ts';
  import { onDestroy, untrack } from 'svelte';
  import { colorBehind } from './surroundings';
  import { findAnchor, look, type Sighting } from './zoom-anchor';
  import { STILL, zoomAround, zoomFrames, type Move } from './zoom-geometry';

  // One camera between Years, Months and All: the card or photo that was clicked grows into the next view, and going
  // back the view shrinks into its card. A still copy of the old view stays up, drifting slightly, until the new one
  // is in place with its photos. Filter changes are TimelineHold's.

  interface Props {
    grouping: TimelineGrouping;
    /** The scrolling element, whose first child is what zooms. */
    view?: HTMLElement;
    /** The new view is loaded and scrolled to its place. */
    ready: boolean;
    /** The period at the top of the view. */
    topDate: () => Sighting['date'];
  }

  let { grouping, view, ready, topDate }: Props = $props();

  const DEPTH: Record<TimelineGrouping, number> = { year: 0, month: 1, day: 2 };
  const ZOOM_MS = 620;
  /** A load that never ends must not leave the old photos on screen. */
  const MAX_HOLD_MS = 4000;
  /** How long the photos get to arrive once the view is there; they come in over their colors after that. */
  const MAX_PHOTO_WAIT_MS = 700;
  const DRIFT_MS = 1400;
  /** The views leave slightly different gaps under the memories. */
  const SAME_TOP_PX = 48;
  /** A click this recent is what asked for the change. */
  const CLICK_AGE_MS = 1000;

  type Held = {
    copy: HTMLElement;
    was: Sighting;
    scrollTop: number;
    inwards: boolean;
    click?: { x: number; y: number };
  };

  let held: Held | undefined = $state.raw();
  let shown = untrack(() => grouping);
  let pointer: { x: number; y: number; at: number } | undefined;
  let stop: (() => void) | undefined;

  const drop = () => {
    stop?.();
    held?.copy.remove();
    held = undefined;
  };
  onDestroy(drop);

  const contentOf = (element: HTMLElement) => element.firstElementChild as HTMLElement | null;

  // Before the DOM updates, so the copy is of what was on screen.
  $effect.pre(() => {
    const next = grouping;
    untrack(() => {
      if (next === shown) {
        return;
      }
      const inwards = DEPTH[next] > DEPTH[shown];
      shown = next;
      drop();
      if (!view?.isConnected || view.clientHeight === 0) {
        return;
      }
      const { left, top } = view.getBoundingClientRect();
      const was = look(view, topDate());
      const recent = pointer && performance.now() - pointer.at < CLICK_AGE_MS;
      const point = recent && pointer ? { x: pointer.x - left, y: pointer.y - top } : undefined;
      const click = point && point.x >= 0 && point.y >= 0 && point.y <= was.view.height ? point : undefined;
      const { offsetLeft, offsetTop, offsetWidth, offsetHeight, scrollTop } = view;
      const copy = holdView(view);
      copy.classList.add('gallery-zooming-view');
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
      copy.scrollTop = scrollTop;
      if (!prefersReducedMotion()) {
        // Moves off at once in the direction it will zoom, so the wait for the server does not feel like one.
        const focus = click ?? { x: was.view.width / 2, y: was.view.height / 2 };
        const { scale, x, y } = zoomAround(focus, inwards ? 1.045 : 0.985);
        contentOf(copy)?.animate(
          [{ transform: 'none' }, { transform: `matrix(${scale}, 0, 0, ${scale}, ${x}, ${y})` }].map((frame) => ({
            ...frame,
            transformOrigin: `0 ${scrollTop}px`,
          })),
          { duration: DRIFT_MS, easing: ease.settle, fill: 'forwards' },
        );
      }
      held = { copy, was, scrollTop, inwards, click };
    });
  });

  const driftOf = (element: Element): Move => {
    const { transform } = getComputedStyle(element);
    if (transform === 'none') {
      return STILL;
    }
    const { a, e, f } = new DOMMatrixReadOnly(transform);
    return { scale: a, x: e, y: f };
  };

  /** The memories above both views stay put while what is below them zooms. */
  const pinTop = (live: HTMLElement, height: number, background: string, drift: Move) => {
    const section = live.querySelector<HTMLElement>('[data-testid="timeline-top-section"]');
    if (!section || height <= 0) {
      return;
    }
    const strip = document.createElement('div');
    strip.setAttribute('aria-hidden', 'true');
    strip.className = 'pointer-events-none absolute overflow-hidden';
    Object.assign(strip.style, {
      left: `${live.offsetLeft}px`,
      top: `${live.offsetTop}px`,
      width: `${live.clientWidth}px`,
      height: `${height}px`,
      zIndex: '22',
      background,
    });
    const top = section.getBoundingClientRect().top - live.getBoundingClientRect().top;
    const copy = holdView(section, (copy) => {
      strip.append(copy);
      live.after(strip);
    });
    copy.classList.add('gallery-zooming-view');
    Object.assign(copy.style, { inset: 'auto', left: '0', right: '0', top: `${top}px`, transform: 'none' });
    // From where the old view had drifted to, so taking over from it does not show.
    const { scale, x, y } = drift;
    copy.animate(
      [{ transform: `matrix(${scale}, 0, 0, ${scale}, ${x}, ${y})` }, { transform: 'none' }].map((frame) => ({
        ...frame,
        transformOrigin: `0 ${-top}px`,
      })),
      { duration: duration.slow, easing: ease.settle, fill: 'both' },
    );
    return strip;
  };

  const play = ({ copy, was, scrollTop, inwards, click }: Held) => {
    held = undefined;
    const old = contentOf(copy);
    const live = view && contentOf(view);
    if (!view || !old || !live) {
      copy.remove();
      return;
    }
    if (prefersReducedMotion()) {
      const fade = copy.animate({ opacity: [1, 0] }, { duration: duration.quick, easing: ease.standard });
      void fade.finished.catch(() => {}).then(() => copy.remove());
      return;
    }

    const now = look(view, topDate());
    const [farther, nearer] = inwards ? [was, now] : [now, was];
    const { near, deep, photo } = findAnchor(farther, nearer, inwards ? click : undefined);
    const drift = driftOf(old);
    // The memories, when both views show them in the same place.
    const tops = [was.contentTop, now.contentTop];
    const pinned = Math.abs(tops[0] - tops[1]) < SAME_TOP_PX ? Math.min(...tops) : 0;
    const frames = zoomFrames({
      near,
      deep,
      view: now.view,
      inwards,
      drift,
      offsets: inwards
        ? { farther: scrollTop, nearer: view.scrollTop }
        : { farther: view.scrollTop, nearer: scrollTop },
      radius: photo ? 4 : 20,
      top: pinned,
    });

    const background = colorBehind(view);
    const top = inwards ? view : copy;
    const topContent = inwards ? live : old;
    const strip = pinned > 0 ? pinTop(view, pinned, background, drift) : undefined;
    // The nearer view is a sheet over the farther one, whichever of the two is the copy.
    const before = { position: view.style.position, zIndex: view.style.zIndex, background: live.style.background };
    if (inwards) {
      Object.assign(view.style, { position: 'relative', zIndex: '21' });
    } else {
      copy.style.background = 'transparent';
    }
    copy.style.zIndex = top === copy ? '21' : '20';
    topContent.style.background = background;

    const timing = { duration: ZOOM_MS, fill: 'both' as const };
    const animations = [
      (inwards ? old : live).animate(frames.farther, timing),
      topContent.animate(frames.nearer, timing),
    ];
    const finish = () => {
      stop = undefined;
      copy.remove();
      strip?.remove();
      for (const animation of animations) {
        animation.cancel();
      }
      if (view) {
        Object.assign(view.style, { position: before.position, zIndex: before.zIndex });
      }
      live.style.background = before.background;
    };
    stop = finish;
    void Promise.all(animations.map(({ finished }) => finished))
      .then(() => stop === finish && finish())
      .catch(() => {});
  };

  /** Nothing on screen is still a placeholder. */
  const isFilled = (element: HTMLElement) => {
    const { top, bottom } = element.getBoundingClientRect();
    const isSeen = (child: Element) => {
      const rect = child.getBoundingClientRect();
      return rect.height > 0 && rect.bottom > top && rect.top < bottom;
    };
    const skeletons = [...element.querySelectorAll('[data-testid="timeline-month-skeleton"]')];
    return {
      laidOut: skeletons.every((skeleton) => !isSeen(skeleton)),
      photos: [...element.querySelectorAll('img')].every((image) => image.complete || !isSeen(image)),
    };
  };

  $effect(() => {
    const current = held;
    if (!current || !ready) {
      return;
    }
    let laidOutAt: number | undefined;
    let frames = 0;
    let frame = 0;
    const check = () => {
      const { laidOut, photos } = view ? isFilled(view) : { laidOut: true, photos: true };
      laidOutAt = laidOut ? (laidOutAt ?? performance.now()) : undefined;
      // The reload starts a tick after the change, so at first `ready` may still speak of the old view.
      const isSettled = ++frames > 2 && laidOutAt !== undefined;
      if (isSettled && (photos || performance.now() - laidOutAt! > MAX_PHOTO_WAIT_MS)) {
        play(current);
      } else {
        frame = requestAnimationFrame(check);
      }
    };
    frame = requestAnimationFrame(check);
    return () => cancelAnimationFrame(frame);
  });

  $effect(() => {
    const current = held;
    if (!current) {
      return;
    }
    const timeout = setTimeout(() => play(current), MAX_HOLD_MS);
    return () => clearTimeout(timeout);
  });
</script>

<svelte:window
  onpointerdowncapture={({ clientX, clientY }) => (pointer = { x: clientX, y: clientY, at: performance.now() })}
/>
