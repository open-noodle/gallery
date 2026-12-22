<script lang="ts">
  import BottomInfo from '#lib/components/shared-components/side-bar/BottomInfo.svelte';
  import RailStorage from '#lib/components/shared-components/side-bar/rail-storage.svelte';
  import SupporterCorner from '#lib/gallery/supporter/SupporterCorner.svelte';
  import { sidebarModeStore } from '#lib/stores/sidebar-mode.svelte.ts';

  const collapsed = $derived(sidebarModeStore.layout === 'rail' && !sidebarModeStore.railExpanded);
</script>

{#if collapsed}
  <RailStorage />
{:else}
  <!-- BottomInfo's three sections carry a start inset only (StorageSpace `ms-4`, PurchaseInfo
       `ps-4`, ServerStatus `ps-5`) because upstream let the sidebar's scrollbar gutter stand in
       for the other side, which reads as lopsided. Supply the matching end inset here rather
       than in BottomInfo itself, which AdminPageLayout also renders with its own chrome.
       `mt-auto` moves onto the wrapper - it is the flex child now, so BottomInfo's own `mt-auto`
       no longer has the panel's free space to absorb - and `gap-3` sets the supporter card apart
       from the storage panel below it (BottomInfo is a single child, so its own rows keep their
       spacing). -->
  <div class="mt-auto flex flex-col gap-3 pe-4">
    <SupporterCorner />
    <BottomInfo />
  </div>
{/if}
