<script lang="ts">
  import FilterToggleButton from '#lib/components/filter-panel/filter-toggle-button.svelte';
  import { getPhoneBar } from '#lib/components/filter-panel/phone-bar.svelte.ts';
  import { usePhoneViewport } from '#lib/components/filter-panel/phone-viewport.svelte.ts';
  import TimelineGroupingControl from '#lib/components/timeline/TimelineGroupingControl.svelte';
  import OverviewSizeControl from '#lib/gallery/timeline/overview/OverviewSizeControl.svelte';
  import type { TimelineGrouping } from '#lib/managers/timeline-manager/types.ts';
  import { sidebarModeStore } from '#lib/stores/sidebar-mode.svelte.ts';
  import { sidebarStore } from '#lib/stores/sidebar.svelte.ts';

  /**
  The floating bar at the bottom of a phone, the same on every page that has one. Years / Months / All in the
  middle (when the page groups), and the page's filter button on its left (when it offers it, see `PhoneBar`),
  below 640 px only: from there up it lives in the toolbar at the top, and the pill has only the size buttons
  beside it.
  */
  interface Props {
    grouping?: TimelineGrouping;
    onGroupingChange?: (grouping: TimelineGrouping) => void;
    /** The page's cards and photos have a size: show its two buttons from 640 px up. A narrower bar has no room, pinch does it. */
    sizeControl?: boolean;
  }

  let { grouping, onGroupingChange, sizeControl = false }: Props = $props();

  const phoneBar = getPhoneBar();
  const phone = usePhoneViewport();
  const filters = $derived(phone.current ? phoneBar?.filters : undefined);
  const hasPill = $derived(grouping !== undefined && onGroupingChange !== undefined);
  // The open side menu lies over the bar: what still shows beside it takes no tap, the tap only closes the menu.
  const behindMenu = $derived(sidebarModeStore.layout === 'overlay' && sidebarStore.isOpen);
</script>

{#if hasPill || filters}
  <div
    class="pointer-events-none fixed inset-x-0 bottom-[calc(env(safe-area-inset-bottom)+1rem)] z-9 flex justify-center px-4 md:hidden"
    data-testid="timeline-mobile-grouping-control-shell"
  >
    <div class={['flex max-w-full', behindMenu && 'pointer-events-auto']}>
      <div
        inert={behindMenu}
        class="flex max-w-full items-center gap-2 *:shrink-0 *:data-[testid=timeline-grouping-control]:shrink"
      >
        {#if filters}
          <FilterToggleButton floating active={filters.active} onExpand={filters.onOpen} />
        {/if}
        {#if hasPill && grouping && onGroupingChange}
          <TimelineGroupingControl class="pointer-events-auto" variant="floating" {grouping} {onGroupingChange} />
          {#if sizeControl && !phone.current}
            <div class="pointer-events-auto"><OverviewSizeControl variant="floating" {grouping} /></div>
          {/if}
        {/if}
      </div>
    </div>
  </div>
{/if}
