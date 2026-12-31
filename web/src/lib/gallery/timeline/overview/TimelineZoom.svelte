<script lang="ts">
  import { holdView } from '#lib/gallery/motion/held-view.ts';
  import { duration, ease, prefersReducedMotion } from '#lib/gallery/motion/tokens.ts';
  import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
  import type { TimelineGrouping, TimelineTemporalAnchor } from '#lib/managers/timeline-manager/types.ts';
  import { mediaQueryManager } from '#lib/stores/media-query-manager.svelte.ts';
  import { onDestroy, untrack } from 'svelte';
  import { dropEarly } from '../early-months';
  import { photoSize } from '../photo-size.svelte';
  import { pinchSteps } from '../pinch-steps';
  import { getTimelineTopVisibleAnchor } from '../timeline-anchor';
  import { colorBehind } from './surroundings';
  import { contains, findAnchor, look, nearestToMiddle, type Sighting } from './zoom-anchor';
  import { STILL, TOP_TRIM, zoomAround, zoomFrames, type Move } from './zoom-geometry';

  // One camera between Years, Months and All: the card or photo that was clicked grows into the next view, and going
  // back the view shrinks into its card. A still copy of the old view stays up, drifting slightly, until the new one
  // is laid out. Its photos come in over their colors while it zooms: waiting for them makes the click feel slow.
  // Filter changes are TimelineHold's.
  //
  // What moves is the scrolling element, not the page inside it: months above that finish loading change how far that
  // page is scrolled, and a zoom laid out on the page would nudge everything when they do.

  // A change of the photo size in All is the same move, around a photo that stays where it is.

  interface Props {
    timelineManager: TimelineManager;
    grouping: TimelineGrouping;
    /** The scrolling element, which is what zooms. */
    view?: HTMLElement;
    /** The new view is loaded and scrolled to its place. */
    ready: boolean;
    /** Where a view that is about to open goes to; the top when undefined. */
    opensAt?: TimelineTemporalAnchor;
  }

  let { timelineManager, grouping, view, ready, opensAt }: Props = $props();

  /** The period at the top of the view. */
  const topDate = () => getTimelineTopVisibleAnchor(timelineManager);

  const DEPTH: Record<TimelineGrouping, number> = { year: 0, month: 1, day: 2 };
  const ZOOM_MS = 620;
  const RESIZE_MS = 420;
  /**
  The end is held this much longer, and taken away during it. Without a GPU, Chromium shows the first clip again for a
  frame when an animation runs out.
  */
  const REST_MS = 400;
  /** A load that never ends must not leave the old photos on screen. */
  const MAX_HOLD_MS = 4000;
  /** How long the photos on the cards get to be named; without them the cards still open their periods. */
  const MAX_CARD_WAIT_MS = 600;
  const DRIFT_MS = 1400;
  /** The views leave slightly different gaps under the memories. */
  const SAME_TOP_PX = 48;
  /** Photos that differ less than this in area look the same. */
  const SAME_AREA = 0.05;
  /** A click this recent is what asked for the change. */
  const CLICK_AGE_MS = 1000;

  type Held = {
    /** Holds the copy in the place of the view, and cuts off what grows out of it. */
    stage: HTMLElement;
    copy: HTMLElement;
    was: Sighting;
    /** The memories, held still from the start when both views will show them. */
    strip?: HTMLElement;
    scrolled: number;
    inwards: boolean;
    click?: { x: number; y: number };
    /** Only the size of the photos changed. */
    isResize: boolean;
  };
  /** The photo that stays in place while the size changes, and where its middle is. */
  type Kept = { id: string; middle: number; at: number; scrollTop?: number };
  /** Changes that follow this fast belong together, as when the slider is dragged: they keep the same photo. */
  const SAME_RESIZE_MS = 1200;

  $effect(() => photoSize.fit(timelineManager.viewportWidth, mediaQueryManager.maxMd));
  $effect(() => {
    if (view && grouping === 'day') {
      return pinchSteps((step, at) => photoSize.set(photoSize.size + step, at))(view);
    }
  });

  let held: Held | undefined = $state.raw();
  let shown = untrack(() => grouping);
  let shownSize = photoSize.chosen;
  let kept: Kept | undefined;
  let pointer: { x: number; y: number; at: number; target: EventTarget | null } | undefined;
  let stop: (() => void) | undefined;

  const drop = () => {
    stop?.();
    held?.stage.remove();
    held?.strip?.remove();
    held = undefined;
  };
  onDestroy(drop);

  /** Over the page while it zooms, but under what floats on it: the date rails (`z-4`) and the phone's bottom bar. */
  const LAYER = { still: 1, sheet: 2, strip: 3 };

  const css = ({ scale, x, y }: Move) => `matrix(${scale}, 0, 0, ${scale}, ${x}, ${y})`;

  /** An empty box over the top of the view, `height` high. */
  const stageOver = (view: HTMLElement, height: number, zIndex: number) => {
    const stage = document.createElement('div');
    stage.setAttribute('aria-hidden', 'true');
    stage.className = 'gallery-zoom-stage pointer-events-none absolute overflow-hidden';
    Object.assign(stage.style, {
      left: `${view.offsetLeft}px`,
      top: `${view.offsetTop}px`,
      width: `${view.offsetWidth}px`,
      height: `${height}px`,
      zIndex: String(zIndex),
      background: colorBehind(view),
    });
    return stage;
  };

  /** The photo that was pinched, or the one in the middle. */
  const chooseKept = (was: Sighting, at?: { x: number; y: number }) => {
    if (kept && performance.now() - kept.at < SAME_RESIZE_MS && kept.scrollTop === view?.scrollTop) {
      kept.at = performance.now();
      return;
    }
    const ids = [...was.photos.keys()];
    // At the very top it stays at the top, with the memories in place.
    const id = was.date && ((at && ids.find((id) => contains(was.photos.get(id)!, at))) ?? nearestToMiddle(ids, was));
    const rect = id && was.photos.get(id);
    kept = id && rect ? { id, middle: rect.top + rect.height / 2, at: performance.now() } : undefined;
  };

  /** Puts it back where it was. */
  const keepInPlace = () => {
    const position = kept && timelineManager.getTimelineMonthByAssetId(kept.id)?.findAssetAbsolutePosition(kept.id);
    if (!kept || !position) {
      return;
    }
    const top = position.top + position.height / 2 - kept.middle;
    if (Math.abs(top - timelineManager.scrollTop) > 1) {
      timelineManager.scrollTo(top);
    }
    kept.scrollTop = view?.scrollTop;
  };

  /**
  The new rows and the place in them at once. One after the other, the grid would first draw the photos at the old
  place, and miss the change to those at the new one.
  */
  const resize = () => {
    timelineManager.setLayoutOptions({ headerHeight: timelineManager.headerHeight, rowHeight: photoSize.rowHeight });
    // Room to scroll to, ahead of the timeline's own update.
    view
      ?.querySelector<HTMLElement>('#virtual-timeline')
      ?.style.setProperty('height', `${timelineManager.domHeight}px`);
    keepInPlace();
  };

  // Before the DOM updates, so the copy is of what was on screen.
  $effect.pre(() => {
    const next = grouping;
    const size = photoSize.chosen;
    untrack(() => {
      const isResize = next === shown && next === 'day' && size !== shownSize;
      const inwards = isResize ? size > shownSize : DEPTH[next] > DEPTH[shown];
      const isSame = next === shown && !isResize;
      shown = next;
      shownSize = size;
      if (isSame) {
        return;
      }
      if (next === 'day') {
        timelineManager.bucketLayout.prepareDays(opensAt);
      }
      drop();
      if (!view?.isConnected || view.clientHeight === 0) {
        return;
      }
      timelineManager.suspendTransitions = true;
      const { left, top } = view.getBoundingClientRect();
      const was = look(view, topDate());
      // Only a click in the view itself: the grouping control floats over it on phones.
      const recent = pointer && performance.now() - pointer.at < CLICK_AGE_MS && view.contains(pointer.target as Node);
      const click = recent && pointer ? { x: pointer.x - left, y: pointer.y - top } : undefined;
      const stage = stageOver(view, view.offsetHeight, LAYER.still);
      // What is under it is not what the user sees. A change of size is quick, and may be one of many in a pinch.
      stage.style.pointerEvents = isResize ? 'none' : 'auto';
      const copy = holdView(view, (copy) => {
        // Only its scroll position is copied after this, and that needs the size.
        Object.assign(copy.style, {
          inset: '0',
          margin: '0',
          background: stage.style.background,
          clipPath: `inset(${TOP_TRIM}px 0 0 0)`,
        });
        stage.append(copy);
        view?.after(stage);
      });
      copy.classList.add('gallery-zooming-view');
      if (!prefersReducedMotion()) {
        // Moves off at once in the direction it will zoom, so the wait for the server does not feel like one.
        const focus = click ?? { x: was.view.width / 2, y: was.view.height / 2 };
        const move = zoomAround(focus, inwards ? 1.045 : 0.985);
        copy.animate(
          { transformOrigin: ['0 0', '0 0'], transform: ['none', css(move)] },
          { duration: DRIFT_MS, easing: ease.settle, fill: 'forwards' },
        );
      }
      // Without a click and above the first period, the next view opens at the top as well.
      const strip = click || topDate() || prefersReducedMotion() ? undefined : pinTop(view, was.contentTop);
      held = { stage, copy, was, strip, scrolled: view.scrollTop, inwards, click, isResize };
      if (isResize) {
        chooseKept(was, photoSize.at && { x: photoSize.at.x - left, y: photoSize.at.y - top });
        resize();
      }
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
  const pinTop = (live: HTMLElement, height: number, drift = STILL) => {
    const section = live.querySelector<HTMLElement>('[data-testid="timeline-top-section"]');
    if (!section || height <= 0) {
      return;
    }
    const strip = stageOver(live, height, LAYER.strip);
    const top = section.getBoundingClientRect().top - live.getBoundingClientRect().top;
    const copy = holdView(section, (copy) => {
      strip.append(copy);
      live.after(strip);
    });
    copy.classList.add('gallery-zooming-view');
    Object.assign(copy.style, {
      inset: 'auto',
      left: '0',
      width: `${live.clientWidth}px`,
      top: `${top}px`,
      background: strip.style.background,
      transform: 'none',
    });
    // From where the old view had drifted to, so taking over from it does not show.
    const origin = `0 ${-top}px`;
    copy.animate(
      { transformOrigin: [origin, origin], transform: [css(drift), 'none'] },
      { duration: duration.slow, easing: ease.settle, fill: 'both' },
    );
    return strip;
  };

  /** The next view opens at the very top, also when the memories were scrolled a little. */
  const glideToTop = (strip: HTMLElement, distance: number, from: number, to: number) => {
    const timing = { duration: duration.slow, easing: ease.settle, fill: 'both' as const };
    strip.animate({ height: [`${from}px`, `${to}px`] }, timing);
    strip.firstElementChild?.animate({ transform: ['none', `translateY(${distance}px)`] }, timing);
  };

  const play = ({ stage, copy, was, strip: early, scrolled, inwards, click, isResize }: Held) => {
    held = undefined;
    stage.style.pointerEvents = 'none';
    dropEarly();
    if (!view) {
      stage.remove();
      early?.remove();
      return;
    }
    const live = view;
    if (prefersReducedMotion()) {
      const fade = stage.animate({ opacity: [1, 0] }, { duration: duration.quick, easing: ease.standard });
      void fade.finished.catch(() => {}).then(() => stage.remove());
      return;
    }

    const now = look(live, topDate());
    const [farther, nearer] = inwards ? [was, now] : [now, was];
    const { near, deep, photo } = findAnchor(
      farther,
      nearer,
      inwards ? click : undefined,
      isResize ? kept?.id : undefined,
    );
    if (
      isResize &&
      photo &&
      Math.abs(deep.width * deep.height - near.width * near.height) < near.width * near.height * SAME_AREA
    ) {
      // The rows came out as they were, as with photos of one shape in a narrow grid.
      stage.remove();
      early?.remove();
      return;
    }
    const drift = driftOf(copy);
    // The memories, when both views show them in the same place.
    const tops = [was.contentTop, now.contentTop];
    const pinned = early || Math.abs(tops[0] - tops[1]) < SAME_TOP_PX ? Math.min(...tops) : 0;
    const frames = zoomFrames({
      near,
      deep,
      view: now.view,
      inwards,
      drift,
      radius: isResize ? 0 : photo ? 4 : 20,
      whole: isResize,
      top: pinned,
    });

    const strip = early ?? (pinned > 0 ? pinTop(live, pinned, drift) : undefined);
    if (early && scrolled > 0) {
      glideToTop(early, scrolled, was.contentTop, now.contentTop);
    } else if (early) {
      early.style.height = `${pinned}px`;
    }
    // The nearer view is a sheet over the farther one, whichever of the two is the copy.
    const { position, zIndex, background } = live.style;
    if (inwards) {
      Object.assign(live.style, { position: 'relative', zIndex: String(LAYER.sheet), background: colorBehind(live) });
    } else {
      stage.style.zIndex = String(LAYER.sheet);
      stage.style.background = 'transparent';
    }

    const zoomMs = isResize ? RESIZE_MS : ZOOM_MS;
    const animate = (element: HTMLElement, keyframes: Keyframe[]) =>
      element.animate(
        [
          ...keyframes.map((frame) => ({ ...frame, offset: (Number(frame.offset) * zoomMs) / (zoomMs + REST_MS) })),
          { ...keyframes.at(-1), offset: 1 },
        ],
        { duration: zoomMs + REST_MS, fill: 'both' },
      );
    const animations = [animate(inwards ? copy : live, frames.farther), animate(inwards ? live : copy, frames.nearer)];
    const finish = () => {
      stop = undefined;
      clearTimeout(timeout);
      stage.remove();
      strip?.remove();
      for (const animation of animations) {
        animation.cancel();
      }
      Object.assign(live.style, { position, zIndex, background });
    };
    const timeout = setTimeout(finish, zoomMs + REST_MS / 4);
    stop = finish;
  };

  /** Nothing on screen is still a placeholder. */
  const isLaidOut = (element: HTMLElement) => {
    const { top, bottom } = element.getBoundingClientRect();
    const isSeen = (child: Element) => {
      const rect = child.getBoundingClientRect();
      return rect.height > 0 && rect.bottom > top && rect.top < bottom;
    };
    const skeletons = [...element.querySelectorAll('[data-testid="timeline-month-skeleton"]')];
    return skeletons.every((skeleton) => !isSeen(skeleton));
  };

  /** Where the photos and cards are: the same twice in a row once the layout has come to rest. */
  const layoutOf = (element: HTMLElement) => {
    const items = [...element.querySelectorAll('[data-asset], [data-period-year]')];
    return [element.scrollTop, ...items.map((item) => Math.round(item.getBoundingClientRect().top))].join(',');
  };

  $effect(() => {
    const current = held;
    if (!current || !ready) {
      return;
    }
    const since = performance.now();
    let frames = 0;
    let frame = 0;
    let layout: string | undefined;
    const check = () => {
      // The reload starts a tick after the change, so at first `ready` may still speak of the old view.
      const before = layout;
      if (current.isResize) {
        // Months in between that arrive now have other heights than expected.
        keepInPlace();
      }
      layout = view && layoutOf(view);
      const isNamed = !timelineManager.bucketLayout.isLoading || performance.now() - since > MAX_CARD_WAIT_MS;
      if (++frames > 2 && isNamed && layout === before && (!view || isLaidOut(view))) {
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
  onpointerdowncapture={({ clientX, clientY, target }) =>
    (pointer = { x: clientX, y: clientY, at: performance.now(), target })}
/>

<style>
  /* The layers count within the page only, so a bar at the top that reaches over it, as on an album, stays over them. */
  :global(main:has(.gallery-zoom-stage)) {
    isolation: isolate;
  }

  /* A copy starts its animations over, such as the bars of a year. */
  :global(.gallery-zooming-view *) {
    animation: none !important;
    transition: none !important;
  }
</style>
