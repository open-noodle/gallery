<script lang="ts">
  // Test host for #1409: Timeline's month loop (keyed on the month object) around the real AssetLayout.
  import AssetLayout from '#lib/components/timeline/AssetLayout.svelte';
  import type { VirtualScrollManager } from '#lib/managers/VirtualScrollManager/VirtualScrollManager.svelte.ts';
  import type { ViewerAsset } from '#lib/managers/timeline-manager/viewer-asset.svelte.ts';

  type Props = {
    data: { months: Array<{ viewerAssets: ViewerAsset[] }> };
    manager: VirtualScrollManager;
  };

  let { data, manager }: Props = $props();
</script>

{#each data.months as month (month)}
  <div data-testid="host-month">
    <AssetLayout viewerAssets={month.viewerAssets} width={600} height={200} {manager}>
      {#snippet thumbnail({ asset })}
        <span>{asset.id}</span>
      {/snippet}
    </AssetLayout>
  </div>
{/each}
