<script lang="ts">
  import { holdView } from '#lib/gallery/motion/held-view.ts';
  import { duration, ease, prefersReducedMotion } from '#lib/gallery/motion/tokens.ts';
  import { untrack, type Snippet } from 'svelte';

  interface Props {
    /** What the view shows; a change to it is what starts a reload. */
    changeKey: string;
    /** Whose photos these are (a space, an album). The view of one is never held over another. */
    scope: string;
    /** The view is still filling in. */
    loading: boolean;
    /** The view is not yet scrolled to where it opens. */
    returning?: boolean;
    children: Snippet;
  }

  let { changeKey, scope, loading, returning = false, children }: Props = $props();

  /** A reload that never ends must not leave old photos on screen. */
  const MAX_HOLD_MS = 4000;
  /** How long the new view's images get to arrive before it is shown without them. */
  const MAX_IMAGE_WAIT_MS = 600;

  let live: HTMLDivElement | undefined = $state();
  let held = $state.raw<HTMLElement>();
  let lastKey = untrack(() => changeKey);
  let lastScope = untrack(() => scope);

  // Before the DOM updates, so the copy is of what was on screen.
  $effect.pre(() => {
    const key = changeKey;
    const owner = scope;
    untrack(() => {
      if (owner !== lastScope) {
        lastScope = owner;
        lastKey = key;
        held?.remove();
        held = undefined;
        return;
      }
      if (key === lastKey) {
        return;
      }
      lastKey = key;
      if (live && !held && !loading) {
        held = holdView(live);
      }
    });
  });

  const reveal = async (copy: HTMLElement) => {
    // No longer held from here on, so the next change copies the new view rather than this fading one.
    held = undefined;
    if (!prefersReducedMotion()) {
      const fade = copy.animate([{ opacity: 1 }, { opacity: 0 }], {
        duration: duration.base,
        easing: ease.standard,
        fill: 'forwards',
      });
      await fade.finished.catch(() => {});
    }
    copy.remove();
  };

  const nextFrame = () => new Promise((resolve) => requestAnimationFrame(resolve));

  const imagesArrived = () => {
    const pending = [...(live?.querySelectorAll('img') ?? [])].filter((image) => !image.complete);
    return Promise.race([
      Promise.allSettled(pending.map((image) => image.decode())),
      new Promise((resolve) => setTimeout(resolve, MAX_IMAGE_WAIT_MS)),
    ]);
  };

  $effect(() => {
    const copy = held;
    if (!copy || loading || returning) {
      return;
    }
    let superseded = false;
    void (async () => {
      // The reload starts a tick after the change, and a change may reload nothing at all.
      await nextFrame();
      await nextFrame();
      if (!superseded) {
        await imagesArrived();
      }
      if (!superseded) {
        await reveal(copy);
      }
    })();
    return () => {
      superseded = true;
    };
  });

  $effect(() => {
    const copy = held;
    if (!copy) {
      return;
    }
    const timeout = setTimeout(() => void reveal(copy), MAX_HOLD_MS);
    return () => clearTimeout(timeout);
  });
</script>

<div class="relative flex min-h-0 flex-1 flex-col">
  <div bind:this={live} class="flex min-h-0 flex-1 flex-col">
    {@render children()}
  </div>
</div>

<style>
  :global(.gallery-held-view *) {
    animation: none !important;
    transition: none !important;
  }
  /* A slow load says so, as the filter panel does. */
  :global(.gallery-held-view:not(.gallery-zooming-view) > *) {
    animation: gallery-held-dim 200ms ease 500ms forwards !important;
  }
  @keyframes -global-gallery-held-dim {
    to {
      opacity: 0.6;
    }
  }
</style>
