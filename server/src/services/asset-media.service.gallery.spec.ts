import type { Readable } from 'node:stream';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { AssetMediaStatus } from 'src/dtos/asset-media-response.dto.js';
import { AssetMediaCreateDto } from 'src/dtos/asset-media.dto.js';
import { MapAsset } from 'src/dtos/asset-response.dto.js';
import { AssetFileType, JobName } from 'src/enum.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { AssetMediaService } from 'src/services/asset-media.service.js';
import { ASSET_CHECKSUM_CONSTRAINT } from 'src/utils/database.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const createDto = Object.freeze({
  fileCreatedAt: new Date('2022-06-19T23:41:36.910Z'),
  fileModifiedAt: new Date('2022-06-19T23:41:36.910Z'),
  isFavorite: false,
}) as AssetMediaCreateDto;

// owned by authStub.user1, which is who uploads it
const assetEntity = Object.freeze({ id: 'id_1', ownerId: authStub.user1.user.id }) as MapAsset & {
  isFavorite: boolean;
};

// /dev/null reads as an empty file
const newFile = () => ({
  uuid: 'random-uuid',
  originalPath: '/dev/null',
  mimeType: 'image/heic',
  checksum: Buffer.from('file hash', 'utf8'),
  originalName: 'asset_1.HEIC',
  size: 0,
});

const newSidecarFile = () => ({
  uuid: 'random-sidecar-uuid',
  originalPath: '/dev/null',
  mimeType: 'application/xml',
  checksum: Buffer.from('sidecar hash', 'utf8'),
  originalName: 'asset_1.xmp',
  size: 12,
});

const expectedKey = 'upload/user-id/id/_1/id_1';
const expectedSidecarKey = 'upload/user-id/id/_1/id_1.xmp';

describe('AssetMediaService.uploadAsset on an S3 write backend', () => {
  let sut: AssetMediaService;
  let mocks: ServiceMocks;
  let s3Backend: { put: ReturnType<typeof vi.fn>; delete: ReturnType<typeof vi.fn> };
  let previousS3Backend: unknown;
  let previousWriteBackendType: unknown;

  beforeAll(() => {
    (storageBackends as any).diskBackend = new DiskStorageBackend('/data', {} as StorageRepository);
  });

  beforeEach(() => {
    ({ sut, mocks } = newTestService(AssetMediaService));
    s3Backend = { put: vi.fn().mockResolvedValue(void 0), delete: vi.fn().mockResolvedValue(void 0) };
    previousS3Backend = (storageBackends as any).s3Backend;
    previousWriteBackendType = (storageBackends as any).writeBackendType;
    (storageBackends as any).s3Backend = s3Backend;
    (storageBackends as any).writeBackendType = 's3';
    mocks.asset.create.mockResolvedValue(assetEntity);
    // the move's transaction saves both rows; a test of a save that finds the rows changed overrides this
    mocks.galleryAsset.saveUploadMove.mockResolvedValue(true);
  });

  afterEach(() => {
    (storageBackends as any).s3Backend = previousS3Backend;
    (storageBackends as any).writeBackendType = previousWriteBackendType;
  });

  /** What this server is about to delete, on its disk or in the bucket. */
  const queuedForDeletion = () =>
    mocks.job.queue.mock.calls.flatMap(([job]) => (job.name === JobName.FileDelete ? job.data.files : []));

  it('uploads the original, points the asset at its key and deletes the local file', async () => {
    const file = newFile();

    await sut.uploadAsset(authStub.user1, createDto, file);

    expect(s3Backend.put).toHaveBeenCalledWith(expectedKey, expect.anything(), {
      contentType: 'application/octet-stream',
    });
    expect(mocks.galleryAsset.saveUploadMove).toHaveBeenCalledWith(
      { id: assetEntity.id, from: '/dev/null', to: expectedKey },
      undefined,
    );
    expect(mocks.storage.unlink).toHaveBeenCalledWith('/dev/null');
    expect(mocks.job.queue).not.toHaveBeenCalledWith(expect.objectContaining({ name: JobName.FileDelete }));
    expect(s3Backend.delete).not.toHaveBeenCalled();
  });

  // The asset exists while its file is sent to the bucket, which can take minutes. Any other upload of the same file is
  // answered as a duplicate of it meanwhile, and a client may delete its own copy on that answer (the CLI's --delete).
  it('keeps an asset that a duplicate was answered with when the bucket then refuses its file', async () => {
    const put = Promise.withResolvers<void>();
    s3Backend.put.mockReturnValueOnce(put.promise);
    mocks.asset.create
      .mockResolvedValueOnce(assetEntity)
      .mockRejectedValueOnce(
        Object.assign(new Error('unique key violation'), { constraint_name: ASSET_CHECKSUM_CONSTRAINT }),
      );
    mocks.asset.getUploadAssetIdByChecksum.mockResolvedValue(assetEntity.id);

    const first = sut.uploadAsset(authStub.user1, createDto, newFile());
    await vi.waitFor(() => expect(s3Backend.put).toHaveBeenCalled());
    const second = { ...newFile(), originalPath: 'fake_path/second.heic' };
    await expect(sut.uploadAsset(authStub.user1, createDto, second)).resolves.toEqual({
      id: assetEntity.id,
      status: AssetMediaStatus.DUPLICATE,
    });
    put.reject(new Error('s3 put failed'));
    await Promise.allSettled([first]);

    expect(mocks.asset.remove).not.toHaveBeenCalled();
    expect(queuedForDeletion()).toEqual([second.originalPath, undefined]);
    expect(mocks.storage.unlink).not.toHaveBeenCalled();
    await expect(first).resolves.toEqual({ id: assetEntity.id, status: AssetMediaStatus.CREATED });
    expect(mocks.job.queue).toHaveBeenCalledWith({
      name: JobName.AssetExtractMetadata,
      data: { id: assetEntity.id, source: 'upload' },
    });
    expect(mocks.event.emit).toHaveBeenCalledWith('AssetCreate', expect.objectContaining({ asset: assetEntity }));
  });

  describe.each([
    { where: 'in the bucket', move: () => s3Backend.put.mockResolvedValue(void 0) },
    {
      where: 'on disk, where a failed move left it',
      move: () => s3Backend.put.mockRejectedValue(new Error('s3 put failed')),
    },
  ])('when a step after the move fails and the file is $where', ({ move }) => {
    it.each([
      {
        step: 'queuing the metadata job',
        fail: (error: Error) =>
          mocks.job.queue.mockImplementation(({ name }) =>
            name === JobName.AssetExtractMetadata ? Promise.reject(error) : Promise.resolve(),
          ),
      },
      {
        step: 'adding the asset to the shared link',
        fail: (error: Error) => mocks.sharedLink.addAssets.mockRejectedValue(error),
      },
      { step: 'the AssetCreate event', fail: (error: Error) => mocks.event.emit.mockRejectedValue(error) },
    ])('keeps the asset and its files, and reports the failure ($step)', async ({ fail }) => {
      const auth = AuthFactory.from(authStub.user1.user).sharedLink({ allowUpload: true }).build();
      const error = new Error('failed after the move');
      move();
      mocks.sharedLink.addAssets.mockResolvedValue([]);
      fail(error);

      await expect(sut.uploadAsset(auth, createDto, newFile(), newSidecarFile())).rejects.toThrow(error);

      expect(mocks.asset.remove).not.toHaveBeenCalled();
      expect(queuedForDeletion()).toEqual([]);
    });
  });

  it('fails the upload and removes the asset when the server cannot read the file it received', async () => {
    const file = { ...newFile(), originalPath: 'fake_path/unreadable.heic' };
    // the real one reads the file while it sends it
    s3Backend.put = vi.fn(async (_key: string, stream: Readable) => {
      await stream.toArray();
    });
    mocks.asset.getById.mockResolvedValue({ ...assetEntity, originalPath: file.originalPath, files: [] } as any);

    await expect(sut.uploadAsset(authStub.user1, createDto, file)).rejects.toThrow('ENOENT');

    expect(mocks.asset.remove).toHaveBeenCalledWith({ id: assetEntity.id });
    expect(queuedForDeletion()).toEqual([file.originalPath, undefined]);
    expect(mocks.job.queue).not.toHaveBeenCalledWith(expect.objectContaining({ name: JobName.AssetExtractMetadata }));
  });

  it('removes the asset and its files when a step before the move fails, as on disk', async () => {
    const error = new Error('failed after asset create');
    mocks.asset.upsertExif.mockRejectedValue(error);

    await expect(sut.uploadAsset(authStub.user1, createDto, newFile(), newSidecarFile())).rejects.toThrow(error);

    expect(s3Backend.put).not.toHaveBeenCalled();
    expect(mocks.asset.remove).toHaveBeenCalledWith({ id: assetEntity.id });
    expect(queuedForDeletion()).toEqual(['/dev/null', '/dev/null']);
  });

  it('accepts the upload and deletes nothing when the save has an unknown outcome', async () => {
    mocks.galleryAsset.saveUploadMove.mockRejectedValue(new Error('connection lost during COMMIT'));

    await expect(sut.uploadAsset(authStub.user1, createDto, newFile(), newSidecarFile())).resolves.toEqual({
      id: assetEntity.id,
      status: AssetMediaStatus.CREATED,
    });

    expect(s3Backend.delete).not.toHaveBeenCalled();
    expect(mocks.storage.unlink).not.toHaveBeenCalled();
    expect(mocks.asset.remove).not.toHaveBeenCalled();
    expect(queuedForDeletion()).toEqual([]);
  });

  it('accepts the upload and logs both errors when deleting an unsaved S3 object fails', async () => {
    s3Backend.put.mockRejectedValue(new Error('s3 put failed'));
    s3Backend.delete.mockRejectedValue(new Error('s3 delete failed'));

    await expect(sut.uploadAsset(authStub.user1, createDto, newFile())).resolves.toEqual({
      id: assetEntity.id,
      status: AssetMediaStatus.CREATED,
    });

    expect(mocks.galleryAsset.saveUploadMove).not.toHaveBeenCalled();
    expect(mocks.asset.remove).not.toHaveBeenCalled();
    expect(s3Backend.delete).toHaveBeenCalledWith(expectedKey);
    expect(mocks.logger.error).toHaveBeenCalledWith(expect.stringContaining('s3 delete failed'));
    expect(mocks.logger.error).toHaveBeenCalledWith(expect.stringContaining('s3 put failed'), expect.anything());
  });

  it('keeps both files on disk and deletes the S3 objects that no row names when the sidecar upload fails', async () => {
    s3Backend.put.mockResolvedValueOnce(void 0).mockRejectedValueOnce(new Error('s3 sidecar put failed'));
    // the asset's rows still name the local files, as the caller saved them
    mocks.asset.getById.mockResolvedValue({
      ...assetEntity,
      originalPath: '/dev/null',
      files: [{ type: AssetFileType.Sidecar, isEdited: false, path: '/dev/null' }],
    } as any);

    await sut.uploadAsset(authStub.user1, createDto, newFile(), newSidecarFile());

    expect(s3Backend.put).toHaveBeenCalledWith(expectedKey, expect.anything(), {
      contentType: 'application/octet-stream',
    });
    expect(s3Backend.put).toHaveBeenCalledWith(expectedSidecarKey, expect.anything());
    expect(mocks.galleryAsset.saveUploadMove).not.toHaveBeenCalled();
    expect(mocks.asset.remove).not.toHaveBeenCalled();
    expect(mocks.storage.unlink).not.toHaveBeenCalled();
    expect(queuedForDeletion()).toEqual([]);
    expect(s3Backend.delete).toHaveBeenCalledWith(expectedKey);
    expect(s3Backend.delete).toHaveBeenCalledWith(expectedSidecarKey);
  });

  it('keeps an uploaded S3 object that a row names when another writer saved first', async () => {
    mocks.galleryAsset.saveUploadMove.mockResolvedValue(false);
    mocks.asset.getById.mockResolvedValue({ ...assetEntity, originalPath: expectedKey, files: [] } as any);

    await sut.uploadAsset(authStub.user1, createDto, newFile(), newSidecarFile());

    expect(mocks.logger.error).toHaveBeenCalledWith(
      expect.stringContaining('was changed by another writer'),
      expect.anything(),
    );
    expect(mocks.asset.remove).not.toHaveBeenCalled();
    expect(s3Backend.delete).not.toHaveBeenCalledWith(expectedKey);
    expect(s3Backend.delete).toHaveBeenCalledWith(expectedSidecarKey);
    expect(mocks.storage.unlink).not.toHaveBeenCalled();
    expect(queuedForDeletion()).toEqual([]);
  });

  it('points the sidecar row at its key after a successful upload', async () => {
    await sut.uploadAsset(authStub.user1, createDto, newFile(), newSidecarFile());

    expect(mocks.galleryAsset.saveUploadMove).toHaveBeenCalledWith(
      { id: assetEntity.id, from: '/dev/null', to: expectedKey },
      { from: '/dev/null', to: expectedSidecarKey },
    );
    expect(mocks.storage.unlink).toHaveBeenCalledTimes(2);
    expect(mocks.job.queue).not.toHaveBeenCalledWith(expect.objectContaining({ name: JobName.FileDelete }));
  });
});

describe('AssetMediaService.uploadAsset on disk', () => {
  let sut: AssetMediaService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(AssetMediaService));
    mocks.asset.create.mockResolvedValue(assetEntity);
  });

  // #569: a row that outlives its files turns a client retry into a duplicate of a row with no file
  it('keeps the uploaded files when removing the incomplete asset row fails', async () => {
    const file = { ...newFile(), originalPath: 'fake_path/asset_1.heic' };
    mocks.asset.upsertExif.mockRejectedValue(new Error('failed after asset create'));
    mocks.asset.remove.mockRejectedValue(new Error('remove failed'));

    await expect(sut.uploadAsset(authStub.user1, createDto, file)).rejects.toThrow();

    expect(mocks.asset.remove).toHaveBeenCalledWith({ id: assetEntity.id });
    expect(mocks.job.queue).not.toHaveBeenCalledWith({
      name: JobName.FileDelete,
      data: { files: [file.originalPath, undefined] },
    });
    expect(mocks.user.updateUsage).not.toHaveBeenCalled();
  });
});

// Private mode (specs/2026-12-27-private-mode-design.md, "Upload duplicate checks"): a link visitor's upload that
// matches a private photo of the link's owner answers DUPLICATE as before, but never adds the photo to the link.
const linkAuth = (albumId: string | null) =>
  AuthFactory.from(authStub.user1.user).sharedLink({ allowUpload: true, albumId }).build();

describe('AssetMediaService.uploadAsset through a shared link, private mode', () => {
  let sut: AssetMediaService;
  let mocks: ServiceMocks;

  beforeAll(() => {
    (storageBackends as any).diskBackend = new DiskStorageBackend('/data', {} as StorageRepository);
  });

  beforeEach(() => {
    ({ sut, mocks } = newTestService(AssetMediaService));
    const error = new Error('unique key violation');
    (error as any).constraint_name = ASSET_CHECKSUM_CONSTRAINT;
    mocks.asset.create.mockRejectedValue(error);
    mocks.asset.getUploadAssetIdByChecksum.mockResolvedValue(assetEntity.id);
  });

  it('adds a duplicate that is not private to the link, as upstream does', async () => {
    const auth = linkAuth(null);
    mocks.sharedLink.addAssets.mockResolvedValue([]);

    await expect(sut.uploadAsset(auth, createDto, newFile())).resolves.toEqual({
      id: assetEntity.id,
      status: AssetMediaStatus.DUPLICATE,
    });

    expect(mocks.access.assetPrivate.getDeniedIds).toHaveBeenCalledWith(undefined, 'asset', new Set([assetEntity.id]));
    expect(mocks.sharedLink.addAssets).toHaveBeenCalledWith(auth.sharedLink!.id, [assetEntity.id]);
  });

  it('does not add a private duplicate to an individual link', async () => {
    mocks.access.assetPrivate.getDeniedIds.mockResolvedValue(new Set([assetEntity.id]));

    await expect(sut.uploadAsset(linkAuth(null), createDto, newFile())).resolves.toEqual({
      id: assetEntity.id,
      status: AssetMediaStatus.DUPLICATE,
    });

    expect(mocks.sharedLink.addAssets).not.toHaveBeenCalled();
  });

  it("adds a duplicate that is not private to an album link's album, as upstream does", async () => {
    mocks.album.getById.mockResolvedValue({ id: 'album-1', albumUsers: [] } as any);

    await sut.uploadAsset(linkAuth('album-1'), createDto, newFile());

    expect(mocks.album.addAssetIds).toHaveBeenCalledWith('album-1', [assetEntity.id]);
    expect(mocks.event.emit).toHaveBeenCalledWith('AlbumUpdate', expect.anything());
  });

  it("does not add a private duplicate to an album link's album", async () => {
    mocks.access.assetPrivate.getDeniedIds.mockResolvedValue(new Set([assetEntity.id]));

    await sut.uploadAsset(linkAuth('album-1'), createDto, newFile());

    expect(mocks.album.getById).not.toHaveBeenCalled();
    expect(mocks.album.addAssetIds).not.toHaveBeenCalled();
    expect(mocks.event.emit).not.toHaveBeenCalledWith('AlbumUpdate', expect.anything());
  });
});
