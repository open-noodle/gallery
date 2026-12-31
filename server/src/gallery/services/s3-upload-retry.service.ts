import { Injectable } from '@nestjs/common';
import { DateTime } from 'luxon';
import { randomUUID } from 'node:crypto';
import { isDiskPath } from 'src/backends/disk-storage.backend.js';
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
  SystemMetadataKey,
} from 'src/enum.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { Resource } from 'src/resource-paths.js';
import { StorageMigrationService } from 'src/services/storage-migration.service.js';

/** S3 is taken to be away after this many assets in a row that ended in an error; the rest wait for the next night. */
const MAX_ERRORS_IN_A_ROW = 5;

/** Also how an earlier notice is found again. */
const NOTICE_TITLE = 'Photos and videos not in S3 yet';

/**
Moves what S3 refused from the server's disk to the bucket, every night, and tells the admin when some of it is left. An
upload whose move to S3 fails is accepted and stays on disk (see BackendMediaServer.moveUploadToBackend), and nothing
else tries it again.

What is on disk for another reason stays there: the files of assets older than the switch to S3, and a library's own.
*/
@Injectable()
export class S3UploadRetryService extends StorageMigrationService {
  /**
  Remembers since when uploads go to S3, because nothing else tells an upload that S3 refused from one made before that.
  The API worker does it, before it accepts the first upload.
  */
  @OnEvent({ name: 'AppBootstrap', priority: BootstrapEventPriority.JobService - 1, workers: [ImmichWorker.Api] })
  async onBootstrap() {
    const state = await this.systemMetadataRepository.get(SystemMetadataKey.S3UploadState);
    if (storageBackends.writeBackendType !== 's3') {
      if (state) {
        await this.systemMetadataRepository.delete(SystemMetadataKey.S3UploadState);
        await this.notifyAdmin(0);
      }
      return;
    }

    if (!state) {
      await this.systemMetadataRepository.set(SystemMetadataKey.S3UploadState, { since: new Date().toISOString() });
    }
  }

  @OnJob({ name: JobName.S3UploadRetry, queue: QueueName.StorageBackendMigration })
  async handleRetry(): Promise<JobStatus> {
    const state = await this.systemMetadataRepository.get(SystemMetadataKey.S3UploadState);
    if (storageBackends.writeBackendType !== 's3' || !state) {
      return JobStatus.Skipped;
    }

    // a younger one may still be on its way to the bucket
    const period = { since: new Date(state.since), before: DateTime.now().minus({ hours: 1 }).toJSDate() };
    const ids = await this.storageMigrationRepository.getUploadsOnDisk(period);
    if (ids.length === 0) {
      await this.notifyAdmin(0);
      return JobStatus.Success;
    }

    const batchId = randomUUID();
    let errorsInARow = 0;
    for (const id of ids) {
      try {
        await this.moveAsset(id, batchId, period.before);
        errorsInARow = 0;
      } catch (error: Error | any) {
        this.logger.error(`Could not finish moving asset ${id} to S3: ${error}`);
        errorsInARow++;
        if (errorsInARow === MAX_ERRORS_IN_A_ROW) {
          this.logger.warn(`Leaving the other assets for the next night, after ${errorsInARow} errors in a row`);
          break;
        }
      }
    }

    // Asked again and not counted above: a file that is gone from the disk was not moved, and only its row still says so.
    const { length: left } = await this.storageMigrationRepository.getUploadsOnDisk(period);
    this.logger.log(
      `Assets with files that belong in S3 on the server's disk: ${ids.length} before the move, ${left} after`,
    );
    await this.notifyAdmin(left);
    return left === 0 ? JobStatus.Success : JobStatus.Failed;
  }

  /**
  Moves the files an asset still has on disk, except those Gallery made after `before`. Throws at the first error, such
  as a refusal by S3.
  */
  private async moveAsset(id: string, batchId: string, before: Date): Promise<void> {
    const asset = await this.assetRepository.getById(id, { files: true });
    if (!asset) {
      return;
    }

    // the same rule as in getUploadsOnDisk: of a library's photo, only what Gallery made from it
    const isUpload = !asset.libraryId;
    const original = {
      entityType: 'asset' as const,
      entityId: id,
      fileType: 'original',
      sourcePath: asset.originalPath,
    };
    const others = (asset.files ?? [])
      .filter(({ type }) => isUpload || type !== AssetFileType.Sidecar)
      .map(({ id, type, path }) => ({
        entityType: 'assetFile' as const,
        entityId: id,
        fileType: type,
        sourcePath: path,
      }));

    const results = new Set<JobStatus>();
    for (const file of isUpload ? [original, ...others] : others) {
      if (!isDiskPath(file.sourcePath) || (await this.isMadeAfter(before, file))) {
        continue;
      }
      const job = { ...file, batchId, direction: 'toS3' as const, deleteSource: true };
      results.add(await this.handleMigration(job, { rethrow: true, skipIfChanged: true }));
    }
    if (results.has(JobStatus.Failed)) {
      return;
    }

    // While S3 could not be asked which names are free, the storage template left the upload where it was. It moves the
    // sidecar with the original, and the video of a live photo with the photo.
    if (isUpload && asset.visibility !== AssetVisibility.Hidden && results.has(JobStatus.Success)) {
      await this.jobRepository.queue({ name: JobName.StorageTemplateMigrationSingle, data: { id } });
    }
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

    const file = await this.statFile(sourcePath);
    if (!file || file.mtime < date) {
      return false;
    }
    this.logger.log(`Leaving ${sourcePath} for the next night: it was written at ${file.mtime.toISOString()}`);
    return true;
  }

  /** Keeps one notice with the number of assets that are left. It is a new one only when the number changes. */
  private async notifyAdmin(left: number) {
    const admin = await this.userRepository.getAdmin();
    if (!admin) {
      return;
    }

    const assets = left === 1 ? '1 photo or video' : `${left} photos and videos`;
    const description = `The files of ${assets} could not be moved to S3 yet. They are only on the server's disk until then, and the server tries again every night. The server log shows the reason.`;

    const notices = await this.notificationRepository.search(admin.id, { type: NotificationType.SystemMessage });
    const earlier = notices.filter(({ title }) => title === NOTICE_TITLE);
    if (left > 0 && earlier.some((notice) => notice.description === description)) {
      return;
    }

    if (earlier.length > 0) {
      await this.notificationRepository.deleteAll(earlier.map(({ id }) => id));
      this.resourceRepository.send({
        userIds: [admin.id],
        deleted: earlier.map(({ id }) => Resource.notification({ id })),
      });
    }
    if (left === 0) {
      return;
    }

    const notice = await this.notificationRepository.create({
      userId: admin.id,
      type: NotificationType.SystemMessage,
      level: NotificationLevel.Warning,
      title: NOTICE_TITLE,
      description,
    });
    this.websocketRepository.clientSend('on_notification', admin.id, mapNotification(notice));
  }
}
