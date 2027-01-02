import { createHash } from 'node:crypto';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { Readable } from 'node:stream';
import { text } from 'node:stream/consumers';
import { Mock } from 'vitest';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { defaults } from 'src/dtos/config.dto.js';
import { AssetFileType, DatabaseLock, ImmichWorker, JobName, JobStatus, QueueName, StorageFolder } from 'src/enum.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { QueueService } from 'src/services/queue.service.js';
import { StorageMigrationService } from 'src/services/storage-migration.service.js';
import { StorageService } from 'src/services/storage.service.js';
import type { JobOf } from 'src/types.js';
import { mockEnvData } from 'test/repositories/config.repository.mock.js';
import { ServiceMocks, automock, makeStream, newTestService } from 'test/utils.js';

describe(StorageMigrationService.name, () => {
  let sut: StorageMigrationService;
  let mocks: ServiceMocks;

  let mockDiskBackend: {
    exists: ReturnType<typeof vi.fn>;
    get: ReturnType<typeof vi.fn>;
    put: ReturnType<typeof vi.fn>;
    stat: ReturnType<typeof vi.fn>;
    delete: ReturnType<typeof vi.fn>;
    getServeStrategy: ReturnType<typeof vi.fn>;
    downloadToTemp: ReturnType<typeof vi.fn>;
  };

  let mockS3Backend: {
    exists: ReturnType<typeof vi.fn>;
    get: ReturnType<typeof vi.fn>;
    put: Mock<(key: string, source: Readable) => Promise<unknown>>;
    stat: ReturnType<typeof vi.fn>;
    delete: ReturnType<typeof vi.fn>;
    getServeStrategy: ReturnType<typeof vi.fn>;
    downloadToTemp: ReturnType<typeof vi.fn>;
  };

  beforeEach(() => {
    ({ sut, mocks } = newTestService(StorageMigrationService));
    mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);

    mockDiskBackend = {
      exists: vi.fn(),
      get: vi.fn(),
      put: vi.fn(),
      stat: vi.fn(),
      delete: vi.fn(),
      getServeStrategy: vi.fn(),
      downloadToTemp: vi.fn(),
    };

    mockS3Backend = {
      exists: vi.fn(),
      get: vi.fn(),
      put: vi.fn(),
      stat: vi.fn(),
      delete: vi.fn(),
      getServeStrategy: vi.fn(),
      downloadToTemp: vi.fn(),
    };

    vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue(
      mockDiskBackend as unknown as ReturnType<typeof StorageService.getDiskBackend>,
    );
    vi.spyOn(StorageService, 'getS3Backend').mockReturnValue(
      mockS3Backend as unknown as ReturnType<typeof StorageService.getS3Backend>,
    );
    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue('/usr/src/app/upload');
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('should work', () => {
    expect(sut).toBeDefined();
  });

  describe('getEstimate', () => {
    it('should return file counts and size from repository', async () => {
      const fileCounts = {
        originals: 100,
        thumbnails: 200,
        previews: 150,
        fullsize: 50,
        sidecars: 10,
        encodedVideos: 30,
        personThumbnails: 20,
        profileImages: 5,
      };
      mocks.storageMigration.getFileCounts.mockResolvedValue(fileCounts);
      mocks.storageMigration.getOriginalsSizeEstimate.mockResolvedValue(1_000_000);

      const result = await sut.getEstimate('toS3');

      expect(result).toEqual({
        direction: 'toS3',
        fileCounts: {
          ...fileCounts,
          total: 565,
        },
        estimatedSizeBytes: 1_000_000,
      });
      expect(mocks.storageMigration.getFileCounts).toHaveBeenCalledWith('toS3', false);
      expect(mocks.storageMigration.getOriginalsSizeEstimate).toHaveBeenCalledWith('toS3', false);
    });
  });

  describe('start', () => {
    const defaultOptions = {
      direction: 'toS3' as const,
      deleteSource: false,
      fileTypes: {
        originals: true,
        thumbnails: true,
        previews: true,
        fullsize: true,
        encodedVideos: true,
        sidecars: true,
        personThumbnails: true,
        profileImages: true,
      },
      concurrency: 4,
    };

    const nonZeroFileCounts = {
      originals: 10,
      thumbnails: 0,
      previews: 0,
      fullsize: 0,
      sidecars: 0,
      encodedVideos: 0,
      personThumbnails: 0,
      profileImages: 0,
    };
    const idleQueue = { active: 0, completed: 0, failed: 0, delayed: 0, waiting: 0 };

    it('should validate backend config, check no migration in progress, queue orchestrator, and return batchId', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ storage: { backend: 's3' } }));
      mocks.job.getJobCounts.mockResolvedValue(idleQueue);
      mockS3Backend.exists.mockResolvedValue(true);
      mocks.storageMigration.getFileCounts.mockResolvedValue(nonZeroFileCounts);

      const result = await sut.start(defaultOptions);

      expect(result).toHaveProperty('batchId');
      expect(typeof result.batchId).toBe('string');
      expect(mocks.job.getJobCounts).toHaveBeenCalledWith(QueueName.StorageBackendMigration);
      expect(mocks.job.queue).toHaveBeenCalledWith(
        expect.objectContaining({
          name: JobName.StorageBackendMigrationQueueAll,
          data: expect.objectContaining({
            direction: 'toS3',
            deleteSource: false,
            batchId: result.batchId,
          }),
        }),
      );
    });

    it('should throw if backend config does not match direction (toS3 but backend=disk)', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ storage: { backend: 'disk' } }));

      await expect(sut.start(defaultOptions)).rejects.toThrow(
        'Storage backend must be set to "s3" (IMMICH_STORAGE_BACKEND=s3) to migrate to S3',
      );
    });

    it('should throw if backend config does not match direction (toDisk but backend=s3)', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ storage: { backend: 's3' } }));

      await expect(sut.start({ ...defaultOptions, direction: 'toDisk' })).rejects.toThrow(
        'Storage backend must be set to "disk" (IMMICH_STORAGE_BACKEND=disk) to migrate to disk',
      );
    });

    it('should throw if migration already active', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ storage: { backend: 's3' } }));
      mocks.job.getJobCounts.mockResolvedValue({ ...idleQueue, active: 1 });
      mockS3Backend.exists.mockResolvedValue(true);
      mocks.storageMigration.getFileCounts.mockResolvedValue(nonZeroFileCounts);

      await expect(sut.start(defaultOptions)).rejects.toThrow('A storage migration is already in progress');
    });

    it('should throw if there are no files to migrate', async () => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ storage: { backend: 's3' } }));
      mockS3Backend.exists.mockResolvedValue(true);
      mocks.storageMigration.getFileCounts.mockResolvedValue({
        originals: 0,
        thumbnails: 0,
        previews: 0,
        fullsize: 0,
        sidecars: 0,
        encodedVideos: 0,
        personThumbnails: 0,
        profileImages: 0,
      });

      await expect(sut.start(defaultOptions)).rejects.toThrow('No files to migrate');
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });
  });

  describe('handleQueueAll', () => {
    const baseJob = {
      direction: 'toS3' as const,
      deleteSource: false,
      batchId: 'batch-1',
      concurrency: 4,
    };

    const allFileTypes = {
      originals: true,
      thumbnails: true,
      previews: true,
      fullsize: true,
      encodedVideos: true,
      sidecars: true,
      personThumbnails: true,
      profileImages: true,
    };

    beforeEach(() => {
      mocks.config.getEnv.mockReturnValue(mockEnvData({ storage: { backend: 's3' } }));
    });

    it('should stream files based on fileTypes flags and queue worker jobs', async () => {
      mocks.storageMigration.streamOriginals.mockReturnValue(
        makeStream([{ id: 'asset-1', originalPath: '/usr/src/app/upload/library/user/ab/cd/file.jpg' }]),
      );
      mocks.storageMigration.streamAssetFiles.mockReturnValue(
        makeStream([
          {
            id: 'file-1',
            assetId: 'asset-1',
            path: '/usr/src/app/upload/thumbs/user/ab/cd/thumb.webp',
            type: AssetFileType.Thumbnail,
          },
        ]),
      );
      mocks.storageMigration.streamDepthMaps.mockReturnValue(
        makeStream([{ assetId: 'asset-1', path: '/usr/src/app/upload/thumbs/user/ab/cd/asset-1_depth.png' }]),
      );
      mocks.storageMigration.streamEncodedVideos.mockReturnValue(
        makeStream([
          {
            id: 'file-2',
            assetId: 'asset-2',
            path: '/usr/src/app/upload/encoded-video/user/ab/cd/video.mp4',
            type: AssetFileType.EncodedVideo,
          },
        ]),
      );
      mocks.storageMigration.streamDataSaverVideos.mockReturnValue(
        makeStream([{ assetId: 'asset-2', path: '/usr/src/app/upload/encoded-video/user/ab/cd/asset-2_ds.mp4' }]),
      );
      mocks.storageMigration.streamPersonThumbnails.mockReturnValue(
        makeStream([
          {
            ownerId: 'owner-1',
            personGroupId: 'person-1',
            thumbnailPath: '/usr/src/app/upload/thumbs/user/ab/cd/person.jpeg',
          },
        ]),
      );
      mocks.storageMigration.streamVideoFaceFrames.mockReturnValue(
        makeStream([{ faceId: 'face-1', path: '/usr/src/app/upload/thumbs/user/ab/cd/asset-2_faces/face-1.jpeg' }]),
      );
      mocks.storageMigration.streamProfileImages.mockReturnValue(
        makeStream([{ id: 'user-1', profileImagePath: '/usr/src/app/upload/profile/user/ab/cd/profile.jpg' }]),
      );

      const result = await sut.handleQueueAll({ ...baseJob, fileTypes: allFileTypes });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.job.queueAll).toHaveBeenCalled();

      // Verify the jobs were queued
      const queuedJobs = mocks.job.queueAll.mock.calls.flat().flat();
      expect(queuedJobs).toHaveLength(8);
      for (const job of queuedJobs) {
        expect(job).toHaveProperty('data.concurrency', baseJob.concurrency);
      }
      expect(queuedJobs).toContainEqual(
        expect.objectContaining({
          data: expect.objectContaining({
            entityType: 'asset',
            entityId: 'asset-2',
            fileType: 'dataSaverVideo',
            sourcePath: '/usr/src/app/upload/encoded-video/user/ab/cd/asset-2_ds.mp4',
          }),
        }),
      );
      expect(queuedJobs).toContainEqual(
        expect.objectContaining({
          data: expect.objectContaining({
            entityType: 'assetFace',
            entityId: 'face-1',
            fileType: 'videoFaceFrame',
            sourcePath: '/usr/src/app/upload/thumbs/user/ab/cd/asset-2_faces/face-1.jpeg',
          }),
        }),
      );
      expect(queuedJobs).toContainEqual(
        expect.objectContaining({
          data: expect.objectContaining({
            entityType: 'asset',
            entityId: 'asset-1',
            fileType: 'depthMap',
            sourcePath: '/usr/src/app/upload/thumbs/user/ab/cd/asset-1_depth.png',
          }),
        }),
      );
      expect(queuedJobs[0]).toEqual(
        expect.objectContaining({
          name: JobName.StorageBackendMigrationSingle,
          data: expect.objectContaining({
            entityType: 'asset',
            entityId: 'asset-1',
            fileType: 'original',
            sourcePath: '/usr/src/app/upload/library/user/ab/cd/file.jpg',
          }),
        }),
      );
    });

    it('should only queue enabled file types (thumbnails=false skips thumbnails)', async () => {
      mocks.storageMigration.streamOriginals.mockReturnValue(
        makeStream([{ id: 'asset-1', originalPath: '/usr/src/app/upload/library/user/ab/cd/file.jpg' }]),
      );
      mocks.storageMigration.streamAssetFiles.mockReturnValue(makeStream([]));
      mocks.storageMigration.streamEncodedVideos.mockReturnValue(makeStream([]));
      mocks.storageMigration.streamPersonThumbnails.mockReturnValue(makeStream([]));
      mocks.storageMigration.streamVideoFaceFrames.mockReturnValue(makeStream([]));
      mocks.storageMigration.streamProfileImages.mockReturnValue(makeStream([]));

      const fileTypes = {
        originals: true,
        thumbnails: false,
        previews: false,
        fullsize: false,
        encodedVideos: false,
        sidecars: false,
        personThumbnails: false,
        profileImages: false,
      };

      const result = await sut.handleQueueAll({ ...baseJob, fileTypes });

      expect(result).toBe(JobStatus.Success);
      expect(mocks.storageMigration.streamOriginals).toHaveBeenCalledWith('toS3', undefined);
      expect(mocks.storageMigration.streamAssetFiles).not.toHaveBeenCalled();
      expect(mocks.storageMigration.streamDepthMaps).not.toHaveBeenCalled();
      expect(mocks.storageMigration.streamEncodedVideos).not.toHaveBeenCalled();
      expect(mocks.storageMigration.streamDataSaverVideos).not.toHaveBeenCalled();
      expect(mocks.storageMigration.streamPersonThumbnails).not.toHaveBeenCalled();
      expect(mocks.storageMigration.streamVideoFaceFrames).not.toHaveBeenCalled();
      expect(mocks.storageMigration.streamProfileImages).not.toHaveBeenCalled();
    });

    it('should stream asset files for selected thumbnail types only', async () => {
      mocks.storageMigration.streamOriginals.mockReturnValue(makeStream([]));
      mocks.storageMigration.streamAssetFiles.mockReturnValue(makeStream([]));
      mocks.storageMigration.streamDepthMaps.mockReturnValue(makeStream([]));
      mocks.storageMigration.streamEncodedVideos.mockReturnValue(makeStream([]));
      mocks.storageMigration.streamPersonThumbnails.mockReturnValue(makeStream([]));
      mocks.storageMigration.streamVideoFaceFrames.mockReturnValue(makeStream([]));
      mocks.storageMigration.streamProfileImages.mockReturnValue(makeStream([]));

      const fileTypes = {
        originals: false,
        thumbnails: true,
        previews: true,
        fullsize: false,
        encodedVideos: false,
        sidecars: false,
        personThumbnails: false,
        profileImages: false,
      };

      await sut.handleQueueAll({ ...baseJob, fileTypes });

      expect(mocks.storageMigration.streamOriginals).not.toHaveBeenCalled();
      expect(mocks.storageMigration.streamAssetFiles).toHaveBeenCalledWith(
        'toS3',
        [AssetFileType.Thumbnail, AssetFileType.Preview],
        undefined,
      );
      expect(mocks.storageMigration.streamDepthMaps).toHaveBeenCalledWith('toS3');
    });
  });

  describe('handleMigration', () => {
    const baseJob = {
      entityType: 'asset' as const,
      entityId: 'asset-1',
      fileType: 'original' as string | null,
      sourcePath: '/usr/src/app/upload/library/user/ab/cd/file.jpg',
      batchId: 'batch-1',
      direction: 'toS3' as const,
      deleteSource: false,
    };

    it('should copy file from source to target, update DB path, write migration log, and return Success', async () => {
      const mockStream = Readable.from([]);
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({ stream: mockStream });
      mockS3Backend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration(baseJob);

      expect(result).toBe(JobStatus.Success);
      // For toS3: source is disk, target is S3
      expect(mockDiskBackend.exists).toHaveBeenCalledWith(baseJob.sourcePath);
      expect(mockS3Backend.exists).toHaveBeenCalledWith('library/user/ab/cd/file.jpg');
      expect(mockDiskBackend.get).toHaveBeenCalledWith(baseJob.sourcePath);
      expect(mockS3Backend.put).toHaveBeenCalledWith('library/user/ab/cd/file.jpg', mockStream);
      expect(mocks.storageMigration.updateAssetOriginalPath).toHaveBeenCalledWith(
        'asset-1',
        baseJob.sourcePath,
        'library/user/ab/cd/file.jpg',
      );
      expect(mocks.storageMigration.createLogEntry).toHaveBeenCalledWith({
        entityType: 'asset',
        entityId: 'asset-1',
        fileType: 'original',
        oldPath: baseJob.sourcePath,
        newPath: 'library/user/ab/cd/file.jpg',
        direction: 'toS3',
        batchId: 'batch-1',
      });
    });

    it.each([
      { label: 'a path on another mount', sourcePath: '/mnt/photos/2024/IMG_1.jpg' },
      { label: 'a sibling of the media location', sourcePath: '/usr/src/app/upload2/library/user/file.jpg' },
    ])(
      'should key $label outside the media location by its whole path without the leading /',
      async ({ sourcePath }) => {
        const mockStream = Readable.from([]);
        const key = sourcePath.slice(1);
        mockDiskBackend.exists.mockResolvedValue(true);
        mockS3Backend.exists.mockResolvedValue(false);
        mockDiskBackend.get.mockResolvedValue({ stream: mockStream });
        mockS3Backend.put.mockResolvedValue(void 0);
        mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
        mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
        mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

        const result = await sut.handleMigration({ ...baseJob, sourcePath });

        expect(result).toBe(JobStatus.Success);
        expect(mockS3Backend.exists).toHaveBeenCalledWith(key);
        expect(mockS3Backend.put).toHaveBeenCalledWith(key, mockStream);
        expect(mocks.storageMigration.updateAssetOriginalPath).toHaveBeenCalledWith('asset-1', sourcePath, key);
      },
    );

    it('should skip when source file not found and return Skipped', async () => {
      mockDiskBackend.exists.mockResolvedValue(false);

      const result = await sut.handleMigration(baseJob);

      expect(result).toBe(JobStatus.Skipped);
      expect(mockS3Backend.put).not.toHaveBeenCalled();
      expect(mocks.storageMigration.updateAssetOriginalPath).not.toHaveBeenCalled();
    });

    it.skipIf(process.getuid?.() === 0)(
      'should fail, not skip as missing, a disk source that exists but cannot be read',
      async () => {
        const mediaLocation = await mkdtemp(join(tmpdir(), 'gallery-migration-'));
        const sourcePath = join(mediaLocation, 'file.jpg');
        await writeFile(sourcePath, 'data', { mode: 0o000 });
        vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue(
          new DiskStorageBackend(
            mediaLocation,
            // eslint-disable-next-line no-sparse-arrays
            new StorageRepository(automock(LoggingRepository, { args: [, { getEnv: () => ({}) }], strict: false })),
          ),
        );
        mockS3Backend.exists.mockResolvedValue(false);
        // read the source like S3's Upload does, which is where the permission error surfaces
        mockS3Backend.put.mockImplementation(async (_key: string, stream: Readable) => {
          await stream.toArray();
        });

        try {
          await expect(sut.handleMigration({ ...baseJob, sourcePath })).resolves.toBe(JobStatus.Failed);
          expect(mocks.storageMigration.updateAssetOriginalPath).not.toHaveBeenCalled();
        } finally {
          await rm(mediaLocation, { recursive: true, force: true });
        }
      },
    );

    it('should skip copy when target already exists with the source size (idempotency) but still update DB and log', async () => {
      const sourcePath = '/usr/src/app/upload/upload/user/ab/cd/asset-1.jpg';
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(true); // target already exists
      mockDiskBackend.stat.mockResolvedValue({ size: 1024 });
      mockS3Backend.stat.mockResolvedValue({ size: 1024 });
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration({ ...baseJob, sourcePath });

      expect(result).toBe(JobStatus.Success);
      expect(mockDiskBackend.stat).toHaveBeenCalledWith(sourcePath);
      expect(mockS3Backend.stat).toHaveBeenCalledWith('upload/user/ab/cd/asset-1.jpg');
      // Should NOT copy
      expect(mockDiskBackend.get).not.toHaveBeenCalled();
      expect(mockS3Backend.put).not.toHaveBeenCalled();
      // But should update DB and log
      expect(mocks.storageMigration.updateAssetOriginalPath).toHaveBeenCalled();
      expect(mocks.storageMigration.createLogEntry).toHaveBeenCalled();
    });

    it('should fail without touching the DB, the log or the source when the existing target has a different size', async () => {
      // e.g. another asset's file already at this key: trusting it would re-point this asset at it and delete the
      // only copy of this original
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(true);
      mockDiskBackend.stat.mockResolvedValue({ size: 1024 });
      mockS3Backend.stat.mockResolvedValue({ size: 512 });

      const result = await sut.handleMigration({ ...baseJob, deleteSource: true });

      expect(result).toBe(JobStatus.Failed);
      expect(mocks.logger.error).toHaveBeenCalledWith(
        expect.stringContaining(`${baseJob.sourcePath} (1024 bytes) -> library/user/ab/cd/file.jpg (512 bytes)`),
      );
      expect(mockDiskBackend.get).not.toHaveBeenCalled();
      expect(mockS3Backend.put).not.toHaveBeenCalled();
      expect(mocks.storageMigration.updateAssetOriginalPath).not.toHaveBeenCalled();
      expect(mocks.storageMigration.createLogEntry).not.toHaveBeenCalled();
      expect(mockDiskBackend.delete).not.toHaveBeenCalled();
    });

    it('should compare an existing disk target with the S3 source on toDisk', async () => {
      mockS3Backend.exists.mockResolvedValue(true);
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.stat.mockResolvedValue({ size: 2048 });
      mockDiskBackend.stat.mockResolvedValue({ size: 100 }); // e.g. a partial file

      const result = await sut.handleMigration({
        ...baseJob,
        sourcePath: 'library/user/ab/cd/file.jpg',
        direction: 'toDisk',
        deleteSource: true,
      });

      expect(result).toBe(JobStatus.Failed);
      expect(mockS3Backend.stat).toHaveBeenCalledWith('library/user/ab/cd/file.jpg');
      expect(mockDiskBackend.stat).toHaveBeenCalledWith('/usr/src/app/upload/library/user/ab/cd/file.jpg');
      expect(mockDiskBackend.put).not.toHaveBeenCalled();
      expect(mocks.storageMigration.updateAssetOriginalPath).not.toHaveBeenCalled();
      expect(mockS3Backend.delete).not.toHaveBeenCalled();
    });

    it('should not stat when the target does not exist yet', async () => {
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({ stream: Readable.from([]) });
      mockS3Backend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      await expect(sut.handleMigration(baseJob)).resolves.toBe(JobStatus.Success);

      expect(mockDiskBackend.stat).not.toHaveBeenCalled();
      expect(mockS3Backend.stat).not.toHaveBeenCalled();
    });

    it('should skip on optimistic concurrency conflict (0 rows affected) and return Skipped', async () => {
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({
        stream: Readable.from([]),
      });
      mockS3Backend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(false); // 0 rows

      const result = await sut.handleMigration(baseJob);

      expect(result).toBe(JobStatus.Skipped);
      expect(mocks.storageMigration.createLogEntry).not.toHaveBeenCalled();
    });

    it('should delete source when deleteSource is true', async () => {
      const mockStream = Readable.from([]);
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({ stream: mockStream });
      mockS3Backend.put.mockResolvedValue(void 0);
      mockDiskBackend.delete.mockResolvedValue(void 0);
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration({ ...baseJob, deleteSource: true });

      expect(result).toBe(JobStatus.Success);
      expect(mockDiskBackend.delete).toHaveBeenCalledWith(baseJob.sourcePath);
    });

    it('should not delete source when deleteSource is false', async () => {
      const mockStream = Readable.from([]);
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({ stream: mockStream });
      mockS3Backend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration({ ...baseJob, deleteSource: false });

      expect(result).toBe(JobStatus.Success);
      expect(mockDiskBackend.delete).not.toHaveBeenCalled();
    });

    it('should return Failed when copy throws an error', async () => {
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockRejectedValue(new Error('Read error'));

      const result = await sut.handleMigration(baseJob);

      expect(result).toBe(JobStatus.Failed);
    });

    it('should handle toDisk direction correctly (S3 source, disk target)', async () => {
      const toDiskJob = {
        entityType: 'asset' as const,
        entityId: 'asset-1',
        fileType: 'original' as string | null,
        sourcePath: 'library/user/ab/cd/file.jpg',
        batchId: 'batch-1',
        direction: 'toDisk' as const,
        deleteSource: false,
      };

      const mockStream = Readable.from([]);
      mockS3Backend.exists.mockResolvedValue(true);
      mockDiskBackend.exists.mockResolvedValue(false);
      mockS3Backend.get.mockResolvedValue({ stream: mockStream });
      mockDiskBackend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration(toDiskJob);

      expect(result).toBe(JobStatus.Success);
      // For toDisk: source is S3, target is disk
      expect(mockS3Backend.exists).toHaveBeenCalledWith('library/user/ab/cd/file.jpg');
      expect(mockDiskBackend.exists).toHaveBeenCalledWith('/usr/src/app/upload/library/user/ab/cd/file.jpg');
      expect(mockS3Backend.get).toHaveBeenCalledWith('library/user/ab/cd/file.jpg');
      expect(mockDiskBackend.put).toHaveBeenCalledWith('/usr/src/app/upload/library/user/ab/cd/file.jpg', mockStream);
    });

    it('should update encoded video path for encodedVideo file type', async () => {
      const encodedVideoJob = {
        ...baseJob,
        fileType: 'encodedVideo',
        sourcePath: '/usr/src/app/upload/encoded-video/user/ab/cd/video.mp4',
      };

      const mockStream = Readable.from([]);
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({ stream: mockStream });
      mockS3Backend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updateAssetEncodedVideoPath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration(encodedVideoJob);

      expect(result).toBe(JobStatus.Success);
      expect(mocks.storageMigration.updateAssetEncodedVideoPath).toHaveBeenCalledWith(
        'asset-1',
        encodedVideoJob.sourcePath,
        'encoded-video/user/ab/cd/video.mp4',
      );
    });

    it('should update the depth map path for depthMap file type', async () => {
      const depthMapJob = {
        ...baseJob,
        fileType: 'depthMap',
        sourcePath: '/usr/src/app/upload/thumbs/user/ab/cd/asset-1_depth.png',
      };

      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({ stream: Readable.from([]) });
      mockS3Backend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updateDepthMapPath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration(depthMapJob);

      expect(result).toBe(JobStatus.Success);
      expect(mocks.storageMigration.updateDepthMapPath).toHaveBeenCalledWith(
        'asset-1',
        depthMapJob.sourcePath,
        'thumbs/user/ab/cd/asset-1_depth.png',
      );
      expect(mocks.storageMigration.updateAssetOriginalPath).not.toHaveBeenCalled();
    });

    it('should update the Data Saver copy path for dataSaverVideo file type', async () => {
      const dataSaverJob = {
        ...baseJob,
        fileType: 'dataSaverVideo',
        sourcePath: '/usr/src/app/upload/encoded-video/user/ab/cd/asset-1_ds.mp4',
      };

      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({ stream: Readable.from([]) });
      mockS3Backend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updateDataSaverVideoPath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration(dataSaverJob);

      expect(result).toBe(JobStatus.Success);
      expect(mocks.storageMigration.updateDataSaverVideoPath).toHaveBeenCalledWith(
        'asset-1',
        dataSaverJob.sourcePath,
        'encoded-video/user/ab/cd/asset-1_ds.mp4',
      );
      expect(mocks.storageMigration.updateAssetEncodedVideoPath).not.toHaveBeenCalled();
    });

    it('should update the best frame path for a video face', async () => {
      const frameJob = {
        ...baseJob,
        entityType: 'assetFace' as const,
        entityId: 'face-1',
        fileType: 'videoFaceFrame',
        sourcePath: '/usr/src/app/upload/thumbs/user/ab/cd/asset-1_faces/face-1.jpeg',
      };

      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({ stream: Readable.from([]) });
      mockS3Backend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updateVideoFaceFramePath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration(frameJob);

      expect(result).toBe(JobStatus.Success);
      expect(mocks.storageMigration.updateVideoFaceFramePath).toHaveBeenCalledWith(
        'face-1',
        frameJob.sourcePath,
        'thumbs/user/ab/cd/asset-1_faces/face-1.jpeg',
      );
      expect(mocks.storageMigration.updateAssetOriginalPath).not.toHaveBeenCalled();
    });

    it('should update asset file path for assetFile entity type', async () => {
      const assetFileJob = {
        ...baseJob,
        entityType: 'assetFile' as const,
        entityId: 'file-1',
        fileType: AssetFileType.Thumbnail,
        sourcePath: '/usr/src/app/upload/thumbs/user/ab/cd/thumb.webp',
      };

      const mockStream = Readable.from([]);
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({ stream: mockStream });
      mockS3Backend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updateAssetFilePath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration(assetFileJob);

      expect(result).toBe(JobStatus.Success);
      expect(mocks.storageMigration.updateAssetFilePath).toHaveBeenCalledWith(
        'file-1',
        assetFileJob.sourcePath,
        'thumbs/user/ab/cd/thumb.webp',
      );
    });

    it('should update person thumbnail path for person entity type', async () => {
      const personJob = {
        ...baseJob,
        entityType: 'person' as const,
        entityId: 'person-1',
        fileType: null,
        sourcePath: '/usr/src/app/upload/thumbs/user/ab/cd/person.jpeg',
      };

      const mockStream = Readable.from([]);
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({ stream: mockStream });
      mockS3Backend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updatePersonThumbnailPath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration(personJob);

      expect(result).toBe(JobStatus.Success);
      expect(mocks.storageMigration.updatePersonThumbnailPath).toHaveBeenCalledWith(
        'person-1',
        personJob.sourcePath,
        'thumbs/user/ab/cd/person.jpeg',
      );
    });

    it('should update user profile image path for user entity type', async () => {
      const userJob = {
        ...baseJob,
        entityType: 'user' as const,
        entityId: 'user-1',
        fileType: null,
        sourcePath: '/usr/src/app/upload/profile/user/ab/cd/profile.jpg',
      };

      const mockStream = Readable.from([]);
      mockDiskBackend.exists.mockResolvedValue(true);
      mockS3Backend.exists.mockResolvedValue(false);
      mockDiskBackend.get.mockResolvedValue({ stream: mockStream });
      mockS3Backend.put.mockResolvedValue(void 0);
      mocks.storageMigration.updateUserProfileImagePath.mockResolvedValue(true);
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

      const result = await sut.handleMigration(userJob);

      expect(result).toBe(JobStatus.Success);
      expect(mocks.storageMigration.updateUserProfileImagePath).toHaveBeenCalledWith(
        'user-1',
        userJob.sourcePath,
        'profile/user/ab/cd/profile.jpg',
      );
    });
  });

  describe('rollback', () => {
    it('should revert paths from migration log and delete log entries', async () => {
      const entries = [
        {
          id: 'log-1',
          entityType: 'asset',
          entityId: 'asset-1',
          fileType: 'original',
          oldPath: '/usr/src/app/upload/library/user/ab/cd/file.jpg',
          newPath: 'library/user/ab/cd/file.jpg',
          direction: 'toS3',
          batchId: 'batch-1',
          createdAt: new Date(),
        },
        {
          id: 'log-2',
          entityType: 'assetFile',
          entityId: 'file-1',
          fileType: AssetFileType.Thumbnail,
          oldPath: '/usr/src/app/upload/thumbs/user/ab/cd/thumb.webp',
          newPath: 'thumbs/user/ab/cd/thumb.webp',
          direction: 'toS3',
          batchId: 'batch-1',
          createdAt: new Date(),
        },
      ];

      mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue(entries as any);
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
      mocks.storageMigration.updateAssetFilePath.mockResolvedValue(true);
      mocks.storageMigration.deleteLogEntriesByBatch.mockResolvedValue(undefined as any);

      const result = await sut.rollback('batch-1');

      expect(result).toEqual({ rolledBack: 2, failed: 0, total: 2 });
      // Rollback swaps newPath -> oldPath
      expect(mocks.storageMigration.updateAssetOriginalPath).toHaveBeenCalledWith(
        'asset-1',
        'library/user/ab/cd/file.jpg',
        '/usr/src/app/upload/library/user/ab/cd/file.jpg',
      );
      expect(mocks.storageMigration.updateAssetFilePath).toHaveBeenCalledWith(
        'file-1',
        'thumbs/user/ab/cd/thumb.webp',
        '/usr/src/app/upload/thumbs/user/ab/cd/thumb.webp',
      );
      expect(mocks.storageMigration.deleteLogEntriesByBatch).toHaveBeenCalledWith('batch-1');
    });

    it('should return zero counts when no entries found for batchId', async () => {
      mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue([]);
      mocks.storageMigration.deleteLogEntriesByBatch.mockResolvedValue(undefined as any);

      const result = await sut.rollback('nonexistent-batch');

      expect(result).toEqual({ rolledBack: 0, failed: 0, total: 0 });
      expect(mocks.storageMigration.deleteLogEntriesByBatch).toHaveBeenCalledWith('nonexistent-batch');
    });

    it('should track failed rollbacks and NOT delete log entries if any fail', async () => {
      const entries = [
        {
          id: 'log-1',
          entityType: 'asset',
          entityId: 'asset-1',
          fileType: 'original',
          oldPath: '/usr/src/app/upload/library/user/ab/cd/file.jpg',
          newPath: 'library/user/ab/cd/file.jpg',
          direction: 'toS3',
          batchId: 'batch-1',
          createdAt: new Date(),
        },
        {
          id: 'log-2',
          entityType: 'asset',
          entityId: 'asset-2',
          fileType: 'original',
          oldPath: '/usr/src/app/upload/library/user/ef/gh/file2.jpg',
          newPath: 'library/user/ef/gh/file2.jpg',
          direction: 'toS3',
          batchId: 'batch-1',
          createdAt: new Date(),
        },
      ];

      mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue(entries as any);
      // First succeeds, second fails due to concurrency conflict
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValueOnce(true).mockResolvedValueOnce(false);

      const result = await sut.rollback('batch-1');

      expect(result).toEqual({ rolledBack: 1, failed: 1, total: 2 });
      // Should NOT delete log entries when there are failures
      expect(mocks.storageMigration.deleteLogEntriesByBatch).not.toHaveBeenCalled();
    });

    it('should track failed rollbacks when updatePath throws an error', async () => {
      const entries = [
        {
          id: 'log-1',
          entityType: 'asset',
          entityId: 'asset-1',
          fileType: 'original',
          oldPath: '/usr/src/app/upload/library/user/ab/cd/file.jpg',
          newPath: 'library/user/ab/cd/file.jpg',
          direction: 'toS3',
          batchId: 'batch-1',
          createdAt: new Date(),
        },
      ];

      mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue(entries as any);
      mocks.storageMigration.updateAssetOriginalPath.mockRejectedValue(new Error('DB error'));

      const result = await sut.rollback('batch-1');

      expect(result).toEqual({ rolledBack: 0, failed: 1, total: 1 });
      expect(mocks.storageMigration.deleteLogEntriesByBatch).not.toHaveBeenCalled();
    });
  });
});

const logEntry = (entry: {
  entityType: 'asset' | 'assetFile';
  entityId?: string;
  fileType: string;
  oldPath: string;
  newPath: string;
  direction: 'toS3' | 'toDisk';
}) => ({ id: 'log-1', entityId: 'id', batchId: 'batch-1', createdAt: new Date(), ...entry });

describe(`${StorageMigrationService.name} external libraries`, () => {
  let sut: StorageMigrationService;
  let mocks: ServiceMocks;
  let mediaLocation: string;
  let externalFolder: string;
  let bucket: Map<string, Buffer>;

  beforeEach(async () => {
    ({ sut, mocks } = newTestService(StorageMigrationService));
    mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
    mediaLocation = await mkdtemp(join(tmpdir(), 'gallery-migration-media-'));
    externalFolder = await mkdtemp(join(tmpdir(), 'gallery-migration-external-'));
    bucket = new Map();
    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue(mediaLocation);
    vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue(
      new DiskStorageBackend(
        mediaLocation,
        // eslint-disable-next-line no-sparse-arrays
        new StorageRepository(automock(LoggingRepository, { args: [, { getEnv: () => ({}) }], strict: false })),
      ),
    );
    // an in-memory bucket
    const s3 = {
      exists: (key: string) => Promise.resolve(bucket.has(key)),
      get: (key: string) => Promise.resolve({ stream: Readable.from([bucket.get(key)!]) }),
      stat: (key: string) => Promise.resolve({ size: bucket.get(key)!.length }),
      put: async (key: string, stream: Readable) => {
        bucket.set(key, Buffer.concat(await stream.toArray()));
      },
      delete: (key: string) => {
        bucket.delete(key);
        return Promise.resolve();
      },
    };
    vi.spyOn(StorageService, 'getS3Backend').mockReturnValue(
      s3 as unknown as ReturnType<typeof StorageService.getS3Backend>,
    );
  });

  afterEach(async () => {
    vi.restoreAllMocks();
    await rm(mediaLocation, { recursive: true, force: true });
    await rm(externalFolder, { recursive: true, force: true });
  });

  it('should never copy, re-point or delete an external library original, even with deleteSource', async () => {
    // the user's own photo, in a folder the library scan watches and Gallery does not own
    const externalPath = join(externalFolder, 'IMG_1.jpg');
    await writeFile(externalPath, 'the user own photo');
    // what the row holds: the asset row of an external library asset (isExternal) carries an absolute path
    let row = externalPath;
    mocks.storageMigration.updateAssetOriginalPath.mockImplementation((_id, oldPath, newPath) => {
      if (row !== oldPath) {
        return Promise.resolve(false);
      }
      row = newPath;
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: [externalFolder], deletedAt: null });

    await sut.handleMigration({
      entityType: 'asset',
      entityId: 'external-asset',
      fileType: 'original',
      sourcePath: externalPath,
      batchId: 'batch-1',
      direction: 'toS3',
      deleteSource: true,
    });

    // external libraries stay on disk
    expect.soft(bucket.size).toBe(0);
    expect.soft(row).toBe(externalPath);
    await expect.soft(readFile(externalPath, 'utf8')).resolves.toBe('the user own photo');
  });

  it.each([
    {
      name: 'original',
      entityType: 'asset' as const,
      fileType: 'original',
      update: 'updateAssetOriginalPath' as const,
    },
    {
      name: 'sidecar',
      entityType: 'assetFile' as const,
      fileType: AssetFileType.Sidecar,
      update: 'updateAssetFilePath' as const,
    },
  ])('should move an external $name to S3 when asked, and back to its own folder', async (file) => {
    const externalPath = join(externalFolder, 'IMG_1.jpg');
    await writeFile(externalPath, 'the user own photo');
    let row = externalPath;
    mocks.storageMigration[file.update].mockImplementation((_id, oldPath, newPath) => {
      if (row !== oldPath) {
        return Promise.resolve(false);
      }
      row = newPath;
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: [externalFolder], deletedAt: null });
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);
    const job = {
      entityType: file.entityType,
      entityId: 'id',
      fileType: file.fileType,
      batchId: 'b',
      deleteSource: true,
    };

    await expect(
      sut.handleMigration({ ...job, sourcePath: row, direction: 'toS3', includeExternalLibraries: true }),
    ).resolves.toBe(JobStatus.Success);
    expect(row).toBe(externalPath.slice(1));
    expect(bucket.keys().toArray()).toEqual([row]);
    await expect(readFile(externalPath)).rejects.toMatchObject({ code: 'ENOENT' });

    // the way back needs no option
    await expect(sut.handleMigration({ ...job, sourcePath: row, direction: 'toDisk' })).resolves.toBe(
      JobStatus.Success,
    );
    expect(row).toBe(externalPath);
    expect(bucket.size).toBe(0);
    await expect(readFile(externalPath, 'utf8')).resolves.toBe('the user own photo');
  });

  // a file in the folder of a library is edited in place, which can leave it at its size
  it.each(['toS3', 'toDisk'] as const)(
    'should not take an older version of an external original for a copy of it (%s)',
    async (direction) => {
      const externalPath = join(externalFolder, 'IMG_1.jpg');
      const key = externalPath.slice(1);
      await writeFile(externalPath, 'version 2');
      bucket.set(key, Buffer.from('version 1'));
      mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: [externalFolder], deletedAt: null });
      const [sourcePath, targetPath] = direction === 'toS3' ? [externalPath, key] : [key, externalPath];

      await expect(
        sut.handleMigration({
          entityType: 'asset',
          entityId: 'id',
          fileType: 'original',
          sourcePath,
          batchId: 'b',
          direction,
          deleteSource: true,
          includeExternalLibraries: true,
        }),
      ).resolves.toBe(JobStatus.Failed);

      expect(mocks.logger.error).toHaveBeenCalledWith(expect.stringContaining(`${sourcePath} -> ${targetPath}`));
      expect(mocks.storageMigration.updateAssetOriginalPath).not.toHaveBeenCalled();
      await expect(readFile(externalPath, 'utf8')).resolves.toBe('version 2');
      expect(bucket.get(key)?.toString()).toBe('version 1');
      // two photos of a library may have one file
      expect(mocks.storageMigration.isNameInUse).not.toHaveBeenCalled();
    },
  );

  it('should keep the source when it cannot tell whether another photo uses it', async () => {
    const externalPath = join(externalFolder, 'IMG_1.jpg');
    await writeFile(externalPath, 'the user own photo');
    mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: [externalFolder], deletedAt: null });
    mocks.storageMigration.isLibraryFileInUse.mockRejectedValue(new Error('connection lost'));

    await expect(
      sut.handleMigration({
        entityType: 'asset',
        entityId: 'id',
        fileType: 'original',
        sourcePath: externalPath,
        batchId: 'b',
        direction: 'toS3',
        deleteSource: true,
        includeExternalLibraries: true,
      }),
    ).resolves.toBe(JobStatus.Success);
    await expect(readFile(externalPath, 'utf8')).resolves.toBe('the user own photo');
  });

  it('should keep a thumbnail of an external asset under the media location on the way to disk', async () => {
    bucket.set('thumbs/user/ab/cd/t.webp', Buffer.from('thumbnail'));
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: [externalFolder], deletedAt: null });
    mocks.storageMigration.updateAssetFilePath.mockResolvedValue(true);
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);

    await sut.handleMigration({
      entityType: 'assetFile',
      entityId: 'id',
      fileType: AssetFileType.Thumbnail,
      sourcePath: 'thumbs/user/ab/cd/t.webp',
      batchId: 'b',
      direction: 'toDisk',
      deleteSource: false,
    });

    await expect(readFile(join(mediaLocation, 'thumbs/user/ab/cd/t.webp'), 'utf8')).resolves.toBe('thumbnail');
  });

  // a folder such as /library cannot be made on the test machine, so these keep the disk in memory too
  const inMemoryDisk = () => {
    const files = new Map<string, Buffer>();
    const folders = new Set<string>();
    const disk = {
      exists: vi.fn((path: string) => Promise.resolve(files.has(path) || folders.has(path))),
      get: vi.fn((path: string) => Promise.resolve({ stream: Readable.from([files.get(path)!]) })),
      stat: vi.fn((path: string) => Promise.resolve({ size: files.get(path)!.length })),
      put: vi.fn(async (path: string, stream: Readable) => {
        files.set(path, Buffer.concat(await stream.toArray()));
      }),
      delete: vi.fn((path: string) => {
        files.delete(path);
        return Promise.resolve();
      }),
    };
    vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue(
      disk as unknown as ReturnType<typeof StorageService.getDiskBackend>,
    );
    return { files, folders, disk };
  };

  it.each([
    ...Object.values(StorageFolder).map((folder) => ({
      name: 'original',
      entityType: 'asset' as const,
      fileType: 'original',
      update: 'updateAssetOriginalPath' as const,
      folder,
      sourcePath: `/${folder}/admin/IMG_1.jpg`,
    })),
    {
      name: 'sidecar',
      entityType: 'assetFile' as const,
      fileType: AssetFileType.Sidecar,
      update: 'updateAssetFilePath' as const,
      folder: StorageFolder.Library,
      sourcePath: '/library/admin/IMG_1.jpg.xmp',
    },
  ])("should not move an external $name under /$folder to a key one of Gallery's own files can have", async (file) => {
    const { files, disk } = inMemoryDisk();
    files.set(file.sourcePath, Buffer.from('the user own photo'));
    let row = file.sourcePath;
    mocks.storageMigration[file.update].mockImplementation((_id, oldPath, newPath) => {
      if (row !== oldPath) {
        return Promise.resolve(false);
      }
      row = newPath;
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({
      importPaths: [`/${file.folder}`],
      deletedAt: null,
    });
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);
    const s3Exists = vi.spyOn(StorageService.getS3Backend()!, 'exists');
    const s3Put = vi.spyOn(StorageService.getS3Backend()!, 'put');

    await expect(
      sut.handleMigration({
        entityType: file.entityType,
        entityId: 'id',
        fileType: file.fileType,
        sourcePath: file.sourcePath,
        batchId: 'b',
        direction: 'toS3',
        deleteSource: true,
        includeExternalLibraries: true,
      }),
    ).resolves.toBe(JobStatus.Failed);

    expect(bucket.size).toBe(0);
    expect(row).toBe(file.sourcePath);
    expect(files.get(file.sourcePath)?.toString()).toBe('the user own photo');
    for (const call of [disk.exists, disk.get, disk.stat, disk.put, disk.delete, s3Exists, s3Put]) {
      expect(call).not.toHaveBeenCalled();
    }
    expect(mocks.storageMigration.createLogEntry).not.toHaveBeenCalled();
    expect(mocks.logger.error).toHaveBeenCalledWith(expect.stringContaining(file.sourcePath));
  });

  it("should not adopt an uploaded photo's object for a library file of the same size, nor delete that file", async () => {
    const sourcePath = '/library/admin/IMG_1.jpg';
    const key = 'library/admin/IMG_1.jpg';
    const upload = Buffer.from('an uploaded photo!');
    const own = Buffer.from('the user own photo');
    expect(upload.length).toBe(own.length);
    bucket.set(key, upload);
    const { files } = inMemoryDisk();
    files.set(sourcePath, own);
    let row = sourcePath;
    mocks.storageMigration.updateAssetOriginalPath.mockImplementation((_id, oldPath, newPath) => {
      if (row !== oldPath) {
        return Promise.resolve(false);
      }
      row = newPath;
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: ['/library'], deletedAt: null });
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);

    const status = await sut.handleMigration({
      entityType: 'asset',
      entityId: 'external-asset',
      fileType: 'original',
      sourcePath,
      batchId: 'b',
      direction: 'toS3',
      deleteSource: true,
      includeExternalLibraries: true,
    });

    expect.soft(status).toBe(JobStatus.Failed);
    expect.soft(bucket.get(key)?.toString()).toBe('an uploaded photo!');
    expect.soft(row).toBe(sourcePath);
    expect.soft(files.get(sourcePath)?.toString()).toBe('the user own photo');
  });

  it("should still move a library folder whose name only starts like one of Gallery's", async () => {
    const sourcePath = '/library2/admin/IMG_1.jpg';
    const { files } = inMemoryDisk();
    files.set(sourcePath, Buffer.from('the user own photo'));
    mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: ['/library2'], deletedAt: null });
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);

    await expect(
      sut.handleMigration({
        entityType: 'asset',
        entityId: 'id',
        fileType: 'original',
        sourcePath,
        batchId: 'b',
        direction: 'toS3',
        deleteSource: true,
        includeExternalLibraries: true,
      }),
    ).resolves.toBe(JobStatus.Success);
    expect(bucket.keys().toArray()).toEqual(['library2/admin/IMG_1.jpg']);
  });

  it("should bring a file already at a key like Gallery's own back to its library folder", async () => {
    const key = 'library/admin/IMG_1.jpg';
    bucket.set(key, Buffer.from('the user own photo'));
    const { files, folders } = inMemoryDisk();
    folders.add('/library/');
    let row = key;
    mocks.storageMigration.updateAssetOriginalPath.mockImplementation((_id, oldPath, newPath) => {
      if (row !== oldPath) {
        return Promise.resolve(false);
      }
      row = newPath;
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: ['/library'], deletedAt: null });
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);

    await expect(
      sut.handleMigration({
        entityType: 'asset',
        entityId: 'id',
        fileType: 'original',
        sourcePath: key,
        batchId: 'b',
        direction: 'toDisk',
        deleteSource: true,
      }),
    ).resolves.toBe(JobStatus.Success);
    expect(row).toBe(`/${key}`);
    expect(files.get(`/${key}`)?.toString()).toBe('the user own photo');
  });

  // two libraries on one folder: the name of a library photo is not its own, unlike that of an upload
  it("should bring two library photos back from one key like Gallery's own to one file", async () => {
    const key = 'library/admin/IMG_1.jpg';
    bucket.set(key, Buffer.from('the user own photo'));
    const { files, folders } = inMemoryDisk();
    folders.add('/library/');
    const rows = new Map([
      ['first', key],
      ['second', key],
    ]);
    mocks.storageMigration.updateAssetOriginalPath.mockImplementation((id, _oldPath, newPath) => {
      rows.set(id, newPath);
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: ['/library'], deletedAt: null });
    mocks.storageMigration.isLibraryFileInUse.mockImplementation((path) =>
      Promise.resolve(rows.values().toArray().includes(path)),
    );

    for (const entityId of rows.keys()) {
      await expect(
        sut.handleMigration({
          entityType: 'asset',
          entityId,
          fileType: 'original',
          sourcePath: key,
          batchId: 'b',
          direction: 'toDisk',
          deleteSource: true,
        }),
      ).resolves.toBe(JobStatus.Success);
    }

    expect(rows.values().toArray()).toEqual([`/${key}`, `/${key}`]);
    expect(files.get(`/${key}`)?.toString()).toBe('the user own photo');
  });

  it('should skip, not fail, such a file when external libraries were not asked for', async () => {
    const sourcePath = '/library/admin/IMG_1.jpg';
    const { files } = inMemoryDisk();
    files.set(sourcePath, Buffer.from('the user own photo'));
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: ['/library'], deletedAt: null });

    await expect(
      sut.handleMigration({
        entityType: 'asset',
        entityId: 'id',
        fileType: 'original',
        sourcePath,
        batchId: 'b',
        direction: 'toS3',
        deleteSource: true,
      }),
    ).resolves.toBe(JobStatus.Skipped);
    expect(mocks.logger.error).not.toHaveBeenCalled();
  });

  it.each([
    {
      name: 'original',
      entityType: 'asset' as const,
      fileType: 'original',
      update: 'updateAssetOriginalPath' as const,
    },
    {
      name: 'sidecar',
      entityType: 'assetFile' as const,
      fileType: AssetFileType.Sidecar,
      update: 'updateAssetFilePath' as const,
    },
  ])('should leave an external $name of a deleted library where it is', async (file) => {
    const externalPath = join(externalFolder, 'IMG_1.jpg');
    await writeFile(externalPath, 'the user own photo');
    let row = externalPath;
    mocks.storageMigration[file.update].mockImplementation((_id, oldPath, newPath) => {
      if (row !== oldPath) {
        return Promise.resolve(false);
      }
      row = newPath;
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({
      importPaths: [externalFolder],
      deletedAt: new Date(),
    });
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);

    const status = await sut.handleMigration({
      entityType: file.entityType,
      entityId: 'id',
      fileType: file.fileType,
      sourcePath: externalPath,
      batchId: 'b',
      direction: 'toS3',
      deleteSource: true,
      includeExternalLibraries: true,
    });

    expect.soft(status).toBe(JobStatus.Skipped);
    expect.soft(bucket.size).toBe(0);
    expect.soft(row).toBe(externalPath);
    await expect.soft(readFile(externalPath, 'utf8')).resolves.toBe('the user own photo');
  });

  it('should still bring a file of a deleted library back from S3 to its folder', async () => {
    const externalPath = join(externalFolder, 'IMG_1.jpg');
    const key = externalPath.slice(1);
    bucket.set(key, Buffer.from('the user own photo'));
    let row = key;
    mocks.storageMigration.updateAssetOriginalPath.mockImplementation((_id, oldPath, newPath) => {
      if (row !== oldPath) {
        return Promise.resolve(false);
      }
      row = newPath;
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({
      importPaths: [externalFolder],
      deletedAt: new Date(),
    });
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);

    await expect(
      sut.handleMigration({
        entityType: 'asset',
        entityId: 'id',
        fileType: 'original',
        sourcePath: key,
        batchId: 'b',
        direction: 'toDisk',
        deleteSource: true,
      }),
    ).resolves.toBe(JobStatus.Success);
    expect(row).toBe(externalPath);
    await expect(readFile(externalPath, 'utf8')).resolves.toBe('the user own photo');
  });

  const originalAndSidecar = [
    {
      name: 'original',
      entityType: 'asset' as const,
      fileType: 'original',
      update: 'updateAssetOriginalPath' as const,
      suffix: '',
    },
    {
      name: 'sidecar',
      entityType: 'assetFile' as const,
      fileType: AssetFileType.Sidecar,
      update: 'updateAssetFilePath' as const,
      suffix: '.xmp',
    },
  ];

  it.each(originalAndSidecar)(
    "should keep the object of an external $name at a key like Gallery's own when it goes back to disk with delete source",
    async (file) => {
      const key = `library/admin/IMG_1.jpg${file.suffix}`;
      bucket.set(key, Buffer.from('the user own photo'));
      const { files, folders } = inMemoryDisk();
      folders.add('/library/');
      let row = key;
      mocks.storageMigration[file.update].mockImplementation((_id, oldPath, newPath) => {
        if (row !== oldPath) {
          return Promise.resolve(false);
        }
        row = newPath;
        return Promise.resolve(true);
      });
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
      mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: ['/library'], deletedAt: null });
      mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);

      await expect(
        sut.handleMigration({
          entityType: file.entityType,
          entityId: 'id',
          fileType: file.fileType,
          sourcePath: key,
          batchId: 'b',
          direction: 'toDisk',
          deleteSource: true,
        }),
      ).resolves.toBe(JobStatus.Success);
      expect(row).toBe(`/${key}`);
      expect(files.get(`/${key}`)?.toString()).toBe('the user own photo');
      expect(bucket.get(key)?.toString()).toBe('the user own photo');
    },
  );

  it('should still delete the object of a library file at a key of its own when it goes back to disk with delete source', async () => {
    const externalPath = join(externalFolder, 'IMG_1.jpg');
    const key = externalPath.slice(1);
    bucket.set(key, Buffer.from('the user own photo'));
    let row = key;
    mocks.storageMigration.updateAssetOriginalPath.mockImplementation((_id, oldPath, newPath) => {
      if (row !== oldPath) {
        return Promise.resolve(false);
      }
      row = newPath;
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: [externalFolder], deletedAt: null });
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);

    await expect(
      sut.handleMigration({
        entityType: 'asset',
        entityId: 'id',
        fileType: 'original',
        sourcePath: key,
        batchId: 'b',
        direction: 'toDisk',
        deleteSource: true,
      }),
    ).resolves.toBe(JobStatus.Success);
    expect(row).toBe(externalPath);
    await expect(readFile(externalPath, 'utf8')).resolves.toBe('the user own photo');
    expect(bucket.has(key)).toBe(false);
  });

  it.each([
    {
      name: 'original',
      entityType: 'asset' as const,
      fileType: 'original',
      update: 'updateAssetOriginalPath' as const,
      key: 'library/admin/IMG_1.jpg',
    },
    {
      name: 'sidecar',
      entityType: 'assetFile' as const,
      fileType: AssetFileType.Sidecar,
      update: 'updateAssetFilePath' as const,
      key: 'library/admin/IMG_1.jpg.xmp',
    },
    {
      name: 'thumbnail',
      entityType: 'assetFile' as const,
      fileType: AssetFileType.Thumbnail,
      update: 'updateAssetFilePath' as const,
      key: 'thumbs/user/ab/cd/t.webp',
    },
  ])(
    'should keep an object a library photo also names when an uploaded $name goes back to disk with delete source',
    async (file) => {
      bucket.set(file.key, Buffer.from('an uploaded photo!'));
      let row = file.key;
      mocks.storageMigration[file.update].mockImplementation((_id, oldPath, newPath) => {
        if (row !== oldPath) {
          return Promise.resolve(false);
        }
        row = newPath;
        return Promise.resolve(true);
      });
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
      mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
      // its row names the object, and not the file that this job makes on disk
      mocks.storageMigration.isLibraryFileInUse.mockImplementation((path) => Promise.resolve(path === file.key));

      await expect(
        sut.handleMigration({
          entityType: file.entityType,
          entityId: 'id',
          fileType: file.fileType,
          sourcePath: file.key,
          batchId: 'b',
          direction: 'toDisk',
          deleteSource: true,
        }),
      ).resolves.toBe(JobStatus.Success);
      expect(row).toBe(join(mediaLocation, file.key));
      await expect(readFile(join(mediaLocation, file.key), 'utf8')).resolves.toBe('an uploaded photo!');
      expect(bucket.get(file.key)?.toString()).toBe('an uploaded photo!');
      expect(mocks.storageMigration.isLibraryFileInUse).toHaveBeenCalledWith(file.key);
    },
  );

  it('should delete the object of an uploaded original no library photo names when it goes back to disk with delete source', async () => {
    const key = 'library/admin/IMG_1.jpg';
    bucket.set(key, Buffer.from('an uploaded photo!'));
    let row = key;
    mocks.storageMigration.updateAssetOriginalPath.mockImplementation((_id, oldPath, newPath) => {
      if (row !== oldPath) {
        return Promise.resolve(false);
      }
      row = newPath;
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);

    await expect(
      sut.handleMigration({
        entityType: 'asset',
        entityId: 'id',
        fileType: 'original',
        sourcePath: key,
        batchId: 'b',
        direction: 'toDisk',
        deleteSource: true,
      }),
    ).resolves.toBe(JobStatus.Success);
    expect(row).toBe(join(mediaLocation, key));
    await expect(readFile(join(mediaLocation, key), 'utf8')).resolves.toBe('an uploaded photo!');
    expect(bucket.has(key)).toBe(false);
  });

  it.each(originalAndSidecar)(
    'should keep the source of an external $name whose library is deleted while the file is sent',
    async (file) => {
      const externalPath = join(externalFolder, 'IMG_1.jpg');
      await writeFile(externalPath, 'the user own photo');
      let row = externalPath;
      mocks.storageMigration[file.update].mockImplementation((_id, oldPath, newPath) => {
        if (row !== oldPath) {
          return Promise.resolve(false);
        }
        row = newPath;
        return Promise.resolve(true);
      });
      mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
      mocks.storageMigration.getExternalLibrary
        .mockResolvedValueOnce({ importPaths: [externalFolder], deletedAt: null })
        .mockResolvedValue({ importPaths: [externalFolder], deletedAt: new Date() });
      mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);

      await expect(
        sut.handleMigration({
          entityType: file.entityType,
          entityId: 'id',
          fileType: file.fileType,
          sourcePath: externalPath,
          batchId: 'b',
          direction: 'toS3',
          deleteSource: true,
          includeExternalLibraries: true,
        }),
      ).resolves.toBe(JobStatus.Success);
      expect(row).toBe(externalPath.slice(1));
      expect(bucket.has(externalPath.slice(1))).toBe(true);
      await expect(readFile(externalPath, 'utf8')).resolves.toBe('the user own photo');
    },
  );

  it('should keep the source of an external original whose row is gone by the time the source would be deleted', async () => {
    const externalPath = join(externalFolder, 'IMG_1.jpg');
    await writeFile(externalPath, 'the user own photo');
    let row = externalPath;
    mocks.storageMigration.updateAssetOriginalPath.mockImplementation((_id, oldPath, newPath) => {
      if (row !== oldPath) {
        return Promise.resolve(false);
      }
      row = newPath;
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary
      .mockResolvedValueOnce({ importPaths: [externalFolder], deletedAt: null })
      .mockResolvedValue(undefined);
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);

    await expect(
      sut.handleMigration({
        entityType: 'asset',
        entityId: 'id',
        fileType: 'original',
        sourcePath: externalPath,
        batchId: 'b',
        direction: 'toS3',
        deleteSource: true,
        includeExternalLibraries: true,
      }),
    ).resolves.toBe(JobStatus.Success);
    expect(row).toBe(externalPath.slice(1));
    expect(bucket.has(externalPath.slice(1))).toBe(true);
    await expect(readFile(externalPath, 'utf8')).resolves.toBe('the user own photo');
  });

  it('should still delete the source of an external original whose library is still there', async () => {
    const externalPath = join(externalFolder, 'IMG_1.jpg');
    await writeFile(externalPath, 'the user own photo');
    let row = externalPath;
    mocks.storageMigration.updateAssetOriginalPath.mockImplementation((_id, oldPath, newPath) => {
      if (row !== oldPath) {
        return Promise.resolve(false);
      }
      row = newPath;
      return Promise.resolve(true);
    });
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: [externalFolder], deletedAt: null });
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);

    await expect(
      sut.handleMigration({
        entityType: 'asset',
        entityId: 'id',
        fileType: 'original',
        sourcePath: externalPath,
        batchId: 'b',
        direction: 'toS3',
        deleteSource: true,
        includeExternalLibraries: true,
      }),
    ).resolves.toBe(JobStatus.Success);
    expect(bucket.has(externalPath.slice(1))).toBe(true);
    await expect(readFile(externalPath)).rejects.toMatchObject({ code: 'ENOENT' });
  });

  describe('rollback', () => {
    beforeEach(() => {
      mocks.storageMigration.deleteLogEntriesByBatch.mockResolvedValue(undefined as any);
    });

    it.each(originalAndSidecar)(
      "should not point an external $name back at a key inside one of Gallery's own folders",
      async (file) => {
        const key = `library/admin/IMG_1.jpg${file.suffix}`;
        const entries = [
          logEntry({
            entityType: file.entityType,
            fileType: file.fileType,
            oldPath: key,
            newPath: `/${key}`,
            direction: 'toDisk',
          }),
        ];
        mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue(entries as any);
        mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: ['/library'], deletedAt: null });
        mocks.storageMigration[file.update].mockResolvedValue(true);

        await expect(sut.rollback('batch-1')).resolves.toEqual({ rolledBack: 0, failed: 1, total: 1 });
        expect(mocks.storageMigration[file.update]).not.toHaveBeenCalled();
        expect(mocks.storageMigration.deleteLogEntriesByBatch).not.toHaveBeenCalled();
        expect(mocks.logger.error).toHaveBeenCalledWith(expect.stringContaining(key));
      },
    );

    it('should point an uploaded original back at its key', async () => {
      const key = 'library/admin/IMG_1.jpg';
      const entries = [
        logEntry({
          entityType: 'asset',
          fileType: 'original',
          oldPath: key,
          newPath: join(mediaLocation, key),
          direction: 'toDisk',
        }),
      ];
      mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue(entries as any);
      mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);

      await expect(sut.rollback('batch-1')).resolves.toEqual({ rolledBack: 1, failed: 0, total: 1 });
      expect(mocks.storageMigration.updateAssetOriginalPath).toHaveBeenCalledWith('id', join(mediaLocation, key), key);
      expect(mocks.storageMigration.deleteLogEntriesByBatch).toHaveBeenCalledWith('batch-1');
    });

    it("should point a library original back at a key outside Gallery's folders", async () => {
      const entries = [
        logEntry({
          entityType: 'asset',
          fileType: 'original',
          oldPath: 'mnt/photos/IMG_1.jpg',
          newPath: '/mnt/photos/IMG_1.jpg',
          direction: 'toDisk',
        }),
      ];
      mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue(entries as any);
      mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: ['/mnt/photos'], deletedAt: null });
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);

      await expect(sut.rollback('batch-1')).resolves.toEqual({ rolledBack: 1, failed: 0, total: 1 });
      expect(mocks.storageMigration.updateAssetOriginalPath).toHaveBeenCalledWith(
        'id',
        '/mnt/photos/IMG_1.jpg',
        'mnt/photos/IMG_1.jpg',
      );
      expect(mocks.storageMigration.deleteLogEntriesByBatch).toHaveBeenCalledWith('batch-1');
    });

    it('should point a library original of a batch to S3 back at its folder', async () => {
      const entries = [
        logEntry({
          entityType: 'asset',
          fileType: 'original',
          oldPath: '/library/admin/IMG_1.jpg',
          newPath: 'library/admin/IMG_1.jpg',
          direction: 'toS3',
        }),
      ];
      mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue(entries as any);
      mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: ['/library'], deletedAt: null });
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);

      await expect(sut.rollback('batch-1')).resolves.toEqual({ rolledBack: 1, failed: 0, total: 1 });
      expect(mocks.storageMigration.updateAssetOriginalPath).toHaveBeenCalledWith(
        'id',
        'library/admin/IMG_1.jpg',
        '/library/admin/IMG_1.jpg',
      );
      expect(mocks.storageMigration.deleteLogEntriesByBatch).toHaveBeenCalledWith('batch-1');
    });

    // two libraries on one folder: the name of a library photo is not its own, unlike that of an upload
    it('should point two library originals back at the file that both had', async () => {
      const oldPath = '/mnt/photos/IMG_1.jpg';
      const newPath = 'mnt/photos/IMG_1.jpg';
      const rows = new Map([
        ['first', newPath],
        ['second', newPath],
      ]);
      const file = { entityType: 'asset', fileType: 'original', oldPath, newPath, direction: 'toS3' } as const;
      const entries = rows
        .keys()
        .map((entityId) => logEntry({ ...file, entityId }))
        .toArray();
      mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue(entries as any);
      mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: ['/mnt/photos'], deletedAt: null });
      mocks.storageMigration.isLibraryFileInUse.mockImplementation((path) =>
        Promise.resolve(rows.values().toArray().includes(path)),
      );
      mocks.storageMigration.updateAssetOriginalPath.mockImplementation((id, _oldPath, newPath) => {
        rows.set(id, newPath);
        return Promise.resolve(true);
      });

      await expect(sut.rollback('batch-1')).resolves.toEqual({ rolledBack: 2, failed: 0, total: 2 });
      expect(rows.values().toArray()).toEqual([oldPath, oldPath]);
    });

    it('should point a thumbnail of a library photo back at its key', async () => {
      const key = 'thumbs/user/ab/cd/t.webp';
      const entries = [
        logEntry({
          entityType: 'assetFile',
          fileType: AssetFileType.Thumbnail,
          oldPath: key,
          newPath: join(mediaLocation, key),
          direction: 'toDisk',
        }),
      ];
      mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue(entries as any);
      mocks.storageMigration.getExternalLibrary.mockResolvedValue({ importPaths: ['/library'], deletedAt: null });
      mocks.storageMigration.updateAssetFilePath.mockResolvedValue(true);

      await expect(sut.rollback('batch-1')).resolves.toEqual({ rolledBack: 1, failed: 0, total: 1 });
      expect(mocks.storageMigration.updateAssetFilePath).toHaveBeenCalledWith('id', join(mediaLocation, key), key);
      expect(mocks.storageMigration.deleteLogEntriesByBatch).toHaveBeenCalledWith('batch-1');
    });

    it('should roll back the rest of a batch and keep its log when one external original cannot go back', async () => {
      const key = 'library/admin/IMG_1.jpg';
      const uploadKey = 'library/admin/IMG_2.jpg';
      const entries = [
        logEntry({
          entityType: 'asset',
          entityId: 'external-asset',
          fileType: 'original',
          oldPath: key,
          newPath: `/${key}`,
          direction: 'toDisk',
        }),
        logEntry({
          entityType: 'asset',
          entityId: 'uploaded-asset',
          fileType: 'original',
          oldPath: uploadKey,
          newPath: join(mediaLocation, uploadKey),
          direction: 'toDisk',
        }),
      ];
      mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue(entries as any);
      mocks.storageMigration.getExternalLibrary.mockImplementation((_type, entityId) =>
        Promise.resolve(entityId === 'external-asset' ? { importPaths: ['/library'], deletedAt: null } : undefined),
      );
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);

      await expect(sut.rollback('batch-1')).resolves.toEqual({ rolledBack: 1, failed: 1, total: 2 });
      expect(mocks.storageMigration.deleteLogEntriesByBatch).not.toHaveBeenCalled();
      expect(mocks.storageMigration.updateAssetOriginalPath).toHaveBeenCalledTimes(1);
      expect(mocks.storageMigration.updateAssetOriginalPath).toHaveBeenCalledWith(
        'uploaded-asset',
        join(mediaLocation, uploadKey),
        uploadKey,
      );
    });
  });
});

describe(`${StorageMigrationService.name} start while jobs wait`, () => {
  let sut: StorageMigrationService;
  let mocks: ServiceMocks;

  const options = {
    direction: 'toS3' as const,
    deleteSource: false,
    fileTypes: {
      originals: true,
      thumbnails: true,
      previews: true,
      fullsize: true,
      encodedVideos: true,
      sidecars: true,
      personThumbnails: true,
      profileImages: true,
    },
    concurrency: 4,
  };
  const idle = { active: 0, completed: 0, failed: 0, delayed: 0, waiting: 0 };

  beforeEach(() => {
    ({ sut, mocks } = newTestService(StorageMigrationService));
    mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
    vi.spyOn(StorageService, 'getS3Backend').mockReturnValue({
      exists: vi.fn().mockResolvedValue(true),
    } as unknown as ReturnType<typeof StorageService.getS3Backend>);
    mocks.config.getEnv.mockReturnValue(mockEnvData({ storage: { backend: 's3' } }));
    mocks.storageMigration.getFileCounts.mockResolvedValue({
      originals: 10,
      thumbnails: 0,
      previews: 0,
      fullsize: 0,
      sidecars: 0,
      encodedVideos: 0,
      personThumbnails: 0,
      profileImages: 0,
    });
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it.each([
    // between two jobs, behind a busy worker and on a paused queue (BullMQ counts its jobs as waiting) no job is active
    { state: 'waiting jobs', counts: { ...idle, waiting: 500 } },
    { state: 'delayed jobs, as with a retry delay', counts: { ...idle, delayed: 3 } },
    { state: 'the queued QueueAll job itself, not yet picked up', counts: { ...idle, waiting: 1 } },
    { state: 'an active job', counts: { ...idle, active: 1 } },
  ])('should refuse a second start with $state', async ({ counts }) => {
    mocks.job.getJobCounts.mockResolvedValue(counts);

    await expect(sut.start(options)).rejects.toThrow('A storage migration is already in progress');
    expect(mocks.job.queue).not.toHaveBeenCalled();
  });

  it.each([
    [{ active: 1 }, true],
    [{ waiting: 1 }, true],
    [{ delayed: 1 }, true],
    [{ completed: 3, failed: 2 }, false],
  ])('should report %j as isActive %s, the rule start uses', async (counts, isActive) => {
    const idle = { active: 0, completed: 0, failed: 0, delayed: 0, waiting: 0 };
    mocks.job.getJobCounts.mockResolvedValue({ ...idle, ...counts });

    await expect(sut.getStatus()).resolves.toMatchObject({ isActive, ...counts });
  });

  it('should accept a start on a queue that only holds finished jobs', async () => {
    mocks.job.getJobCounts.mockResolvedValue({ ...idle, completed: 12, failed: 3 });

    await expect(sut.start(options)).resolves.toHaveProperty('batchId');
  });
});

describe(`${StorageMigrationService.name} upload lock`, () => {
  let sut: StorageMigrationService;
  let mocks: ServiceMocks;
  let order: string[];
  let source: { exists: Mock<(path: string) => Promise<boolean>> };
  let target: { exists: Mock<(path: string) => Promise<boolean>> };
  let dispose: Mock<() => Promise<void>>;

  const job = {
    entityType: 'asset' as 'asset' | 'assetFile' | 'person',
    entityId: 'asset-1',
    fileType: 'original' as string | null,
    sourcePath: '/usr/src/app/upload/upload/user-1/as/se/asset-1.jpg',
    batchId: 'batch-1',
    direction: 'toS3' as 'toS3' | 'toDisk',
    deleteSource: true,
  };

  beforeEach(() => {
    ({ sut, mocks } = newTestService(StorageMigrationService));
    mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
    order = [];
    // the source is gone, so a job ends right after its first check
    source = {
      exists: vi.fn(() => {
        order.push('exists');
        return Promise.resolve(false);
      }),
    };
    target = { exists: vi.fn() };
    dispose = vi.fn(() => {
      order.push('dispose');
      return Promise.resolve();
    });
    mocks.lock.lock.mockImplementation(() => {
      order.push('lock');
      return Promise.resolve({ [Symbol.asyncDispose]: dispose });
    });
    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue('/usr/src/app/upload');
    vi.spyOn(StorageService, 'getDiskBackend').mockImplementation(
      () => (job.direction === 'toS3' ? source : target) as unknown as ReturnType<typeof StorageService.getDiskBackend>,
    );
    vi.spyOn(StorageService, 'getS3Backend').mockImplementation(
      () => (job.direction === 'toS3' ? target : source) as unknown as ReturnType<typeof StorageService.getS3Backend>,
    );
  });

  afterEach(() => {
    job.direction = 'toS3';
    vi.restoreAllMocks();
  });

  it.each(['toS3', 'toDisk'] as const)(
    'takes the asset lock for an original before its first check and releases it at the end (%s)',
    async (direction) => {
      job.direction = direction;
      const sourcePath = direction === 'toS3' ? job.sourcePath : 'upload/user-1/as/se/asset-1.jpg';

      await expect(sut.handleMigration({ ...job, direction, sourcePath })).resolves.toBe(JobStatus.Skipped);

      expect(mocks.lock.lock).toHaveBeenCalledWith('asset-1');
      expect(order).toEqual(['lock', 'exists', 'dispose']);
    },
  );

  it('releases the lock when the file fails', async () => {
    source.exists.mockImplementation(() => {
      order.push('exists');
      return Promise.reject(new Error('disk unavailable'));
    });

    await expect(sut.handleMigration(job)).resolves.toBe(JobStatus.Failed);

    expect(order).toEqual(['lock', 'exists', 'dispose']);
  });

  // only the nightly retry gives up after some minutes
  it('waits for the lock for as long as it takes', async () => {
    vi.useFakeTimers();
    const { promise, resolve } = Promise.withResolvers<AsyncDisposable>();
    mocks.lock.lock.mockReturnValue(promise);

    const migration = sut.handleMigration(job);
    await vi.advanceTimersByTimeAsync(24 * 60 * 60 * 1000);
    resolve({ [Symbol.asyncDispose]: dispose });

    await expect(migration).resolves.toBe(JobStatus.Skipped);
    vi.useRealTimers();
  });

  it('fails the file without checking it when the lock cannot be taken', async () => {
    mocks.lock.lock.mockRejectedValue(new Error('redis unavailable'));

    await expect(sut.handleMigration(job)).resolves.toBe(JobStatus.Failed);

    expect(source.exists).not.toHaveBeenCalled();
  });

  // the lock of whoever writes the sidecar, see BackendMediaServer.writeSidecar
  it.each([
    { direction: 'toS3' as const, sourcePath: '/usr/src/app/upload/upload/user-1/as/se/asset-1.jpg.xmp' },
    { direction: 'toDisk' as const, sourcePath: 'upload/user-1/as/se/asset-1.jpg.xmp' },
  ])("takes the sidecar's lock for a sidecar ($direction)", async ({ direction, sourcePath }) => {
    job.direction = direction;
    const sidecar = { entityType: 'assetFile' as const, entityId: 'file-1', fileType: AssetFileType.Sidecar };

    await expect(sut.handleMigration({ ...job, ...sidecar, direction, sourcePath })).resolves.toBe(JobStatus.Skipped);

    expect(mocks.lock.lock).toHaveBeenCalledExactlyOnceWith('sidecar:upload/user-1/as/se/asset-1.jpg.xmp');
    expect(order).toEqual(['lock', 'exists', 'dispose']);
  });

  // A name under library/ is reserved, and that waits for the storage template once. A sidecar has the name of its
  // original, and does not keep anyone from writing to it while it waits for that one to be sent.
  it.each([
    {
      file: 'an original',
      fields: { entityType: 'asset' as const, fileType: 'original' },
      suffix: '',
      steps: ['asset-1', 'storage-name:library/user-1/IMG.jpg', 'template', 'exists'],
    },
    {
      file: 'a sidecar',
      fields: { entityType: 'assetFile' as const, fileType: AssetFileType.Sidecar },
      suffix: '.xmp',
      steps: ['storage-name:library/user-1/IMG.jpg', 'template', 'sidecar:library/user-1/IMG.jpg.xmp', 'exists'],
    },
  ])('reserves the name of $file before its first check, and gives it back at the end', async (file) => {
    mocks.lock.lock.mockImplementation((name) => {
      order.push(name);
      return Promise.resolve({ [Symbol.asyncDispose]: dispose });
    });
    mocks.database.withLock.mockImplementation((_, run) => {
      order.push('template');
      return run();
    });

    for (const direction of ['toS3', 'toDisk'] as const) {
      order.length = 0;
      job.direction = direction;
      const sourcePath = `${direction === 'toS3' ? '/usr/src/app/upload/' : ''}library/user-1/IMG.jpg${file.suffix}`;

      await expect(sut.handleMigration({ ...job, ...file.fields, direction, sourcePath })).resolves.toBe(
        JobStatus.Skipped,
      );

      expect(order).toEqual([...file.steps, 'dispose', 'dispose']);
    }
  });

  it.each([
    { entityType: 'asset' as const, fileType: 'encodedVideo' },
    { entityType: 'asset' as const, fileType: 'depthMap' },
    { entityType: 'assetFile' as const, fileType: AssetFileType.Preview },
    { entityType: 'person' as const, fileType: null },
  ])('takes no lock for any other file ($entityType $fileType)', async ({ entityType, fileType }) => {
    await expect(sut.handleMigration({ ...job, entityType, fileType })).resolves.toBe(JobStatus.Skipped);

    expect(mocks.lock.lock).not.toHaveBeenCalled();
    expect(order).toEqual(['exists']);
  });
});

describe(`${StorageMigrationService.name} chosen concurrency`, () => {
  let sut: StorageMigrationService;
  let mocks: ServiceMocks;
  let queueService: QueueService;
  let source: { exists: Mock<() => Promise<boolean>>; get: Mock<() => Promise<unknown>> };
  let target: { exists: Mock<() => Promise<boolean>>; put: Mock<() => Promise<void>> };

  /** a server process: it keeps nothing of the one before */
  const boot = () => {
    ({ sut, mocks } = newTestService(StorageMigrationService));
    ({ sut: queueService } = newTestService(QueueService, {
      config: mocks.config as unknown as ConfigRepository,
      job: mocks.job as unknown as JobRepository,
    }));
    mocks.config.getWorker.mockReturnValue(ImmichWorker.Microservices);
    mocks.config.getEnv.mockReturnValue(mockEnvData({ storage: { backend: 's3' } }));
    mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
    mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
  };

  /** lists the one file of a run with 5 at once and returns the job queued for it */
  const startRun = async () => {
    mocks.storageMigration.streamOriginals.mockReturnValue(
      makeStream([{ id: 'asset-1', originalPath: '/usr/src/app/upload/library/user/file.jpg' }]),
    );
    await sut.handleQueueAll({
      direction: 'toS3',
      deleteSource: false,
      fileTypes: {
        originals: true,
        thumbnails: false,
        previews: false,
        fullsize: false,
        encodedVideos: false,
        sidecars: false,
        personThumbnails: false,
        profileImages: false,
      },
      concurrency: 5,
      batchId: 'batch-1',
    });
    return mocks.job.queueAll.mock.calls[0][0][0].data as JobOf<JobName.StorageBackendMigrationSingle>;
  };

  /** the numbers this process gave the migration queue, in order */
  const concurrencies = () =>
    mocks.job.setConcurrency.mock.calls
      .filter(([queue]) => queue === QueueName.StorageBackendMigration)
      .map(([, concurrency]) => concurrency);

  beforeEach(() => {
    source = {
      exists: vi.fn(() => Promise.resolve(true)),
      get: vi.fn(() => Promise.resolve({ stream: Readable.from([]) })),
    };
    target = { exists: vi.fn(() => Promise.resolve(false)), put: vi.fn(() => Promise.resolve()) };
    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue('/usr/src/app/upload');
    vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue(
      source as unknown as ReturnType<typeof StorageService.getDiskBackend>,
    );
    vi.spyOn(StorageService, 'getS3Backend').mockReturnValue(
      target as unknown as ReturnType<typeof StorageService.getS3Backend>,
    );
    boot();
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('should outlast a settings save while files are moving', async () => {
    const job = await startRun();
    target.put.mockImplementation(() => {
      queueService.onConfigUpdate({ newConfig: defaults, oldConfig: defaults });
      return Promise.resolve();
    });

    await expect(sut.handleMigration(job)).resolves.toBe(JobStatus.Success);

    // set by the start of the run, by the save, and by the file when it ends
    expect(concurrencies()).toEqual([5, 1, 5]);
  });

  it.each([
    { outcome: JobStatus.Success, arrange: () => {} },
    { outcome: JobStatus.Skipped, arrange: () => source.exists.mockResolvedValue(false) },
    { outcome: JobStatus.Failed, arrange: () => target.put.mockRejectedValue(new Error('bucket unavailable')) },
  ])('should be back after a restart once the first file ends ($outcome)', async ({ outcome, arrange }) => {
    const job = await startRun();
    arrange();

    boot();
    await queueService.onConfigInit({ newConfig: defaults });
    await expect(sut.handleMigration(job)).resolves.toBe(outcome);

    expect(concurrencies()).toEqual([1, 5]);
  });

  it('should move the file of a job queued by an older build, which does not carry the number', async () => {
    const { concurrency: _, ...job } = await startRun();

    boot();
    await queueService.onConfigInit({ newConfig: defaults });
    await expect(sut.handleMigration(job)).resolves.toBe(JobStatus.Success);

    expect(target.put).toHaveBeenCalled();
    expect(concurrencies()).toEqual([1]);
  });
});

/** A file that gives one part after the other, or fails at the second one. */
const newStream = (error?: Error) => {
  let parts = 0;
  const stream: Readable = new Readable({
    read: () => void (error && parts++ > 0 ? stream.destroy(error) : stream.push('part')),
  });
  return stream;
};

/** Runs jobs over a disk and a bucket held in memory, which the sidecar and the original of one photo are in. */
describe(`${StorageMigrationService.name} what it finds and leaves in S3`, () => {
  let sut: StorageMigrationService;
  let mocks: ServiceMocks;
  // what each file holds, by its path or key
  let disk: Map<string, string>;
  let bucket: Map<string, string>;
  let diskBackend: ReturnType<typeof newBackend>;
  let s3Backend: ReturnType<typeof newBackend>;

  const key = 'library/user/IMG.jpg';
  const job = {
    entityType: 'asset' as 'asset' | 'assetFile',
    entityId: 'asset-1',
    fileType: 'original' as string,
    sourcePath: `/data/${key}`,
    batchId: 'batch-1',
    direction: 'toS3' as 'toS3' | 'toDisk',
    deleteSource: true,
  };
  const sidecarKey = `${key}.xmp`;
  const sidecarJob = {
    ...job,
    entityType: 'assetFile' as const,
    entityId: 'file-1',
    fileType: AssetFileType.Sidecar,
    sourcePath: `/data/${sidecarKey}`,
  };

  const toDisk = (from: typeof job) => ({
    ...from,
    sourcePath: from.sourcePath.slice('/data/'.length),
    direction: 'toDisk' as const,
  });
  const originals = [
    { file: 'an original to S3', job, target: key },
    { file: 'an original to disk', job: toDisk(job), target: job.sourcePath },
  ];
  const originalsAndSidecars = [
    ...originals,
    { file: 'a sidecar to S3', job: sidecarJob, target: sidecarKey },
    { file: 'a sidecar to disk', job: toDisk(sidecarJob), target: sidecarJob.sourcePath },
  ];

  const newBackend = (files: Map<string, string>) => ({
    exists: vi.fn((path: string) => Promise.resolve(files.has(path))),
    stat: vi.fn((path: string): Promise<{ size: number; etag?: string }> =>
      Promise.resolve({ size: files.get(path)!.length }),
    ),
    get: vi.fn((path: string) => Promise.resolve({ stream: Readable.from([Buffer.from(files.get(path)!)]) })),
    readAll: vi.fn((path: string) => Promise.resolve(Buffer.from(files.get(path)!))),
    put: vi.fn(async (path: string, source: Readable) => void files.set(path, await text(source))),
    copy: vi.fn((from: string, to: string) => Promise.resolve(void files.set(to, files.get(from)!))),
    delete: vi.fn((path: string) => Promise.resolve(void files.delete(path))),
  });

  beforeEach(() => {
    ({ sut, mocks } = newTestService(StorageMigrationService));
    disk = new Map();
    bucket = new Map();
    diskBackend = newBackend(disk);
    s3Backend = newBackend(bucket);
    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue('/data');
    vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue(diskBackend as never);
    vi.spyOn(StorageService, 'getS3Backend').mockReturnValue(s3Backend as never);
    mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as never);
    mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(true);
    mocks.storageMigration.updateAssetFilePath.mockResolvedValue(true);
    mocks.storageMigration.isPathInUse.mockResolvedValue(false);
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  /** Puts a file where the job takes it from, and one where it sends it. */
  const putBoth = ({ sourcePath, direction }: typeof job, target: string, contents: [string, string]) => {
    const [from, to] = direction === 'toS3' ? [disk, bucket] : [bucket, disk];
    from.set(sourcePath, contents[0]);
    to.set(target, contents[1]);
  };

  /** The job fails with both paths in the log, and everything stays as it is. */
  const expectRefused = async (job: Parameters<typeof sut.handleMigration>[0], target: string) => {
    const files = [[...disk], [...bucket]];

    await expect(sut.handleMigration(job)).resolves.toBe(JobStatus.Failed);

    expect([[...disk], [...bucket]]).toEqual(files);
    expect(mocks.storageMigration.updateAssetOriginalPath).not.toHaveBeenCalled();
    expect(mocks.storageMigration.updateAssetFilePath).not.toHaveBeenCalled();
    expect(mocks.logger.error).toHaveBeenCalledExactlyOnceWith(
      expect.stringContaining(`${job.sourcePath} -> ${target}`),
    );
  };

  // an edit can leave a sidecar at its size, and the one on disk is the one in use
  describe('an earlier copy of a sidecar', () => {
    beforeEach(() => {
      disk.set(sidecarJob.sourcePath, 'rating 5');
    });

    it('should be used when nothing has changed since', async () => {
      bucket.set(sidecarKey, 'rating 5');

      await expect(sut.handleMigration(sidecarJob)).resolves.toBe(JobStatus.Success);

      expect(s3Backend.put).not.toHaveBeenCalled();
      expect(mocks.storageMigration.updateAssetFilePath).toHaveBeenCalledWith(
        'file-1',
        sidecarJob.sourcePath,
        sidecarKey,
      );
      expect(disk.size).toBe(0);
    });

    it.each(['rating 4', 'rating 4, and a description'])('should be replaced when it is older: %s', async (older) => {
      bucket.set(sidecarKey, older);

      await expect(sut.handleMigration(sidecarJob)).resolves.toBe(JobStatus.Success);

      expect([...bucket]).toEqual([[sidecarKey, 'rating 5']]);
      expect(disk.size).toBe(0);
      expect(mocks.storageMigration.isPathInUse).toHaveBeenCalledExactlyOnceWith(sidecarKey);
    });

    it('should stay when it belongs to another photo', async () => {
      bucket.set(sidecarKey, 'rating 4');
      mocks.storageMigration.isPathInUse.mockResolvedValue(true);

      await expect(sut.handleMigration(sidecarJob)).resolves.toBe(JobStatus.Failed);

      expect([...bucket]).toEqual([[sidecarKey, 'rating 4']]);
      expect([...disk]).toEqual([[sidecarJob.sourcePath, 'rating 5']]);
      expect(mocks.storageMigration.updateAssetFilePath).not.toHaveBeenCalled();
    });

    // nothing tells there which of the two is in use
    it.each([
      { folder: 'library', other: 'rating 4' },
      { folder: 'library', other: 'rating 4, and a description' },
      { folder: 'upload', other: 'rating 4' },
    ])('should stay on the way to disk, in $folder/: $other', async ({ folder, other }) => {
      const key = `${folder}/user/IMG.jpg.xmp`;
      disk.set(`/data/${key}`, 'rating 5');
      bucket.set(key, other);

      await expect(sut.handleMigration({ ...toDisk(sidecarJob), sourcePath: key })).resolves.toBe(JobStatus.Failed);

      expect(disk.get(`/data/${key}`)).toBe('rating 5');
      expect([...bucket]).toEqual([[key, other]]);
      expect(mocks.storageMigration.updateAssetFilePath).not.toHaveBeenCalled();
    });
  });

  // The storage template can give a name under library/ twice, and RAW files of one camera often have the same size.
  describe('a file that is already at the target', () => {
    // two photos with one file: deleting either for good would take it from the other
    it.each(originalsAndSidecars)(
      'should not be used for $file when another photo has the name, not even with the same contents',
      async ({ job, target }) => {
        putBoth(job, target, ['content', 'content']);
        mocks.storageMigration.isNameInUse.mockResolvedValue(true);

        await expectRefused(job, target);

        expect(mocks.storageMigration.isNameInUse).toHaveBeenCalledExactlyOnceWith(target, job.entityId, '/data');
      },
    );

    // that photo may have no sidecar, and would take this one for its own, or its file may be missing
    it.each(originalsAndSidecars)(
      'should not be made for $file when another photo has the name',
      async ({ job, target }) => {
        const files = job.direction === 'toS3' ? disk : bucket;
        files.set(job.sourcePath, 'content');
        mocks.storageMigration.isNameInUse.mockResolvedValue(true);

        await expectRefused(job, target);
      },
    );

    // an earlier release could give one a key under library/
    it('should not be used when a photo of an external library has it', async () => {
      putBoth(job, key, ['content', 'content']);
      mocks.storageMigration.isLibraryFileInUse.mockImplementation((path) => Promise.resolve(path === key));

      await expectRefused(job, key);
    });

    // such as what a photo that is gone by now left there
    it.each(originals)('should not be used for $file when only its size is the same', async ({ job, target }) => {
      putBoth(job, target, ['photo A', 'photo B']);

      await expectRefused(job, target);
    });

    it.each(originalsAndSidecars)('should be used for $file when it is a copy of it', async ({ job, target }) => {
      putBoth(job, target, ['content', 'content']);

      await expect(sut.handleMigration(job)).resolves.toBe(JobStatus.Success);

      expect(diskBackend.put).not.toHaveBeenCalled();
      expect(s3Backend.put).not.toHaveBeenCalled();
      const update = job.entityType === 'asset' ? 'updateAssetOriginalPath' : 'updateAssetFilePath';
      expect(mocks.storageMigration[update]).toHaveBeenCalledExactlyOnceWith(job.entityId, job.sourcePath, target);
      expect([...disk.keys(), ...bucket.keys()]).toEqual([target]);
    });

    it.each(originals)('should be known for a copy of $file by its ETag alone', async ({ job, target }) => {
      putBoth(job, target, ['content', 'content']);
      const etag = `"${createHash('md5').update('content').digest('hex')}"`;
      s3Backend.stat.mockResolvedValue({ size: 7, etag });

      await expect(sut.handleMigration(job)).resolves.toBe(JobStatus.Success);

      expect(s3Backend.get).not.toHaveBeenCalled();
    });

    // no other file can have its name, which has an id in it
    it.each(['toS3', 'toDisk'] as const)('should be known by its size under upload/ (%s)', async (direction) => {
      const upload = { ...job, sourcePath: '/data/upload/user/asset-1.jpg' };
      disk.set(upload.sourcePath, 'photo A');
      bucket.set('upload/user/asset-1.jpg', 'photo B');

      await expect(sut.handleMigration(direction === 'toS3' ? upload : toDisk(upload))).resolves.toBe(
        JobStatus.Success,
      );

      expect(diskBackend.get).not.toHaveBeenCalled();
      expect(s3Backend.get).not.toHaveBeenCalled();
      expect(mocks.storageMigration.isNameInUse).not.toHaveBeenCalled();
    });
  });

  // an earlier release could let two photos have one file
  it.each(originalsAndSidecars)(
    'should not delete the source of $file when another photo has it too',
    async ({ job, target }) => {
      const [from, to] = job.direction === 'toS3' ? [disk, bucket] : [bucket, disk];
      from.set(job.sourcePath, 'content');
      mocks.storageMigration.isNameInUse.mockImplementation((path) => Promise.resolve(path === job.sourcePath));

      await expect(sut.handleMigration(job)).resolves.toBe(JobStatus.Success);

      expect([...from]).toEqual([[job.sourcePath, 'content']]);
      expect([...to]).toEqual([[target, 'content']]);
      expect(mocks.storageMigration.isNameInUse.mock.calls).toEqual([
        [target, job.entityId, '/data'],
        [job.sourcePath, job.entityId, '/data'],
      ]);
    },
  );

  // its file can have been deleted after it had moved, and the storage template can have given the name away since
  it.each(originalsAndSidecars)(
    'should not point $file back at a file that another photo has by now',
    async ({ job, target }) => {
      const entry = { id: 'log-1', ...job, oldPath: job.sourcePath, newPath: target, createdAt: new Date() };
      mocks.storageMigration.getLogEntriesByBatch.mockResolvedValue([entry] as never);
      mocks.storageMigration.isNameInUse.mockResolvedValue(true);

      await expect(sut.rollback('batch-1')).resolves.toEqual({ rolledBack: 0, failed: 1, total: 1 });

      expect(mocks.storageMigration.isNameInUse).toHaveBeenCalledExactlyOnceWith(job.sourcePath, job.entityId, '/data');
      expect(mocks.storageMigration.updateAssetOriginalPath).not.toHaveBeenCalled();
      expect(mocks.storageMigration.updateAssetFilePath).not.toHaveBeenCalled();
      expect(mocks.logger.error).toHaveBeenCalledExactlyOnceWith(expect.stringContaining(job.sourcePath));
    },
  );

  // for the nightly retry, whose files other jobs may be using
  const nightly = { skipIfChanged: true, assetId: 'asset-1' };
  const thumbnailJob = { ...sidecarJob, fileType: AssetFileType.Thumbnail, sourcePath: '/data/thumbs/user/1.webp' };

  // its row was changed by another job meanwhile, or went with the photo
  describe('the copy of a file whose row no longer names it', () => {
    beforeEach(() => {
      mocks.storage.stat.mockResolvedValue({ size: 7, mtimeMs: 1 } as never);
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(false);
      mocks.storageMigration.updateAssetFilePath.mockResolvedValue(false);
    });

    it.each([
      ['an original', job, key],
      ['a sidecar', sidecarJob, sidecarKey],
    ])('should be deleted, for %s', async (_, job, key) => {
      disk.set(job.sourcePath, 'content');

      await expect(sut.handleMigration(job, nightly)).resolves.toBe(JobStatus.Skipped);

      expect(s3Backend.put).toHaveBeenCalledTimes(1);
      expect(mocks.storageMigration.isPathInUse).toHaveBeenCalledExactlyOnceWith(key);
      expect(bucket.size).toBe(0);
      expect([...disk]).toEqual([[job.sourcePath, 'content']]);
    });

    it('should stay when a row names it', async () => {
      disk.set(job.sourcePath, 'content');
      mocks.storageMigration.isPathInUse.mockResolvedValue(true);

      await expect(sut.handleMigration(job, nightly)).resolves.toBe(JobStatus.Skipped);

      expect([...bucket]).toEqual([[key, 'content']]);
    });

    it('should stay when this job has only found it', async () => {
      disk.set(job.sourcePath, 'content');
      bucket.set(key, 'content');

      await expect(sut.handleMigration(job, nightly)).resolves.toBe(JobStatus.Skipped);

      expect([...bucket]).toEqual([[key, 'content']]);
    });

    it('should stay after a migration that an admin started', async () => {
      disk.set(job.sourcePath, 'content');

      await expect(sut.handleMigration(job)).resolves.toBe(JobStatus.Skipped);

      expect([...bucket]).toEqual([[key, 'content']]);
    });

    // the job that makes such a file stores it at the same key before it saves the row
    it.each([
      { asset: 'is still there', assetId: 'asset-1', row: { id: 'asset-1' }, left: 1 },
      { asset: 'is not known', assetId: undefined, row: undefined, left: 1 },
      { asset: 'is gone', assetId: 'asset-1', row: undefined, left: 0 },
    ])('should be deleted for a thumbnail only when its photo is gone: it $asset', async ({ assetId, row, left }) => {
      disk.set(thumbnailJob.sourcePath, 'content');
      mocks.asset.getById.mockResolvedValue(row as never);

      await expect(sut.handleMigration(thumbnailJob, { ...nightly, assetId })).resolves.toBe(JobStatus.Skipped);

      expect(bucket.size).toBe(left);
    });

    it('should not turn the job into an error when it cannot be deleted', async () => {
      disk.set(job.sourcePath, 'content');
      s3Backend.delete.mockRejectedValue(new Error('AccessDenied'));

      await expect(sut.handleMigration(job, { ...nightly, rethrow: true })).resolves.toBe(JobStatus.Skipped);

      expect(mocks.logger.warn).toHaveBeenCalledWith(expect.stringContaining('AccessDenied'));
    });
  });

  // Under it, the storage template renames a file and saves its new path. In between, the name can be another file's.
  describe("the storage template's lock", () => {
    const withLock = ' (with the lock)';
    let steps: string[];

    beforeEach(() => {
      mocks.storage.stat.mockResolvedValue({ size: 7, mtimeMs: 1 } as never);

      let isLocked = false;
      mocks.database.withLock.mockImplementation(async (lock, run) => {
        isLocked = lock === DatabaseLock.StorageTemplateMigration;
        const result = await run();
        isLocked = false;
        return result;
      });

      steps = [];
      const note = (step: string) => void steps.push(isLocked ? step + withLock : step);
      const save = () => {
        note('save');
        return Promise.resolve(true);
      };
      mocks.storageMigration.updateAssetOriginalPath.mockImplementation(save);
      mocks.storageMigration.updateAssetFilePath.mockImplementation(save);
      s3Backend.put.mockImplementation(() => Promise.resolve(note('send')));
      s3Backend.copy.mockImplementation(() => Promise.resolve(note('copy')));
      s3Backend.delete.mockImplementation(() => Promise.resolve(note('delete in S3')));
      diskBackend.delete.mockImplementation(() => Promise.resolve(note('delete on disk')));
    });

    it.each([
      ['an original', job],
      ['a sidecar', sidecarJob],
    ])('should be held from saving the path until the file on disk is deleted, for %s', async (_, job) => {
      disk.set(job.sourcePath, 'content');

      await expect(sut.handleMigration(job, nightly)).resolves.toBe(JobStatus.Success);

      expect(steps).toEqual(['send', `save${withLock}`, `delete on disk${withLock}`]);
      // slow to ask, and only a file that the template has named can share its name on disk
      expect(mocks.storageMigration.isPathInUse).not.toHaveBeenCalled();
    });

    // so that no other photo gets the name meanwhile
    it('should be held while a file gets its name in S3', async () => {
      disk.set(job.sourcePath, 'content');

      await expect(sut.handleMigration(job, { ...nightly, key: 'upload/user/asset-1.jpg' })).resolves.toBe(
        JobStatus.Success,
      );

      expect(steps).toEqual([
        'send',
        ...['copy', 'save', 'delete in S3', 'delete on disk'].map((step) => step + withLock),
      ]);
      // not about the name in S3, because no file has it
      expect(mocks.storageMigration.isPathInUse).toHaveBeenCalledExactlyOnceWith(job.sourcePath);
      // it is not sent to its name, so that is not reserved
      expect(mocks.lock.lock).toHaveBeenCalledExactlyOnceWith(job.entityId);
      expect(mocks.storageMigration.isNameInUse).not.toHaveBeenCalled();
    });

    it('should be held until a copy that no row names is deleted', async () => {
      disk.set(job.sourcePath, 'content');
      mocks.storageMigration.updateAssetOriginalPath.mockResolvedValue(false);

      await expect(sut.handleMigration(job, nightly)).resolves.toBe(JobStatus.Skipped);

      expect(steps).toEqual(['send', `delete in S3${withLock}`]);
    });

    it('should not be taken for a file the template does not name', async () => {
      disk.set(thumbnailJob.sourcePath, 'content');

      await expect(sut.handleMigration(thumbnailJob, nightly)).resolves.toBe(JobStatus.Success);

      expect(steps).toEqual(['send', 'save', 'delete on disk']);
      expect(mocks.database.withLock).not.toHaveBeenCalled();
    });

    // it reserves the name instead, and only waits for what the template is doing when it begins
    it('should not be held in a migration that an admin started', async () => {
      disk.set(job.sourcePath, 'content');

      await expect(sut.handleMigration(job)).resolves.toBe(JobStatus.Success);

      expect(steps).toEqual(['send', 'save', 'delete on disk']);
      expect(mocks.database.withLock).toHaveBeenCalledTimes(1);
      expect(mocks.database.withLock.mock.invocationCallOrder[0]).toBeLessThan(
        diskBackend.exists.mock.invocationCallOrder[0],
      );
    });
  });

  // for the nightly retry, which takes S3 to be away after some errors
  describe('with rethrow', () => {
    const error = new Error('the error');

    beforeEach(() => {
      disk.set(job.sourcePath, 'content');
      disk.set(sidecarJob.sourcePath, 'content');
      mocks.storage.stat.mockResolvedValue({ size: 7, mtimeMs: 1 } as never);
    });

    it.each([
      ['asked about', job, () => mocks.storage.stat.mockRejectedValue(error)],
      ['opened', job, () => diskBackend.get.mockRejectedValue(error)],
      ['read to its end', job, () => diskBackend.get.mockResolvedValue({ stream: newStream(error) })],
      [
        'compared with a copy',
        job,
        () => {
          bucket.set(key, 'content');
          diskBackend.stat.mockRejectedValue(error);
        },
      ],
      [
        'compared with a copy, as a sidecar',
        sidecarJob,
        () => {
          bucket.set(sidecarKey, 'content');
          diskBackend.readAll.mockRejectedValue(error);
        },
      ],
    ])('should only fail the file when it cannot be %s', async (_, job, arrange) => {
      arrange();

      await expect(sut.handleMigration(job, { rethrow: true, skipIfChanged: true })).resolves.toBe(JobStatus.Failed);

      expect(mocks.logger.error).toHaveBeenCalledWith(expect.stringContaining('the error'), expect.anything());
      expect(disk.size).toBe(2);
    });

    it.each([
      ['is asked for a copy', job, () => s3Backend.exists.mockRejectedValue(error)],
      ['refuses the file', job, () => s3Backend.put.mockRejectedValue(error)],
      [
        'gives no size',
        job,
        () => {
          bucket.set(key, 'content');
          s3Backend.stat.mockRejectedValue(error);
        },
      ],
      [
        'does not give back a sidecar',
        sidecarJob,
        () => {
          bucket.set(sidecarKey, 'content');
          s3Backend.readAll.mockRejectedValue(error);
        },
      ],
    ])('should throw when S3 %s', async (_, job, arrange) => {
      arrange();

      await expect(sut.handleMigration(job, { rethrow: true, skipIfChanged: true })).rejects.toBe(error);
    });

    // as the SDK does with a large file: it stops reading, which leaves an error on the stream as well
    it('should throw when S3 refuses a file after it has read a part of it', async () => {
      const stream = newStream();
      diskBackend.get.mockResolvedValue({ stream });
      s3Backend.put.mockImplementation(async (_, source) => {
        const parts = source[Symbol.asyncIterator]();
        await parts.next();
        await parts.return!();
        throw error;
      });

      await expect(sut.handleMigration(job, { rethrow: true })).rejects.toBe(error);

      expect(stream.errored).toMatchObject({ name: 'AbortError' });
    });
  });

  // the files of a manual migration are moved whether or not Gallery makes them again meanwhile
  it('should not ask when a file was written, unless told to leave one that changes', async () => {
    disk.set(job.sourcePath, 'content');

    await expect(sut.handleMigration(job)).resolves.toBe(JobStatus.Success);

    expect(mocks.storage.stat).not.toHaveBeenCalled();
  });
});
