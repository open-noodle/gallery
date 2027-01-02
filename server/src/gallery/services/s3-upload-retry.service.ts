import { Injectable } from '@nestjs/common';
import { DateTime } from 'luxon';
import { randomUUID } from 'node:crypto';
import { isDiskPath } from 'src/backends/disk-storage.backend.js';
import { S3StorageBackend, S3StorageConfig } from 'src/backends/s3-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { OnEvent, OnJob } from 'src/decorators.js';
import { mapNotification } from 'src/dtos/notification.dto.js';
import {
  AssetFileType,
  AssetVisibility,
  BootstrapEventPriority,
  ImmichWorker,
  JobName,
  JobStatus,
  NotificationLevel,
  NotificationType,
  QueueName,
  StorageFolder,
  SystemMetadataKey,
} from 'src/enum.js';
import { isInStorageFolder } from 'src/gallery/utils/s3-key.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { getRelativeNestedPath } from 'src/gallery/utils/storage-keys.js';
import { StorageBackend } from 'src/interfaces/storage-backend.interface.js';
import { Resource } from 'src/resource-paths.js';
import { StorageMigrationService } from 'src/services/storage-migration.service.js';
import { getFilenameExtension } from 'src/utils/file.js';

/** S3 is taken to be away after this many errors with no asset moved in between; the rest wait for the next night. */
const MAX_ERRORS_IN_A_ROW = 5;

/** How long a request to S3 may go without any traffic. Putting a large video together from its parts can take minutes. */
const S3_SOCKET_TIMEOUT_MS = 5 * 60 * 1000;

/** Also how an earlier notice is found again. */
const NOTICE_TITLE = 'Photos and videos not in S3 yet';

/** A notice that was read comes again after this long, if the number of assets is still the same. */
const DAYS_BETWEEN_NOTICES = 7;

type UploadOnDisk = {
  id: string;
  /** of the video of a live photo whose photo does not follow: the storage template names the video with its photo */
  photoId?: string | null;
};

/**
The uploads in the order given, but the video of each live photo right before its photo. Once a photo has moved, the
storage template's job gives both their new names: it must not find the video on disk, where this job could be sending it.
*/
const withVideosFirst = (uploads: UploadOnDisk[]): UploadOnDisk[] => {
  const ids = new Set(uploads.map(({ id }) => id));
  const videoIds = new Map(uploads.map(({ id, photoId }) => [photoId, id]));
  return uploads
    .filter(({ photoId }) => !photoId || !ids.has(photoId))
    .flatMap((upload) => {
      const videoId = videoIds.get(upload.id);
      return videoId ? [{ id: videoId }, upload] : upload;
    });
};

/**
Moves what S3 refused from the server's disk to the bucket, every night, and tells the admin when some of it is left. An
upload whose move to S3 fails is accepted and stays on disk (see BackendMediaServer.moveUploadToBackend), and nothing
else tries it again.

What is on disk for another reason stays there: the files of assets older than the switch to S3, and a library's own.
*/
@Injectable()
export class S3UploadRetryService extends StorageMigrationService {
  private s3?: StorageBackend;
  /** Overridden in tests so no real S3 client is built. */
  protected createS3Backend: (config: S3StorageConfig) => StorageBackend = (config) => new S3StorageBackend(config);

  /**
  Remembers since when uploads go to S3, because nothing else tells an upload that S3 refused from one made before that.
  The API worker does it, before it accepts the first upload.

  At the first start with uploads on disk again, it remembers the ones S3 has refused so far one by one. They still go to
  the bucket once uploads do. What is uploaded to the disk meanwhile stays there, and so does what a storage migration
  takes back from S3, whenever it was uploaded.
  */
  @OnEvent({ name: 'AppBootstrap', priority: BootstrapEventPriority.JobService - 1, workers: [ImmichWorker.Api] })
  async onBootstrap() {
    const state = await this.systemMetadataRepository.get(SystemMetadataKey.S3UploadState);
    if (storageBackends.writeBackendType === 's3') {
      if (!state?.since) {
        const since = new Date().toISOString();
        await this.systemMetadataRepository.set(SystemMetadataKey.S3UploadState, { ...state, since });
      }
      return;
    }

    if (!state?.since) {
      return;
    }
    // also those in the trash, which can be restored later
    const uploads = { since: new Date(state.since), before: new Date(), ids: state.refused, withDeleted: true };
    const refused = await this.storageMigrationRepository.getUploadsOnDisk(uploads);
    await this.systemMetadataRepository.set(SystemMetadataKey.S3UploadState, { refused: refused.map(({ id }) => id) });
    await this.notifyAdmins(0);
  }

  @OnJob({ name: JobName.S3UploadRetry, queue: QueueName.StorageBackendMigration })
  async handleRetry(): Promise<JobStatus> {
    const state = await this.systemMetadataRepository.get(SystemMetadataKey.S3UploadState);
    if (storageBackends.writeBackendType !== 's3' || !state?.since) {
      return JobStatus.Skipped;
    }

    const now = DateTime.now();
    const uploads = {
      since: new Date(state.since),
      // a younger one may still be on its way to the bucket: a large video on a slow line takes hours
      before: now.minus({ days: 1 }).toJSDate(),
      ids: state.refused,
    };
    const assets = await this.storageMigrationRepository.getUploadsOnDisk(uploads);
    if (assets.length === 0) {
      await this.notifyAdmins(0);
      return JobStatus.Success;
    }

    const batchId = randomUUID();
    const anHourAgo = now.minus({ hours: 1 }).toJSDate();
    let errorsInARow = 0;
    for (const upload of withVideosFirst(assets)) {
      try {
        if (await this.moveAsset(upload, batchId, anHourAgo)) {
          errorsInARow = 0;
        }
      } catch (error: Error | any) {
        this.logger.error(`Could not finish moving asset ${upload.id} to S3: ${error}`);
        errorsInARow++;
        if (errorsInARow === MAX_ERRORS_IN_A_ROW) {
          this.logger.warn(`Leaving the other assets for the next night, after ${errorsInARow} errors in a row`);
          break;
        }
      }
    }

    // Asked again and not counted above: a file that is gone from the disk was not moved, and only its row still says so.
    const { length: left } = await this.storageMigrationRepository.getUploadsOnDisk(uploads);
    this.logger.log(
      `Assets with files that belong in S3 on the server's disk: ${assets.length} before the move, ${left} after`,
    );
    await this.notifyAdmins(left);
    return left === 0 ? JobStatus.Success : JobStatus.Failed;
  }

  /**
  S3 over connections of its own, which end when nothing moves on them. The ones everything else uses wait for as long as
  S3 takes. A bucket that accepts requests and never answers would keep this job busy for good, and with it every later
  night and any storage migration.
  */
  protected override getS3Backend(): StorageBackend {
    return (this.s3 ??= this.createS3Backend({
      ...this.configRepository.getEnv().storage.s3,
      socketTimeout: S3_SOCKET_TIMEOUT_MS,
    }));
  }

  /**
  Moves the files an asset still has on disk, except those Gallery made after `before`. Returns whether it moved one.
  Throws at the first error that is not about the file itself, such as a refusal by S3.
  */
  private async moveAsset({ id, photoId }: UploadOnDisk, batchId: string, before: Date): Promise<boolean> {
    const asset = await this.assetRepository.getById(id, { files: true });
    if (!asset) {
      return false;
    }

    const original = {
      entityType: 'asset' as const,
      entityId: id,
      fileType: 'original',
      sourcePath: asset.originalPath,
    };
    const files = (asset.files ?? []).map(({ id, type, path }) => ({
      entityType: 'assetFile' as const,
      entityId: id,
      fileType: type,
      sourcePath: path,
    }));
    const sidecars = files.filter(({ fileType }) => fileType === AssetFileType.Sidecar);
    const madeByGallery = files.filter(({ fileType }) => fileType !== AssetFileType.Sidecar);

    // The same rule as in getUploadsOnDisk: of a library's photo, only what Gallery made from it. A sidecar goes before
    // its original: a storage template job that began earlier would otherwise find it alone on disk, and give it a name
    // that is free for another photo, whose sidecar then replaces it.
    const isUpload = !asset.libraryId;
    let hasMoved = false;
    for (const file of isUpload ? [...sidecars, original, ...madeByGallery] : madeByGallery) {
      if (!isDiskPath(file.sourcePath) || (await this.isMadeAfter(before, file))) {
        continue;
      }
      const job = { ...file, batchId, direction: 'toS3' as const, deleteSource: true };
      const key = this.getUploadKey(asset, file.sourcePath);
      const result = await this.handleMigration(job, { rethrow: true, skipIfChanged: true, assetId: id, key });
      hasMoved ||= result === JobStatus.Success;
    }

    // While S3 could not be asked which names are free, the storage template left the upload where it was. It moves the
    // sidecar with the original, and the video of a live photo with the photo.
    const templateId = asset.visibility === AssetVisibility.Hidden ? photoId : id;
    if (isUpload && templateId && hasMoved) {
      await this.jobRepository.queue({ name: JobName.StorageTemplateMigrationSingle, data: { id: templateId } });
    }
    return hasMoved;
  }

  /**
  The key that an original or a sidecar named by the storage template would have got as an upload, and undefined for any
  other file. The template can give the same name to another photo while this one is on its way to the bucket, or can have
  done so while S3 could not be asked, and then one would replace the other. Once the file has arrived, it gets its name
  there too if that is free, and the template's job finds another one if it is not.
  */
  private getUploadKey({ id, ownerId }: { id: string; ownerId: string }, path: string): string | undefined {
    return isInStorageFolder(path, StorageFolder.Library, StorageCore.getMediaLocation())
      ? getRelativeNestedPath(StorageFolder.Upload, ownerId, `${id}${getFilenameExtension(path)}`)
      : undefined;
  }

  /**
  Whether this is a file Gallery made, and has written to since `date`. Such a file is written in place when it is made
  again, and converting a video can take hours, so it may be only half there. The date of an original or a sidecar is
  the one its client sent, which says nothing about that.
  */
  private async isMadeAfter(date: Date, { fileType, sourcePath }: { fileType: string; sourcePath: string }) {
    if (fileType === 'original' || fileType === AssetFileType.Sidecar) {
      return false;
    }

    // one that cannot be read is no error of S3, and handleMigration reports it
    const file = await this.statFile(sourcePath).catch(() => null);
    if (!file || file.mtime < date) {
      return false;
    }
    this.logger.log(`Leaving ${sourcePath} for the next night: it was written at ${file.mtime.toISOString()}`);
    return true;
  }

  /**
  Keeps one notice with the number of assets that are left, for every admin. It is a new one when the number changes, and
  some days after it was read: the web app shows only unread ones.
  */
  private async notifyAdmins(left: number) {
    const assets = left === 1 ? '1 photo or video' : `${left} photos and videos`;
    const description = `The files of ${assets} could not be moved to S3 yet. The server tries again every night. The server log shows the reason.`;
    const readBefore = DateTime.now().minus({ days: DAYS_BETWEEN_NOTICES }).toJSDate();

    for (const userId of await this.userRepository.getAdminIds()) {
      const notices = await this.notificationRepository.search(userId, { type: NotificationType.SystemMessage });
      const earlier = notices.filter(({ title }) => title === NOTICE_TITLE);
      const isCurrent = earlier.some(
        (notice) => notice.description === description && (!notice.readAt || notice.readAt > readBefore),
      );
      if (left > 0 && isCurrent) {
        continue;
      }

      if (earlier.length > 0) {
        await this.notificationRepository.deleteAll(earlier.map(({ id }) => id));
        this.resourceRepository.send({
          userIds: [userId],
          deleted: earlier.map(({ id }) => Resource.notification({ id })),
        });
      }
      if (left === 0) {
        continue;
      }

      const notice = await this.notificationRepository.create({
        userId,
        type: NotificationType.SystemMessage,
        level: NotificationLevel.Warning,
        title: NOTICE_TITLE,
        description,
      });
      this.websocketRepository.clientSend('on_notification', userId, mapNotification(notice));
    }
  }
}
