<script lang="ts">
  import DescriptionBadge from '#lib/gallery/description-badge/DescriptionBadge.svelte';
  import SpaceBadge from '#lib/gallery/space-badge/SpaceBadge.svelte';
  import type { TimelineAsset } from '#lib/managers/timeline-manager/types.ts';

  interface Props {
    asset: TimelineAsset;
    /** A thumbnail without selection, such as the viewer's stack strip: no badge. */
    readonly: boolean;
    showArchiveIcon: boolean;
    /** The selection check has the top-left corner. */
    covered: boolean;
  }

  let { asset, readonly, showArchiveIcon, covered }: Props = $props();
</script>

<SpaceBadge assetId={asset.id} enabled={!readonly} {covered} />
<DescriptionBadge {asset} enabled={!readonly} {showArchiveIcon} />
