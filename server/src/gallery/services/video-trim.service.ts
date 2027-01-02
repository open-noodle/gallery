import { Injectable } from '@nestjs/common';
import { OnJob } from 'src/decorators.js';
import { SystemConfig } from 'src/dtos/config.dto.js';
import { AssetFileType, JobName, JobStatus, QueueName } from 'src/enum.js';
import { getEditedEncodedVideoPath, getRelativeEditedEncodedVideoPath } from 'src/gallery/utils/storage-keys.js';
import { trimFramePath, trimWorkPath } from 'src/gallery/utils/work-files.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { MediaService } from 'src/services/media.service.js';
import type { JobOf } from 'src/types.js';

type ThumbnailAsset = NonNullable<Awaited<ReturnType<AssetJobRepository['getForGenerateThumbnailJob']>>>;

/**
The video trim job: writes the trimmed encode (`{id}_edited.mp4`) and the edited poster and thumbnails for a video
with a row in `asset_video_trim`, or removes them once the trim is gone. GalleryAssetService queues it on every trim
write, and a thumbnail refresh does for a trimmed video; MediaService hands it the videos the edit-thumbnail job gets.
It extends MediaService for its protected thumbnail and file-sync steps; only its own handler is registered (the job
and event discovery read a service's own prototype).
*/
@Injectable()
export class VideoTrimService extends MediaService {
  @OnJob({ name: JobName.AssetVideoTrimGenerate, queue: QueueName.Editor })
  async handleVideoTrimGenerate({ id }: JobOf<JobName.AssetVideoTrimGenerate>): Promise<JobStatus> {
    // One trim or undo of a video at a time, in all worker processes: they write and delete the same files
    // (issue #743 item 2). Taken before anything is read, because the job before changes the trim's files,
    // and the user may have changed the trim itself while this one waited.
    await using _lock = await this.lockRepository.lock(`video-trim:${id}`);
    const asset = await this.assetJobRepository.getForGenerateThumbnailJob(id);
    const config = await this.getConfig({ withCache: true });

    if (!asset) {
      this.logger.warn(`Thumbnail generation failed for asset ${id}: not found in database or missing metadata`);
      return JobStatus.Failed;
    }

    const trim = await this.videoTrimRepository.get(asset.id);
    if (!trim) {
      // `await`, or the lock is released as soon as the undo starts, and the next trim runs beside it
      return await this.removeTrimmedFiles(asset);
    }

    // For S3 assets, download the original to a local temp file for processing
    await using original = await this.backendMedia.ensureLocalFile(asset.originalPath);
    const { localPath } = original;

    return await this.trimVideo(asset, config, trim, localPath);
  }

  // Trim undo: clean up edited files and regenerate thumbnails from the original
  private async removeTrimmedFiles(asset: ThumbnailAsset): Promise<JobStatus> {
    // asset.files never contains EncodedVideo rows (getForGenerateThumbnailJob only loads
    // thumbnail/preview/fullsize), so the trimmed video has to be looked up. Without this,
    // getForVideo (isEdited DESC) would keep serving the trimmed video after an undo.
    const editedVideo = await this.galleryAssetRepository.getEditedEncodedVideo(asset.id);
    const edited = [...asset.files.filter((file) => file.isEdited), ...(editedVideo ? [editedVideo] : [])];
    if (edited.length > 0) {
      await this.assetRepository.deleteFiles(edited);
      await this.deleteNow(edited.map(({ path }) => path));
    }

    // No row names the video of a trim that failed before its rows were saved, so look at both places where a trim of
    // this video can be stored. Asked first, because the disk backend warns about a file that is not there.
    for (const path of [getEditedEncodedVideoPath(asset), getRelativeEditedEncodedVideoPath(asset)]) {
      if (await this.backendMedia.exists(path).catch(() => false)) {
        await this.deleteNow([path]);
      }
    }

    await this.jobRepository.queue({ name: JobName.AssetGenerateThumbnails, data: { id: asset.id } });
    return JobStatus.Success;
  }

  // Whether a row names a trimmed video. Also true when the database does not answer: that video is not to be deleted.
  private async hasTrimmedVideo(assetId: string): Promise<boolean> {
    try {
      return !!(await this.galleryAssetRepository.getEditedEncodedVideo(assetId));
    } catch {
      return true;
    }
  }

  // Not through a FileDelete job: every trim of a video is stored at the same paths, and such a job
  // could still be waiting when the next trim has written its files there.
  private async deleteNow(paths: string[]): Promise<void> {
    for (const path of paths) {
      try {
        const backend = await this.backendMedia.backendFor(path);
        await backend.delete(path);
      } catch (error) {
        this.logger.warn(`Unable to remove ${path}: ${error}`);
      }
    }
  }

  private async trimVideo(
    asset: ThumbnailAsset,
    config: SystemConfig,
    params: { startTime: number; endTime: number },
    localPath: string,
  ): Promise<JobStatus> {
    const duration = params.endTime - params.startTime;

    // ffmpeg always reads the original. The asset's encoded video is not a candidate:
    // getForGenerateThumbnailJob never loads EncodedVideo rows (asset-job.repository.ts),
    // and on S3 its path would be a relative key ffmpeg cannot open anyway.
    const inputPath = localPath;

    // Output path for edited encoded video in EncodedVideo directory
    const outputPath = getEditedEncodedVideoPath(asset);
    this.storageCore.ensureFolders(outputPath);

    // Trim to a unique temp path, and read the result from there. outputPath can hold the trim that
    // plays now, which a trim that fails has to leave as it was.
    const trimTempPath = trimWorkPath(outputPath);
    try {
      await this.videoTrimRepository.trim(inputPath, trimTempPath, params.startTime, duration);
    } catch (error) {
      this.logger.error(`FFmpeg trim failed for asset ${asset.id}: ${error}`);
      await this.storageRepository.unlink(trimTempPath).catch(() => {});
      return JobStatus.Failed;
    }

    // Every step below can throw. The catch then removes the temp video and the extracted frame, so
    // an error doesn't leak temps on the pod's local disk.
    //
    // The frame path is unique per invocation too: should a worker fail to renew its lock in time,
    // a fixed name would let one job's cleanup unlink the frame another job is still reading
    // (issue #743 item 2).
    const framePath = trimFramePath(outputPath);
    let editedVideoPath: string | undefined;
    try {
      // Re-probe for the actual trimmed duration. It is committed to the DB only after the
      // trimmed video is durably persisted (below), so a mid-op failure can't leave the trim's
      // duration pointing at a video that was never stored.
      const probeResult = await this.mediaRepository.probe(trimTempPath);
      const probedDuration = probeResult.format.duration;
      let newDuration: number;
      if (probedDuration && probedDuration > 0) {
        newDuration = Math.round(probedDuration * 1000);
        this.logger.debug(`Trim: updating duration from probe: ${newDuration} (${probedDuration}s)`);
      } else {
        // Probe didn't return duration — use calculated duration from trim parameters
        newDuration = Math.round((params.endTime - params.startTime) * 1000);
        this.logger.debug(`Trim: probe duration unavailable, using calculated: ${newDuration}`);
      }

      // Extract a frame at ~10% into the trimmed video for thumbnail generation
      const frameTime = duration * 0.1;
      await this.videoTrimRepository.extractFrame(trimTempPath, framePath, frameTime);

      // Generate thumbnail/preview/fullsize from extracted frame
      const thumbnailResult = await this.generateImageThumbnails(
        { ...asset, originalPath: framePath },
        config,
        true,
        framePath,
      );

      // This replaces the trim that plays now and uses up the temp video, so it must come AFTER every
      // step that reads it. It comes before the pictures are uploaded: when the bucket refuses the
      // video, the pictures there still match the trim before.
      const videoBefore = await this.galleryAssetRepository.getEditedEncodedVideo(asset.id);
      editedVideoPath = await this.storeVideo(asset, trimTempPath, outputPath);

      // Clean up temp frame
      await this.storageRepository.unlink(framePath).catch(() => {});

      // Persist output files to S3 if needed
      await this.backendMedia.persistImageFiles(asset, thumbnailResult.files);

      // Sync both edited encoded video and edited thumbnail files
      const editedVideoFile = {
        assetId: asset.id,
        type: AssetFileType.EncodedVideo,
        path: editedVideoPath,
        isEdited: true,
        isProgressive: false,
        isTransparent: false,
      };
      const newFiles = [editedVideoFile, ...thumbnailResult.files];

      await this.syncFiles(
        asset.files.filter((file) => file.isEdited),
        newFiles,
      );
      if (videoBefore && videoBefore.path !== editedVideoPath) {
        // The server was switched between disk and S3 since the trim before
        await this.deleteNow([videoBefore.path]);
      }
      if (editedVideoPath !== outputPath && (await this.storageRepository.checkFileExists(outputPath))) {
        // A migration to S3 leaves its source on the disk by default. One back to disk would fail on that old trim.
        await this.deleteNow([outputPath]);
      }

      // Commit the new duration only now that the trimmed video + files are persisted.
      await this.videoTrimRepository.setDuration(asset.id, newDuration);

      if (
        thumbnailResult.thumbhash &&
        (!asset.thumbhash || Buffer.compare(asset.thumbhash, thumbnailResult.thumbhash) !== 0)
      ) {
        await this.assetRepository.update({ id: asset.id, thumbhash: thumbnailResult.thumbhash });
      }

      return JobStatus.Success;
    } catch (error) {
      // A post-trim step failed. Remove this job's own files only, because outputPath can hold the trim
      // that plays (storeVideo may already have used up the temp video; unlink is best-effort).
      // Rethrow so the job fails.
      this.logger.error(`Trim post-processing failed for asset ${asset.id}: ${error}`);
      await this.storageRepository.unlink(trimTempPath).catch(() => {});
      await this.storageRepository.unlink(framePath).catch(() => {});
      // A first trim has no row yet, and nothing would lead to its video once the asset is deleted
      if (editedVideoPath && !(await this.hasTrimmedVideo(asset.id))) {
        await this.deleteNow([editedVideoPath]);
      }
      throw error;
    }
  }

  // Uploads the trimmed video in S3 mode. On disk it is renamed over the trim before, so that a reader
  // never opens a partial file (issue #743 item 2). Returns the path to save.
  private async storeVideo(asset: ThumbnailAsset, tempPath: string, outputPath: string): Promise<string> {
    const key = getRelativeEditedEncodedVideoPath(asset);
    const storedPath = await this.backendMedia.persistFile(tempPath, key, 'video/mp4');
    if (storedPath !== tempPath) {
      return storedPath;
    }

    await this.storageRepository.rename(tempPath, outputPath);
    return outputPath;
  }
}
