/**
`MetadataService` cuts the video out of a motion photo, creates the video's asset row, counts its usage and links the
still photo, and only then writes the file. These tests run the real extraction against a fake bucket (and once against
the disk) whose write fails, and check that the row this extraction created is removed again through
`GalleryAssetRepository.removeUnwrittenMotionVideo`, while a row from an earlier extraction is left alone.

What the removal does to the rows is pinned in `test/medium/specs/gallery/unwritten-motion-video.medium.spec.ts`, and
every way the write can fail in `src/gallery/utils/backend-media-server.motion-video.spec.ts`.
*/
import { BinaryField } from 'exiftool-vendored';
import { randomBytes } from 'node:crypto';
import { Stats } from 'node:fs';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { S3StorageBackend } from 'src/backends/s3-storage.backend.js';
import { AssetType, AssetVisibility, ImmichWorker, JobName, StorageFolder } from 'src/enum.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { getRelativeNestedPath } from 'src/gallery/utils/storage-keys.js';
import { ImmichTags } from 'src/repositories/metadata.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { MetadataService } from 'src/services/metadata.service.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { getForMetadataExtraction } from 'test/mappers.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const diskMotionPath = (motionId: string) => `/data/encoded-video/user-1/mo/ti/${motionId}-MP.mp4`;

describe(`${MetadataService.name} motion photo whose video cannot be stored (gallery)`, () => {
  let sut: MetadataService;
  let mocks: ServiceMocks;
  let s3: {
    downloadToTemp: ReturnType<typeof vi.fn>;
    exists: ReturnType<typeof vi.fn>;
    put: ReturnType<typeof vi.fn>;
    stat: ReturnType<typeof vi.fn>;
    delete: ReturnType<typeof vi.fn>;
  };
  let previous: { s3Backend: unknown; diskBackend: unknown; writeBackendType: unknown };

  const video = randomBytes(512);
  const stagedStill = '/tmp/immich-still.jpg';

  /** A motion photo ready for extraction; the motion video's row is the one `asset.create` answers with. */
  const setup = (still: { originalPath: string; isExternal?: boolean }, motionPath: (motionId: string) => string) => {
    const asset = AssetFactory.create(still);
    const motionAsset = AssetFactory.create({ type: AssetType.Video, visibility: AssetVisibility.Hidden });
    const motionRow = { ...motionAsset, ownerId: asset.ownerId, originalPath: motionPath(motionAsset.id) };

    mocks.assetJob.getForMetadataExtraction.mockResolvedValue(getForMetadataExtraction(asset));
    const stats = {
      size: 123_456,
      mtime: asset.fileModifiedAt,
      mtimeMs: asset.fileModifiedAt.valueOf(),
      birthtimeMs: asset.fileCreatedAt.valueOf(),
    } as Stats;
    // the still photo is read where it was staged, or in place on disk; nothing else exists on disk
    mocks.storage.stat.mockImplementation((path: string) =>
      path === stagedStill || path === asset.originalPath
        ? Promise.resolve(stats)
        : Promise.reject(Object.assign(new Error(`ENOENT: ${path}`), { code: 'ENOENT' })),
    );
    mocks.metadata.readTags.mockReset();
    mocks.metadata.readTags.mockResolvedValueOnce({
      MotionPhoto: 1,
      MotionPhotoVideo: new BinaryField(0, ''),
    } as Partial<ImmichTags>);
    mocks.metadata.readTags.mockResolvedValue({});
    mocks.metadata.extractBinaryTag.mockResolvedValue(video);
    mocks.crypto.hashSha1.mockReturnValue(randomBytes(20));
    mocks.crypto.randomUUID.mockReturnValue(motionAsset.id);
    mocks.asset.create.mockResolvedValue(motionRow as any);
    return { asset, motionRow };
  };

  const s3Still = (still: { isExternal?: boolean } = {}) =>
    setup({ originalPath: 'upload/user-1/st/il/still.jpg', ...still }, (motionId) =>
      getRelativeNestedPath(StorageFolder.EncodedVideo, 'user-1', `${motionId}-MP.mp4`),
    );

  beforeEach(() => {
    ({ sut, mocks } = newTestService(MetadataService));
    mocks.config.getWorker.mockReturnValue(ImmichWorker.Microservices);
    mocks.faceIdentity.ensurePersonIdentity.mockResolvedValue({ id: 'identity-1' } as any);
    mocks.sharedSpace.getSpaceIdsForAsset.mockResolvedValue([]);
    mocks.galleryAsset.removeUnwrittenMotionVideo.mockResolvedValue(true);
    process.env.TZ = 'UTC';

    previous = {
      s3Backend: storageBackends.s3Backend,
      diskBackend: storageBackends.diskBackend,
      writeBackendType: storageBackends.writeBackendType,
    };
    s3 = {
      downloadToTemp: vi.fn().mockResolvedValue({ tempPath: stagedStill, cleanup: () => Promise.resolve() }),
      exists: vi.fn().mockResolvedValue(false),
      put: vi.fn().mockRejectedValue(new Error('S3 put failed')),
      stat: vi.fn().mockRejectedValue(Object.assign(new Error('NotFound'), { $metadata: { httpStatusCode: 404 } })),
      delete: vi.fn().mockResolvedValue(void 0),
    };
    storageBackends.diskBackend = new DiskStorageBackend('/data', {} as StorageRepository);
    storageBackends.s3Backend = s3 as unknown as S3StorageBackend;
    storageBackends.writeBackendType = 's3';
  });

  afterEach(async () => {
    await sut.onShutdown();
    Object.assign(storageBackends, previous);
  });

  it('removes the row it created, with the usage it counted, when the video cannot be put in S3', async () => {
    const { asset, motionRow } = s3Still();

    await expect(sut.handleMetadataExtraction({ id: asset.id })).resolves.toBeUndefined();

    // the extraction created the row, counted its usage and linked the still photo before the write
    expect(mocks.asset.create).toHaveBeenCalledTimes(1);
    expect(mocks.user.updateUsage).toHaveBeenCalledWith(asset.ownerId, video.byteLength);
    expect(mocks.asset.update).toHaveBeenCalledWith({ id: asset.id, livePhotoVideoId: motionRow.id });
    expect(s3.put).toHaveBeenCalledWith(motionRow.originalPath, video, { contentType: 'video/mp4' });

    // the write failed: the row goes, which unlinks the still photo, and its usage is taken back
    expect(mocks.galleryAsset.removeUnwrittenMotionVideo).toHaveBeenCalledExactlyOnceWith({
      id: motionRow.id,
      path: motionRow.originalPath,
      ownerId: asset.ownerId,
      usage: video.byteLength,
    });
    expect(mocks.job.queue).not.toHaveBeenCalledWith(expect.objectContaining({ name: JobName.AssetEncodeVideo }));

    // the photo's own metadata is saved, as after any other failed motion extraction, and the failure is logged
    expect(mocks.logger.error).toHaveBeenCalledWith(
      expect.stringContaining('Failed to extract motion video'),
      expect.anything(),
    );
    expect(mocks.asset.upsertJobStatus).toHaveBeenCalledWith(
      expect.objectContaining({ assetId: asset.id, metadataExtractedAt: expect.any(Date) }),
    );
  });

  it('takes back no usage for a photo of an external library, which counted none', async () => {
    const { asset, motionRow } = s3Still({ isExternal: true });

    await sut.handleMetadataExtraction({ id: asset.id });

    expect(mocks.user.updateUsage).not.toHaveBeenCalled();
    expect(mocks.galleryAsset.removeUnwrittenMotionVideo).toHaveBeenCalledExactlyOnceWith({
      id: motionRow.id,
      path: motionRow.originalPath,
      ownerId: asset.ownerId,
      usage: 0,
    });
  });

  it('leaves the row of an earlier extraction when its missing file cannot be written again', async () => {
    const { asset, motionRow } = s3Still();
    mocks.asset.getByChecksum.mockResolvedValue(motionRow as any);

    await sut.handleMetadataExtraction({ id: asset.id });

    expect(mocks.asset.create).not.toHaveBeenCalled();
    expect(s3.put).toHaveBeenCalledTimes(1);
    expect(mocks.galleryAsset.removeUnwrittenMotionVideo).not.toHaveBeenCalled();
  });

  it('keeps the row and queues the encode when the video is stored (control)', async () => {
    const { asset, motionRow } = s3Still();
    s3.put.mockResolvedValue(void 0);

    await sut.handleMetadataExtraction({ id: asset.id });

    expect(s3.put).toHaveBeenCalledWith(motionRow.originalPath, video, { contentType: 'video/mp4' });
    expect(mocks.galleryAsset.removeUnwrittenMotionVideo).not.toHaveBeenCalled();
    expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.AssetEncodeVideo, data: { id: motionRow.id } });
  });

  it('removes the row it created when the video cannot be written to disk', async () => {
    const { asset, motionRow } = setup({ originalPath: '/data/library/user-1/still.jpg' }, diskMotionPath);
    mocks.storage.checkFileExists.mockResolvedValue(false);
    mocks.storage.createFile.mockRejectedValue(
      Object.assign(new Error('ENOSPC: no space left on device'), { code: 'ENOSPC' }),
    );

    await expect(sut.handleMetadataExtraction({ id: asset.id })).resolves.toBeUndefined();

    expect(mocks.storage.createFile).toHaveBeenCalledWith(motionRow.originalPath, video);
    expect(mocks.galleryAsset.removeUnwrittenMotionVideo).toHaveBeenCalledExactlyOnceWith({
      id: motionRow.id,
      path: motionRow.originalPath,
      ownerId: asset.ownerId,
      usage: video.byteLength,
    });
    // what the failed write left of the file is deleted
    expect(mocks.storage.unlink).toHaveBeenCalledWith(motionRow.originalPath);
    expect(s3.put).not.toHaveBeenCalled();
  });
});
