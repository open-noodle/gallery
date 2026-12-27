import {
  applyTakeoutMetadata,
  createUploadId,
  isFromUpload,
  pendingWorkKey,
  uploadTag,
  type ImportOptions,
} from '#lib/gallery/import/takeout-metadata.ts';
import { takeoutMetadataManager } from '#lib/gallery/managers/takeout-metadata-manager.svelte.ts';
import { uploadRequest } from '#lib/utils.ts';
import { hashFile } from '#lib/utils/file-uploader.ts';
import type { TakeoutMediaItem } from '#lib/utils/google-takeout-parser.ts';
import {
  AssetMediaStatus,
  AssetUploadAction,
  checkBulkUpload,
  getBaseUrl,
  type AssetMediaResponseDto,
} from '@immich/sdk';

export interface UploadResult {
  /** Also set on an error, when the photo was uploaded but its metadata was not saved. */
  assetId: string;
  status: 'imported' | 'duplicate' | 'error';
  /** On a duplicate: the copy on the server is in the trash, and goes when that is emptied. */
  isTrashed?: boolean;
  error?: unknown;
}

/** The server answered and turned the upload down, so it did not keep the photo. A 5xx may come from a proxy. */
const isRefusal = (error: unknown) =>
  error instanceof Error && 'statusCode' in error && Number(error.statusCode) >= 400 && Number(error.statusCode) < 500;

export async function uploadTakeoutItem(
  item: TakeoutMediaItem,
  options: ImportOptions,
  onProgress?: (loadedBytes: number) => void,
): Promise<UploadResult> {
  let assetId = '';
  let uploadKey = '';
  let isTrashed = false;
  /** Names this upload on the server. Kept from an earlier attempt that got no answer, which may still have arrived. */
  let uploadId: string | undefined;

  const finish = async (isDuplicate: boolean): Promise<UploadResult> => {
    const isRecovered = isDuplicate && uploadId !== undefined && (await isFromUpload(assetId, uploadId));
    if (uploadKey && !isRecovered) {
      takeoutMetadataManager.setPending(uploadKey, false);
    }
    await applyTakeoutMetadata(assetId, item, options, isDuplicate && !isRecovered);
    // Without a sidecar the metadata is still missing, so a later import that has it may finish the job.
    if (isRecovered && item.metadata) {
      takeoutMetadataManager.setPending(uploadKey, false);
    }
    return { assetId, status: isDuplicate && !isRecovered ? 'duplicate' : 'imported', ...(isTrashed && { isTrashed }) };
  };

  try {
    const fileCreatedAt = item.metadata?.dateTaken
      ? item.metadata.dateTaken.toISOString()
      : new Date(item.lastModified).toISOString();
    const file = await item.getFile();

    // The server turns duplicates away as well; asking first saves sending the file.
    try {
      const checksum = await hashFile(file);
      uploadKey = pendingWorkKey('upload', checksum);
      uploadId = takeoutMetadataManager.getPending(uploadKey);
      const {
        results: [checkResult],
      } = await checkBulkUpload({
        assetBulkUploadCheckDto: { assets: [{ id: item.name, checksum }] },
      });
      if (checkResult.action === AssetUploadAction.Reject && checkResult.assetId) {
        assetId = checkResult.assetId;
        isTrashed = checkResult.isTrashed === true;
      }
    } catch (error) {
      console.error('Error checking duplicate', error);
    }
    if (assetId) {
      return await finish(true);
    }

    // Build FormData
    const formData = new FormData();
    formData.append('fileCreatedAt', fileCreatedAt);
    formData.append('fileModifiedAt', fileCreatedAt);
    formData.append('isFavorite', String(options.importFavorites && item.metadata?.isFavorite === true));
    if (options.addedById) {
      formData.append('addedById', options.addedById);
    }
    // Do not send `duration`: upstream #28003 changed the server DTO to a numeric (ms) field
    // (z.coerce.number().int()), which rejects the old "0:00:00.000000" string as NaN -> 400.
    // The canonical file-uploader omits duration entirely; the server probes it during processing.
    formData.append('assetData', new File([file], item.name, { lastModified: item.lastModified }));

    // Recorded before sending: the server can keep the photo and its answer still get lost.
    if (uploadKey) {
      uploadId ??= createUploadId();
      formData.append('metadata', JSON.stringify([uploadTag(uploadId)]));
      takeoutMetadataManager.setPending(uploadKey, uploadId);
    }
    const response = await uploadRequest<AssetMediaResponseDto>({
      url: getBaseUrl() + '/assets',
      data: formData,
      onUploadProgress: ({ loaded }) => onProgress?.(Math.min(loaded, item.size)),
    }).catch((error: unknown) => {
      if (uploadKey && isRefusal(error)) {
        takeoutMetadataManager.setPending(uploadKey, false);
      }
      throw error;
    });

    assetId = response.data.id;
    return await finish(response.data.status === AssetMediaStatus.Duplicate);
  } catch (error) {
    return { assetId, status: 'error', error };
  }
}
