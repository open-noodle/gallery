import { Readable } from 'node:stream';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { AssetEditAction } from 'src/dtos/editing.dto.js';
import { AssetFileType, AssetType, JobName } from 'src/enum.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { MediaService } from 'src/services/media.service.js';
import { StorageService } from 'src/services/storage.service.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { getForGenerateThumbnail } from 'test/mappers.js';
import { newUuid } from 'test/small.factory.js';
import { newTestService } from 'test/utils.js';

type Row = { id: string; type: AssetFileType; path: string; isEdited: boolean };
type Job = 'handleAssetEditThumbnailGeneration' | 'handleGenerateThumbnails';

const editJob = 'handleAssetEditThumbnailGeneration';
const thumbnailJob = 'handleGenerateThumbnails';

/** A photo whose jobs run on an in-memory disk or bucket. FileDelete jobs wait until `runFileDeletes`. */
const newPhoto = (server: 'disk' | 's3') => {
  const { sut, mocks } = newTestService(MediaService);
  const asset = AssetFactory.from().exif({ exifImageWidth: 1000, exifImageHeight: 1000 }).build();
  const disk = new Map<string, string>();
  const bucket = new Map<string, string>();
  const stored = server === 's3' ? bucket : disk;
  const fileDeletes: string[][] = [];
  let rows: Row[] = [];
  let angle = 0;

  const s3Delete = vi.fn((key: string) => Promise.resolve(void bucket.delete(key)));
  storageBackends.writeBackendType = server;
  storageBackends.diskBackend = new DiskStorageBackend('/data', mocks.storage as never);
  storageBackends.s3Backend = {
    put: async (key: string, source: Readable) => {
      bucket.set(key, Buffer.concat(await source.toArray()).toString());
    },
    delete: s3Delete,
  } as never;
  mocks.storage.createPlainReadStream.mockImplementation(
    (path) => Readable.from([Buffer.from(disk.get(path)!)]) as never,
  );
  mocks.storage.unlink.mockImplementation((path) => Promise.resolve(void disk.delete(path)));

  mocks.assetJob.getForGenerateThumbnailJob.mockImplementation(() => {
    const edits = angle ? [{ action: AssetEditAction.Rotate, parameters: { angle } }] : [];
    return Promise.resolve({ ...getForGenerateThumbnail(asset), edits, files: rows } as never);
  });
  mocks.media.decodeImage.mockImplementation(() =>
    Promise.resolve({ width: 1000, height: 1000, isTransparent: false, [Symbol.dispose]: () => {} } as never),
  );
  mocks.media.generateThumbhash.mockResolvedValue(Buffer.from('thumbhash'));
  mocks.media.generateThumbnail.mockImplementation((_bitmap, { edits }, path) => {
    const [edit] = edits as { parameters: { angle: number } }[];
    disk.set(path as string, edit ? `rotated by ${edit.parameters.angle}` : 'original');
    return Promise.resolve();
  });
  mocks.person.getFaces.mockResolvedValue([]);
  mocks.ocr.getByAssetId.mockResolvedValue([]);

  mocks.assetFile.get.mockImplementation((id) => {
    const row = rows.find((row) => row.id === id);
    return Promise.resolve(row && ({ ...row, assetId: asset.id } as never));
  });
  mocks.asset.getById.mockImplementation(() => Promise.resolve({ ...asset, isEdited: angle > 0 } as never));
  mocks.asset.upsertFiles.mockImplementation((files) => {
    for (const file of files as Omit<Row, 'id'>[]) {
      const old = rows.find(({ type, isEdited }) => type === file.type && isEdited === file.isEdited);
      rows = [...rows.filter((row) => row !== old), { ...file, id: old?.id ?? newUuid() }];
    }
    return Promise.resolve();
  });
  mocks.asset.deleteFiles.mockImplementation((files) => {
    rows = rows.filter(({ id }) => files.every((file) => file.id !== id));
    return Promise.resolve();
  });
  mocks.job.queue.mockImplementation((item) => {
    if (item.name === JobName.FileDelete) {
      fileDeletes.push(item.data.files as string[]);
    }
    return Promise.resolve();
  });

  return {
    mocks,
    deleteStored: server === 's3' ? s3Delete : mocks.storage.unlink,
    /** saves the photo's rotation (0: no edit), then runs the job */
    run: (job: Job, newAngle: number) => {
      angle = newAngle;
      return sut[job]({ id: asset.id });
    },
    runFileDeletes: async () => {
      const storage = newTestService(StorageService, { storage: mocks.storage as never });
      for (const files of fileDeletes.splice(0)) {
        await storage.sut.handleDeleteFiles({ files });
      }
    },
    /** what is stored at the paths in the photo's rows */
    pictures: ({ isEdited }: { isEdited: boolean }) =>
      Object.fromEntries(
        rows.filter((row) => row.isEdited === isEdited).map(({ type, path }) => [type, stored.get(path) ?? 'missing']),
      ),
    countStored: () => stored.size,
  };
};

// Every edit of a photo writes its pictures to the same paths. Removing an edit used to leave its files to a FileDelete
// job. When that job was still waiting after the next edit, it deleted the next edit's pictures, and their rows stayed.
describe.each(['disk', 's3'] as const)('pictures of a photo whose edit is removed (%s)', (server) => {
  const rotatedBy180 = { fullsize: 'rotated by 180', preview: 'rotated by 180', thumbnail: 'rotated by 180' };

  beforeEach(() => {
    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue('/data');
  });

  afterEach(() => {
    storageBackends.writeBackendType = 'disk';
    storageBackends.diskBackend = undefined as never;
    storageBackends.s3Backend = undefined;
    vi.restoreAllMocks();
  });

  describe.each([editJob, thumbnailJob] as const)('by %s', (job) => {
    it('should keep those of the next edit when queued deletions run late', async () => {
      const photo = newPhoto(server);
      await photo.run(editJob, 90);
      await photo.run(job, 0);
      await photo.run(editJob, 180);

      await photo.runFileDeletes();

      expect(photo.pictures({ isEdited: true })).toEqual(rotatedBy180);
    });

    it('should delete those of the edit, and no others', async () => {
      const photo = newPhoto(server);
      await photo.run(thumbnailJob, 0);
      await photo.run(editJob, 90);
      expect(photo.countStored()).toBe(5);

      await photo.run(job, 0);
      await photo.runFileDeletes();

      expect(photo.pictures({ isEdited: true })).toEqual({});
      expect(photo.pictures({ isEdited: false })).toEqual({ preview: 'original', thumbnail: 'original' });
      expect(photo.countStored()).toBe(2);
    });
  });

  // the editor queue runs two jobs at once
  it('should keep those of an edit that is saved and made while the job still runs', async () => {
    const photo = newPhoto(server);
    await photo.run(editJob, 90);
    photo.mocks.person.getFaces.mockImplementationOnce(async () => {
      await photo.run(editJob, 180);
      return [];
    });

    await photo.run(editJob, 0);
    await photo.runFileDeletes();

    expect(photo.pictures({ isEdited: true })).toEqual(rotatedBy180);
  });

  it('should keep those of an edit made while a thumbnail job that read the rows before still runs', async () => {
    const photo = newPhoto(server);
    await photo.run(editJob, 90);
    photo.mocks.media.decodeImage.mockImplementationOnce(async (...args) => {
      await photo.run(editJob, 0);
      await photo.run(editJob, 180);
      return await photo.mocks.media.decodeImage(...args);
    });

    await photo.run(thumbnailJob, 0);
    await photo.runFileDeletes();

    expect(photo.pictures({ isEdited: true })).toEqual(rotatedBy180);
  });

  it('should keep them while the database cannot delete their rows', async () => {
    const photo = newPhoto(server);
    await photo.run(editJob, 90);
    photo.mocks.asset.deleteFiles.mockRejectedValueOnce(new Error('Connection terminated'));

    await expect(photo.run(editJob, 0)).rejects.toThrow('Connection terminated');
    await photo.runFileDeletes();

    expect(photo.pictures({ isEdited: true })).toEqual({
      fullsize: 'rotated by 90',
      preview: 'rotated by 90',
      thumbnail: 'rotated by 90',
    });
  });

  it('should not fail the job when the files cannot be deleted', async () => {
    const photo = newPhoto(server);
    await photo.run(editJob, 90);
    photo.deleteStored.mockRejectedValue(new Error('Access denied'));

    await photo.run(editJob, 0);

    expect(photo.pictures({ isEdited: true })).toEqual({});
    expect(photo.mocks.logger.warn).toHaveBeenCalledWith(expect.stringContaining('Access denied'));
  });
});

it('should leave the pictures of a trimmed video to its own jobs', async () => {
  const { sut, mocks } = newTestService(MediaService);
  const video = AssetFactory.create({ type: AssetType.Video });
  const path = `/data/thumbs/${video.id}_preview_edited.jpeg`;
  const file = { id: newUuid(), type: AssetFileType.Preview, isEdited: true, path };
  mocks.assetFile.get.mockResolvedValue({ ...file, assetId: video.id } as never);
  mocks.asset.getById.mockResolvedValue(video as never);
  const files = new Set([file]);

  await sut['deleteEditedFiles'](files);

  expect([...files]).toEqual([file]);
  expect(mocks.asset.deleteFiles).not.toHaveBeenCalled();
});
