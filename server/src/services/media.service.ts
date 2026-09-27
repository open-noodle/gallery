import { Injectable } from '@nestjs/common';
import AsyncLock from 'async-lock';
import { randomUUID } from 'node:crypto';
import { isAbsolute } from 'node:path';
import type {
  AudioStreamInfo,
  DecodeToBufferOptions,
  GenerateThumbnailOptions,
  ImageDimensions,
  JobItem,
  JobOf,
  VideoFormat,
  VideoInterfaces,
  VideoStreamInfo,
} from 'src/types.js';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { FACE_THUMBNAIL_SIZE } from 'src/constants.js';
import { ImagePathOptions, StorageCore, ThumbnailPathEntity } from 'src/cores/storage.core.js';
import { AssetFile } from 'src/database.js';
import { OnEvent, OnJob } from 'src/decorators.js';
import { ConfigFFmpegDto, SystemConfig } from 'src/dtos/config.dto.js';
import { AssetEditAction, CropParameters, TrimParameters } from 'src/dtos/editing.dto.js';
import {
  AssetFileType,
  AssetType,
  AssetVisibility,
  AudioCodec,
  Colorspace,
  ImageFormat,
  ImmichWorker,
  JobName,
  JobStatus,
  QueueName,
  RawExtractedFormat,
  StorageFolder,
  TranscodeHardwareAcceleration,
  TranscodePolicy,
  TranscodeTarget,
  VideoCodec,
  VideoContainer,
} from 'src/enum.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { BoundingBox } from 'src/repositories/machine-learning.repository.js';
import { EmbeddedImage } from 'src/repositories/media.repository.js';
import { BaseService } from 'src/services/base.service.js';
import { StorageService } from 'src/services/storage.service.js';
import { getAssetFile, getDimensions } from 'src/utils/asset.util.js';
import { tokenizeForSearch } from 'src/utils/database.js';
import { checkFaceVisibility, checkOcrVisibility } from 'src/utils/editor.js';
import { BaseConfig, ThumbnailConfig } from 'src/utils/media.js';
import { mimeTypes } from 'src/utils/mime-types.js';
import { batched, clamp } from 'src/utils/misc.js';
import { getOutputDimensions } from 'src/utils/transform.js';

interface UpsertFileOptions {
  assetId: string;
  type: AssetFileType;
  path: string;
  isEdited: boolean;
  isProgressive: boolean;
  isTransparent: boolean;
}

type ThumbnailAsset = NonNullable<Awaited<ReturnType<AssetJobRepository['getForGenerateThumbnailJob']>>>;

const EMBEDDED_IMAGE_FORMATS: Record<string, RawExtractedFormat> = {
  JpgFromRaw2: RawExtractedFormat.Jpeg,
  JpgFromRaw: RawExtractedFormat.Jpeg,
  PreviewJXL: RawExtractedFormat.Jxl,
  PreviewImage: RawExtractedFormat.Jpeg,
};

//Raw sensor data
const RAW_PHOTOMETRIC_INTERPRETATIONS: ReadonlySet<number | undefined> = new Set([32_803, 34_892]);

@Injectable()
export class MediaService extends BaseService {
  videoInterfaces: VideoInterfaces = { dri: [], mali: false };

  // Serializes video trims per asset id. Rapid re-trims otherwise race: the second
  // job overwrites `{id}_edited.mp4` while the first may still be probing/reading it,
  // and both share the trim output as thumbnail input (issue #743 item 2).
  private videoTrimLock = new AsyncLock();

  @OnEvent({ name: 'AppBootstrap', workers: [ImmichWorker.Microservices] })
  async onBootstrap() {
    this.videoInterfaces = await this.storageCore.getVideoInterfaces();
  }

  /**
   * After generating a file locally, uploads it to S3 if the write backend is S3.
   * Returns the key to store in the DB.
   */
  private async persistFile(localPath: string, relativeKey: string, contentType?: string): Promise<string> {
    const writeBackend = StorageService.getWriteBackend();
    if (!writeBackend || writeBackend instanceof DiskStorageBackend) {
      // Disk mode: the file was already written to the final path
      return localPath;
    }
    // S3 mode: upload the locally-generated file
    const stream = this.storageRepository.createPlainReadStream(localPath);
    await writeBackend.put(relativeKey, stream, { contentType });
    // Clean up local temp file
    await this.storageRepository.unlink(localPath).catch(() => {
      /* ignore */
    });
    return relativeKey;
  }

  /**
   * Persists every generated image file and rewrites its path to the stored location.
   * Every ffmpeg/sharp output path must go through this — forgetting it is how the
   * trim thumbnails ended up unpersisted on S3 (gh#671).
   */
  private async persistImageFiles(asset: ThumbnailAsset, files: UpsertFileOptions[]): Promise<void> {
    for (const file of files) {
      const relativeKey = StorageCore.getRelativeImagePath(asset, {
        fileType: file.type,
        format: file.path.split('.').pop() as ImageFormat,
        isEdited: file.isEdited,
      });
      file.path = await this.persistFile(file.path, relativeKey, mimeTypes.lookup(file.path));
    }
  }

  @OnJob({ name: JobName.AssetGenerateThumbnailsQueueAll, queue: QueueName.ThumbnailGeneration })
  async handleQueueGenerateThumbnails({ force }: JobOf<JobName.AssetGenerateThumbnailsQueueAll>): Promise<JobStatus> {
    const config = await this.getConfig({ withCache: true });

    const isFullsizeEnabled = config.image.fullsize.enabled;
    for await (const assets of batched(
      this.assetJobRepository.streamForThumbnailJob({ force, fullsizeEnabled: isFullsizeEnabled }),
    )) {
      const jobs: JobItem[] = [];
      for (const asset of assets) {
        if (force || !asset.isEdited) {
          jobs.push({ name: JobName.AssetGenerateThumbnails, data: { id: asset.id } });
        }

        if (asset.isEdited) {
          jobs.push({ name: JobName.AssetEditThumbnailGeneration, data: { id: asset.id } });
        }
      }

      await this.jobRepository.queueAll(jobs);
    }

    for await (const people of batched(this.personRepository.getAll(force ? undefined : { thumbnailPath: '' }))) {
      const jobs: JobItem[] = [];
      for (const person of people) {
        const { ownerId, personGroupId } = person;
        if (!person.faceAssetId) {
          const face = await this.personRepository.getRandomFace(personGroupId);
          if (!face) {
            continue;
          }

          await this.personRepository.update({ ownerId, personGroupId, faceAssetId: face.id });
        }

        jobs.push({ name: JobName.PersonGenerateThumbnail, data: { ownerId, personGroupId } });
      }

      await this.jobRepository.queueAll(jobs);
    }

    return JobStatus.Success;
  }

  @OnJob({ name: JobName.FileMigrationQueueAll, queue: QueueName.Migration })
  async handleQueueMigration(): Promise<JobStatus> {
    const { active, waiting } = await this.jobRepository.getJobCounts(QueueName.Migration);
    if (active === 1 && waiting === 0) {
      for (const folder of [StorageFolder.Thumbnails, StorageFolder.EncodedVideo]) {
        const path = StorageCore.getBaseFolder(folder);
        if (await this.storageRepository.checkFileExists(path)) {
          await this.storageRepository.removeEmptyDirs(path);
        }
      }
    }

    for await (const assets of batched(this.assetJobRepository.streamForMigrationJob())) {
      await this.jobRepository.queueAll(
        assets.map((asset) => ({ name: JobName.AssetFileMigration, data: { id: asset.id } })),
      );
    }

    for await (const people of batched(this.personRepository.getAll())) {
      await this.jobRepository.queueAll(
        people.map(({ ownerId, personGroupId }) => ({
          name: JobName.PersonFileMigration,
          data: { ownerId, personGroupId },
        })),
      );
    }

    return JobStatus.Success;
  }

  @OnJob({ name: JobName.AssetFileMigration, queue: QueueName.Migration })
  async handleAssetMigration({ id }: JobOf<JobName.AssetFileMigration>): Promise<JobStatus> {
    const { image } = await this.getConfig({ withCache: true });
    const asset = await this.assetJobRepository.getForMigrationJob(id);
    if (!asset) {
      return JobStatus.Failed;
    }

    if (!asset.originalPath || !isAbsolute(asset.originalPath)) {
      // S3 assets live under relative keys and are managed by the S3 backend, not fs.rename.
      this.logger.debug(`Skipping asset file migration for S3 asset ${id}`);
      return JobStatus.Skipped;
    }

    await this.storageCore.moveAssetImage(asset, AssetFileType.FullSize, image.fullsize.format);
    await this.storageCore.moveAssetImage(asset, AssetFileType.Preview, image.preview.format);
    await this.storageCore.moveAssetImage(asset, AssetFileType.Thumbnail, image.thumbnail.format);
    await this.storageCore.moveAssetVideo(asset);

    return JobStatus.Success;
  }

  @OnJob({ name: JobName.AssetEditThumbnailGeneration, queue: QueueName.Editor })
  async handleAssetEditThumbnailGeneration({ id }: JobOf<JobName.AssetEditThumbnailGeneration>): Promise<JobStatus> {
    const asset = await this.assetJobRepository.getForGenerateThumbnailJob(id);
    const config = await this.getConfig({ withCache: true });

    if (!asset) {
      this.logger.warn(`Thumbnail generation failed for asset ${id}: not found in database or missing metadata`);
      return JobStatus.Failed;
    }

    // For S3 assets, download the original to a local temp file for processing
    const { localPath, cleanup } = await this.ensureLocalFile(asset.originalPath);

    try {
      const trimEdit = asset.edits.find((e) => e.action === AssetEditAction.Trim);

      if (asset.type === AssetType.Video && trimEdit) {
        return await this.videoTrimLock.acquire(asset.id, () =>
          this.handleVideoTrim(asset, config, trimEdit, localPath),
        );
      }

      if (asset.type === AssetType.Video && asset.edits.length === 0) {
        // Video undo path — clean up edited files and regenerate thumbnails from original
        await this.syncFiles(
          asset.files.filter((file) => file.isEdited),
          [],
        );

        // asset.files never contains EncodedVideo rows (getForGenerateThumbnailJob only loads
        // thumbnail/preview/fullsize), so syncFiles cannot see the trimmed video. Without this,
        // getForVideo (isEdited DESC) would keep serving the trimmed video after an undo.
        const editedVideo = await this.assetRepository.getEditedEncodedVideo(asset.id);
        if (editedVideo) {
          await this.assetRepository.deleteFiles([editedVideo]);
          await this.jobRepository.queue({ name: JobName.FileDelete, data: { files: [editedVideo.path] } });
        }

        await this.jobRepository.queue({ name: JobName.AssetGenerateThumbnails, data: { id } });
        return JobStatus.Success;
      }

      const generated = await this.generateEditedThumbnails(asset, config, localPath);

      // Persist output files to S3 if needed
      if (generated?.files) {
        await this.persistImageFiles(asset, generated.files);
      }

      await this.syncFiles(
        asset.files.filter((file) => file.isEdited),
        generated?.files ?? [],
      );

      let thumbhash: Buffer | undefined = generated?.thumbhash;
      if (!thumbhash) {
        const extractedImage = await this.extractOriginalImage(asset, config.image, false, localPath);
        const { info, data, colorspace } = extractedImage;

        thumbhash = await this.mediaRepository.generateThumbhash(
          { data, info },
          { colorspace, processInvalidImages: false, edits: [] },
        );
      }

      if (!asset.thumbhash || Buffer.compare(asset.thumbhash, thumbhash) !== 0) {
        await this.assetRepository.update({ id: asset.id, thumbhash });
      }

      const fullsizeDimensions = generated?.fullsizeDimensions ?? getDimensions(asset.exifInfo!);
      await this.assetRepository.update({ id: asset.id, ...fullsizeDimensions });

      return JobStatus.Success;
    } finally {
      await cleanup();
    }
  }

  private async handleVideoTrim(
    asset: ThumbnailAsset,
    config: SystemConfig,
    trimEdit: ThumbnailAsset['edits'][number],
    localPath: string,
  ): Promise<JobStatus> {
    const params = trimEdit.parameters as TrimParameters & { originalDuration: number };
    const duration = params.endTime - params.startTime;

    // ffmpeg always reads the original. The asset's encoded video is not a candidate:
    // getForGenerateThumbnailJob never loads EncodedVideo rows (asset-job.repository.ts),
    // and on S3 its path would be a relative key ffmpeg cannot open anyway.
    const inputPath = localPath;

    // Output path for edited encoded video in EncodedVideo directory
    const outputPath = StorageCore.getEditedEncodedVideoPath(asset);
    this.storageCore.ensureFolders(outputPath);

    // Trim to a unique temp path and atomically rename into place — ffmpeg writing
    // the final path in place would let a concurrent reader (probe / frame extraction
    // in another worker process) open a partial file (issue #743 item 2).
    const trimTempPath = `${outputPath}.tmp-${randomUUID()}.mp4`;
    try {
      await this.mediaRepository.trim(inputPath, trimTempPath, params.startTime, duration);
      await this.storageRepository.rename(trimTempPath, outputPath);
    } catch (error) {
      this.logger.error(`FFmpeg trim failed for asset ${asset.id}: ${error}`);
      await this.storageRepository.unlink(trimTempPath).catch(() => {});
      return JobStatus.Failed;
    }

    // outputPath is now a locally-written trimmed video. Every step below can throw; on failure
    // the catch removes it (and the extracted frame) so an S3-mode error doesn't leak temps on
    // the pod's local disk — persistFile is what hands ownership of outputPath to the write backend.
    //
    // The frame path is unique per invocation: the in-process trim lock does not cover other
    // worker processes, and a fixed name would let one job's cleanup unlink the frame another
    // job is still reading (issue #743 item 2).
    const framePath = `${outputPath}.frame-${randomUUID()}.jpg`;
    try {
      // Re-probe for the actual trimmed duration. It is committed to the DB only after the
      // trimmed video is durably persisted (below), so a mid-op failure can't leave the asset's
      // duration pointing at a video that was never stored.
      const probeResult = await this.mediaRepository.probe(outputPath);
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
      await this.mediaRepository.extractFrame(outputPath, framePath, frameTime);

      // Generate thumbnail/preview/fullsize from extracted frame
      const thumbnailResult = await this.generateImageThumbnails(
        { ...asset, originalPath: framePath },
        config,
        true,
        framePath,
      );

      // Clean up temp frame
      await this.storageRepository.unlink(framePath).catch(() => {});

      // Persist output files to S3 if needed
      await this.persistImageFiles(asset, thumbnailResult.files);

      // persistFile unlinks the local file after uploading, so this must come AFTER
      // probe() and extractFrame() have read outputPath.
      const editedVideoPath = await this.persistFile(
        outputPath,
        StorageCore.getRelativeEditedEncodedVideoPath(asset),
        'video/mp4',
      );

      // Sync both edited encoded video and edited thumbnail files
      const editedVideoFile: UpsertFileOptions = {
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

      // Commit the new duration only now that the trimmed video + files are persisted.
      await this.assetRepository.update({ id: asset.id, duration: newDuration });

      if (
        thumbnailResult.thumbhash &&
        (!asset.thumbhash || Buffer.compare(asset.thumbhash, thumbnailResult.thumbhash) !== 0)
      ) {
        await this.assetRepository.update({ id: asset.id, thumbhash: thumbnailResult.thumbhash });
      }

      return JobStatus.Success;
    } catch (error) {
      // A post-trim step failed. Remove the local trimmed video + extracted frame so an S3-mode
      // failure doesn't leak temps on local disk (persistFile may already have removed outputPath
      // on the S3 happy path — unlink is best-effort). Rethrow so the job fails and BullMQ retries.
      this.logger.error(`Trim post-processing failed for asset ${asset.id}: ${error}`);
      await this.storageRepository.unlink(outputPath).catch(() => {});
      await this.storageRepository.unlink(framePath).catch(() => {});
      throw error;
    }
  }

  @OnJob({ name: JobName.AssetGenerateThumbnails, queue: QueueName.ThumbnailGeneration })
  async handleGenerateThumbnails({ id }: JobOf<JobName.AssetGenerateThumbnails>): Promise<JobStatus> {
    const asset = await this.assetJobRepository.getForGenerateThumbnailJob(id);
    const config = await this.getConfig({ withCache: true });

    if (!asset) {
      this.logger.warn(`Thumbnail generation failed for asset ${id}: not found in database or missing metadata`);
      return JobStatus.Failed;
    }

    if (asset.visibility === AssetVisibility.Hidden) {
      this.logger.verbose(`Thumbnail generation skipped for asset ${id}: not visible`);
      return JobStatus.Skipped;
    }

    // For S3 assets, download the original to a local temp file for processing
    const { localPath, cleanup } = await this.ensureLocalFile(asset.originalPath);

    try {
      let generated: Awaited<ReturnType<MediaService['generateImageThumbnails']>>;
      if (asset.type === AssetType.Video || asset.originalFileName.toLowerCase().endsWith('.gif')) {
        this.logger.verbose(`Thumbnail generation for video ${id} ${asset.originalPath}`);
        generated = await this.generateVideoThumbnails(asset, config, localPath);
      } else if (asset.type === AssetType.Image) {
        this.logger.verbose(`Thumbnail generation for image ${id} ${asset.originalPath}`);
        generated = await this.generateImageThumbnails(asset, config, false, localPath);
      } else {
        this.logger.warn(`Skipping thumbnail generation for asset ${id}: ${asset.type} is not an image or video`);
        return JobStatus.Skipped;
      }

      // Persist output files to S3 if needed
      await this.persistImageFiles(asset, generated.files);

      const editedGenerated = await this.generateEditedThumbnails(asset, config, localPath);
      if (editedGenerated) {
        await this.persistImageFiles(asset, editedGenerated.files);
        generated.files.push(...editedGenerated.files);
      }

      await this.syncFiles(asset.files, generated.files);
      const thumbhash = editedGenerated?.thumbhash || generated.thumbhash;

      if (!asset.thumbhash || Buffer.compare(asset.thumbhash, thumbhash) !== 0) {
        await this.assetRepository.update({ id: asset.id, thumbhash });
      }

      return JobStatus.Success;
    } finally {
      await cleanup();
    }
  }

  private async extractImage(originalPath: string, minSize: number) {
    let images: EmbeddedImage[];
    try {
      images = await this.mediaRepository.getEmbeddedImages(originalPath, Object.keys(EMBEDDED_IMAGE_FORMATS));
    } catch (error) {
      this.logger.debug(`Could not read embedded images from ${originalPath}: ${error}`);
      return null;
    }

    const candidates = await Promise.all(
      images
        .filter(({ photometricInterpretation }) => !RAW_PHOTOMETRIC_INTERPRETATIONS.has(photometricInterpretation))
        .map(async ({ tag, buffer }) => ({
          buffer,
          format: EMBEDDED_IMAGE_FORMATS[tag],
          size: await this.getImageSize(buffer),
        })),
    );

    const best = candidates.filter(({ size }) => size >= minSize).sort((a, b) => b.size - a.size)[0];
    return best ? { buffer: best.buffer, format: best.format } : null;
  }

  private async decodeImage(thumbSource: string | Buffer, exifInfo: ThumbnailAsset['exifInfo'], targetSize?: number) {
    const { image } = await this.getConfig({ withCache: true });
    const colorspace = this.isSRGB(exifInfo) ? Colorspace.Srgb : image.colorspace;
    const decodeOptions: DecodeToBufferOptions = {
      colorspace,
      processInvalidImages: process.env.IMMICH_PROCESS_INVALID_IMAGES === 'true',
      size: targetSize,
      orientation: exifInfo.orientation ? Number(exifInfo.orientation) : undefined,
    };

    const { info, data } = await this.mediaRepository.decodeImage(thumbSource, decodeOptions);
    return { info, data, colorspace };
  }

  private async extractOriginalImage(
    asset: ThumbnailAsset,
    image: SystemConfig['image'],
    useEdits = false,
    localOriginalPath?: string,
  ) {
    const inputPath = localOriginalPath ?? asset.originalPath;
    const extractEmbedded = image.extractEmbedded && mimeTypes.isRaw(asset.originalFileName);
    const extracted = extractEmbedded ? await this.extractImage(inputPath, image.preview.size) : null;
    const generateFullsize =
      ((image.fullsize.enabled || asset.exifInfo.projectionType === 'EQUIRECTANGULAR') &&
        !mimeTypes.isWebSupportedImage(asset.originalPath)) ||
      useEdits;
    const convertFullsize = generateFullsize && (!extracted || !mimeTypes.isWebSupportedImage(` .${extracted.format}`));

    const thumbSource = extracted ? extracted.buffer : inputPath;
    const { data, info, colorspace } = await this.decodeImage(
      thumbSource,
      // only specify orientation to extracted images which don't have EXIF orientation data
      // or it can double rotate the image
      extracted ? asset.exifInfo : { ...asset.exifInfo, orientation: null },
      convertFullsize ? undefined : image.preview.size,
    );

    let isTransparent = false;
    if (!extracted && mimeTypes.canBeTransparent(asset.originalPath)) {
      ({ isTransparent } = await this.mediaRepository.getImageMetadata(inputPath));
    }

    return {
      extracted,
      data,
      info,
      colorspace,
      convertFullsize,
      generateFullsize,
      isTransparent,
    };
  }

  private async generateImageThumbnails(
    asset: ThumbnailAsset,
    { image }: SystemConfig,
    useEdits: boolean = false,
    localOriginalPath?: string,
  ) {
    // Handle embedded preview extraction for RAW files
    const extractedImage = await this.extractOriginalImage(asset, image, useEdits, localOriginalPath);
    const { info, data, colorspace, generateFullsize, convertFullsize, extracted, isTransparent } = extractedImage;

    const previewFormat = image.preview.format;
    this.warnOnTransparencyLoss(isTransparent, previewFormat, asset.id);

    const thumbnailFormat = image.thumbnail.format;
    this.warnOnTransparencyLoss(isTransparent, thumbnailFormat, asset.id);

    const previewFile = this.getImageFile(asset, {
      fileType: AssetFileType.Preview,
      format: previewFormat,
      isEdited: useEdits,
      isProgressive: !!image.preview.progressive && previewFormat !== ImageFormat.Webp,
      isTransparent,
    });
    const thumbnailFile = this.getImageFile(asset, {
      fileType: AssetFileType.Thumbnail,
      format: thumbnailFormat,
      isEdited: useEdits,
      isProgressive: !!image.thumbnail.progressive && thumbnailFormat !== ImageFormat.Webp,
      isTransparent,
    });
    this.storageCore.ensureFolders(previewFile.path);

    // generate final images
    const decoded = { data, info };
    const baseOptions = { colorspace, processInvalidImages: false, edits: useEdits ? asset.edits : [] };
    const thumbnailOptions = { ...image.thumbnail, ...baseOptions, format: thumbnailFormat };
    const previewOptions = { ...image.preview, ...baseOptions, format: previewFormat };
    const promises = [
      this.mediaRepository.generateThumbhash(decoded, baseOptions),
      this.mediaRepository.generateThumbnail(decoded, thumbnailOptions, thumbnailFile.path),
      this.mediaRepository.generateThumbnail(decoded, previewOptions, previewFile.path),
    ];

    let fullsizeFile: UpsertFileOptions | undefined;
    if (convertFullsize) {
      const fullsizeFormat = image.fullsize.format;
      this.warnOnTransparencyLoss(isTransparent, fullsizeFormat, asset.id);
      // convert a new fullsize image from the same source as the thumbnail
      fullsizeFile = this.getImageFile(asset, {
        fileType: AssetFileType.FullSize,
        format: fullsizeFormat,
        isEdited: useEdits,
        isProgressive: !!image.fullsize.progressive && fullsizeFormat !== ImageFormat.Webp,
        isTransparent,
      });
      const fullsizeOptions = {
        ...baseOptions,
        format: fullsizeFormat,
        quality: image.fullsize.quality,
        progressive: image.fullsize.progressive,
      };
      promises.push(this.mediaRepository.generateThumbnail(decoded, fullsizeOptions, fullsizeFile.path));
    } else if (generateFullsize && extracted && extracted.format === RawExtractedFormat.Jpeg) {
      fullsizeFile = this.getImageFile(asset, {
        fileType: AssetFileType.FullSize,
        format: extracted.format,
        isEdited: false,
        isProgressive: !!image.fullsize.progressive && image.fullsize.format !== ImageFormat.Webp,
        isTransparent,
      });
      this.storageCore.ensureFolders(fullsizeFile.path);

      // Write the buffer to disk with essential EXIF data
      await this.storageRepository.createOrOverwriteFile(fullsizeFile.path, extracted.buffer);
      await this.mediaRepository.writeExif(
        {
          orientation: asset.exifInfo.orientation,
          colorspace: asset.exifInfo.colorspace,
        },
        fullsizeFile.path,
      );
    }

    const outputs = await Promise.all(promises);

    if (asset.exifInfo.projectionType === 'EQUIRECTANGULAR') {
      const copySource = localOriginalPath ?? asset.originalPath;
      const promises = [
        this.mediaRepository.copyTagGroup('XMP-GPano', copySource, previewFile.path),
        fullsizeFile
          ? this.mediaRepository.copyTagGroup('XMP-GPano', copySource, fullsizeFile.path)
          : Promise.resolve(),
      ];
      await Promise.all(promises);
    }

    const decodedDimensions = { width: info.width, height: info.height };
    const fullsizeDimensions = useEdits ? getOutputDimensions(asset.edits, decodedDimensions) : decodedDimensions;

    return {
      files: fullsizeFile ? [previewFile, thumbnailFile, fullsizeFile] : [previewFile, thumbnailFile],
      thumbhash: outputs[0] as Buffer,
      fullsizeDimensions,
    };
  }

  @OnJob({ name: JobName.PersonGenerateThumbnail, queue: QueueName.ThumbnailGeneration })
  async handleGeneratePersonThumbnail({
    ownerId,
    personGroupId,
  }: JobOf<JobName.PersonGenerateThumbnail>): Promise<JobStatus> {
    const { image } = await this.getConfig({ withCache: true });
    const data = await this.personRepository.getDataForThumbnailGenerationJob({ ownerId, personGroupId });
    if (!data) {
      this.logger.error(`Could not generate person thumbnail for ${personGroupId}: missing data`);
      return JobStatus.Failed;
    }

    const { x1, y1, x2, y2, oldWidth, oldHeight, exifOrientation, previewPath, originalPath } = data;

    // For S3 assets, download to local temp files for processing
    const originalLocal = await this.ensureLocalFile(originalPath);
    const previewLocal = previewPath ? await this.ensureLocalFile(previewPath) : undefined;

    try {
      let inputImage: string | Buffer;
      if (data.type === AssetType.Video) {
        if (!previewLocal?.localPath) {
          this.logger.error(`Could not generate person thumbnail for video ${personGroupId}: missing preview path`);
          return JobStatus.Failed;
        }
        inputImage = previewLocal.localPath;
      } else if (image.extractEmbedded && mimeTypes.isRaw(originalPath)) {
        const extracted = await this.extractImage(originalLocal.localPath, image.preview.size);
        inputImage = extracted ? extracted.buffer : originalLocal.localPath;
      } else {
        inputImage = originalLocal.localPath;
      }

      const decoded = await this.mediaRepository.decodeImage(inputImage, {
        colorspace: image.colorspace,
        processInvalidImages: process.env.IMMICH_PROCESS_INVALID_IMAGES === 'true',
        // if this is an extracted image, it may not have orientation metadata
        orientation: Buffer.isBuffer(inputImage) && exifOrientation ? Number(exifOrientation) : undefined,
      });

      const thumbnailPath = StorageCore.getPersonThumbnailPath({ ownerId, personGroupId });
      this.storageCore.ensureFolders(thumbnailPath);

      const thumbnailOptions: GenerateThumbnailOptions = {
        colorspace: image.colorspace,
        format: ImageFormat.Jpeg,
        quality: image.thumbnail.quality,
        progressive: false,
        processInvalidImages: false,
        size: FACE_THUMBNAIL_SIZE,
        edits: [
          {
            action: AssetEditAction.Crop,
            parameters: this.getCrop(
              {
                old: { width: oldWidth, height: oldHeight },
                new: { width: decoded.info.width, height: decoded.info.height },
              },
              { x1, y1, x2, y2 },
            ),
          },
        ],
      };

      await this.mediaRepository.generateThumbnail(decoded, thumbnailOptions, thumbnailPath);

      // Persist person thumbnail to S3 if needed
      const relativeKey = StorageCore.getRelativePersonThumbnailPath({ ownerId, personGroupId });
      const finalPath = await this.persistFile(thumbnailPath, relativeKey, 'image/jpeg');

      await this.personRepository.update({ ownerId, personGroupId, thumbnailPath: finalPath });

      return JobStatus.Success;
    } finally {
      await originalLocal.cleanup();
      await previewLocal?.cleanup();
    }
  }

  private getCrop(
    dims: { old: ImageDimensions; new: ImageDimensions },
    { x1, y1, x2, y2 }: BoundingBox,
  ): CropParameters {
    // face bounding boxes can spill outside the image dimensions
    const clampedX1 = clamp(x1, 0, dims.old.width);
    const clampedY1 = clamp(y1, 0, dims.old.height);
    const clampedX2 = clamp(x2, 0, dims.old.width);
    const clampedY2 = clamp(y2, 0, dims.old.height);

    const widthScale = dims.new.width / dims.old.width;
    const heightScale = dims.new.height / dims.old.height;

    const halfWidth = (widthScale * (clampedX2 - clampedX1)) / 2;
    const halfHeight = (heightScale * (clampedY2 - clampedY1)) / 2;

    const middleX = Math.round(widthScale * clampedX1 + halfWidth);
    const middleY = Math.round(heightScale * clampedY1 + halfHeight);

    // zoom out 10%
    const targetHalfSize = Math.floor(Math.max(halfWidth, halfHeight) * 1.1);

    // get the longest distance from the center of the image without overflowing
    const newHalfSize = Math.min(
      middleX - Math.max(0, middleX - targetHalfSize),
      middleY - Math.max(0, middleY - targetHalfSize),
      Math.min(dims.new.width - 1, middleX + targetHalfSize) - middleX,
      Math.min(dims.new.height - 1, middleY + targetHalfSize) - middleY,
    );

    return {
      x: middleX - newHalfSize,
      y: middleY - newHalfSize,
      width: newHalfSize * 2,
      height: newHalfSize * 2,
    };
  }

  private async generateVideoThumbnails(
    asset: ThumbnailAsset,
    { ffmpeg, image }: SystemConfig,
    localOriginalPath?: string,
  ) {
    const inputPath = localOriginalPath ?? asset.originalPath;
    const previewFile = this.getImageFile(asset, {
      fileType: AssetFileType.Preview,
      format: image.preview.format,
      isEdited: false,
      isProgressive: false,
      isTransparent: false,
    });
    const thumbnailFile = this.getImageFile(asset, {
      fileType: AssetFileType.Thumbnail,
      format: image.thumbnail.format,
      isEdited: false,
      isProgressive: false,
      isTransparent: false,
    });
    this.storageCore.ensureFolders(previewFile.path);

    const { videoStream, format } = asset;
    if (!videoStream || !format) {
      throw new Error(`Missing video metadata for asset ${asset.id}`);
    }

    const previewConfig = ThumbnailConfig.create({ ...ffmpeg, targetResolution: image.preview.size.toString() });
    const thumbConfig = ThumbnailConfig.create({ ...ffmpeg, targetResolution: image.thumbnail.size.toString() });
    const previewOptions = previewConfig.getCommand(TranscodeTarget.Video, videoStream, undefined, format ?? undefined);
    const thumbnailOptions = thumbConfig.getCommand(TranscodeTarget.Video, videoStream, undefined, format ?? undefined);

    await this.mediaRepository.transcode(inputPath, previewFile.path, previewOptions);
    await this.mediaRepository.transcode(inputPath, thumbnailFile.path, thumbnailOptions);

    const processInvalidImages = process.env.IMMICH_PROCESS_INVALID_IMAGES === 'true';
    const preview = await this.mediaRepository.decodeImage(previewFile.path, {
      colorspace: image.colorspace,
      processInvalidImages,
    });
    const thumbhash = await this.mediaRepository.generateThumbhash(preview, {
      colorspace: image.colorspace,
      processInvalidImages,
    });

    return {
      files: [previewFile, thumbnailFile],
      thumbhash,
      fullsizeDimensions: { width: videoStream.width, height: videoStream.height },
    };
  }

  @OnJob({ name: JobName.AssetEncodeVideoQueueAll, queue: QueueName.VideoConversion })
  async handleQueueVideoConversion(job: JobOf<JobName.AssetEncodeVideoQueueAll>): Promise<JobStatus> {
    const { force } = job;

    for await (const assets of batched(this.assetJobRepository.streamForVideoConversion(force))) {
      await this.jobRepository.queueAll(
        assets.map((asset) => ({ name: JobName.AssetEncodeVideo, data: { id: asset.id } })),
      );
    }

    return JobStatus.Success;
  }

  @OnJob({ name: JobName.AssetEncodeVideo, queue: QueueName.VideoConversion })
  async handleVideoConversion({ id }: JobOf<JobName.AssetEncodeVideo>): Promise<JobStatus> {
    const asset = await this.assetJobRepository.getForVideoConversion(id);
    if (!asset) {
      return JobStatus.Failed;
    }

    // For S3 assets, download the original to a local temp file for processing
    const { localPath: input, cleanup } = await this.ensureLocalFile(asset.originalPath);
    const output = StorageCore.getEncodedVideoPath(asset);
    this.storageCore.ensureFolders(output);

    try {
      const { videoStream, format } = asset;
      const audioStream = asset.audioStream ?? undefined;
      if (!videoStream || !format) {
        this.logger.warn(`Skipped transcoding for asset ${asset.id}: missing metadata; re-run extraction first`);
        return JobStatus.Failed;
      }
      if (!videoStream.height || !videoStream.width) {
        this.logger.warn(`Skipped transcoding for asset ${asset.id}: no video dimensions`);
        return JobStatus.Failed;
      }

      let { ffmpeg } = await this.getConfig({ withCache: true });
      const target = this.getTranscodeTarget(ffmpeg, videoStream, audioStream);
      if (target === TranscodeTarget.None && !this.isRemuxRequired(ffmpeg, format)) {
        const encodedVideo = getAssetFile(asset.files, AssetFileType.EncodedVideo, { isEdited: false });
        if (encodedVideo) {
          this.logger.log(`Transcoded video exists for asset ${asset.id}, but is no longer required. Deleting...`);
          await this.jobRepository.queue({ name: JobName.FileDelete, data: { files: [encodedVideo.path] } });
          await this.assetRepository.deleteFiles([encodedVideo]);
        } else {
          this.logger.verbose(`Asset ${asset.id} does not require transcoding based on current policy, skipping`);
        }

        return JobStatus.Skipped;
      }

      const command = BaseConfig.create(ffmpeg, this.videoInterfaces).getCommand(target, videoStream, audioStream);
      if (ffmpeg.accel === TranscodeHardwareAcceleration.Disabled) {
        this.logger.log(`Transcoding video ${asset.id} without hardware acceleration`);
      } else {
        this.logger.log(
          `Transcoding video ${asset.id} with ${ffmpeg.accel.toUpperCase()}-accelerated encoding and${ffmpeg.accelDecode ? '' : ' software'} decoding`,
        );
      }

      try {
        await this.mediaRepository.transcode(input, output, command);
      } catch (error: any) {
        this.logger.error(`Error occurred during transcoding: ${error.message}`);
        if (ffmpeg.accel === TranscodeHardwareAcceleration.Disabled) {
          return JobStatus.Failed;
        }

        let partialFallbackSuccess = false;
        if (ffmpeg.accelDecode) {
          try {
            this.logger.error(`Retrying with ${ffmpeg.accel.toUpperCase()}-accelerated encoding and software decoding`);
            ffmpeg = { ...ffmpeg, accelDecode: false };
            const command = BaseConfig.create(ffmpeg, this.videoInterfaces).getCommand(
              target,
              videoStream,
              audioStream,
            );
            await this.mediaRepository.transcode(input, output, command);
            partialFallbackSuccess = true;
          } catch (error: any) {
            this.logger.error(`Error occurred during transcoding: ${error.message}`);
          }
        }

        if (!partialFallbackSuccess) {
          this.logger.error(`Retrying with ${ffmpeg.accel.toUpperCase()} acceleration disabled`);
          ffmpeg = { ...ffmpeg, accel: TranscodeHardwareAcceleration.Disabled };
          const command = BaseConfig.create(ffmpeg, this.videoInterfaces).getCommand(target, videoStream, audioStream);
          await this.mediaRepository.transcode(input, output, command);
        }
      }

      this.logger.log(`Successfully encoded ${asset.id}`);

      // Persist encoded video to S3 if needed
      const relativeKey = StorageCore.getRelativeEncodedVideoPath(asset);
      const finalPath = await this.persistFile(output, relativeKey, 'video/mp4');

      await this.assetRepository.upsertFile({
        assetId: asset.id,
        type: AssetFileType.EncodedVideo,
        path: finalPath,
        isEdited: false,
      });

      return JobStatus.Success;
    } finally {
      await cleanup();
    }
  }

  private getTranscodeTarget(
    config: ConfigFFmpegDto,
    videoStream: VideoStreamInfo,
    audioStream?: AudioStreamInfo,
  ): TranscodeTarget {
    const isAudioTranscodeRequired = this.isAudioTranscodeRequired(config, audioStream);
    const isVideoTranscodeRequired = this.isVideoTranscodeRequired(config, videoStream);

    if (isAudioTranscodeRequired && isVideoTranscodeRequired) {
      return TranscodeTarget.All;
    }

    if (isAudioTranscodeRequired) {
      return TranscodeTarget.Audio;
    }

    if (isVideoTranscodeRequired) {
      return TranscodeTarget.Video;
    }

    return TranscodeTarget.None;
  }

  private isAudioTranscodeRequired(ffmpegConfig: ConfigFFmpegDto, stream?: AudioStreamInfo): boolean {
    if (!stream) {
      return false;
    }

    switch (ffmpegConfig.transcode) {
      case TranscodePolicy.Disabled: {
        return false;
      }
      case TranscodePolicy.All: {
        return true;
      }
      case TranscodePolicy.Required:
      case TranscodePolicy.Optimal:
      case TranscodePolicy.Bitrate: {
        return !ffmpegConfig.acceptedAudioCodecs.includes(stream.codecName as AudioCodec);
      }
      default: {
        throw new Error(`Unsupported transcode policy: ${ffmpegConfig.transcode}`);
      }
    }
  }

  private isVideoTranscodeRequired(ffmpegConfig: ConfigFFmpegDto, stream: VideoStreamInfo): boolean {
    const scalingEnabled = ffmpegConfig.targetResolution !== 'original';
    const targetRes = Number.parseInt(ffmpegConfig.targetResolution);
    const isLargerThanTargetRes = scalingEnabled && Math.min(stream.height, stream.width) > targetRes;
    const maxBitrate = this.parseBitrateToBps(ffmpegConfig.maxBitrate);
    const isLargerThanTargetBitrate = maxBitrate > 0 && stream.bitrate > maxBitrate;

    const isTargetVideoCodec = ffmpegConfig.acceptedVideoCodecs.includes(stream.codecName as VideoCodec);
    const isRequired = !isTargetVideoCodec || !stream.pixelFormat.endsWith('420p');

    switch (ffmpegConfig.transcode) {
      case TranscodePolicy.Disabled: {
        return false;
      }
      case TranscodePolicy.All: {
        return true;
      }
      case TranscodePolicy.Required: {
        return isRequired;
      }
      case TranscodePolicy.Optimal: {
        return isRequired || isLargerThanTargetRes;
      }
      case TranscodePolicy.Bitrate: {
        return isRequired || isLargerThanTargetBitrate;
      }
      default: {
        throw new Error(`Unsupported transcode policy: ${ffmpegConfig.transcode}`);
      }
    }
  }

  private isRemuxRequired(
    ffmpegConfig: ConfigFFmpegDto,
    { formatName, formatLongName, isFragmented }: VideoFormat,
  ): boolean {
    if (ffmpegConfig.transcode === TranscodePolicy.Disabled) {
      return false;
    }

    const formatLongNameMapping: Record<string, VideoContainer> = {
      'QuickTime / MOV': VideoContainer.Mov,
      'Matroska / WebM': VideoContainer.Webm,
    };

    const name = (formatLongName ? formatLongNameMapping[formatLongName] : undefined) ?? (formatName as VideoContainer);

    return isFragmented || (name !== VideoContainer.Mp4 && !ffmpegConfig.acceptedContainers.includes(name));
  }

  isSRGB({
    colorspace,
    profileDescription,
    bitsPerSample,
  }: {
    colorspace: string | null;
    profileDescription: string | null;
    bitsPerSample: number | null;
  }): boolean {
    if (colorspace || profileDescription) {
      return [colorspace, profileDescription].some((s) => s?.toLowerCase().includes('srgb'));
    }
    if (bitsPerSample) {
      // assume sRGB for 8-bit images with no color profile or colorspace metadata
      return bitsPerSample === 8;
    }
    // assume sRGB for images with no relevant metadata
    return true;
  }

  private parseBitrateToBps(bitrateString: string) {
    const bitrateValue = Number.parseInt(bitrateString);

    if (Number.isNaN(bitrateValue)) {
      this.logger.log(`Maximum bitrate '${bitrateString} is not a number and will be ignored.`);
      return 0;
    }

    if (bitrateString.toLowerCase().endsWith('k')) {
      return bitrateValue * 1000; // Kilobits per second to bits per second
    }
    if (bitrateString.toLowerCase().endsWith('m')) {
      return bitrateValue * 1_000_000; // Megabits per second to bits per second
    }
    return bitrateValue;
  }

  private async getImageSize(image: Buffer) {
    try {
      const { width, height } = await this.mediaRepository.getImageMetadata(image);
      return Math.min(width, height);
    } catch (error) {
      this.logger.debug(`Could not read embedded image dimensions: ${error}`);
      return 0;
    }
  }

  private async syncFiles(
    oldFiles: (AssetFile & { isProgressive: boolean; isTransparent: boolean })[],
    newFiles: UpsertFileOptions[],
  ) {
    const toUpsert: UpsertFileOptions[] = [];
    const pathsToDelete: string[] = [];
    const toDelete = new Set(oldFiles);

    for (const newFile of newFiles) {
      const existingFile = oldFiles.find((file) => file.type === newFile.type && file.isEdited === newFile.isEdited);
      if (existingFile) {
        toDelete.delete(existingFile);
      }

      // upsert new file path
      // eslint-disable-next-line unicorn/prefer-continue
      if (
        existingFile?.path !== newFile.path ||
        existingFile.isProgressive !== newFile.isProgressive ||
        existingFile.isTransparent !== newFile.isTransparent
      ) {
        toUpsert.push(newFile);

        // delete old file from disk
        if (existingFile && existingFile.path !== newFile.path) {
          this.logger.debug(
            `Deleting old ${newFile.type} image for asset ${newFile.assetId} in favor of a replacement`,
          );
          pathsToDelete.push(existingFile.path);
        }
      }
    }

    if (toUpsert.length > 0) {
      await this.assetRepository.upsertFiles(toUpsert);
    }

    if (toDelete.size > 0) {
      const toDeleteArray = [...toDelete];
      for (const file of toDeleteArray) {
        pathsToDelete.push(file.path);
      }
      await this.assetRepository.deleteFiles(toDeleteArray);
    }

    if (pathsToDelete.length > 0) {
      await this.jobRepository.queue({ name: JobName.FileDelete, data: { files: pathsToDelete } });
    }
  }

  private async generateEditedThumbnails(asset: ThumbnailAsset, config: SystemConfig, localOriginalPath?: string) {
    if (asset.type !== AssetType.Image || (asset.files.length === 0 && asset.edits.length === 0)) {
      return;
    }

    const generated =
      asset.edits.length > 0 ? await this.generateImageThumbnails(asset, config, true, localOriginalPath) : undefined;

    const crop = asset.edits.find((e) => e.action === AssetEditAction.Crop);
    const cropBox = crop
      ? {
          x1: crop.parameters.x,
          y1: crop.parameters.y,
          x2: crop.parameters.x + crop.parameters.width,
          y2: crop.parameters.y + crop.parameters.height,
        }
      : undefined;

    const originalDimensions = getDimensions(asset.exifInfo!);
    const assetFaces = await this.personRepository.getFaces(asset.id, { viewingUserId: asset.ownerId });
    const ocrData = await this.ocrRepository.getByAssetId(asset.id, {});

    const faceStatuses = checkFaceVisibility(assetFaces, originalDimensions, cropBox);
    await this.personRepository.updateVisibility(faceStatuses.visible, faceStatuses.hidden);

    const ocrStatuses = checkOcrVisibility(ocrData, originalDimensions, cropBox);
    const searchText = (cropBox ? ocrStatuses.visible : ocrData)
      .flatMap(({ text }) => tokenizeForSearch(text))
      .join(' ');
    await this.ocrRepository.updateOcrVisibilities(asset.id, ocrStatuses.visible, ocrStatuses.hidden, searchText);

    return generated;
  }

  private warnOnTransparencyLoss(isTransparent: boolean, format: ImageFormat, assetId: string) {
    if (isTransparent && format === ImageFormat.Jpeg) {
      this.logger.warn(
        `Asset ${assetId} has transparency but the configured format is ${format} which does not support it, consider using a format that does, such as ${ImageFormat.Webp}`,
      );
    }
  }

  private getImageFile(
    asset: ThumbnailPathEntity,
    options: ImagePathOptions & { isProgressive: boolean; isTransparent: boolean },
  ) {
    const path = StorageCore.getImagePath(asset, options);
    return {
      assetId: asset.id,
      type: options.fileType,
      path,
      isEdited: options.isEdited,
      isProgressive: options.isProgressive,
      isTransparent: options.isTransparent,
    };
  }
}
