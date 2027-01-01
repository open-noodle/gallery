import { AssetType } from 'src/enum.js';
import type { AssetJobRepository } from 'src/repositories/asset-job.repository.js';

export type ThumbnailAsset = NonNullable<Awaited<ReturnType<AssetJobRepository['getForGenerateThumbnailJob']>>>;
export type GeneratedThumbnails = {
  files: (Omit<ThumbnailAsset['files'][number], 'id'> & { assetId: string })[];
  thumbhash: Buffer;
};

/**
Adds the edited files and the thumbhash of a trimmed video to what its thumbnail job generated. That job makes a photo's
edited files again, but a video's are its trim's, which only VideoTrimService makes and removes. The job deletes every
file it does not name, and would take them for leftovers.
*/
export const keepTrimmedFiles = <T extends GeneratedThumbnails>(asset: ThumbnailAsset, generated: T): T => {
  const trimmed = asset.type === AssetType.Video ? asset.files.filter((file) => file.isEdited) : [];
  if (trimmed.length === 0) {
    return generated;
  }

  return {
    ...generated,
    files: [...generated.files, ...trimmed.map((file) => ({ ...file, assetId: asset.id }))],
    thumbhash: asset.thumbhash ?? generated.thumbhash,
  };
};
