import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import type { TimelineAsset } from '#lib/managers/timeline-manager/types.ts';
import type { AssetResponseDto } from '@immich/sdk';
import { SvelteMap } from 'svelte/reactivity';

const hasText = (description?: string | null) => !!description?.trim();

/**
What a loaded asset says about its badge, spread into the timeline asset. Nothing when the response carries no
metadata: such an update leaves the badge as it was, and hidden metadata stays hidden.
*/
export const descriptionMark = ({ exifInfo }: Pick<AssetResponseDto, 'exifInfo'>) =>
  exifInfo ? { hasDescription: hasText(exifInfo.description) } : {};

// The descriptions changed since the page was loaded. The grids keep what they loaded, each in its own way.
const changed = new SvelteMap<string, boolean>();

eventManager.on({
  AssetUpdate: ({ id, exifInfo }) => {
    if (exifInfo) {
      changed.set(id, hasText(exifInfo.description));
    }
  },
  AssetsUpdate: ({ ids, description }) => {
    if (description !== undefined) {
      for (const id of ids) {
        changed.set(id, hasText(description));
      }
    }
  },
  AuthLogout: () => changed.clear(),
});

/** An asset the server says nothing about (hidden metadata, an older server) has no badge, whatever changed since. */
export const isDescribed = ({ id, hasDescription }: Pick<TimelineAsset, 'id' | 'hasDescription'>) =>
  hasDescription !== undefined && (changed.get(id) ?? hasDescription);
