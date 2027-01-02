<script lang="ts">
  import { focusTrap } from '#lib/actions/focus-trap.ts';
  import Portal from '#lib/elements/Portal.svelte';
  import type { Snippet } from 'svelte';
  import { t } from 'svelte-i18n';

  interface Props {
    onClose: () => void;
    testId?: string;
    children: Snippet;
  }

  let { onClose, testId = 'filter-drawer-overlay', children }: Props = $props();

  function onkeydown(event: KeyboardEvent) {
    if (event.key === 'Escape') {
      // The page's own Escape (leave the album, clear a selection) must not fire as well.
      event.stopPropagation();
      onClose();
    }
  }
</script>

<!-- Window-wide and first (capture), so Escape works wherever the focus is. -->
<svelte:window onkeydowncapture={onkeydown} />

<!-- The phone drawer of every filter panel: over the page, not beside it.

     Portalled to the body, not nested in the page layout: the page header row is a later sibling of
     the content pane inside <main>, so it paints over everything the pane holds, and an `isolate`
     around the pane traps any z-index that tries to out-rank it. That is what put "Map" on top of the
     panel's "Timeline" heading (#964).

     Over the whole page, its top bar too, like the phone's search: from under the bar it cut the bar's
     lower edge. `z-50` keeps it above the bar in iOS Safari, and the panel's header clears the notch. -->
<Portal target="body">
  <div
    class="fixed inset-0 z-50"
    role="dialog"
    aria-modal="true"
    tabindex="-1"
    data-testid={testId}
    {@attach focusTrap()}
  >
    <button
      type="button"
      class="absolute inset-0 touch-none bg-black/50"
      aria-label={$t('close')}
      tabindex="-1"
      onclick={onClose}
    ></button>
    <!-- overscroll-contain: scrolling past the end of the panel must not scroll the page under it. -->
    <div
      class="absolute inset-y-0 left-0 w-64 overscroll-contain bg-light pt-[env(safe-area-inset-top)] shadow-xl dark:bg-immich-dark-bg"
    >
      {@render children()}
    </div>
  </div>
</Portal>
