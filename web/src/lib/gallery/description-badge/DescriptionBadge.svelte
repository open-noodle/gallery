<script lang="ts">
  import { showDescriptionBadges } from '#lib/gallery/stores/preferences.store.ts';
  import { badgeStyle } from '#lib/gallery/thumbnail-badges/badge-style.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import type { TimelineAsset } from '#lib/managers/timeline-manager/types.ts';
  import { AssetVisibility } from '@immich/sdk';
  import { Icon } from '@immich/ui';
  import { mdiText } from '@mdi/js';
  import { isDescribed } from './description-badge';

  interface Props {
    asset: TimelineAsset;
    /** Off for thumbnails without selection, such as the viewer's stack strip. */
    enabled?: boolean;
    showArchiveIcon?: boolean;
  }

  let { asset, enabled = true, showArchiveIcon = false }: Props = $props();

  // Above the marks the thumbnail draws in the same corner, as its archive icon sits above the heart.
  const slots = ['bottom-2', 'bottom-10', 'bottom-18'];
  const marksBelow = $derived(
    authManager.isSharedLink
      ? 0
      : Number(asset.isFavorite) + Number(showArchiveIcon && asset.visibility === AssetVisibility.Archive),
  );
</script>

{#if enabled && isDescribed(asset) && $showDescriptionBadges}
  <div class={[badgeStyle, slots[marksBelow]]} aria-hidden="true" data-description-badge>
    <Icon icon={mdiText} size="20" class="text-white" />
  </div>
{/if}
