import { isAbsolute } from 'node:path';
import { Readable } from 'node:stream';
import { StorageCore } from 'src/cores/storage.core.js';
import { AssetType, ImageFormat, JobName, JobStatus } from 'src/enum.js';
import { getRelativePersonThumbnailPath } from 'src/gallery/utils/storage-keys.js';
import { MediaService } from 'src/services/media.service.js';
import { StorageMigrationService } from 'src/services/storage-migration.service.js';
import { StorageService } from 'src/services/storage.service.js';
import type { Bitmap } from 'src/types.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { personThumbnailStub } from 'test/fixtures/person.stub.js';
import { getForGenerateThumbnail } from 'test/mappers.js';
import { newUuid } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

describe('Gallery edit completion through video thumbnail delegation', () => {
  it('carries the initiating user to the final trim job', async () => {
    const { sut, mocks } = newTestService(MediaService);
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    const initiatorId = newUuid();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    await expect(sut.handleAssetEditThumbnailGeneration({ id: asset.id, initiatorId })).resolves.toBe(
      JobStatus.Success,
    );
    expect(mocks.job.queue).toHaveBeenCalledExactlyOnceWith({
      name: JobName.AssetVideoTrimGenerate,
      data: { id: asset.id, initiatorId },
    });
  });
});

describe('MediaService.handleAssetEditThumbnailGeneration for a video', () => {
  let sut: MediaService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(MediaService));
  });

  it('hands the video to the trim job and generates nothing itself', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));

    await expect(sut.handleAssetEditThumbnailGeneration({ id: asset.id })).resolves.toBe(JobStatus.Success);

    expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.AssetVideoTrimGenerate, data: { id: asset.id } });
    expect(mocks.videoTrim.trim).not.toHaveBeenCalled();
    expect(mocks.asset.deleteFiles).not.toHaveBeenCalled();
    expect(mocks.asset.upsertFiles).not.toHaveBeenCalled();
  });
});

// A person thumbnail regenerated right after a switch to S3 renders to the local path P, uploads it, unlinks P and
// queues a FileDelete for the person's earlier path, which is P itself. The key it was stored under maps back to P
// for a migration to disk, so a FileDelete still waiting then deletes the file the migration just wrote.
describe('Person thumbnail regenerated after a switch to S3, then migrated back to disk', () => {
  const ownerId = newUuid();
  const personGroupId = newUuid();
  const mediaLocation = '/usr/src/app/upload';

  let disk: Map<string, Buffer>;
  let bucket: Map<string, Buffer>;

  // an in-memory disk or bucket, with just the backend methods these handlers call
  const fakeBackend = (files: Map<string, Buffer>) => ({
    exists: (key: string) => Promise.resolve(files.has(key)),
    stat: (key: string) => Promise.resolve({ size: files.get(key)!.length }),
    get: (key: string) => Promise.resolve({ stream: Readable.from([files.get(key)!]) }),
    put: async (key: string, stream: Readable) => {
      files.set(key, Buffer.concat(await stream.toArray()));
    },
    delete: (key: string) => {
      files.delete(key);
      return Promise.resolve();
    },
  });

  beforeEach(() => {
    disk = new Map();
    bucket = new Map();
    const fakeDisk = fakeBackend(disk);
    const fakeS3 = fakeBackend(bucket);
    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue(mediaLocation);
    vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue(fakeDisk as never);
    vi.spyOn(StorageService, 'getS3Backend').mockReturnValue(fakeS3 as never);
    // the server was switched to S3: new files go to the bucket
    vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue(fakeS3 as never);
    vi.spyOn(StorageService, 'backendFor').mockImplementation((key) => (isAbsolute(key) ? fakeDisk : fakeS3) as never);
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  const localPath = () => StorageCore.getPersonThumbnailPath({ ownerId, personGroupId }, ImageFormat.Webp);
  const key = () => getRelativePersonThumbnailPath({ ownerId, personGroupId }, ImageFormat.Webp);

  // runs the real handler against the fakes and returns the files its FileDelete jobs name
  const regenerate = async (row: { thumbnailPath: string }) => {
    const { sut, mocks } = newTestService(MediaService);
    mocks.person.getDataForThumbnailGenerationJob.mockImplementation(() =>
      Promise.resolve({ ...personThumbnailStub.newThumbnailMiddle, ownerId, thumbnailPath: row.thumbnailPath }),
    );
    mocks.media.decodeImage.mockResolvedValue({
      width: 1000,
      height: 1000,
      isTransparent: false,
      [Symbol.dispose]: () => {},
    } as Bitmap);
    mocks.media.generateThumbnail.mockImplementation((_bitmap, _options, output) => {
      disk.set(output as string, Buffer.from('new thumbnail'));
      return Promise.resolve();
    });
    mocks.storage.createPlainReadStream.mockImplementation((path) => Readable.from([disk.get(path)!]) as never);
    mocks.storage.unlink.mockImplementation((path) => {
      disk.delete(path);
      return Promise.resolve();
    });
    mocks.person.update.mockImplementation((person) => {
      row.thumbnailPath = person.thumbnailPath as string;
      return Promise.resolve({} as never);
    });
    vi.spyOn(sut['backendMedia'], 'ensureLocalFile').mockResolvedValue({
      localPath: '/original/path.jpg',
      cleanup: async () => {},
      [Symbol.asyncDispose]: async () => {},
    });

    await expect(sut.handleGeneratePersonThumbnail({ ownerId, personGroupId })).resolves.toBe(JobStatus.Success);

    return mocks.job.queue.mock.calls
      .map(([item]) => item)
      .filter((item) => item.name === JobName.FileDelete)
      .flatMap((item) => (item.data as { files: string[] }).files);
  };

  it('should not queue a FileDelete for the path it has just rendered and uploaded from', async () => {
    // the thumbnail made before the switch, on disk, named by the row
    disk.set(localPath(), Buffer.from('old thumbnail'));
    const row = { thumbnailPath: localPath() };

    const deleted = await regenerate(row);

    expect(row.thumbnailPath).toBe(key());
    expect(bucket.get(key())?.toString()).toBe('new thumbnail');
    // the job has already deleted the local file itself, and a migration to disk names the same path again
    expect(disk.has(localPath())).toBe(false);
    expect(deleted).not.toContain(StorageCore.getPersonThumbnailPath({ ownerId, personGroupId }, ImageFormat.Webp));
  });

  it('should leave the file a migration to disk wrote for the person after a waiting FileDelete runs', async () => {
    disk.set(localPath(), Buffer.from('old thumbnail'));
    const row = { thumbnailPath: localPath() };
    const deleted = await regenerate(row);
    expect(row.thumbnailPath).toBe(key());

    // the server is switched back to disk, and a whole migration runs while the FileDelete still waits
    const migration = newTestService(StorageMigrationService);
    migration.mocks.storageMigration.updatePersonThumbnailPath.mockImplementation((_id, oldPath, newPath) => {
      if (row.thumbnailPath !== oldPath) {
        return Promise.resolve(false);
      }
      row.thumbnailPath = newPath;
      return Promise.resolve(true);
    });
    migration.mocks.storageMigration.createLogEntry.mockResolvedValue({} as never);
    await expect(
      migration.sut.handleMigration({
        entityType: 'person',
        entityId: personGroupId,
        fileType: null,
        sourcePath: row.thumbnailPath,
        batchId: 'batch-1',
        direction: 'toDisk',
        deleteSource: false,
      }),
    ).resolves.toBe(JobStatus.Success);
    expect(row.thumbnailPath).toBe(localPath());
    expect(disk.has(row.thumbnailPath)).toBe(true);

    // then the waiting FileDelete is picked up
    const storage = newTestService(StorageService);
    await storage.sut.handleDeleteFiles({ files: deleted });

    // the person row names a file that must still exist
    expect(disk.has(row.thumbnailPath)).toBe(true);
  });
});
