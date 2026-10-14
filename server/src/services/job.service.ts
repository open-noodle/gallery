import { BadRequestException, Injectable } from '@nestjs/common';
import type { JobItem } from 'src/types.js';
import { OnEvent, OnJob } from 'src/decorators.js';
import { mapAsset } from 'src/dtos/asset-response.dto.js';
import { AssetEditAction } from 'src/dtos/editing.dto.js';
import { JobCreateDto } from 'src/dtos/job.dto.js';
import {
  AssetType,
  AssetVisibility,
  IntegrityReport,
  JobName,
  JobStatus,
  ManualJobName,
  QueueName,
  SystemMetadataKey,
} from 'src/enum.js';
import { ArgsOf } from 'src/repositories/event.repository.js';
import { BaseService } from 'src/services/base.service.js';
import { hexOrBufferToBase64 } from 'src/utils/bytes.js';
import { isFaceSuggestionEnabled } from 'src/utils/misc.js';

const asJobItem = (dto: JobCreateDto): JobItem => {
  switch (dto.name) {
    case ManualJobName.TagCleanup: {
      return { name: JobName.TagCleanup };
    }

    case ManualJobName.PersonCleanup: {
      return { name: JobName.PersonCleanup };
    }

    case ManualJobName.UserCleanup: {
      return { name: JobName.UserDeleteCheck };
    }

    case ManualJobName.MemoryCleanup: {
      return { name: JobName.MemoryCleanup };
    }

    case ManualJobName.MemoryCreate: {
      return { name: JobName.MemoryGenerate };
    }

    case ManualJobName.BackupDatabase: {
      return { name: JobName.DatabaseBackup };
    }

    case ManualJobName.IntegrityMissingFiles: {
      return { name: JobName.IntegrityMissingFilesQueueAll };
    }

    case ManualJobName.IntegrityUntrackedFiles: {
      return { name: JobName.IntegrityUntrackedFilesQueueAll };
    }

    case ManualJobName.IntegrityChecksumFiles: {
      return { name: JobName.IntegrityChecksumFiles };
    }

    case ManualJobName.IntegrityMissingFilesRefresh: {
      return { name: JobName.IntegrityMissingFilesQueueAll, data: { refreshOnly: true } };
    }

    case ManualJobName.IntegrityUntrackedFilesRefresh: {
      return { name: JobName.IntegrityUntrackedFilesQueueAll, data: { refreshOnly: true } };
    }

    case ManualJobName.IntegrityChecksumFilesRefresh: {
      return { name: JobName.IntegrityChecksumFiles, data: { refreshOnly: true } };
    }

    case ManualJobName.IntegrityMissingFilesDeleteAll: {
      return { name: JobName.IntegrityDeleteReportType, data: { type: IntegrityReport.MissingFile } };
    }

    case ManualJobName.IntegrityUntrackedFilesDeleteAll: {
      return { name: JobName.IntegrityDeleteReportType, data: { type: IntegrityReport.UntrackedFile } };
    }

    case ManualJobName.IntegrityChecksumFilesDeleteAll: {
      return { name: JobName.IntegrityDeleteReportType, data: { type: IntegrityReport.ChecksumFail } };
    }

    case ManualJobName.FaceIdentityBackfill: {
      return { name: JobName.FaceIdentityBackfill, data: {} };
    }

    case ManualJobName.FaceSuggestionMaintenance: {
      return { name: JobName.FaceSuggestionMaintenance, data: {} };
    }

    case ManualJobName.SharedSpacePersonMetadataBackfill: {
      return { name: JobName.SharedSpacePersonMetadataBackfill, data: {} };
    }

    default: {
      throw new BadRequestException('Invalid job name');
    }
  }
};

@Injectable()
export class JobService extends BaseService {
  async create(dto: JobCreateDto): Promise<void> {
    await this.jobRepository.queue(asJobItem(dto));
  }

  @OnJob({ name: JobName.FaceSuggestionMaintenance, queue: QueueName.PeopleBackfill })
  async handleFaceSuggestionMaintenance(): Promise<JobStatus> {
    const { machineLearning } = await this.getConfig({ withCache: false });
    if (!isFaceSuggestionEnabled(machineLearning)) {
      return JobStatus.Skipped;
    }

    await this.jobRepository.queueAll([
      { name: JobName.PersonSuggestionScanQueueAll, data: {} },
      { name: JobName.SpacePersonSuggestionScanQueueAll, data: {} },
    ]);

    // The one-shot boot sweep's marker (PersonService.queueInitialFaceSuggestionSweep) is written HERE, not
    // where the job is queued, so it records "a sweep ran" rather than "a sweep was queued". This job is
    // attempts:1 / removeOnFail:true, so a marker burnt at queue time would survive a run that failed and
    // vanished. Only the success path may claim the slot — the `Skipped` return above deliberately does not,
    // so an admin running this by hand while the feature is off doesn't consume the boot sweep. Setting it
    // on a manual run once the feature IS on is correct and intentional: a full sweep genuinely happened.
    await this.systemMetadataRepository.set(SystemMetadataKey.FaceSuggestionDefaultOnState, {
      sweptAt: new Date().toISOString(),
    });
    return JobStatus.Success;
  }

  @OnEvent({ name: 'JobRun' })
  async onJobRun(...[queueName, job]: ArgsOf<'JobRun'>) {
    try {
      await this.eventRepository.emit('JobStart', queueName, job);
      const response = await this.jobRepository.run(job);
      await this.eventRepository.emit('JobSuccess', { job, response });
      if (response && typeof response === 'string' && [JobStatus.Success, JobStatus.Skipped].includes(response)) {
        await this.onDone(job);
      }
    } catch (error: Error | any) {
      await this.eventRepository.emit('JobError', { job, error });
      throw error;
    } finally {
      await this.eventRepository.emit('JobComplete', queueName, job);
    }
  }

  /** Queue follow up jobs */
  private async onDone(item: JobItem) {
    switch (item.name) {
      case JobName.SidecarCheck: {
        await this.jobRepository.queue({ name: JobName.AssetExtractMetadata, data: item.data });
        break;
      }

      case JobName.SidecarWrite: {
        await this.jobRepository.queue({
          name: JobName.AssetExtractMetadata,
          data: { id: item.data.id, source: 'sidecar-write' },
        });
        break;
      }

      case JobName.StorageTemplateMigrationSingle: {
        if (item.data.source === 'upload' || item.data.source === 'copy') {
          await this.jobRepository.queue({ name: JobName.AssetGenerateThumbnails, data: item.data });
        }
        break;
      }

      case JobName.PersonGenerateThumbnail: {
        const { ownerId, personGroupId } = item.data;
        this.websocketRepository.clientSend('on_person_thumbnail', ownerId, personGroupId);
        break;
      }

      case JobName.AssetEditThumbnailGeneration: {
        const asset = await this.assetRepository.getById(item.data.id);
        const edits = await this.assetEditRepository.getWithSyncInfo(item.data.id);

        if (asset) {
          const payload = {
            asset: {
              id: asset.id,
              ownerId: asset.ownerId,
              originalFileName: asset.originalFileName,
              thumbhash: asset.thumbhash ? hexOrBufferToBase64(asset.thumbhash) : null,
              checksum: hexOrBufferToBase64(asset.checksum),
              fileCreatedAt: asset.fileCreatedAt,
              fileModifiedAt: asset.fileModifiedAt,
              createdAt: asset.createdAt,
              localDateTime: asset.localDateTime,
              duration: asset.duration,
              type: asset.type,
              deletedAt: asset.deletedAt,
              // #763: OWNER-scoped — assetRepository.getById/getByIdsWithAllRelationsButStacks
              // project `isFavorite` from favoriteExistsForOwner (SqlBool), not a plain boolean;
              // both events here are always sent to the asset's owner, so this IS the correct
              // value, just needing the same `!!` normalization mapAsset applies elsewhere.
              isFavorite: !!asset.isFavorite,
              visibility: asset.visibility,
              livePhotoVideoId: asset.livePhotoVideoId,
              stackId: asset.stackId,
              libraryId: asset.libraryId,
              width: asset.width,
              height: asset.height,
              isEdited: asset.isEdited,
            },
            edit: edits,
          };
          // Stock Immich apps cannot decode trim edits; the sync stream drops them for the same clients.
          this.websocketRepository.clientSendByClient(
            'AssetEditReadyV2',
            asset.ownerId,
            [payload],
            [{ ...payload, edit: edits.filter(({ action }) => action !== AssetEditAction.Trim) }],
          );
        }

        break;
      }

      case JobName.AssetGenerateThumbnails: {
        if (!item.data.notify && item.data.source !== 'upload') {
          break;
        }

        const [asset] = await this.assetRepository.getByIdsWithAllRelationsButStacks([item.data.id]);
        if (!asset) {
          this.logger.warn(`Could not find asset ${item.data.id} after generating thumbnails`);
          break;
        }

        const jobs: JobItem[] = [
          { name: JobName.SmartSearch, data: item.data },
          { name: JobName.AssetDetectFaces, data: item.data },
          { name: JobName.Ocr, data: item.data },
          { name: JobName.PetDetection, data: item.data },
        ];

        if (asset.type === AssetType.Video) {
          jobs.push({ name: JobName.AssetEncodeVideo, data: item.data });
        }

        await this.jobRepository.queueAll(jobs);
        // External library scans queue these jobs per asset with source
        // 'upload', which would emit an on_upload_success / AssetUploadReadyV2
        // websocket message for every scanned file. On a large library that
        // floods web and mobile clients and thrashes the timeline. Library
        // assets surface on the next bucket refresh, so suppress the per-asset
        // push for external assets while keeping it for genuine uploads.
        if (
          !asset.isExternal &&
          (asset.visibility === AssetVisibility.Timeline || asset.visibility === AssetVisibility.Archive)
        ) {
          // #763: deliberately NOT projecting isFavoriteForUser — this is a background job with no
          // auth (the asset came from getByIdsWithAllRelationsButStacks called with no authUserId
          // above), so `false` is correct and matches pre-#763 behavior for this synthetic path.
          this.websocketRepository.clientSend('on_upload_success', asset.ownerId, mapAsset(asset));
          if (asset.exifInfo) {
            const exif = asset.exifInfo;
            this.websocketRepository.clientSend('AssetUploadReadyV2', asset.ownerId, {
              // TODO remove `on_upload_success` and then modify the query to select only the required fields)
              asset: {
                id: asset.id,
                ownerId: asset.ownerId,
                originalFileName: asset.originalFileName,
                thumbhash: asset.thumbhash ? hexOrBufferToBase64(asset.thumbhash) : null,
                checksum: hexOrBufferToBase64(asset.checksum),
                fileCreatedAt: asset.fileCreatedAt,
                fileModifiedAt: asset.fileModifiedAt,
                createdAt: asset.createdAt,
                localDateTime: asset.localDateTime,
                duration: asset.duration,
                type: asset.type,
                deletedAt: asset.deletedAt,
                // #763: OWNER-scoped — assetRepository.getById/getByIdsWithAllRelationsButStacks
                // project `isFavorite` from favoriteExistsForOwner (SqlBool), not a plain boolean;
                // both events here are always sent to the asset's owner, so this IS the correct
                // value, just needing the same `!!` normalization mapAsset applies elsewhere.
                isFavorite: !!asset.isFavorite,
                visibility: asset.visibility,
                livePhotoVideoId: asset.livePhotoVideoId,
                stackId: asset.stackId,
                libraryId: asset.libraryId,
                width: asset.width,
                height: asset.height,
                isEdited: asset.isEdited,
              },
              exif: {
                assetId: exif.assetId,
                description: exif.description,
                exifImageWidth: exif.exifImageWidth,
                exifImageHeight: exif.exifImageHeight,
                fileSizeInByte: exif.fileSizeInByte,
                orientation: exif.orientation,
                dateTimeOriginal: exif.dateTimeOriginal ? new Date(exif.dateTimeOriginal) : null,
                modifyDate: exif.modifyDate ? new Date(exif.modifyDate) : null,
                timeZone: exif.timeZone,
                latitude: exif.latitude,
                longitude: exif.longitude,
                projectionType: exif.projectionType,
                city: exif.city,
                state: exif.state,
                country: exif.country,
                make: exif.make,
                model: exif.model,
                lensModel: exif.lensModel,
                fNumber: exif.fNumber,
                focalLength: exif.focalLength,
                iso: exif.iso,
                exposureTime: exif.exposureTime,
                profileDescription: exif.profileDescription,
                rating: exif.rating,
                fps: exif.fps,
              },
            });
          }
        }

        break;
      }

      case JobName.SmartSearch: {
        if (item.data.source === 'upload') {
          await this.jobRepository.queue({ name: JobName.AssetDetectDuplicates, data: item.data });
        }
        await this.jobRepository.queue({ name: JobName.AssetClassify, data: { id: item.data.id } });
        break;
      }

      // no default
    }
  }
}
