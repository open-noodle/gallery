import { onMount } from 'svelte';

/** Phone width: the filter panel opens over the page instead of beside it. Same limit as the map. */
const PHONE_MAX_WIDTH = 640;

/** Reactive "is this a phone-width window". Call during component initialisation. */
export function usePhoneViewport() {
  let current = $state(false);

  const update = () => {
    current = window.innerWidth < PHONE_MAX_WIDTH;
  };

  onMount(() => {
    update();
    // ResizeObserver observes elements, not the viewport; this tracks window width.
    // eslint-disable-next-line unicorn/prefer-observer-apis
    window.addEventListener('resize', update);
    return () => window.removeEventListener('resize', update);
  });

  return {
    get current() {
      return current;
    },
  };
}
