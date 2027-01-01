import { HttpException, HttpStatus } from '@nestjs/common';
import type { Request } from 'express';
import { CLS_REQ, ClsServiceManager } from 'nestjs-cls';
import { randomUUID } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { basename, dirname, join } from 'node:path';
import type { Readable } from 'node:stream';
import { DiskStorageBackend, isDiskPath } from 'src/backends/disk-storage.backend.js';
import { FACE_THUMBNAIL_SIZE, THUMBNAIL_DECODING_TIER } from 'src/constants.js';
import { StorageCore, ThumbnailPathEntity } from 'src/cores/storage.core.js';
import { AssetFace, AssetFile } from 'src/database.js';
import { SystemConfig } from 'src/dtos/config.dto.js';
import { AssetEditAction, type CropParameters } from 'src/dtos/editing.dto.js';
import { AssetFileType, AssetType, CacheControl, ImageFormat, ImmichHeader, JobName, StorageFolder } from 'src/enum.js';
import type { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import type { VideoFaceRepository } from 'src/gallery/repositories/video-face.repository.js';
import { toS3Key } from 'src/gallery/utils/s3-key.js';
import {
  getRelativeEncodedVideoPath,
  getRelativeImagePath,
  getRelativeNestedPath,
  getRelativePersonThumbnailPath,
  getRelativeProfileImagePath,
} from 'src/gallery/utils/storage-keys.js';
import { widenSmallFace } from 'src/gallery/utils/video-faces.js';
import { RangeNotSatisfiableError, ServeStrategy, StorageBackend } from 'src/interfaces/storage-backend.interface.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import type { LockRepository } from 'src/repositories/lock.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import type { BoundingBox } from 'src/repositories/machine-learning.repository.js';
import { MediaRepository } from 'src/repositories/media.repository.js';
import type { PersonId, PersonRepository } from 'src/repositories/person.repository.js';
import type { StorageMigrationRepository } from 'src/repositories/storage-migration.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import type { GenerateThumbnailOptions, ImageDimensions, UploadFile } from 'src/types.js';
import { getAssetFile, getAssetFiles } from 'src/utils/asset.util.js';
import {
  ContentDisposition,
  ImmichFileResponse,
  ImmichMediaResponse,
  ImmichRedirectResponse,
  ImmichStreamResponse,
  getFilenameExtension,
  getResponseSignal,
} from 'src/utils/file.js';
import { mimeTypes } from 'src/utils/mime-types.js';
import { clamp } from 'src/utils/misc.js';

// HTTP clients resend custom headers (and some resend Authorization) when they follow a redirect to another host, so a
// request carrying its credential in one of these is proxied instead of redirected to the storage host. Cookies are
// host-scoped and query credentials are not part of the presigned URL, so browsers and the apps keep the redirect.
// Authorization counts only as a bearer token, the one scheme the server reads: Basic auth added by a reverse proxy in
// front of Gallery is not a Gallery credential, and browsers do not resend it to another host.
const CREDENTIAL_HEADERS = [
  ImmichHeader.ApiKey,
  ImmichHeader.UserToken,
  ImmichHeader.SessionToken,
  ImmichHeader.SharedLinkKey,
  ImmichHeader.SharedLinkSlug,
];

const sendsHeaderCredential = () => {
  const headers = ClsServiceManager.getClsService().get<Request | undefined>(CLS_REQ)?.headers;
  if (!headers) {
    return false;
  }
  const authorization = headers.authorization;
  const bearer = typeof authorization === 'string' && authorization.split(' ', 1)[0].toLowerCase() === 'bearer';
  return bearer || CREDENTIAL_HEADERS.some((header) => headers[header]);
};

/** The number of bytes read from a local file up to its end, or undefined when that fails. */
const readSize = async (file: Readable): Promise<number | undefined> => {
  let size = 0;
  try {
    for await (const chunk of file) {
      size += chunk.length;
    }
  } catch {
    return undefined;
  }
  return size;
};

type FaceThumbnailBounds = {
  x1: number;
  y1: number;
  x2: number;
  y2: number;
};

type BackendMediaServerDependencies = {
  assetRepository: AssetRepository;
  galleryAssetRepository: GalleryAssetRepository;
  jobRepository: JobRepository;
  lockRepository: LockRepository;
  logger: LoggingRepository;
  mediaRepository: MediaRepository;
  personRepository: PersonRepository;
  storageMigrationRepository: StorageMigrationRepository;
  storageRepository: StorageRepository;
  videoFaceRepository: VideoFaceRepository;
  getConfig: (options: { withCache: boolean }) => Promise<SystemConfig>;
};

// Plain class (not @Injectable, not a repository), built once in BaseService's constructor and shared as
// `this.backendMedia`: serves files from whichever storage backend owns them (disk or S3), stages S3 objects
// locally for tools that need a path, and renders face crops.
export class BackendMediaServer {
  constructor(private deps: BackendMediaServerDependencies) {}

  /**
  @param options.acceptsRanges set by callers whose route forwards the client's `Range`
         header, so the response may advertise `Accept-Ranges: bytes`.
  @param options.range the client's raw `Range` header, when the route forwards one.
         The backend decides whether to honor it: disk serves ranges through express,
         and S3 in redirect mode leaves them to S3 — so it only changes the S3 proxy
         stream path, which previously ignored ranges entirely.
  */
  async serveFromBackend(
    filePath: string,
    contentType: string,
    cacheControl: CacheControl,
    fileName?: string,
    disposition: ContentDisposition = 'inline',
    options: { range?: string; acceptsRanges?: boolean } = {},
  ): Promise<ImmichMediaResponse> {
    const backend = await this.backendFor(filePath);
    let strategy: ServeStrategy;
    try {
      strategy = await backend.getServeStrategy(filePath, {
        contentType,
        cacheControl,
        fileName,
        disposition,
        range: options.range,
        signal: getResponseSignal(),
        ...(sendsHeaderCredential() && { proxy: true }),
      });
    } catch (error) {
      if (error instanceof RangeNotSatisfiableError) {
        throw new HttpException('Requested range not satisfiable', HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
      }
      throw error;
    }
    const responseDisposition = disposition === 'inline' ? undefined : disposition;

    switch (strategy.type) {
      case 'file': {
        return new ImmichFileResponse({
          path: strategy.path,
          contentType,
          cacheControl,
          fileName,
          disposition: responseDisposition,
        });
      }
      case 'redirect': {
        return new ImmichRedirectResponse({
          url: strategy.url,
          cacheControl: CacheControl.PrivateWithoutCache,
        });
      }
      case 'stream': {
        return new ImmichStreamResponse({
          stream: strategy.stream,
          contentType,
          length: strategy.length,
          contentRange: strategy.contentRange,
          acceptsRanges: options.acceptsRanges,
          cacheControl,
          fileName,
          disposition: responseDisposition,
        });
      }
    }
  }

  /**
  For assets on S3 backends, download to a local temp file for processing by
  tools that require a filesystem path (ffmpeg, exiftool, sharp). Caller is
  responsible for catching `downloadToTemp` errors or letting them propagate.
  
  @param filePath absolute disk path OR S3 relative key (anything that might
                  come from a DB column such as `asset.originalPath`).
  @returns { localPath, cleanup } — cleanup is a no-op for disk paths and
           removes the temp file for S3-sourced paths. Declare the result with
           `await using` (disposal runs cleanup), or call cleanup in a `finally` block.
  */
  async ensureLocalFile(
    filePath: string,
  ): Promise<{ localPath: string; cleanup: () => Promise<void> } & AsyncDisposable> {
    const backend = await this.backendFor(filePath);
    const { tempPath, cleanup } = await backend.downloadToTemp(filePath);
    return { localPath: tempPath, cleanup, [Symbol.asyncDispose]: cleanup };
  }

  /**
  Returns something ffmpeg/ffprobe can read directly: an absolute path as-is,
  or a presigned URL for a storage-backend key. Unlike ensureLocalFile this
  does NOT download the object, so it is safe to call inside a request handler.
  */
  async getProbeInput(filePath: string): Promise<string> {
    const backend = await this.backendFor(filePath);
    return backend.getReadableUrl(filePath);
  }

  /**
  The storage backend that owns `key`, as StorageService.backendFor decides. An absolute path is read through
  the owning service's StorageRepository, so disk I/O goes where upstream code (and its specs) expect it.
  */
  async backendFor(key: string): Promise<StorageBackend> {
    // lazy import to avoid circular dependency (StorageService extends BaseService)
    const { StorageService } = await import('../../services/storage.service.js');
    // no media location: this backend only ever receives absolute paths
    return StorageService.backendFor(key, new DiskStorageBackend('', this.deps.storageRepository));
  }

  /** Whether `path` exists on its backend; with `readable`, a disk file must also be readable. */
  async exists(path: string, options?: { readable?: boolean }): Promise<boolean> {
    const backend = await this.backendFor(path);
    return backend.exists(path, options);
  }

  /**
  The size of what is stored at `path`, on the disk or under an S3 key. Nothing there rejects with an `ENOENT` error
  on either backend, the one upstream's callers already handle for a local file.
  */
  async stat(path: string): Promise<{ size: number }> {
    const backend = await this.backendFor(path);
    try {
      return await backend.stat(path);
    } catch (error: any) {
      if (error?.name === 'NotFound' || error?.$metadata?.httpStatusCode === 404) {
        throw Object.assign(new Error(`ENOENT: nothing is stored at '${path}'`, { cause: error }), { code: 'ENOENT' });
      }
      throw error;
    }
  }

  /**
  Writes `data` to `path` unless something is already there, on the disk (creating its folder) or the S3 backend.
  Returns whether it wrote.

  A motion photo's video goes through here after its row is created and linked to the photo, as upstream orders it, so a
  write that fails leaves the photo linked to a video that is not there. That is left as it is on purpose. The photo
  itself is not affected, and extracting its metadata again finds the row, sees the file is missing and writes it.
  Removing the row on failure is worse: two photos can share one video, and the job whose write failed could delete the
  row and file the other job had just stored. Failing the photo's whole metadata job would lose its other metadata, as
  jobs are not retried.
  */
  async writeFileIfMissing(path: string, data: Buffer, contentType: string): Promise<boolean> {
    const { storageRepository } = this.deps;
    if (isDiskPath(path)) {
      if (await storageRepository.checkFileExists(path)) {
        return false;
      }
      storageRepository.mkdirSync(dirname(path));
      await storageRepository.createFile(path, data);
      return true;
    }

    const backend = await this.backendFor(path);
    if (await backend.exists(path)) {
      return false;
    }
    await backend.put(path, data, { contentType });
    return true;
  }

  /**
  Runs `write` on the sidecar at `sidecarPath`: in place on disk; for an S3 key against a local temp file that is
  then uploaded. An existing S3 sidecar is downloaded first so its contents are kept; otherwise `write` creates a
  fresh XMP at the temp path.

  Writes of one S3 key run one at a time. Two jobs writing an asset's sidecar at once would otherwise both start from
  the same object (or from none), and the later upload would drop what the earlier one wrote. The lock is not shared
  with the other writers of a sidecar key (a storage-template move inside S3, a storage migration): a copy of theirs
  that lands between the check below and the upload is still overwritten.
  */
  async writeSidecar(sidecarPath: string, write: (localPath: string) => Promise<unknown>): Promise<void> {
    if (isDiskPath(sidecarPath)) {
      await write(sidecarPath);
      return;
    }

    const { lockRepository, storageRepository } = this.deps;
    await using _lock = await lockRepository.lock(`sidecar:${sidecarPath}`);
    const backend = await this.backendFor(sidecarPath);
    const sidecarExists = await backend.exists(sidecarPath);
    let localSidecar: { localPath: string; cleanup: () => Promise<void> };
    if (sidecarExists) {
      localSidecar = await this.ensureLocalFile(sidecarPath);
    } else {
      const tempPath = join(tmpdir(), `immich-sidecar-${randomUUID()}.xmp`);
      localSidecar = {
        localPath: tempPath,
        cleanup: async () => {
          try {
            await storageRepository.unlink(tempPath);
          } catch {
            // ignore — file may never have been created if the write failed
          }
        },
      };
    }
    try {
      await write(localSidecar.localPath);
      const stream = storageRepository.createPlainReadStream(localSidecar.localPath);
      await backend.put(sidecarPath, stream, { contentType: 'application/xml' });
    } finally {
      await localSidecar.cleanup();
    }
  }

  /** The configured write backend when it is not the disk: a locally written file then has to be uploaded to it. */
  async getRemoteWriteBackend(): Promise<StorageBackend | undefined> {
    // lazy import to avoid circular dependency (StorageService extends BaseService)
    const { StorageService } = await import('../../services/storage.service.js');
    const writeBackend = StorageService.getWriteBackend();
    return !writeBackend || writeBackend instanceof DiskStorageBackend ? undefined : writeBackend;
  }

  /**
  After generating a file locally, uploads it to S3 if the write backend is S3.
  Returns the key to store in the DB. With `unlink: false` the uploaded file is left for the caller to delete.
  */
  async persistFile(
    localPath: string,
    relativeKey: string,
    contentType?: string,
    { unlink = true }: { unlink?: boolean } = {},
  ): Promise<string> {
    const writeBackend = await this.getRemoteWriteBackend();
    if (!writeBackend) {
      // Disk mode: the file was already written to the final path
      return localPath;
    }
    // S3 mode: upload the locally-generated file
    const stream = this.deps.storageRepository.createPlainReadStream(localPath);
    await writeBackend.put(relativeKey, stream, { contentType });
    // Clean up local temp file
    if (unlink) {
      await this.deps.storageRepository.unlink(localPath).catch(() => {
        /* ignore */
      });
    }
    return relativeKey;
  }

  /**
  Leaves a file the bucket refused (`error`) on disk, as an upload is left there (see `moveUploadToBackend`), until an
  admin runs a storage migration to S3. Failing the job would be final, because jobs are not retried, and an uploaded
  photo's smart search, face and text recognition are only queued after a thumbnail job that succeeded.

  `readPath` is the path the job read from the file's row, if it has one. When that is an S3 key, the refusal fails the
  job as before: the object is still good, and a row moved to the disk would leave it in the way of a later migration.
  It also fails the job when `save`, for a caller that saves the path here, returns that it did not, and when the file
  cannot be read to its end. That can be what `error` is about, and "Missing" skips a file that has a row.
  */
  private async keepOnDisk(
    error: unknown,
    localPath: string,
    readPath: string | null | undefined,
    save: () => Promise<boolean> = () => Promise.resolve(true),
  ): Promise<void> {
    const isInBucket = !!readPath && !isDiskPath(readPath);
    // Read in full, because a path on a bad disk can still answer a stat. Another job that makes the same file may also
    // have uploaded and unlinked it already: then there is nothing to keep.
    const isReadable = async () =>
      (await readSize(this.deps.storageRepository.createPlainReadStream(localPath))) !== undefined;
    if (isInBucket || !(await isReadable()) || !(await save())) {
      throw error;
    }
    this.deps.logger.error(`Failed to move ${localPath} to the storage backend, so it stays on disk: ${error}`);
  }

  /**
  Deletes files that no row names any more. Where uploads go to S3, those on disk go at once: a queued deletion could
  run after the next job has kept a file at the same path (see `keepOnDisk`), and delete that one.
  */
  async deleteFiles(paths: string[]): Promise<void> {
    const { jobRepository, logger, storageRepository } = this.deps;
    const isKeptOnDisk = !!(await this.getRemoteWriteBackend());
    const queued: string[] = [];
    for (const path of paths) {
      if (!isKeptOnDisk || !isDiskPath(path)) {
        queued.push(path);
        continue;
      }
      try {
        await storageRepository.unlink(path);
      } catch (error: any) {
        logger.warn('Unable to remove file', error);
      }
    }
    if (queued.length > 0) {
      await jobRepository.queue({ name: JobName.FileDelete, data: { files: queued } });
    }
  }

  /**
  `persistFile` for a single file, whose path it also saves. The local file goes only after that, because saving can
  fail while the row names this very file, as it does after an outage. It goes at once: a queued deletion could hit the
  file the next job makes at the same path.

  `row.saveKept` saves the path of a file that stays on disk, but only while the row names `from`. Since the job read
  the row, a storage migration can have moved the old file to the bucket, or another job can have stored the same file
  there, and both delete the file on disk.
  */
  private async persistAndSave(
    localPath: string,
    relativeKey: string,
    readPath: string | null,
    row: { save: (path: string) => Promise<unknown>; saveKept: (from: string | null) => Promise<boolean> },
  ): Promise<string> {
    let path: string;
    try {
      path = await this.persistFile(localPath, relativeKey, mimeTypes.lookup(localPath), { unlink: false });
    } catch (error) {
      await this.keepOnDisk(
        error,
        localPath,
        readPath,
        // the row can also name this very file by now, because another job that makes it was refused as well
        async () => (await row.saveKept(readPath)) || row.saveKept(localPath),
      );
      return localPath;
    }
    await row.save(path);
    if (path !== localPath) {
      await this.deps.storageRepository.unlink(localPath).catch(() => {
        /* ignore */
      });
    }
    return path;
  }

  /** Stores the converted video written at `localPath`, on S3 if that is the write backend, and saves its path. */
  async saveEncodedVideo(asset: ThumbnailPathEntity & { files: AssetFile[] }, localPath: string): Promise<void> {
    const file = { assetId: asset.id, type: AssetFileType.EncodedVideo };
    const readPath = getAssetFile(asset.files, file.type, { isEdited: false })?.path ?? null;
    await this.persistAndSave(localPath, getRelativeEncodedVideoPath(asset), readPath, {
      save: (path) => this.deps.assetRepository.upsertFile({ ...file, path, isEdited: false }),
      saveKept: (from) =>
        this.deps.galleryAssetRepository.saveFileIfUnchanged({ ...file, readPath: from, path: localPath }),
    });
  }

  /** The same for the thumbnail of a person whose row named `readPath`. Returns the path it saved. */
  savePersonThumbnail(person: PersonId, localPath: string, readPath: string): Promise<string> {
    const format = localPath.split('.').pop() as ImageFormat;
    return this.persistAndSave(localPath, getRelativePersonThumbnailPath(person, format), readPath, {
      save: (thumbnailPath) => this.deps.personRepository.update({ ...person, thumbnailPath }),
      // an unchanged path is saved too: that moves `updatedAt`, which tells clients to fetch the picture again
      saveKept: (from) =>
        this.deps.storageMigrationRepository.updatePersonThumbnailPath(person.personGroupId, from ?? '', localPath),
    });
  }

  /**
  Lets one job at a time make the image files of an asset or move them, where they go to S3. Two would write them at the
  same local paths: one keeps a file the bucket refused, and the other deletes it after its own upload, as a storage
  migration does after its copy. Take it before reading the asset's files. It is not the lock of the asset itself, which
  an upload or a move of the original can hold for long.
  */
  async lockImageFiles(assetId: string): Promise<AsyncDisposable | undefined> {
    return (await this.getRemoteWriteBackend()) ? this.deps.lockRepository.lock(`image-files:${assetId}`) : undefined;
  }

  /**
  Persists every generated image file and rewrites its path to the stored location.
  Every ffmpeg/sharp output path must go through this — forgetting it is how the
  trim thumbnails ended up unpersisted on S3 (gh#671).

  A file the bucket refuses stays on disk, which needs `lockImageFiles`. With `keepRefused: false` the refusal throws.
  */
  async persistImageFiles(
    asset: ThumbnailPathEntity & { files: { path: string; type: AssetFileType; isEdited: boolean }[] },
    files: { path: string; type: AssetFileType; isEdited: boolean }[],
    { keepRefused = true }: { keepRefused?: boolean } = {},
  ): Promise<void> {
    for (const file of files) {
      const relativeKey = getRelativeImagePath(asset, {
        fileType: file.type,
        format: file.path.split('.').pop() as ImageFormat,
        isEdited: file.isEdited,
      });
      const current = asset.files.find(({ type, isEdited }) => type === file.type && isEdited === file.isEdited);
      // A local file its row still names stays until the row is saved, because the job can fail before that. `syncFiles`
      // then deletes it, as every file it replaces.
      const unlink = current?.path !== file.path;
      try {
        file.path = await this.persistFile(file.path, relativeKey, mimeTypes.lookup(file.path), { unlink });
      } catch (error) {
        if (!keepRefused) {
          throw error;
        }
        await this.keepOnDisk(error, file.path, current?.path);
      }
    }
  }

  /** Uploads a locally generated profile image to an S3 write backend; returns the path to store on the user. */
  async persistProfileImage(userId: string, profileImagePath: string): Promise<string> {
    const writeBackend = await this.getRemoteWriteBackend();
    if (!writeBackend) {
      return profileImagePath;
    }

    const relativeKey = getRelativeProfileImagePath(userId, basename(profileImagePath));
    const stream = createReadStream(profileImagePath);
    await writeBackend.put(relativeKey, stream, { contentType: mimeTypes.lookup(profileImagePath) });
    // After S3 upload, drop the local generated file and store the relative key. The file goes now, not through a
    // queued job: the key maps back to this path for a migration to disk, which a job still waiting would then undo.
    await this.deps.storageRepository.unlink(profileImagePath).catch(() => {
      /* ignore */
    });
    return relativeKey;
  }

  /**
  Moves a just-created upload (and its sidecar) to an S3 write backend. Returns whether there is one: the caller must
  then keep the asset and its files from here on, whatever fails later. When that is queuing the upload's first job, the
  nightly run does it (see `GalleryBaseService.queueUnprocessedUploads`).

  The asset exists before its file is sent, which can take minutes. Meanwhile any other upload of the same file by the
  same user is answered as a duplicate of it, and a client may delete its own copy on that answer (the CLI's
  `--delete`), so removing the asset afterwards could remove the last copy of a photo. A failed move is therefore
  logged, not thrown, and the asset stays where its row says. That is normally the server's disk, until an admin runs a
  storage migration to S3. It is elsewhere if another writer moved the file first, or in the bucket if a save that
  reported an error had in fact committed.

  It is thrown only when it leaves the asset with a local file that cannot be read. The good copy is then the client's,
  which a client may delete once the upload succeeds, so the caller has to remove the asset and fail the upload.
  */
  async moveUploadToBackend(
    asset: { id: string; ownerId: string },
    file: Pick<UploadFile, 'originalPath' | 'size'>,
    sidecarFile?: Pick<UploadFile, 'originalPath'>,
  ): Promise<boolean> {
    const writeBackend = await this.getRemoteWriteBackend();
    if (!writeBackend) {
      return false;
    }

    try {
      await this.sendUpload(writeBackend, asset, file, sidecarFile);
    } catch (error: Error | any) {
      this.deps.logger.error(`Failed to move upload ${asset.id} to the storage backend: ${error}`, error?.stack);
      if (await this.isUploadUnreadable(asset.id, file, sidecarFile)) {
        throw error;
      }
    }
    return true;
  }

  /**
  Whether a row of the asset names a local file of this upload that cannot be read to its end. Both are read again in
  full, because a path on a bad disk can still answer a stat. The original must also have the size it was received with.
  The sidecar need not: an edit of the asset's metadata meanwhile writes into this very file.
  */
  private async isUploadUnreadable(
    assetId: string,
    file: Pick<UploadFile, 'originalPath' | 'size'>,
    sidecarFile?: Pick<UploadFile, 'originalPath'>,
  ) {
    const unreadable: string[] = [];
    if ((await readSize(createReadStream(file.originalPath))) !== file.size) {
      unreadable.push(file.originalPath);
    }
    if (sidecarFile && (await readSize(createReadStream(sidecarFile.originalPath))) === undefined) {
      unreadable.push(sidecarFile.originalPath);
    }
    if (unreadable.length === 0) {
      return false;
    }

    // no row names it when another writer moved the file, or when the asset was deleted meanwhile
    const named = await this.getNamedPaths(assetId);
    const lost = unreadable.filter((path) => named.has(path));
    if (lost.length > 0) {
      this.deps.logger.error(`Failing upload ${assetId}: ${lost.join(', ')} cannot be read from the server's disk`);
    }
    return lost.length > 0;
  }

  /** What the asset's original and sidecar rows name now, local paths or keys. Empty when the asset is gone. */
  private async getNamedPaths(assetId: string): Promise<Set<string | undefined>> {
    const current = await this.deps.assetRepository.getById(assetId, { files: true });
    return new Set(current ? [current.originalPath, getAssetFiles(current.files ?? []).sidecarFile?.path] : []);
  }

  /**
  Uploads both files, saves both rows at the keys in one transaction that changes them only while they still name the
  local files, and then unlinks the local files itself. A queued deletion could run long after a storage migration to
  disk had adopted the local file again. Nothing is undone once the transaction has committed: an unlink that fails is
  logged and that file stays on disk.

  A failure before the commit (an upload that failed, or rows another writer changed first) changes no row and deletes
  no local file, and is rethrown: the asset is where its row says. The objects sent so far are then deleted only where
  no other job can come to name them. When the original's key is the key a storage migration to S3 computes for its
  local file (a resumable upload, named by the asset's id), that migration adopts an object it finds there, so every
  object stays and is logged. Otherwise (a multipart upload, named by the upload's uuid) an object is deleted once a
  fresh read of the asset shows that no row names it.

  A save that throws has an unknown outcome, since it may have committed: this method deletes nothing, in the bucket or
  on disk, logs both keys and both local paths, and rethrows.
  */
  private async sendUpload(
    writeBackend: StorageBackend,
    asset: { id: string; ownerId: string },
    file: Pick<UploadFile, 'originalPath'>,
    sidecarFile?: Pick<UploadFile, 'originalPath'>,
  ) {
    const { galleryAssetRepository, logger } = this.deps;
    const key = getRelativeNestedPath(
      StorageFolder.Upload,
      asset.ownerId,
      `${asset.id}${getFilenameExtension(file.originalPath)}`,
    );
    const sidecar = sidecarFile && {
      from: sidecarFile.originalPath,
      to: getRelativeNestedPath(StorageFolder.Upload, asset.ownerId, `${asset.id}.xmp`),
    };

    // an upload that reports an error may still have stored the object, so each one counts as sent once it is started
    const sent: string[] = [];
    try {
      sent.push(key);
      await writeBackend.put(key, createReadStream(file.originalPath), {
        contentType: mimeTypes.lookup(file.originalPath),
      });
      if (sidecar) {
        sent.push(sidecar.to);
        await writeBackend.put(sidecar.to, createReadStream(sidecar.from));
      }
    } catch (error) {
      await this.discardUnsavedUpload(writeBackend, asset.id, file.originalPath, key, sent);
      throw error;
    }

    let saved: boolean;
    try {
      saved = await galleryAssetRepository.saveUploadMove({ id: asset.id, from: file.originalPath, to: key }, sidecar);
    } catch (error: Error | any) {
      const paths = [file.originalPath, sidecar?.from, key, sidecar?.to].filter(Boolean).join(', ');
      logger.error(`Saving the move of upload ${asset.id} had an unknown outcome, keeping ${paths}: ${error}`);
      throw error;
    }
    if (!saved) {
      await this.discardUnsavedUpload(writeBackend, asset.id, file.originalPath, key, sent);
      throw new Error(
        `Asset ${asset.id} was changed by another writer while its upload was moved to the storage backend`,
      );
    }

    for (const localPath of [file.originalPath, sidecar?.from]) {
      if (!localPath) {
        continue;
      }
      try {
        await this.deps.storageRepository.unlink(localPath);
      } catch (error: Error | any) {
        logger.error(`Failed to delete ${localPath} after moving upload ${asset.id} to the storage backend: ${error}`);
      }
    }
  }

  /** After a move that saved nothing: deletes each object it sent that no other job can come to name (see above). */
  private async discardUnsavedUpload(
    writeBackend: StorageBackend,
    assetId: string,
    localPath: string,
    key: string,
    sent: string[],
  ) {
    const { logger } = this.deps;
    if (toS3Key(localPath, StorageCore.getMediaLocation()) === key) {
      logger.warn(`Keeping ${sent.join(', ')} of upload ${assetId}: a storage migration to S3 adopts it from there`);
      return;
    }

    let named: Set<string | undefined>;
    try {
      named = await this.getNamedPaths(assetId);
    } catch (error: Error | any) {
      logger.error(`Keeping ${sent.join(', ')} of upload ${assetId}: its rows could not be read: ${error}`);
      return;
    }

    for (const object of sent) {
      if (named.has(object)) {
        logger.warn(`Keeping ${object} of upload ${assetId}: a row of the asset names it`);
        continue;
      }
      try {
        await writeBackend.delete(object);
      } catch (error: Error | any) {
        logger.error(`Failed to delete ${object} of the unsaved upload ${assetId}: ${error}`);
      }
    }
  }

  /**
  Resumable uploads (immich-34070) finish on disk in the upload folder, as multipart uploads do, but after the asset
  row exists. Move them to the write backend the same way. A sidecar sits next to the file as `<path>.xmp`. A failed
  move is only logged, because the client has finished the upload. The objects it sent stay in the bucket. The
  original's object is at the key a storage migration to S3 computes for the local file, so that migration adopts it.
  The sidecar's key (`<id>.xmp`) is not the key that migration computes for the local `<path>.xmp` (`<id><ext>.xmp`), so
  a kept sidecar object is found only by the sidecar check's `<dir>/<name>.xmp` candidate, beside the original's key.
  */
  async moveResumableUploadToBackend(asset: { id: string; ownerId: string }, path: string) {
    const writeBackend = await this.getRemoteWriteBackend();
    if (!writeBackend) {
      return;
    }

    const sidecarPath = `${path}.xmp`;
    const hasSidecar = await this.deps.storageRepository.checkFileExists(sidecarPath);
    try {
      await this.sendUpload(
        writeBackend,
        asset,
        { originalPath: path },
        hasSidecar ? { originalPath: sidecarPath } : undefined,
      );
    } catch (error: Error | any) {
      this.deps.logger.error(`Failed to move upload ${asset.id} to the storage backend: ${error}`, error?.stack);
    }
  }

  /**
  The image a face's box refers to: the best frame of a video face sampled across the whole video
  (specs/2026-10-31-video-face-frames-design.md), else the asset's preview, else its thumbnail.
  */
  async getFaceThumbnailSource({ id, assetId }: { id: string; assetId: string }): Promise<string | null> {
    const framePath = await this.deps.videoFaceRepository.getFramePath(id);
    if (framePath) {
      return framePath;
    }

    const preview = await this.deps.assetRepository.getForThumbnail(assetId, AssetFileType.Preview, false);
    if (preview.path) {
      return preview.path;
    }

    const thumbnail = await this.deps.assetRepository.getForThumbnail(assetId, AssetFileType.Thumbnail, false);
    return thumbnail.path ?? null;
  }

  /**
  The person thumbnail's source and crop region. For a video whose representative face was sampled across the whole
  video, that is the face's best frame, with a small face widened to show its surroundings (widenSmallFace).
  Otherwise the preview and the face box, as upstream crops them.
  */
  async getPersonThumbnailSource(
    { ownerId, personGroupId }: { ownerId: string; personGroupId: string },
    data: { type: AssetType; previewPath: string | null; oldWidth: number; oldHeight: number } & BoundingBox,
  ): Promise<{ previewPath: string | null } & BoundingBox> {
    const { type, previewPath, oldWidth, oldHeight, x1, y1, x2, y2 } = data;
    const framePath =
      type === AssetType.Video
        ? await this.deps.videoFaceRepository.getRepresentativeFramePath({ ownerId, personGroupId })
        : undefined;
    if (!framePath) {
      return { previewPath, x1, y1, x2, y2 };
    }
    return { previewPath: framePath, ...widenSmallFace({ x1, y1, x2, y2 }, { width: oldWidth, height: oldHeight }) };
  }

  /**
  `widen` says the source is a sampled video frame; left out, that is the case when it is the face's stored best
  frame. A sighting's frame, extracted for one request, passes it explicitly.
  */
  async generateFaceThumbnailResponse(
    face: AssetFace,
    sourcePath: string,
    { widen }: { widen?: boolean } = {},
  ): Promise<ImmichMediaResponse> {
    const { image } = await this.deps.getConfig({ withCache: true });
    const faceBox = { x1: face.boundingBoxX1, y1: face.boundingBoxY1, x2: face.boundingBoxX2, y2: face.boundingBoxY2 };
    // A video face cut from a sampled frame is widened when small, as its person thumbnail is.
    const isVideoFrame = widen ?? sourcePath === (await this.deps.videoFaceRepository.getFramePath(face.id));
    const cropBox = isVideoFrame
      ? widenSmallFace(faceBox, { width: face.imageWidth, height: face.imageHeight })
      : faceBox;
    const source = await this.ensureLocalFile(sourcePath);
    const tempDir = await mkdtemp(join(tmpdir(), 'gallery-face-thumbnail-'));
    const outputPath = join(tempDir, 'thumbnail.jpeg');

    try {
      using decoded = await this.deps.mediaRepository.decodeImage(source.localPath, {
        profile: image.colorspace,
        strict: process.env.IMMICH_PROCESS_INVALID_IMAGES !== 'true',
      });

      const thumbnailOptions: GenerateThumbnailOptions = {
        format: ImageFormat.Jpeg,
        quality: image.thumbnail.quality,
        progressive: false,
        effort: image.thumbnail.effort,
        size: FACE_THUMBNAIL_SIZE,
        decodingTier: THUMBNAIL_DECODING_TIER,
        edits: [
          {
            action: AssetEditAction.Crop,
            parameters: this.getFaceThumbnailCrop(
              {
                old: { width: face.imageWidth, height: face.imageHeight },
                new: { width: decoded.width, height: decoded.height },
              },
              cropBox,
            ),
          },
        ],
      };

      await this.deps.mediaRepository.generateThumbnail(decoded, thumbnailOptions, outputPath);
    } catch (error) {
      await rm(tempDir, { recursive: true, force: true });
      throw error;
    } finally {
      await source.cleanup();
    }

    const cleanup = () => {
      void rm(tempDir, { recursive: true, force: true }).catch(() => {});
    };
    const stream = createReadStream(outputPath);
    stream.once('close', cleanup);
    stream.once('error', cleanup);

    return new ImmichStreamResponse({
      stream,
      contentType: 'image/jpeg',
      // A face crop is immutable for a given faceId (the bounding box and source preview don't change), so let
      // the browser cache it (B5). Without this the review grid re-fetched — and the server re-decoded, cropped
      // and re-encoded — every visible tile on every visit.
      cacheControl: CacheControl.PrivateWithCache,
    });
  }

  private getFaceThumbnailCrop(
    dims: { old: ImageDimensions; new: ImageDimensions },
    { x1, y1, x2, y2 }: FaceThumbnailBounds,
  ): CropParameters {
    if (
      !this.hasPositiveDimensions(dims.old) ||
      !this.hasPositiveDimensions(dims.new) ||
      [x1, y1, x2, y2].some((value) => !Number.isFinite(value)) ||
      x2 <= x1 ||
      y2 <= y1
    ) {
      return this.getCenteredFaceThumbnailCrop(dims.new);
    }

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
    const targetHalfSize = Math.floor(Math.max(halfWidth, halfHeight) * 1.1);
    const newHalfSize = Math.min(
      middleX - Math.max(0, middleX - targetHalfSize),
      middleY - Math.max(0, middleY - targetHalfSize),
      Math.min(dims.new.width - 1, middleX + targetHalfSize) - middleX,
      Math.min(dims.new.height - 1, middleY + targetHalfSize) - middleY,
    );

    const crop = {
      x: middleX - newHalfSize,
      y: middleY - newHalfSize,
      width: newHalfSize * 2,
      height: newHalfSize * 2,
    };

    return this.hasValidCrop(crop) ? crop : this.getCenteredFaceThumbnailCrop(dims.new);
  }

  private hasPositiveDimensions(dimensions: ImageDimensions) {
    return (
      Number.isFinite(dimensions.width) &&
      dimensions.width > 0 &&
      Number.isFinite(dimensions.height) &&
      dimensions.height > 0
    );
  }

  private hasValidCrop(crop: CropParameters) {
    return (
      Number.isFinite(crop.x) &&
      crop.x >= 0 &&
      Number.isFinite(crop.y) &&
      crop.y >= 0 &&
      Number.isFinite(crop.width) &&
      crop.width > 0 &&
      Number.isFinite(crop.height) &&
      crop.height > 0
    );
  }

  private getCenteredFaceThumbnailCrop(dimensions: ImageDimensions): CropParameters {
    const width = this.toPositiveInteger(dimensions.width, FACE_THUMBNAIL_SIZE);
    const height = this.toPositiveInteger(dimensions.height, FACE_THUMBNAIL_SIZE);
    const size = Math.min(width, height);

    return {
      x: Math.floor((width - size) / 2),
      y: Math.floor((height - size) / 2),
      width: size,
      height: size,
    };
  }

  private toPositiveInteger(value: number, fallback: number) {
    const rounded = Math.floor(value);
    return Number.isFinite(rounded) && rounded > 0 ? rounded : fallback;
  }
}
