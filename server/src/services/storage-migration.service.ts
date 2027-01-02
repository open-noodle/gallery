import { BadRequestException, Injectable } from '@nestjs/common';
import { randomUUID } from 'node:crypto';
import type { Stats } from 'node:fs';
import { join } from 'node:path';
import { StorageCore } from 'src/cores/storage.core.js';
import { OnJob } from 'src/decorators.js';
import { AssetFileType, JobName, JobStatus, QueueName, StorageFolder } from 'src/enum.js';
import { lockStorageTemplate, lockWithin, reserveName } from 'src/gallery/utils/locks.js';
import { isInStorageFolder, storageFolderOfKey, toS3Key } from 'src/gallery/utils/s3-key.js';
import { hasSameContents } from 'src/gallery/utils/same-contents.js';
import { StorageBackend } from 'src/interfaces/storage-backend.interface.js';
import { StorageMigrationDirection } from 'src/repositories/storage-migration.repository.js';
import { BaseService } from 'src/services/base.service.js';
import { StorageService } from 'src/services/storage.service.js';
import type { JobOf } from 'src/types.js';

interface StorageMigrationFileTypes {
  originals: boolean;
  thumbnails: boolean;
  previews: boolean;
  fullsize: boolean;
  encodedVideos: boolean;
  sidecars: boolean;
  personThumbnails: boolean;
  profileImages: boolean;
}

/**
How long the nightly retry waits for a lock that another job can hold while S3 works for it: the storage template can
take minutes to move a large video there, and an upload waits for as long as S3 takes to answer.
*/
const LOCK_TIMEOUT_MS = 5 * 60 * 1000;

/** The file to move cannot be read, which says nothing about where it was to go. */
class UnreadableSourceError extends Error {}

interface MigrationOptions {
  /** for a caller that must tell an error, such as S3 being away, from a file that cannot be moved (`Failed`) */
  rethrow?: boolean;
  /**
  for a caller that runs beside other jobs: take turns with the storage template, and leave a file on disk that one of
  them changes while it is copied, with no copy in S3 that no row names
  */
  skipIfChanged?: boolean;
  /** the asset a file belongs to, needed with `skipIfChanged` */
  assetId?: string;
  /**
  for a file that the storage template has named: the key to send it to first, because another photo can have that name
  already, or get it meanwhile
  */
  key?: string;
}

const failUnreadable = (error: Error): never => {
  throw new UnreadableSourceError(error.message, { cause: error });
};

@Injectable()
export class StorageMigrationService extends BaseService {
  private validateBackendConfig(direction: StorageMigrationDirection): void {
    const backend = this.configRepository.getEnv().storage.backend;
    if (direction === 'toS3' && backend !== 's3') {
      throw new BadRequestException('Storage backend must be set to "s3" (IMMICH_STORAGE_BACKEND=s3) to migrate to S3');
    }
    if (direction === 'toDisk' && backend !== 'disk') {
      throw new BadRequestException(
        'Storage backend must be set to "disk" (IMMICH_STORAGE_BACKEND=disk) to migrate to disk',
      );
    }
  }

  private async validateS3Connection(): Promise<void> {
    const s3Backend = StorageService.getS3Backend();
    if (!s3Backend) {
      throw new BadRequestException('S3 storage backend is not configured');
    }

    try {
      await s3Backend.exists('__immich_connection_test__');
    } catch (error: any) {
      throw new BadRequestException(`S3 connection test failed: ${error.message}`);
    }
  }

  async getEstimate(direction: StorageMigrationDirection, includeExternalLibraries = false) {
    const [fileCounts, estimatedSizeBytes] = await Promise.all([
      this.storageMigrationRepository.getFileCounts(direction, includeExternalLibraries),
      this.storageMigrationRepository.getOriginalsSizeEstimate(direction, includeExternalLibraries),
    ]);

    const total =
      fileCounts.originals +
      fileCounts.thumbnails +
      fileCounts.previews +
      fileCounts.fullsize +
      fileCounts.sidecars +
      fileCounts.encodedVideos +
      fileCounts.personThumbnails +
      fileCounts.profileImages;

    return {
      direction,
      fileCounts: { ...fileCounts, total },
      estimatedSizeBytes,
    };
  }

  async start(options: {
    direction: StorageMigrationDirection;
    deleteSource: boolean;
    fileTypes: StorageMigrationFileTypes;
    concurrency: number;
    includeExternalLibraries?: boolean;
  }) {
    this.validateBackendConfig(options.direction);
    await this.validateS3Connection();

    const fileCounts = await this.storageMigrationRepository.getFileCounts(
      options.direction,
      options.includeExternalLibraries,
    );
    const total =
      fileCounts.originals +
      fileCounts.thumbnails +
      fileCounts.previews +
      fileCounts.fullsize +
      fileCounts.sidecars +
      fileCounts.encodedVideos +
      fileCounts.personThumbnails +
      fileCounts.profileImages;
    if (total === 0) {
      throw new BadRequestException('No files to migrate');
    }

    const { isActive } = await this.getStatus();
    if (isActive) {
      throw new BadRequestException('A storage migration is already in progress');
    }

    const batchId = randomUUID();

    await this.jobRepository.queue({
      name: JobName.StorageBackendMigrationQueueAll,
      data: { ...options, batchId },
    });

    return { batchId };
  }

  async getStatus() {
    const counts = await this.jobRepository.getJobCounts(QueueName.StorageBackendMigration);
    // A batch is in progress while any of its jobs is active, waiting or delayed. Between two jobs, behind a busy
    // worker or on a paused queue (whose jobs count as waiting) none is active.
    const isActive = counts.active > 0 || counts.waiting > 0 || counts.delayed > 0;

    return { isActive, ...counts };
  }

  @OnJob({ name: JobName.StorageBackendMigrationQueueAll, queue: QueueName.StorageBackendMigration })
  async handleQueueAll(job: JobOf<JobName.StorageBackendMigrationQueueAll>): Promise<JobStatus> {
    const { direction, deleteSource, fileTypes, concurrency, batchId, includeExternalLibraries } = job;

    this.validateBackendConfig(direction);
    this.jobRepository.setConcurrency(QueueName.StorageBackendMigration, concurrency);

    let totalQueued = 0;
    const batch: Array<{
      name: JobName.StorageBackendMigrationSingle;
      data: JobOf<JobName.StorageBackendMigrationSingle>;
    }> = [];

    const flushBatch = async () => {
      if (batch.length === 0) {
        return;
      }
      await this.jobRepository.queueAll([...batch]);
      totalQueued += batch.length;
      this.logger.log(`Queued ${totalQueued} files for migration`);
      batch.length = 0;
    };

    const enqueue = async (data: JobOf<JobName.StorageBackendMigrationSingle>) => {
      batch.push({ name: JobName.StorageBackendMigrationSingle, data: { ...data, concurrency } });
      if (batch.length >= 1000) {
        await flushBatch();
      }
    };

    // Stream originals
    if (fileTypes.originals) {
      for await (const row of this.storageMigrationRepository.streamOriginals(direction, includeExternalLibraries)) {
        await enqueue({
          entityType: 'asset',
          entityId: row.id,
          fileType: 'original',
          sourcePath: row.originalPath,
          batchId,
          direction,
          deleteSource,
          includeExternalLibraries,
        });
      }
    }

    // Stream asset files (thumbnails, previews, fullsize, sidecars)
    const assetFileTypes: AssetFileType[] = [];
    if (fileTypes.thumbnails) {
      assetFileTypes.push(AssetFileType.Thumbnail);
    }
    if (fileTypes.previews) {
      assetFileTypes.push(AssetFileType.Preview);
    }
    if (fileTypes.fullsize) {
      assetFileTypes.push(AssetFileType.FullSize);
    }
    if (fileTypes.sidecars) {
      assetFileTypes.push(AssetFileType.Sidecar);
    }

    if (assetFileTypes.length > 0) {
      for await (const row of this.storageMigrationRepository.streamAssetFiles(
        direction,
        assetFileTypes,
        includeExternalLibraries,
      )) {
        await enqueue({
          entityType: 'assetFile',
          entityId: row.id,
          fileType: row.type,
          sourcePath: row.path,
          batchId,
          direction,
          deleteSource,
          includeExternalLibraries,
        });
      }
    }

    // Stream Spatial Scene depth maps, which move with the previews they were made from
    if (fileTypes.previews) {
      for await (const row of this.storageMigrationRepository.streamDepthMaps(direction)) {
        await enqueue({
          entityType: 'asset',
          entityId: row.assetId,
          fileType: 'depthMap',
          sourcePath: row.path,
          batchId,
          direction,
          deleteSource,
        });
      }
    }

    // Stream encoded videos
    if (fileTypes.encodedVideos) {
      for await (const row of this.storageMigrationRepository.streamEncodedVideos(direction)) {
        await enqueue({
          entityType: 'asset',
          entityId: row.assetId,
          fileType: 'encodedVideo',
          sourcePath: row.path,
          batchId,
          direction,
          deleteSource,
        });
      }
    }

    // Stream Data Saver video copies, which move with the encoded videos they sit beside
    if (fileTypes.encodedVideos) {
      for await (const row of this.storageMigrationRepository.streamDataSaverVideos(direction)) {
        await enqueue({
          entityType: 'asset',
          entityId: row.assetId,
          fileType: 'dataSaverVideo',
          sourcePath: row.path,
          batchId,
          direction,
          deleteSource,
        });
      }
    }

    // Stream person thumbnails
    if (fileTypes.personThumbnails) {
      for await (const row of this.storageMigrationRepository.streamPersonThumbnails(direction)) {
        await enqueue({
          entityType: 'person',
          entityId: row.personGroupId,
          fileType: null,
          sourcePath: row.thumbnailPath,
          batchId,
          direction,
          deleteSource,
        });
      }
    }

    // Stream the best frames of video faces, which move with the person thumbnails cut from them
    if (fileTypes.personThumbnails) {
      for await (const row of this.storageMigrationRepository.streamVideoFaceFrames(direction)) {
        await enqueue({
          entityType: 'assetFace',
          entityId: row.faceId,
          fileType: 'videoFaceFrame',
          sourcePath: row.path,
          batchId,
          direction,
          deleteSource,
        });
      }
    }

    // Stream profile images
    if (fileTypes.profileImages) {
      for await (const row of this.storageMigrationRepository.streamProfileImages(direction)) {
        await enqueue({
          entityType: 'user',
          entityId: row.id,
          fileType: null,
          sourcePath: row.profileImagePath,
          batchId,
          direction,
          deleteSource,
        });
      }
    }

    // Flush remaining
    await flushBatch();

    this.logger.log(`Finished queueing ${totalQueued} files for storage migration (batchId=${batchId})`);
    return JobStatus.Success;
  }

  @OnJob({ name: JobName.StorageBackendMigrationSingle, queue: QueueName.StorageBackendMigration })
  async handleMigration(
    job: JobOf<JobName.StorageBackendMigrationSingle>,
    { rethrow, skipIfChanged, assetId, key }: MigrationOptions = {},
  ): Promise<JobStatus> {
    const { entityType, entityId, fileType, sourcePath, batchId, direction, deleteSource, includeExternalLibraries } =
      job;

    try {
      // An original waits for the asset's lock, which a resumable upload holds while it moves the file to S3 at the key
      // computed here and then deletes the local file, the target a migration to disk computes. A sidecar takes a lock of
      // its own below, and other files take none.
      const isOriginal = entityType === 'asset' && fileType === 'original';
      const wait = (name: string, lock: Promise<AsyncDisposable>) =>
        skipIfChanged ? lockWithin(LOCK_TIMEOUT_MS, name, lock) : lock;
      await using _lock = isOriginal ? await wait('The asset', this.lockRepository.lock(entityId)) : undefined;
      const sourceBackend = this.resolveSourceBackend(direction);
      const targetBackend = this.resolveTargetBackend(direction);
      const library = await this.getLibrary(entityType, entityId, fileType);
      const pathKey = this.computeTargetPath(sourcePath, direction, !!library);
      const targetPath = key ?? pathKey;

      // An external library stays on disk unless the admin asked for it: a job queued by a build without that choice
      // must not copy its file, re-point its row or delete the source
      if (library && direction === 'toS3' && !includeExternalLibraries) {
        this.logger.log(`Skipping a file of an external library: ${sourcePath}`);
        return JobStatus.Skipped;
      }

      // A deleted library's photos wait for their own delete jobs, which leave the files where they are: its folder is
      // to stay as it is, and this job may have waited since before the library was deleted. A migration to disk goes
      // on, because it puts the file back in that folder.
      if (library?.deletedAt && direction === 'toS3') {
        this.logger.log(`Skipping a file of a deleted external library: ${sourcePath}`);
        return JobStatus.Skipped;
      }

      // A library file's key is its path without the leading slash. Under a folder named like one of Gallery's own
      // (/library, /upload, ...) that is a key Gallery gives its own files, an uploaded photo's for one, and nothing
      // keeps the two apart: isLibraryFileInUse sees only library photos. This job could adopt or overwrite the other
      // file, and deleting either photo for good would delete the object both name. So the file stays in its folder,
      // and neither backend is asked anything.
      const ownFolder = library && direction === 'toS3' ? storageFolderOfKey(targetPath) : undefined;
      if (ownFolder) {
        this.logger.error(
          `Not migrating ${sourcePath} to S3: its key ${targetPath} would be inside ${ownFolder}/, where Gallery keeps its own files. The file stays in its folder.`,
        );
        return JobStatus.Failed;
      }

      // The disk backend creates missing folders. For a library folder that is not mounted that is a folder inside the
      // container, lost with it, and one outside the import paths is trashed by the next scan. The file stays on S3.
      if (library && direction === 'toDisk' && !(await this.isInImportPath(targetPath, library.importPaths))) {
        this.logger.error(
          `Not migrating ${sourcePath} to ${targetPath}: it is not inside an import path of its library that exists on disk`,
        );
        return JobStatus.Failed;
      }

      // Several photos can name one library file (see isLibraryFileInUse, which keeps the source until the last one has
      // moved). Their jobs run one at a time, so that the first copies the file and the others reuse the copy.
      const s3Key = direction === 'toS3' ? targetPath : sourcePath;
      await using _fileLock = library ? await this.lockRepository.lock(`library-file:${s3Key}`) : undefined;
      const isSidecar = entityType === 'assetFile' && fileType === AssetFileType.Sidecar;

      // The names under library/ come from the storage template, which gives this one to another photo as soon as it is
      // free. So it is reserved until this job is done. A sidecar has the name of its original, and waits here while
      // that one is sent. It takes its own lock after that, because an edit can be waiting for it. `key` is no such
      // name: a file that goes there first gets its name under the template's lock below.
      const isTemplateName =
        !library && (isOriginal || isSidecar) && storageFolderOfKey(s3Key) === StorageFolder.Library;
      await using _nameLock = isTemplateName
        ? await reserveName(this.lockRepository, this.databaseRepository, s3Key.replace(/\.xmp$/, ''))
        : undefined;
      await using _sidecarLock = isSidecar
        ? await wait('The sidecar', this.backendMedia.lockSidecar(sourcePath))
        : undefined;

      // Check source exists
      const sourceExists = await sourceBackend.exists(sourcePath);
      if (!sourceExists) {
        this.logger.warn(`Source file not found, skipping: ${sourcePath}`);
        return JobStatus.Skipped;
      }
      const before = skipIfChanged ? await this.storageRepository.stat(sourcePath).catch(failUnreadable) : undefined;

      // The template can give a name twice: while S3 cannot be asked, or in a build that only looked on the disk. The
      // file that is there, if any, is then another photo's, and one that is sent there would be taken for it.
      if (isTemplateName && (await this.isNameOfAnother(targetPath, entityId))) {
        this.logger.error(`Target belongs to another photo or video, not migrating: ${sourcePath} -> ${targetPath}`);
        return JobStatus.Failed;
      }

      // Idempotency: check if target already exists
      const targetExists = await targetBackend.exists(targetPath);
      let isCopyNeeded = !targetExists;
      if (targetExists && isSidecar && direction === 'toS3') {
        // An edit can leave a sidecar at its size, so only its contents tell a copy of this version from one of an
        // earlier version, left by a run that stopped before saving or by a migration to disk that kept its sources.
        // The one on disk is the version in use, and replaces any that no row names.
        const [source, target] = await Promise.all([
          sourceBackend.readAll(sourcePath).catch(failUnreadable),
          targetBackend.readAll(targetPath),
        ]);
        isCopyNeeded = !source.equals(target);
        if (isCopyNeeded && (await this.storageMigrationRepository.isPathInUse(targetPath))) {
          this.logger.error(
            `Target already exists with other contents and is in use, not migrating: ${sourcePath} -> ${targetPath}`,
          );
          return JobStatus.Failed;
        }
      } else if (targetExists) {
        // Reuse an existing target only at the source's size. Usually it is this file's own copy: from a run of this
        // migration that stopped before saving, or from a migration the other way with deleteSource off, stale if the
        // source was rewritten in place since (a regenerated thumbnail or encoded video, a re-trim, a sidecar write).
        // It can also be a partial or different file left by a build before atomic disk writes, by a host crash before
        // a disk write was flushed, or by a thumbnail or encoded video for S3 whose render at this disk path stopped or
        // whose upload failed (MediaService.persistFile); or, under library/, what another asset with this name left
        // behind.
        // Adopting a different file would re-point this entity at it and, with deleteSource, delete the only current
        // copy; overwriting it could destroy another asset's file or one a job just wrote here. So a mismatch fails.
        const [source, target] = await Promise.all([
          sourceBackend.stat(sourcePath).catch(failUnreadable),
          targetBackend.stat(targetPath),
        ]);
        if (source.size !== target.size) {
          this.logger.error(
            `Target already exists with a different size, not migrating: ${sourcePath} (${source.size} bytes) -> ${targetPath} (${target.size} bytes)`,
          );
          return JobStatus.Failed;
        }

        // The size is enough where the name has an id in it that no other file has. Elsewhere it is not: RAW files of
        // one camera often have the same size, and an edit can leave a sidecar, or a file in a library's folder, at the
        // size it had.
        if (
          (isTemplateName || library || isSidecar) &&
          !(await hasSameContents(
            { backend: sourceBackend, path: sourcePath, ...source },
            { backend: targetBackend, path: targetPath, ...target },
          ))
        ) {
          this.logger.error(`Target already exists with other contents, not migrating: ${sourcePath} -> ${targetPath}`);
          return JobStatus.Failed;
        }
      }
      if (isCopyNeeded) {
        // Copy: get stream from source, put to target
        const { stream } = await sourceBackend.get(sourcePath).catch(failUnreadable);
        await targetBackend.put(targetPath, stream).catch((error) => {
          // It fails with the stream's own error when the file cannot be read. A target that refuses the file can leave
          // an error on the stream too, but another one: that reading it was aborted.
          throw error === stream.errored ? new UnreadableSourceError(error.message, { cause: error }) : error;
        });
      }

      // The jobs that make thumbnails and videos write them in place and take no lock, so the copy can be the old version
      // or half of the new one. The file stays, and the job that makes it stores its own version over the copy. A file
      // that is gone cannot stay: its row then names the copy.
      const after = before && (await this.statFile(sourcePath).catch(failUnreadable));
      if (after && (after.size !== before.size || after.mtimeMs !== before.mtimeMs)) {
        this.logger.warn(`Leaving ${sourcePath} where it is: it changed while it was copied`);
        return JobStatus.Skipped;
      }

      // The storage template can be giving this file a new name, and its name on disk to another file. It does both under
      // this lock, so that is over before the row is saved, or comes after the file on disk is deleted.
      await using _templateLock =
        skipIfChanged && (isOriginal || isSidecar)
          ? await lockStorageTemplate(this.databaseRepository, LOCK_TIMEOUT_MS)
          : undefined;
      const newPath = key ? await this.copyToName(targetBackend, key, pathKey) : targetPath;

      // Update DB path with optimistic concurrency
      const updated = await this.updatePath(entityType, entityId, fileType, sourcePath, newPath);
      if (!updated) {
        this.logger.warn(
          `Path was concurrently modified, skipping DB update: ${entityType}/${entityId} (${sourcePath} -> ${newPath})`,
        );
        if (skipIfChanged && (isCopyNeeded || key)) {
          for (const copy of new Set([targetPath, newPath])) {
            await this.discardCopy(job, assetId, targetBackend, copy);
          }
        }
        return JobStatus.Skipped;
      }
      if (newPath !== targetPath) {
        await targetBackend
          .delete(targetPath)
          .catch((error) => this.logger.warn(`Could not delete ${targetPath} from S3: ${error.message}`));
      }

      // Write to migration log
      await this.storageMigrationRepository.createLogEntry({
        entityType,
        entityId,
        fileType,
        oldPath: sourcePath,
        newPath,
        direction,
        batchId,
      });

      // Optionally delete source
      if (deleteSource) {
        try {
          // The storage template can give two sidecars one name, because it looks only whether the original's is free. And
          // if the server stops after it has renamed an original and before it saves that, another photo gets the name.
          const isShared = key && (await this.storageMigrationRepository.isPathInUse(sourcePath));
          if (!isShared && !(await this.keepsSource(job, !!library, isTemplateName))) {
            await sourceBackend.delete(sourcePath);
          }
        } catch (error: any) {
          this.logger.warn(`Failed to delete source file after migration: ${sourcePath}: ${error.message}`);
        }
      }

      return JobStatus.Success;
    } catch (error: any) {
      this.logger.error(`Failed to migrate file ${sourcePath}: ${error.message}`, error.stack);
      if (rethrow && !(error instanceof UnreadableSourceError)) {
        throw error;
      }
      return JobStatus.Failed;
    } finally {
      // Saving any setting and starting the server both set this queue back to one file at a time (QueueService), so
      // each file sets the number the admin chose again. It does so when it ends, which is when BullMQ decides how many
      // to take next. At its start would be too late: after a save, no file starts until all the running ones have ended.
      if (job.concurrency) {
        this.jobRepository.setConcurrency(QueueName.StorageBackendMigration, job.concurrency);
      }
    }
  }

  async rollback(batchId: string) {
    const entries = await this.storageMigrationRepository.getLogEntriesByBatch(batchId);

    let rolledBack = 0;
    let failed = 0;
    const total = entries.length;

    for (const entry of entries) {
      try {
        // A batch to disk is rolled back to keys. A library file's old key inside one of Gallery's own folders (see
        // handleMigration) can be an uploaded photo's by now: the storage template finds it free once the library file
        // is back on disk and its object deleted. Pointed back at it, two rows would name one object, and deleting
        // either photo for good would delete it. The row stays on disk, where the file is.
        const ownFolder = storageFolderOfKey(entry.oldPath);
        if (ownFolder && (await this.getLibrary(entry.entityType, entry.entityId, entry.fileType))) {
          this.logger.error(
            `Rollback: not pointing ${entry.entityType}/${entry.entityId} back at ${entry.oldPath}: a library file must not have a key inside ${ownFolder}/, where Gallery keeps its own files`,
          );
          failed++;
          continue;
        }

        // The storage template can have given the old name to another photo by now, if the file there was deleted after
        // it had moved. Pointed back at it, this photo would show the other one's file, and deleting either photo for
        // good would delete it.
        const isTemplateName = isInStorageFolder(entry.oldPath, StorageFolder.Library, StorageCore.getMediaLocation());
        if (isTemplateName && (await this.isNameOfAnother(entry.oldPath, entry.entityId))) {
          this.logger.error(
            `Rollback: not pointing ${entry.entityType}/${entry.entityId} back at ${entry.oldPath}: another photo or video has that name by now`,
          );
          failed++;
          continue;
        }

        const updated = await this.updatePath(
          entry.entityType,
          entry.entityId,
          entry.fileType,
          entry.newPath,
          entry.oldPath,
        );
        if (updated) {
          rolledBack++;
        } else {
          this.logger.warn(
            `Rollback: path was concurrently modified for ${entry.entityType}/${entry.entityId}, skipping`,
          );
          failed++;
        }
      } catch (error: any) {
        this.logger.error(`Rollback failed for ${entry.entityType}/${entry.entityId}: ${error.message}`, error.stack);
        failed++;
      }
    }

    if (failed === 0) {
      await this.storageMigrationRepository.deleteLogEntriesByBatch(batchId);
    }

    return { rolledBack, failed, total };
  }

  /** The size and dates of a file on disk, or undefined when it is gone. */
  protected async statFile(path: string): Promise<Stats | undefined> {
    try {
      return await this.storageRepository.stat(path);
    } catch (error: any) {
      if (error.code === 'ENOENT') {
        return;
      }
      throw error;
    }
  }

  private resolveSourceBackend(direction: StorageMigrationDirection): StorageBackend {
    return direction === 'toS3' ? StorageService.getDiskBackend() : this.getS3Backend();
  }

  private resolveTargetBackend(direction: StorageMigrationDirection): StorageBackend {
    return direction === 'toS3' ? this.getS3Backend() : StorageService.getDiskBackend();
  }

  protected getS3Backend(): StorageBackend {
    const s3Backend = StorageService.getS3Backend();
    if (!s3Backend) {
      throw new BadRequestException('S3 storage backend is not configured');
    }
    return s3Backend;
  }

  /**
  The library of an external library's own file: an original or a sidecar. Its thumbnails and other generated files
  are Gallery's, so they have none, and neither has any file of an uploaded photo.
  */
  private async getLibrary(entityType: string, entityId: string, fileType: string | null) {
    const isOriginal = entityType === 'asset' && fileType === 'original';
    const isSidecar = entityType === 'assetFile' && fileType === AssetFileType.Sidecar;
    return isOriginal || isSidecar
      ? this.storageMigrationRepository.getExternalLibrary(entityType, entityId)
      : undefined;
  }

  /** Whether another photo or video than the one `entityId` is from has the name `path`, which is under library/. */
  private async isNameOfAnother(path: string, entityId: string): Promise<boolean> {
    return (
      (await this.storageMigrationRepository.isNameInUse(path, entityId, StorageCore.getMediaLocation())) ||
      // an earlier release could give a library file a key under library/
      (await this.storageMigrationRepository.isLibraryFileInUse(path))
    );
  }

  /** Whether a job that was told to delete its source has to leave it, after the file has moved and its row is saved. */
  private async keepsSource(
    { entityType, entityId, fileType, sourcePath, direction }: JobOf<JobName.StorageBackendMigrationSingle>,
    isLibraryFile: boolean,
    isTemplateName: boolean,
  ): Promise<boolean> {
    // To disk, the source is an object. At a key inside one of Gallery's own folders (a migration of an earlier release
    // could give a library file such a key) an uploaded photo can name the same object, and a library file's job cannot
    // see that: isLibraryFileInUse looks at library photos only. The object stays, for good. If no photo names it,
    // nothing lists it.
    const ownFolder = isLibraryFile && direction === 'toDisk' ? storageFolderOfKey(sourcePath) : undefined;
    if (ownFolder) {
      this.logger.log(`Keeping ${sourcePath}: one of Gallery's own files can have a key inside ${ownFolder}/ too`);
      return true;
    }

    // Several library photos can name one file, and the last of them to move deletes it. To disk this is asked for
    // every file: the object of one of Gallery's own files can be a library photo's too (see above), and the job of
    // Gallery's file must not take it from that photo.
    if (
      (isLibraryFile || direction === 'toDisk') &&
      (await this.storageMigrationRepository.isLibraryFileInUse(sourcePath))
    ) {
      this.logger.debug(`Keeping ${sourcePath}: ${isLibraryFile ? 'another' : 'a library'} photo still uses it`);
      return true;
    }

    // Two uploaded photos can name one file as well: an earlier release took any file of the same size that it found at
    // the target for its own copy.
    const mediaLocation = StorageCore.getMediaLocation();
    if (isTemplateName && (await this.storageMigrationRepository.isNameInUse(sourcePath, entityId, mediaLocation))) {
      this.logger.log(`Keeping ${sourcePath}: another photo or video still uses it`);
      return true;
    }

    // To S3, the source is the file in the library's folder. The library was read when the job began, and it can be
    // deleted while the file is sent or while the job waits for the file's lock. Its photos' delete jobs leave the
    // files in the folder, so this job does too, also for a photo whose row is gone by now. It asks last, so that as
    // little as possible happens between the answer and the delete. The copy in the bucket stays.
    if (isLibraryFile && direction === 'toS3') {
      const library = await this.getLibrary(entityType, entityId, fileType);
      if (!library || library.deletedAt) {
        this.logger.log(`Keeping ${sourcePath}: its library or its photo has been deleted`);
        return true;
      }
    }

    return false;
  }

  /**
  Deletes the object this job has just stored for a row that changed meanwhile, or that is gone with its photo. Nothing
  would find it later, because every job goes by rows. It stays if it may be a file in use.
  */
  private async discardCopy(
    { fileType }: JobOf<JobName.StorageBackendMigrationSingle>,
    assetId: string | undefined,
    backend: StorageBackend,
    key: string,
  ) {
    try {
      // A thumbnail or a video that is made again gets the same key. The job that makes it stores the file first and
      // saves the row after that, so this can be its new file by now, unless the asset is gone.
      const isOwnFile = fileType === 'original' || fileType === AssetFileType.Sidecar;
      if (!isOwnFile && (!assetId || (await this.assetRepository.getById(assetId)))) {
        return;
      }

      if (await this.storageMigrationRepository.isPathInUse(key)) {
        return;
      }
      await backend.delete(key);
      this.logger.log(`Deleted ${key} from S3 again: no photo or video uses it`);
    } catch (error: any) {
      this.logger.warn(`Could not delete ${key} from S3, which no photo or video may be using: ${error.message}`);
    }
  }

  /**
  Copies a file that was sent to `key` to the name it has on disk, and returns where it is to stay. The name stays taken
  that way, first by the file on disk and then by the one in S3. If it became free, another photo could get it, while a
  storage template job that read this row earlier still takes the file with that name for this one.

  It is to stay at `key` if another photo has the name in S3 already: the template can give a name away twice while S3
  cannot be asked. A sidecar has the name of its original, which follows it.
  */
  private async copyToName(backend: StorageBackend, key: string, name: string): Promise<string> {
    for (const path of new Set([name, name.replace(/\.xmp$/, '')])) {
      if ((await backend.exists(path)) && (await this.storageMigrationRepository.isPathInUse(path))) {
        return key;
      }
    }
    await backend.copy(key, name);
    return name;
  }

  /** whether `path` is inside one of `importPaths`, and that folder is there */
  private async isInImportPath(path: string, importPaths: string[]): Promise<boolean> {
    for (const importPath of importPaths) {
      const folder = join(importPath, '/');
      if (path.startsWith(folder) && (await StorageService.getDiskBackend().exists(folder))) {
        return true;
      }
    }
    return false;
  }

  private computeTargetPath(sourcePath: string, direction: StorageMigrationDirection, isLibraryFile: boolean): string {
    const mediaLocation = StorageCore.getMediaLocation();
    if (direction === 'toS3') {
      // e.g. /usr/src/app/upload/library/user/file.jpg -> library/user/file.jpg. A path outside the media location has
      // no key of its own (an external library): it keeps the whole path without its leading slash, as it always has
      return toS3Key(sourcePath, mediaLocation) ?? sourcePath.slice(1);
    }

    // The reverse of the fallback above. Under the media location the next library scan would not find the file in an
    // import path and would trash the photo.
    if (isLibraryFile) {
      return `/${sourcePath}`;
    }

    // toDisk: e.g. library/user/file.jpg -> /usr/src/app/upload/library/user/file.jpg
    return join(mediaLocation, sourcePath);
  }

  private async updatePath(
    entityType: string,
    entityId: string,
    fileType: string | null,
    oldPath: string,
    newPath: string,
  ): Promise<boolean> {
    switch (entityType) {
      case 'asset': {
        if (fileType === 'encodedVideo') {
          return this.storageMigrationRepository.updateAssetEncodedVideoPath(entityId, oldPath, newPath);
        }
        if (fileType === 'depthMap') {
          return this.storageMigrationRepository.updateDepthMapPath(entityId, oldPath, newPath);
        }
        if (fileType === 'dataSaverVideo') {
          return this.storageMigrationRepository.updateDataSaverVideoPath(entityId, oldPath, newPath);
        }
        return this.storageMigrationRepository.updateAssetOriginalPath(entityId, oldPath, newPath);
      }
      case 'assetFace': {
        return this.storageMigrationRepository.updateVideoFaceFramePath(entityId, oldPath, newPath);
      }
      case 'assetFile': {
        return this.storageMigrationRepository.updateAssetFilePath(entityId, oldPath, newPath);
      }
      case 'person': {
        return this.storageMigrationRepository.updatePersonThumbnailPath(entityId, oldPath, newPath);
      }
      case 'user': {
        return this.storageMigrationRepository.updateUserProfileImagePath(entityId, oldPath, newPath);
      }
      default: {
        this.logger.warn(`Unknown entity type: ${entityType}`);
        return false;
      }
    }
  }
}
