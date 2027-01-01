import { AssetJobName, AssetJobsDto } from 'src/dtos/asset.dto.js';
import { AssetType, JobName } from 'src/enum.js';
import type { VideoTrimRepository } from 'src/gallery/repositories/video-trim.repository.js';
import type { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import type { AssetRepository } from 'src/repositories/asset.repository.js';
import type { JobRepository } from 'src/repositories/job.repository.js';
import type { JobItem } from 'src/types.js';

export type ThumbnailAsset = NonNullable<Awaited<ReturnType<AssetJobRepository['getForGenerateThumbnailJob']>>>;
export type GeneratedThumbnails = {
  files: (Omit<ThumbnailAsset['files'][number], 'id'> & { assetId: string })[];
  thumbhash: Buffer;
};
type TrimFileRepositories = {
  jobRepository: JobRepository;
  videoTrimRepository: VideoTrimRepository;
};

// A video's edited files are those of its trim, and only VideoTrimService makes and removes them. Immich's thumbnail job
// makes a photo's edited files again, but not a video's, and it deletes every file it does not name.

/**
What the thumbnail job has to save for a video: what it generated, and the edited files as they are. The thumbhash stays
as it is too while there is a trim, because the trim job saves that one.
Edited files without a trim are left over from one that was undone. The trim job removes those, since it alone can do it
without hitting the files of the next trim, which are stored at the same paths.
*/
export const keepTrimmedFiles = async <T extends GeneratedThumbnails>(
  { jobRepository, videoTrimRepository }: TrimFileRepositories,
  asset: ThumbnailAsset,
  generated: T,
): Promise<T> => {
  if (asset.type !== AssetType.Video) {
    return generated;
  }

  const edited = asset.files.filter((file) => file.isEdited);
  const files = [...generated.files, ...edited.map((file) => ({ ...file, assetId: asset.id }))];
  if (await videoTrimRepository.get(asset.id)) {
    // undefined is not saved: the trim job may have saved a first thumbhash since this job read the asset
    return { ...generated, files, thumbhash: asset.thumbhash ?? (undefined as never) };
  }

  if (edited.length > 0) {
    await jobRepository.queue({ name: JobName.AssetVideoTrimGenerate, data: { id: asset.id } });
  }
  return { ...generated, files };
};

/**
What "Refresh thumbnails" queues besides the thumbnail job, which leaves a trim's files as they are. As with "All", the
trims are made again too, so a refresh repairs one whose files are missing or out of date. It queues the trim job itself:
the edit job only passes a video on to it, and clients are told that the edit is ready as soon as that job ends.
*/
export const getRefreshTrimJobs = async (
  assetRepository: AssetRepository,
  { name, assetIds }: AssetJobsDto,
): Promise<JobItem[]> => {
  if (name !== AssetJobName.REGENERATE_THUMBNAIL) {
    return [];
  }

  const assets = await assetRepository.getByIds(assetIds);
  return assets
    .filter(({ type, isEdited }) => type === AssetType.Video && isEdited)
    .map(({ id }) => ({ name: JobName.AssetVideoTrimGenerate, data: { id } }));
};
