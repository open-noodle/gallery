<script lang="ts">
  import { showDescriptionBadges } from '#lib/gallery/stores/preferences.store.ts';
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
  <!-- Drawn like the space badge: an icon on the photo, slightly see-through and with a thin shadow. -->
  <div
    class={[
      'pointer-events-none absolute inset-s-2 z-2 opacity-90 filter-[drop-shadow(0_0_1px_rgb(0_0_0/0.8))_drop-shadow(0_1px_2px_rgb(0_0_0/0.5))]',
      slots[marksBelow],
    ]}
    aria-hidden="true"
    data-description-badge
  >
    <Icon icon={mdiText} size="20" class="text-white" />
  </div>
{/if}
