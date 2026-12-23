import { takeoutMetadataManager } from '#lib/gallery/managers/takeout-metadata-manager.svelte.ts';
import { updateTakeoutMetadata } from '#lib/gallery/queries/asset.query.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import type { TakeoutMediaItem } from '#lib/utils/google-takeout-parser.ts';
import { AssetVisibility, getBaseUrl, type UpdateAssetDto } from '@immich/sdk';

export interface ImportOptions {
  importFavorites: boolean;
  importArchived: boolean;
  importDescriptions: boolean;
}

/** Where the journal keeps work cut short: `metadata` by asset id, `upload` by checksum, before there is an id. */
export const pendingWorkKey = (work: 'metadata' | 'upload', id: string) =>
  `gallery:takeout-${work}:${JSON.stringify([getBaseUrl(), authManager.user.id, id])}`;

/** Finish this import's metadata work without changing ordinary pre-existing duplicates. */
export async function applyTakeoutMetadata(
  assetId: string,
  item: TakeoutMediaItem,
  options: ImportOptions,
  isDuplicate: boolean,
): Promise<void> {
  if (!item.metadata) {
    return;
  }
  const key = pendingWorkKey('metadata', assetId);
  if (isDuplicate && !takeoutMetadataManager.hasPending(key)) {
    return;
  }

  const updateDto: UpdateAssetDto = {};
  if (item.metadata?.latitude !== undefined && item.metadata?.longitude !== undefined) {
    updateDto.latitude = item.metadata.latitude;
    updateDto.longitude = item.metadata.longitude;
  }
  if (options.importDescriptions && item.metadata?.description) {
    updateDto.description = item.metadata.description;
  }
  if (options.importArchived && item.metadata?.isArchived) {
    updateDto.visibility = AssetVisibility.Archive;
  }
  if (item.metadata?.dateTaken) {
    updateDto.dateTimeOriginal = item.metadata.dateTaken.toISOString();
  }

  if (Object.keys(updateDto).length > 0) {
    // Record before awaiting: a failed/ambiguous response must remain retryable, including
    // after a reload. Only clear the marker once the metadata write succeeds.
    takeoutMetadataManager.setPending(key, true);
    await updateTakeoutMetadata({ id: assetId, updateAssetDto: updateDto });
  }
  takeoutMetadataManager.setPending(key, false);
}
