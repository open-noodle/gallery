import { applyTakeoutMetadata, type ImportOptions } from '#lib/gallery/import/takeout-metadata.ts';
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
  error?: unknown;
}

export async function uploadTakeoutItem(
  item: TakeoutMediaItem,
  options: ImportOptions,
  onProgress?: (loadedBytes: number) => void,
): Promise<UploadResult> {
  let assetId = '';
  try {
    const fileCreatedAt = item.metadata?.dateTaken
      ? item.metadata.dateTaken.toISOString()
      : new Date(item.lastModified).toISOString();
    const file = await item.getFile();

    // The server turns duplicates away as well; asking first saves sending the file.
    try {
      const checksum = await hashFile(file);
      const {
        results: [checkResult],
      } = await checkBulkUpload({
        assetBulkUploadCheckDto: { assets: [{ id: item.name, checksum }] },
      });
      if (checkResult.action === AssetUploadAction.Reject && checkResult.assetId) {
        assetId = checkResult.assetId;
      }
    } catch (error) {
      console.error('Error checking duplicate', error);
    }
    if (assetId) {
      await applyTakeoutMetadata(assetId, item, options, true);
      return { assetId, status: 'duplicate' };
    }

    // Build FormData
    const formData = new FormData();
    formData.append('fileCreatedAt', fileCreatedAt);
    formData.append('fileModifiedAt', fileCreatedAt);
    formData.append('isFavorite', String(options.importFavorites && item.metadata?.isFavorite === true));
    // Do not send `duration`: upstream #28003 changed the server DTO to a numeric (ms) field
    // (z.coerce.number().int()), which rejects the old "0:00:00.000000" string as NaN -> 400.
    // The canonical file-uploader omits duration entirely; the server probes it during processing.
    formData.append('assetData', new File([file], item.name, { lastModified: item.lastModified }));

    // Upload
    const response = await uploadRequest<AssetMediaResponseDto>({
      url: getBaseUrl() + '/assets',
      data: formData,
      onUploadProgress: ({ loaded }) => onProgress?.(Math.min(loaded, item.size)),
    });

    assetId = response.data.id;
    const isDuplicate = response.data.status === AssetMediaStatus.Duplicate;
    await applyTakeoutMetadata(assetId, item, options, isDuplicate);
    return { assetId, status: isDuplicate ? 'duplicate' : 'imported' };
  } catch (error) {
    return { assetId, status: 'error', error };
  }
}
