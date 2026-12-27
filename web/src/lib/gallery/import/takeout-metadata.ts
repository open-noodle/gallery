import { takeoutMetadataManager } from '#lib/gallery/managers/takeout-metadata-manager.svelte.ts';
import { updateTakeoutMetadata } from '#lib/gallery/queries/asset.query.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import type { TakeoutMediaItem } from '#lib/utils/google-takeout-parser.ts';
import {
  AssetVisibility,
  getAssetMetadata,
  getBaseUrl,
  isHttpError,
  type AssetMetadataUpsertItemDto,
  type UpdateAssetDto,
} from '@immich/sdk';

export interface ImportOptions {
  importFavorites: boolean;
  importArchived: boolean;
  importDescriptions: boolean;
  /** Who the photos are recorded as added by, in a library several accounts work in. Unset: the one signed in. */
  addedById?: string;
}

/** Where the journal keeps work cut short: `metadata` by asset id, `upload` by checksum, before there is an id. */
export const pendingWorkKey = (work: 'metadata' | 'upload', id: string) =>
  `gallery:takeout-${work}:${JSON.stringify([getBaseUrl(), authManager.user.id, id])}`;

const UPLOAD_TAG = 'gallery-takeout-upload';

/** `crypto.randomUUID` is missing on a server reached over plain http. */
export const createUploadId = () =>
  Array.from(crypto.getRandomValues(new Uint8Array(16)), (byte) => byte.toString(16).padStart(2, '0')).join('');

/** Sent with an upload and kept with the photo, so that it can be told from the same photo uploaded another way. */
export const uploadTag = (uploadId: string): AssetMetadataUpsertItemDto => ({
  key: UPLOAD_TAG,
  value: { id: uploadId },
});

/** Whether the server's copy of a photo came from the upload with this id. Throws when the server cannot say. */
export async function isFromUpload(assetId: string, uploadId: string): Promise<boolean> {
  try {
    const items = await getAssetMetadata({ id: assetId });
    return items.some(({ key, value }) => key === UPLOAD_TAG && value.id === uploadId);
  } catch (error) {
    // No access, for example because the photo was moved to the locked folder since. Leave it alone.
    if (isHttpError(error) && error.status === 400) {
      return false;
    }
    throw error;
  }
}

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
