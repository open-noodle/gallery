import type { Stats } from 'node:fs';
import { Readable } from 'node:stream';
import { text } from 'node:stream/consumers';
import type { Mock } from 'vitest';
import { isDiskPath } from 'src/backends/disk-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import {
  AssetFileType,
  AssetVisibility,
  JobName,
  JobStatus,
  NotificationLevel,
  NotificationType,
  SystemMetadataKey,
} from 'src/enum.js';
import { S3UploadRetryService } from 'src/gallery/services/s3-upload-retry.service.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { StorageService } from 'src/services/storage.service.js';
import { mockEnvData } from 'test/repositories/config.repository.mock.js';
import { ServiceMocks, expectResourceEvents, newTestService } from 'test/utils.js';

type Row = {
  ownerId: string;
  createdAt: string;
  deletedAt: Date | null;
  libraryId: string | null;
  livePhotoVideoId: string | null;
  visibility: AssetVisibility;
  originalPath: string;
  files: { id: string; type: AssetFileType; path: string }[];
};

const readError = Object.assign(new Error('EIO: i/o error, read'), { code: 'EIO' });

const newUnreadableStream = () => {
  const stream: Readable = new Readable({ read: () => void stream.destroy(readError) });
  return stream;
};

/** Runs the job with the real code that moves a file, over rows, a disk and a bucket held in memory. */
describe(S3UploadRetryService.name, () => {
  let sut: S3UploadRetryService;
  let mocks: ServiceMocks;
  const previousType = storageBackends.writeBackendType;

  const now = new Date('2026-12-31T00:00:00.000Z');
  const since = '2026-11-01T10:00:00.000Z';

  let state: { since?: string; refused?: string[] } | null;
  let rows: Map<string, Row>;
  // what each file holds, by its path or key
  let disk: Map<string, string>;
  let bucket: Map<string, string>;
  // when a file on disk was last written, if not long ago
  let written: Map<string, Date>;
  let isRefused: (key: string) => boolean;
  let isUnreadable: (path: string) => boolean;
  let put: Mock<(key: string, source: Readable) => Promise<void>>;
  let copy: Mock<(from: string, to: string) => Promise<void>>;
  let createS3Backend: Mock;

  const rowPaths = ({ originalPath, files }: Row) => [originalPath, ...files.map(({ path }) => path)];
  const paths = (id: string) => rowPaths(rows.get(id)!);

  const newBackend = (files: Map<string, string>) => ({
    exists: (path: string) => Promise.resolve(files.has(path)),
    stat: (path: string) => Promise.resolve({ size: files.get(path)!.length }),
    get: (path: string) => Promise.resolve({ stream: Readable.from([Buffer.from(files.get(path)!)]) }),
    readAll: (path: string) => Promise.resolve(Buffer.from(files.get(path)!)),
    delete: (path: string) => Promise.resolve(void files.delete(path)),
  });

  /** An asset whose files are all on disk, as after an upload that S3 refused. */
  const addAsset = (id: string, fileTypes: AssetFileType[] = [], row: Partial<Row> = {}) => {
    const files = fileTypes.map((type) => ({ id: `${id}-${type}`, type, path: `/data/upload/user/${id}.${type}` }));
    rows.set(id, {
      ownerId: 'user',
      createdAt: '2026-12-01T00:00:00.000Z',
      deletedAt: null,
      libraryId: null,
      livePhotoVideoId: null,
      visibility: AssetVisibility.Timeline,
      originalPath: `/data/upload/user/${id}.jpg`,
      files,
      ...row,
    });
    for (const path of paths(id)) {
      disk.set(path, `content of ${path}`);
    }
  };

  /** Deletes the asset `photo` for good, with the files its rows name. */
  const deletePhoto = () => {
    for (const path of paths('photo')) {
      disk.delete(path);
      bucket.delete(path);
    }
    rows.delete('photo');
  };

  const addAssets = (count: number, fileTypes: AssetFileType[] = []) => {
    for (let i = 1; i <= count; i++) {
      addAsset(`photo-${i}`, fileTypes);
    }
  };

  /** Lets S3 refuse three uploads for a night, and returns the notice of that night. */
  const refuseThree = async () => {
    addAssets(3);
    isRefused = () => true;
    await sut.handleRetry();
    const [[{ title, description }]] = mocks.notification.create.mock.calls;
    mocks.notification.create.mockClear();
    mocks.websocket.clientSend.mockClear();
    return { id: 'old', title, description } as any;
  };

  const templateJobs = () =>
    mocks.job.queue.mock.calls
      .map(([item]) => item)
      .filter(({ name }) => name === JobName.StorageTemplateMigrationSingle);

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(now);
    ({ sut, mocks } = newTestService(S3UploadRetryService));

    storageBackends.writeBackendType = 's3';
    state = { since };
    rows = new Map();
    disk = new Map();
    bucket = new Map();
    written = new Map();
    isRefused = () => false;
    isUnreadable = () => false;
    put = vi.fn(async (key: string, source: Readable) => {
      if (isRefused(key)) {
        throw new Error('AccessDenied');
      }
      bucket.set(key, await text(source));
    });

    mocks.systemMetadata.get.mockImplementation((key) =>
      Promise.resolve((key === SystemMetadataKey.S3UploadState ? state : null) as any),
    );
    mocks.systemMetadata.set.mockImplementation((_key, value) => Promise.resolve(void (state = value as any)));

    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue('/data');
    vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue({
      ...newBackend(disk),
      get: (path: string) =>
        isUnreadable(path) ? Promise.resolve({ stream: newUnreadableStream() }) : newBackend(disk).get(path),
    } as any);
    copy = vi.fn((from, to) => Promise.resolve(void bucket.set(to, bucket.get(from)!)));
    createS3Backend = vi.fn(() => ({ ...newBackend(bucket), put, copy }));
    (sut as any).createS3Backend = createS3Backend;

    mocks.storage.stat.mockImplementation((path) => {
      const mtime = written.get(path) ?? new Date('2026-12-01T00:00:00.000Z');
      return disk.has(path)
        ? Promise.resolve({ size: disk.get(path)!.length, mtime, mtimeMs: mtime.getTime() } as Stats)
        : Promise.reject(Object.assign(new Error('no such file'), { code: 'ENOENT' }));
    });

    mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    // the rule of the query, which s3-uploads-on-disk.medium.spec.ts tests on a database
    mocks.storageMigration.getUploadsOnDisk.mockImplementation(({ since, before, ids, withDeleted }) =>
      Promise.resolve(
        rows
          .entries()
          .filter(([id, { createdAt }]) => new Date(createdAt) >= since || ids?.includes(id))
          .filter(([, { createdAt }]) => new Date(createdAt) < before)
          .filter(([, { deletedAt }]) => withDeleted || !deletedAt)
          .filter(
            ([, { libraryId, originalPath, files }]) =>
              (!libraryId && isDiskPath(originalPath)) ||
              files.some(({ type, path }) => isDiskPath(path) && (!libraryId || type !== AssetFileType.Sidecar)),
          )
          .map(([id]) => ({ id, photoId: [...rows].find(([, row]) => row.livePhotoVideoId === id)?.[0] ?? null }))
          .toArray(),
      ),
    );
    mocks.storageMigration.isPathInUse.mockImplementation((path) =>
      Promise.resolve(rows.values().some((row) => rowPaths(row).includes(path))),
    );
    mocks.asset.getById.mockImplementation((id) =>
      Promise.resolve((rows.has(id) ? { id, ...rows.get(id)! } : undefined) as any),
    );
    mocks.storageMigration.updateAssetOriginalPath.mockImplementation((id, from, to) => {
      const row = rows.get(id);
      if (row?.originalPath !== from) {
        return Promise.resolve(false);
      }
      row.originalPath = to;
      return Promise.resolve(true);
    });
    mocks.storageMigration.updateAssetFilePath.mockImplementation((id, from, to) => {
      const file = rows
        .values()
        .flatMap(({ files }) => files)
        .find((file) => file.id === id);
      if (file?.path !== from) {
        return Promise.resolve(false);
      }
      file.path = to;
      return Promise.resolve(true);
    });

    mocks.job.queue.mockResolvedValue();
    mocks.user.getAdminIds.mockResolvedValue(['admin']);
    mocks.notification.deleteAll.mockResolvedValue();
    mocks.notification.search.mockResolvedValue([]);
    mocks.notification.create.mockImplementation((notification) =>
      Promise.resolve({ id: 'new', createdAt: now, readAt: null, data: null, ...notification } as any),
    );
  });

  afterEach(() => {
    storageBackends.writeBackendType = previousType;
    vi.restoreAllMocks();
    vi.useRealTimers();
  });

  describe('onBootstrap', () => {
    it('should remember since when uploads go to S3', async () => {
      state = null;

      await sut.onBootstrap();

      expect(mocks.systemMetadata.set).toHaveBeenCalledExactlyOnceWith(SystemMetadataKey.S3UploadState, {
        since: now.toISOString(),
      });
    });

    it('should keep that date on later starts', async () => {
      await sut.onBootstrap();

      expect(mocks.systemMetadata.set).not.toHaveBeenCalled();
    });

    it('should remember which uploads S3 had refused when uploads go to disk again', async () => {
      storageBackends.writeBackendType = 'disk';
      addAsset('refused');
      addAsset('made-before-s3', [], { createdAt: '2026-10-31T00:00:00.000Z' });
      addAsset('in-the-bucket', [], { originalPath: 'upload/user/in-the-bucket.jpg' });

      await sut.onBootstrap();

      expect(mocks.systemMetadata.set).toHaveBeenCalledExactlyOnceWith(SystemMetadataKey.S3UploadState, {
        refused: ['refused'],
      });
    });

    it('should remember those in the trash too, and take them once they are restored', async () => {
      addAsset('in-the-trash', [], { deletedAt: new Date('2026-12-30T00:00:00.000Z') });
      storageBackends.writeBackendType = 'disk';
      await sut.onBootstrap();
      storageBackends.writeBackendType = 's3';
      await sut.onBootstrap();

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);
      expect(paths('in-the-trash')).toEqual(['/data/upload/user/in-the-trash.jpg']);

      rows.get('in-the-trash')!.deletedAt = null;
      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);
      expect(paths('in-the-trash')).toEqual(['upload/user/in-the-trash.jpg']);
    });

    it('should keep the ones of an earlier time with S3 that are still on disk', async () => {
      storageBackends.writeBackendType = 'disk';
      state = { since: '2026-12-15T00:00:00.000Z', refused: ['still-on-disk', 'moved', 'deleted'] };
      addAsset('still-on-disk');
      addAsset('moved', [], { originalPath: 'upload/user/moved.jpg' });

      await sut.onBootstrap();

      expect(state).toEqual({ refused: ['still-on-disk'] });
    });

    it('should save nothing on later starts with the disk, or on a server that never used S3', async () => {
      storageBackends.writeBackendType = 'disk';
      addAsset('made-on-disk');

      for (const before of [{ refused: ['refused'] }, null]) {
        state = before;
        await sut.onBootstrap();
      }

      expect(mocks.systemMetadata.set).not.toHaveBeenCalled();
    });
  });

  describe('handleRetry', () => {
    it.each([
      ['uploads go to disk', () => (storageBackends.writeBackendType = 'disk')],
      ['it is not known since when uploads go to S3', () => (state = null)],
    ])('should do nothing when %s', async (_, arrange) => {
      addAsset('photo');
      arrange();

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Skipped);

      expect(mocks.storageMigration.getUploadsOnDisk).not.toHaveBeenCalled();
      expect(paths('photo')).toEqual(['/data/upload/user/photo.jpg']);
    });

    // older assets were on disk before S3, and a large video can be on its way to the bucket for hours
    it('should take uploads made since then that are at least a day old', async () => {
      addAsset('before-s3', [], { createdAt: '2026-11-01T09:59:59.999Z' });
      addAsset('first', [], { createdAt: since });
      addAsset('last', [], { createdAt: '2026-12-29T23:59:59.999Z' });
      addAsset('of-today', [], { createdAt: '2026-12-30T00:00:00.000Z' });

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

      expect(bucket.keys().toArray()).toEqual(['upload/user/first.jpg', 'upload/user/last.jpg']);
      expect(mocks.notification.create).not.toHaveBeenCalled();
    });

    // the disk is the default, so a single start without the variable is enough for this
    it('should still take what S3 had refused before uploads went to disk for a while', async () => {
      addAsset('refused');
      storageBackends.writeBackendType = 'disk';
      await sut.onBootstrap();
      addAsset('made-on-disk', [], { createdAt: '2026-12-31T12:00:00.000Z' });

      vi.setSystemTime('2027-01-01T00:00:00.000Z');
      storageBackends.writeBackendType = 's3';
      await sut.onBootstrap();
      addAsset('refused-again', [], { createdAt: '2027-01-01T12:00:00.000Z' });

      vi.setSystemTime('2027-01-03T00:00:00.000Z');
      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

      expect(bucket.keys().toArray()).toEqual(['upload/user/refused.jpg', 'upload/user/refused-again.jpg']);
      expect(paths('made-on-disk')).toEqual(['/data/upload/user/made-on-disk.jpg']);
    });

    // the ones everything else uses would wait for a bucket that takes requests and never answers
    it('should use connections to S3 of its own, which end when nothing moves on them', async () => {
      const storage = { ...mockEnvData({}).storage, backend: 's3' as const };
      storage.s3 = { ...storage.s3, bucket: 'photos' };
      mocks.config.getEnv.mockReturnValue(mockEnvData({ storage }));
      addAssets(2);

      await sut.handleRetry();

      expect(createS3Backend).toHaveBeenCalledExactlyOnceWith({ ...storage.s3, socketTimeout: 300_000 });
      expect(bucket.size).toBe(2);
    });

    it('should move an upload with all its files to the bucket and delete the local copies', async () => {
      addAsset('photo', [AssetFileType.Sidecar, AssetFileType.Preview, AssetFileType.EncodedVideo]);

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

      expect(paths('photo')).toEqual([
        'upload/user/photo.jpg',
        'upload/user/photo.sidecar',
        'upload/user/photo.preview',
        'upload/user/photo.encoded_video',
      ]);
      expect(bucket.keys().toArray().sort()).toEqual(paths('photo').sort());
      expect(disk.size).toBe(0);
      expect(mocks.notification.create).not.toHaveBeenCalled();
    });

    // Otherwise a storage template job that has read the rows before finds only the sidecar on disk. It gives it a name
    // that is free for another photo, whose own sidecar then replaces it.
    it('should move a sidecar before its original', async () => {
      addAsset('photo', [AssetFileType.Preview, AssetFileType.Sidecar]);

      await sut.handleRetry();

      expect(put.mock.calls.map(([key]) => key)).toEqual([
        'upload/user/photo.sidecar',
        'upload/user/photo.jpg',
        'upload/user/photo.preview',
      ]);
    });

    it('should move an original whose sidecar cannot be read', async () => {
      addAsset('photo', [AssetFileType.Sidecar]);
      isUnreadable = (path) => path.endsWith('.sidecar');

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

      expect(paths('photo')).toEqual(['upload/user/photo.jpg', '/data/upload/user/photo.sidecar']);
    });

    it('should move only the files that are still on disk', async () => {
      addAsset('photo', [AssetFileType.Preview], { originalPath: 'upload/user/in-the-bucket.jpg' });

      await sut.handleRetry();

      expect(paths('photo')).toEqual(['upload/user/in-the-bucket.jpg', 'upload/user/photo.preview']);
      expect(bucket.keys().toArray()).toEqual(['upload/user/photo.preview']);
    });

    it("should leave a library's own files on disk, and move what Gallery made from them", async () => {
      addAsset('photo', [AssetFileType.Sidecar, AssetFileType.Preview], { libraryId: 'library' });
      // the video taken out of a library's motion photo is written to disk on purpose, see getMotionVideoPath
      addAsset('motion-video', [AssetFileType.EncodedVideo], {
        libraryId: 'library',
        visibility: AssetVisibility.Hidden,
      });

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

      expect(paths('photo')).toEqual([
        '/data/upload/user/photo.jpg',
        '/data/upload/user/photo.sidecar',
        'upload/user/photo.preview',
      ]);
      expect(paths('motion-video')).toEqual([
        '/data/upload/user/motion-video.jpg',
        'upload/user/motion-video.encoded_video',
      ]);
      expect(mocks.notification.create).not.toHaveBeenCalled();
    });

    it('should leave out an upload that was deleted meanwhile', async () => {
      addAsset('photo');
      mocks.asset.getById.mockImplementation((id) => {
        rows.delete(id);
        return Promise.resolve(undefined);
      });

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

      expect(put).not.toHaveBeenCalled();
      expect(mocks.notification.create).not.toHaveBeenCalled();
    });

    // nothing would ever find the copy: every other job goes by the rows
    it.each([
      ['original', 'upload/user/photo.jpg', 1],
      ['preview', 'upload/user/photo.preview', 2],
    ])('should leave nothing in the bucket of an upload that is deleted while its %s is sent', async (_, at, sent) => {
      addAsset('photo', [AssetFileType.Preview]);
      put.mockImplementation(async (key, source) => {
        bucket.set(key, await text(source));
        if (key === at) {
          deletePhoto();
        }
      });

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

      expect(put).toHaveBeenCalledTimes(sent);
      expect(bucket.keys().toArray()).toEqual([]);
    });

    it('should not leave a second copy of a photo in the bucket that is renamed while it is sent', async () => {
      const renamed = '/data/library/user/2026/photo.jpg';
      addAsset('photo');
      put.mockImplementation(async (key, source) => {
        bucket.set(key, await text(source));
        disk.set(renamed, disk.get('/data/upload/user/photo.jpg')!);
        disk.delete('/data/upload/user/photo.jpg');
        rows.get('photo')!.originalPath = renamed;
      });

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

      expect(bucket.size).toBe(0);
      expect(disk.keys().toArray()).toEqual([renamed]);
    });

    // lost with the server's disk, for example: the photo is in neither place, so the admin must keep hearing about it
    it('should not count a file that is gone from the disk as moved, nor say that it is there', async () => {
      addAsset('photo');
      disk.clear();

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

      expect(bucket.size).toBe(0);
      expect(templateJobs()).toEqual([]);
      expect(mocks.notification.create).toHaveBeenCalledExactlyOnceWith(
        expect.objectContaining({
          description:
            'The files of 1 photo or video could not be moved to S3 yet. The server tries again every night. The server log shows the reason.',
        }),
      );
    });

    it('should let the storage template name an upload once all its files are in the bucket', async () => {
      addAsset('photo', [AssetFileType.Sidecar]);
      let pathsThen: string[] = [];
      mocks.job.queue.mockImplementation(() => {
        pathsThen = paths('photo');
        return Promise.resolve();
      });

      await sut.handleRetry();

      expect(templateJobs()).toEqual([{ name: JobName.StorageTemplateMigrationSingle, data: { id: 'photo' } }]);
      expect(pathsThen).toEqual(['upload/user/photo.jpg', 'upload/user/photo.sidecar']);
    });

    // the template moves such a video with its photo, and never a library's files
    it('should not ask that for a video without its photo, nor for a library photo', async () => {
      addAsset('live-video', [], { visibility: AssetVisibility.Hidden });
      addAsset('library-photo', [AssetFileType.Preview], { libraryId: 'library' });

      await sut.handleRetry();

      expect(bucket.keys().toArray()).toEqual(['upload/user/live-video.jpg', 'upload/user/library-photo.preview']);
      expect(templateJobs()).toEqual([]);
    });

    // otherwise the template's job for the photo would rename the video on disk, while this one is sending it
    it('should move the video of a live photo right before the photo', async () => {
      addAsset('live-photo', [], { livePhotoVideoId: 'live-video' });
      addAsset('with-its-video-in-the-bucket', [], { livePhotoVideoId: 'not-on-disk' });
      addAsset('live-video', [], { visibility: AssetVisibility.Hidden });

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

      expect(put.mock.calls.map(([key]) => key)).toEqual([
        'upload/user/live-video.jpg',
        'upload/user/live-photo.jpg',
        'upload/user/with-its-video-in-the-bucket.jpg',
      ]);
      expect(templateJobs().map(({ data }: any) => data.id)).toEqual(['live-photo', 'with-its-video-in-the-bucket']);
    });

    it('should let the template name the video of a live photo whose photo S3 had taken', async () => {
      const name = 'library/user/2026/IMG_1';
      addAsset('live-photo', [], { originalPath: `${name}.heic`, livePhotoVideoId: 'live-video' });
      addAsset('live-video', [], { originalPath: `/data/${name}.mov`, visibility: AssetVisibility.Hidden });

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

      expect(paths('live-video')).toEqual([`${name}.mov`]);
      expect(templateJobs()).toEqual([{ name: JobName.StorageTemplateMigrationSingle, data: { id: 'live-photo' } }]);
    });

    // its name must stay taken, and can be another photo's in the bucket by now
    describe('when the storage template has named an upload', () => {
      const name = 'library/user/2026/IMG_1.jpg';
      const named = `/data/${name}`;
      const ownKey = 'upload/user/ph/ot/photo.jpg';
      const sidecar = { id: 'photo-sidecar', type: AssetFileType.Sidecar, path: `${named}.xmp` };
      const sidecarKey = 'upload/user/ph/ot/photo.xmp';

      beforeEach(() => {
        addAsset('photo', [], { originalPath: named, files: [{ ...sidecar }] });
        disk.set(named, 'of the photo');
      });

      it('should keep that name in the bucket, and its sidecar too', async () => {
        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(paths('photo')).toEqual([name, `${name}.xmp`]);
        expect(Object.fromEntries(bucket)).toEqual({
          [name]: 'of the photo',
          [`${name}.xmp`]: `content of ${named}.xmp`,
        });
        expect(disk.size).toBe(0);
        expect(copy.mock.calls).toEqual([
          [sidecarKey, `${name}.xmp`],
          [ownKey, name],
        ]);
        expect(mocks.storageMigration.createLogEntry).toHaveBeenLastCalledWith(
          expect.objectContaining({ oldPath: named, newPath: name }),
        );
        expect(templateJobs()).toEqual([{ name: JobName.StorageTemplateMigrationSingle, data: { id: 'photo' } }]);
      });

      // a storage template job that finds it there looks for another name, because this one is taken by then
      it('should never say that it is where it was sent first', async () => {
        await sut.handleRetry();

        expect(mocks.storageMigration.updateAssetFilePath.mock.calls).toEqual([
          ['photo-sidecar', `${named}.xmp`, `${name}.xmp`],
        ]);
        expect(mocks.storageMigration.updateAssetOriginalPath.mock.calls).toEqual([['photo', named, name]]);
      });

      it('should replace a file with that name in the bucket that no photo uses', async () => {
        bucket.set(name, 'left behind');

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(paths('photo')).toEqual([name, `${name}.xmp`]);
        expect(bucket.get(name)).toBe('of the photo');
      });

      // given out while uploads went to disk and S3 could not be asked; both files having the same size is enough
      it('should not take the file of another photo with that name for its own', async () => {
        addAsset('other', [], { originalPath: name });
        bucket.set(name, 'of the other');

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(paths('photo')).toEqual([ownKey, sidecarKey]);
        expect(bucket.get(ownKey)).toBe('of the photo');
        expect(bucket.get(name)).toBe('of the other');
        expect(templateJobs()).toEqual([{ name: JobName.StorageTemplateMigrationSingle, data: { id: 'photo' } }]);
      });

      it('should leave it on disk for the next night when S3 does not copy it to that name', async () => {
        copy.mockRejectedValueOnce(new Error('AccessDenied'));

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

        expect(paths('photo')).toEqual([named, `${named}.xmp`]);
        expect(disk.keys().toArray().sort()).toEqual(paths('photo'));
        expect(templateJobs()).toEqual([]);

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(paths('photo')).toEqual([name, `${name}.xmp`]);
        expect(bucket.keys().toArray().sort()).toEqual(paths('photo'));
        expect(disk.size).toBe(0);
        // the sidecar was there from the night before
        expect(put).toHaveBeenCalledTimes(2);
      });

      it('should be done although the copy it was sent as cannot be deleted', async () => {
        const deleteObject = vi.fn().mockRejectedValue(new Error('AccessDenied'));
        createS3Backend.mockReturnValue({ ...newBackend(bucket), put, copy, delete: deleteObject });

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(deleteObject.mock.calls).toEqual([[sidecarKey], [ownKey]]);
        expect(paths('photo')).toEqual([name, `${name}.xmp`]);
        expect(disk.size).toBe(0);
      });

      it.each([
        ['its sidecar', `${name}.xmp`, undefined],
        ['its original', name, undefined],
        ['its original, sent in an earlier night', name, ownKey],
      ])(
        'should leave nothing in the bucket of a photo that is deleted while this gets its name: %s',
        async (_, last, earlier) => {
          if (earlier) {
            bucket.set(earlier, disk.get(named)!);
          }
          copy.mockImplementation((from, to) => {
            bucket.set(to, bucket.get(from)!);
            if (to === last) {
              deletePhoto();
            }
            return Promise.resolve();
          });

          await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

          expect(bucket.size).toBe(0);
          expect(disk.size).toBe(0);
        },
      );

      // the template renames the original first
      it('should move a sidecar that is renamed meanwhile the night after', async () => {
        const row = rows.get('photo')!;
        const before = { id: 'photo', ...row, files: [{ ...sidecar, path: '/data/upload/user/photo.jpg.xmp' }] };
        mocks.asset.getById.mockResolvedValueOnce(before as any);

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

        expect(paths('photo')).toEqual([name, `${named}.xmp`]);
        expect(disk.keys().toArray()).toEqual([`${named}.xmp`]);

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(paths('photo')).toEqual([name, sidecarKey]);
        expect(disk.size).toBe(0);
      });

      // The template renames a sidecar with its original, whether or not another one has the new name. And it gives the
      // name of an original away again when the server stops after the file was renamed and before that is saved.
      it.each([
        ['a sidecar', { originalPath: 'upload/user/other.jpg', files: [{ ...sidecar, id: 'other-sidecar' }] }],
        ['an original', { originalPath: named }],
      ])('should not delete %s on disk that another photo uses as well', async (_, other) => {
        addAsset('other', [], other);
        disk.delete('upload/user/other.jpg');
        disk.set(named, 'of both');
        // the other photo is not moved in this night
        rows.get('other')!.deletedAt = now;

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(paths('photo')).toEqual([name, `${name}.xmp`]);
        expect(disk.keys().toArray()).toEqual(paths('other').filter((path) => isDiskPath(path)));
      });

      it.each([
        [
          'renamed',
          () => {
            rows.get('photo')!.originalPath = '/data/library/user/2025/IMG_1.jpg';
            disk.set('/data/library/user/2025/IMG_1.jpg', disk.get(named)!);
            disk.delete(named);
          },
        ],
        ['deleted', deletePhoto],
      ])(
        'should not replace another photo that gets the name when this one is %s while it is sent',
        async (_, free) => {
          put.mockImplementation(async (key, source) => {
            const content = await text(source);
            if (content === 'of the photo') {
              free();
              addAsset('other', [], { originalPath: name });
              bucket.set(name, 'of the other');
            }
            bucket.set(key, content);
          });

          await sut.handleRetry();

          expect(bucket.get(name)).toBe('of the other');
          expect(bucket.values().toArray()).not.toContain('of the photo');
          const original = rows.get('photo')?.originalPath;
          expect(original && disk.get(original)).toBe(original && 'of the photo');
        },
      );
    });

    it('should let the storage template name an upload although one of its thumbnails cannot be moved', async () => {
      addAsset('photo', [AssetFileType.Preview]);
      isUnreadable = (path) => path.endsWith('.preview');

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

      expect(paths('photo')).toEqual(['upload/user/photo.jpg', '/data/upload/user/photo.preview']);
      expect(templateJobs()).toHaveLength(1);

      // and not again every night
      await sut.handleRetry();

      expect(templateJobs()).toHaveLength(1);
    });

    it('should not replace a file in the bucket that another photo uses', async () => {
      addAsset('photo', [AssetFileType.Sidecar]);
      addAsset('other', [], { originalPath: 'upload/user/photo.sidecar' });
      bucket.set('upload/user/photo.sidecar', 'of another photo');

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

      expect(paths('photo')).toEqual(['upload/user/photo.jpg', '/data/upload/user/photo.sidecar']);
      expect(bucket.get('upload/user/photo.sidecar')).toBe('of another photo');
    });

    // whoever holds the lock asks S3 meanwhile, and S3 may never answer
    it.each([
      ['the storage template is busy', [], () => mocks.database.withLock],
      ['an upload holds its lock', [], () => mocks.lock.lock],
      ['another job holds the lock of its sidecar', [AssetFileType.Sidecar], () => mocks.lock.lock],
    ])('should leave a photo for the next night when %s for five minutes', async (_, fileTypes, getLock) => {
      vi.useFakeTimers({ now, toFake: ['Date', 'setTimeout', 'clearTimeout'] });
      addAsset('photo', fileTypes);
      const before = paths('photo');
      const lock = getLock() as Mock;
      lock.mockReturnValueOnce(new Promise(() => {}));

      const night = sut.handleRetry();
      await vi.waitFor(() => expect(lock).toHaveBeenCalled());
      await vi.advanceTimersByTimeAsync(5 * 60 * 1000);

      await expect(night).resolves.toBe(JobStatus.Failed);
      expect(paths('photo')).toEqual(before);
      expect(disk.keys().toArray()).toEqual(before);
      expect(mocks.notification.create).toHaveBeenCalledTimes(1);

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);
      expect(paths('photo').filter((path) => isDiskPath(path))).toEqual([]);
      expect(disk.size).toBe(0);
      expect(put).toHaveBeenCalledTimes(before.length);
    });

    // from a night that broke off before the new path was saved
    it.each([
      ['the same length', 'rating 4', 'rating 5'],
      ['another length', 'rating 4', 'rating 5, and a description'],
    ])('should replace an older copy of an edited sidecar in the bucket, of %s', async (_, copied, edited) => {
      addAsset('photo', [AssetFileType.Sidecar]);
      bucket.set('upload/user/photo.sidecar', copied);
      disk.set('/data/upload/user/photo.sidecar', edited);

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

      expect(paths('photo')).toEqual(['upload/user/photo.jpg', 'upload/user/photo.sidecar']);
      expect(bucket.get('upload/user/photo.sidecar')).toBe(edited);
      expect(disk.size).toBe(0);
    });

    describe('when S3 refuses files', () => {
      it('should keep the upload on disk for the next night and tell the admin', async () => {
        addAsset('photo', [AssetFileType.Preview]);
        isRefused = () => true;

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

        expect(put).toHaveBeenCalledTimes(1);
        expect(paths('photo')).toEqual(['/data/upload/user/photo.jpg', '/data/upload/user/photo.preview']);
        expect(disk.keys().toArray()).toEqual(paths('photo'));
        expect(templateJobs()).toEqual([]);
        expect(mocks.notification.create).toHaveBeenCalledExactlyOnceWith({
          userId: 'admin',
          type: NotificationType.SystemMessage,
          level: NotificationLevel.Warning,
          title: 'Photos and videos not in S3 yet',
          description: expect.stringMatching(/^The files of 1 photo or video could not be moved/),
        });
        expect(mocks.websocket.clientSend).toHaveBeenCalledExactlyOnceWith(
          'on_notification',
          'admin',
          expect.objectContaining({ id: 'new', title: 'Photos and videos not in S3 yet' }),
        );
      });

      // it takes small files during some outages, and no larger ones
      it('should finish an upload of which it took only the sidecar', async () => {
        addAsset('photo', [AssetFileType.Sidecar]);
        isRefused = (key) => key.endsWith('.jpg');

        await sut.handleRetry();

        expect(paths('photo')).toEqual(['/data/upload/user/photo.jpg', 'upload/user/photo.sidecar']);
        expect(templateJobs()).toEqual([]);

        isRefused = () => false;
        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(paths('photo')).toEqual(['upload/user/photo.jpg', 'upload/user/photo.sidecar']);
        expect(templateJobs()).toHaveLength(1);
      });

      it('should stop after five uploads in a row, and count the ones it did not try', async () => {
        addAssets(20);
        isRefused = () => true;

        await sut.handleRetry();

        expect(put).toHaveBeenCalledTimes(5);
        expect(mocks.notification.create).toHaveBeenCalledExactlyOnceWith(
          expect.objectContaining({
            description: expect.stringMatching(/^The files of 20 photos and videos could not be moved/),
          }),
        );
      });

      it('should go on as long as it takes one in between', async () => {
        addAssets(20);
        isRefused = (key) => !/-(5|10|15|20)\.jpg$/.test(key);

        await sut.handleRetry();

        expect(put).toHaveBeenCalledTimes(20);
        expect(bucket.size).toBe(4);
        expect(mocks.notification.create).toHaveBeenCalledExactlyOnceWith(
          expect.objectContaining({
            description: expect.stringMatching(/^The files of 16 photos and videos could not be moved/),
          }),
        );
      });

      it('should not go on because of files that it cannot move for another reason', async () => {
        addAssets(20);
        for (const path of disk.keys().filter((path) => /[13579]\.jpg$/.test(path))) {
          disk.delete(path);
        }
        isRefused = () => true;

        await sut.handleRetry();

        expect(put).toHaveBeenCalledTimes(5);
      });
    });

    // Gallery writes thumbnails and converted videos in place, at the path of the old one
    describe('when a file is being made again', () => {
      const video = '/data/upload/user/video.encoded_video';

      it('should leave one that changed in the last hour for the next night, and move the others', async () => {
        addAsset('video', [AssetFileType.Preview, AssetFileType.EncodedVideo]);
        written.set(video, new Date('2026-12-30T23:00:00.000Z'));

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

        expect(paths('video')).toEqual(['upload/user/video.jpg', 'upload/user/video.preview', video]);
        expect(disk.keys().toArray()).toEqual([video]);
        expect(bucket.keys().toArray()).toEqual(['upload/user/video.jpg', 'upload/user/video.preview']);
        expect(templateJobs()).toHaveLength(1);
      });

      it('should move one that changed before that', async () => {
        addAsset('video', [AssetFileType.EncodedVideo]);
        written.set(video, new Date('2026-12-30T22:59:59.999Z'));

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(paths('video')).toEqual(['upload/user/video.jpg', 'upload/user/video.encoded_video']);
        expect(disk.size).toBe(0);
      });

      // a client sends that date with the file, and a camera with a wrong clock can put it in the future
      it('should not go by the date of an original or its sidecar', async () => {
        addAsset('photo', [AssetFileType.Sidecar]);
        for (const path of paths('photo')) {
          written.set(path, new Date('2036-01-01T00:00:00.000Z'));
        }

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(paths('photo')).toEqual(['upload/user/photo.jpg', 'upload/user/photo.sidecar']);
      });

      it.each([
        ['size', () => disk.set(video, 'half of it')],
        ['date', () => written.set(video, now)],
      ])('should keep one on disk whose %s changes while it is copied', async (_, change) => {
        addAsset('video', [AssetFileType.EncodedVideo]);
        put.mockImplementation(async (key, source) => {
          bucket.set(key, await text(source));
          if (key.endsWith('.encoded_video')) {
            change();
          }
        });

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

        expect(paths('video')).toEqual(['upload/user/video.jpg', video]);
        expect(disk.keys().toArray()).toEqual([video]);
        // the job that makes it may store it in the bucket itself, and then no later night looks at this asset
        expect(templateJobs()).toHaveLength(1);
      });

      // the bucket has the only copy then
      it('should still name the copy when the file is gone after it', async () => {
        addAsset('video', [AssetFileType.EncodedVideo]);
        put.mockImplementation(async (key, source) => {
          bucket.set(key, await text(source));
          disk.delete(`/data/${key}`);
        });

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(paths('video')).toEqual(['upload/user/video.jpg', 'upload/user/video.encoded_video']);
      });
    });

    // such a file fails every night, so it says nothing about S3 and must not end the run for the others
    it('should go on after any number of files whose place in the bucket is taken', async () => {
      addAssets(10);
      for (const id of rows.keys()) {
        bucket.set(`upload/user/${id}.jpg`, 'something else');
      }
      addAsset('last');

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

      expect(paths('last')).toEqual(['upload/user/last.jpg']);
      expect(paths('photo-1')).toEqual(['/data/upload/user/photo-1.jpg']);
      expect(templateJobs()).toEqual([{ name: JobName.StorageTemplateMigrationSingle, data: { id: 'last' } }]);
      expect(mocks.notification.create).toHaveBeenCalledExactlyOnceWith(
        expect.objectContaining({
          description: expect.stringMatching(/^The files of 10 photos and videos could not be moved/),
        }),
      );
    });

    // the same for a failing disk, or files with the wrong permissions
    it.each([
      ['read', () => (isUnreadable = (path) => path.includes('/photo-'))],
      [
        'asked about',
        () => {
          const stat = mocks.storage.stat.getMockImplementation()!;
          mocks.storage.stat.mockImplementation((path) =>
            path.includes('/photo-') ? Promise.reject(readError) : stat(path),
          );
        },
      ],
    ])('should go on after any number of local files that cannot be %s', async (_, arrange) => {
      addAssets(10, [AssetFileType.Preview]);
      addAsset('last', [AssetFileType.Preview]);
      arrange();

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

      expect(paths('last')).toEqual(['upload/user/last.jpg', 'upload/user/last.preview']);
      expect(bucket.size).toBe(2);
      expect(disk.size).toBe(20);
    });
  });

  describe('the notice to the admin', () => {
    const other = { id: 'other', title: 'Something else', description: 'Something else' } as any;

    it('should not be repeated while the number stays the same', async () => {
      mocks.notification.search.mockResolvedValue([other, await refuseThree()]);

      await sut.handleRetry();

      expect(mocks.notification.search).toHaveBeenLastCalledWith('admin', { type: NotificationType.SystemMessage });
      expect(mocks.notification.create).not.toHaveBeenCalled();
      expect(mocks.notification.deleteAll).not.toHaveBeenCalled();
      expect(mocks.websocket.clientSend).not.toHaveBeenCalled();
    });

    // the web app shows only unread ones, and nobody may upload anything that changes the number
    it('should come back a week after the admin has read it', async () => {
      const readAt = new Date('2026-12-31T08:00:00.000Z');
      mocks.notification.search.mockResolvedValue([other, { ...(await refuseThree()), readAt }]);

      vi.setSystemTime('2027-01-07T00:00:00.000Z');
      await sut.handleRetry();

      expect(mocks.notification.create).not.toHaveBeenCalled();

      vi.setSystemTime('2027-01-08T00:00:00.000Z');
      await sut.handleRetry();

      expect(mocks.notification.deleteAll).toHaveBeenCalledExactlyOnceWith(['old']);
      expect(mocks.notification.create).toHaveBeenCalledTimes(1);
      expect(mocks.websocket.clientSend).toHaveBeenCalledTimes(1);
    });

    it('should go to every admin, and go away for each of them', async () => {
      mocks.user.getAdminIds.mockResolvedValue(['admin-1', 'admin-2']);
      addAssets(1);
      isRefused = () => true;

      await sut.handleRetry();

      const notices = mocks.notification.create.mock.calls.map(([notice]) => notice);
      expect(notices.map(({ userId }) => userId)).toEqual(['admin-1', 'admin-2']);
      expect(mocks.websocket.clientSend.mock.calls.map(([, userId]) => userId)).toEqual(['admin-1', 'admin-2']);

      mocks.notification.search.mockImplementation((userId) =>
        Promise.resolve(
          notices
            .filter((notice) => notice.userId === userId)
            .map((notice) => ({ ...notice, id: `notice of ${userId}`, readAt: null }) as any),
        ),
      );
      isRefused = () => false;
      await sut.handleRetry();

      expect(mocks.notification.deleteAll.mock.calls).toEqual([[['notice of admin-1']], [['notice of admin-2']]]);
      expectResourceEvents(
        mocks,
        { userIds: ['admin-1'], deleted: ['/notifications/notice of admin-1'] },
        { userIds: ['admin-2'], deleted: ['/notifications/notice of admin-2'] },
      );
    });

    it('should be replaced when the number changes', async () => {
      mocks.notification.search.mockResolvedValue([other, await refuseThree()]);
      addAsset('one-more');

      await sut.handleRetry();

      expect(mocks.notification.deleteAll).toHaveBeenCalledExactlyOnceWith(['old']);
      expect(mocks.notification.create).toHaveBeenCalledExactlyOnceWith(
        expect.objectContaining({
          description: expect.stringMatching(/^The files of 4 photos and videos could not be moved/),
        }),
      );
    });

    it('should go away once nothing is left on disk', async () => {
      mocks.notification.search.mockResolvedValue([other, await refuseThree()]);
      isRefused = () => false;

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

      expect(mocks.notification.deleteAll).toHaveBeenCalledExactlyOnceWith(['old']);
      expect(mocks.notification.create).not.toHaveBeenCalled();
      // an open page drops it too
      expectResourceEvents(mocks, { userIds: ['admin'], deleted: ['/notifications/old'] });
    });

    // after a storage migration by hand, for example
    it('should go away when there is nothing to move any more', async () => {
      mocks.notification.search.mockResolvedValue([other, await refuseThree()]);
      rows.clear();

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

      expect(mocks.notification.deleteAll).toHaveBeenCalledExactlyOnceWith(['old']);
    });

    // it says that the server tries again every night, which is over then
    it('should go away when uploads go to disk again', async () => {
      mocks.notification.search.mockResolvedValue([other, await refuseThree()]);
      storageBackends.writeBackendType = 'disk';

      await sut.onBootstrap();

      expect(mocks.notification.deleteAll).toHaveBeenCalledExactlyOnceWith(['old']);
      expect(mocks.notification.create).not.toHaveBeenCalled();
    });

    it('should be left out when there is no admin', async () => {
      addAssets(1);
      isRefused = () => true;
      mocks.user.getAdminIds.mockResolvedValue([]);

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

      expect(mocks.notification.create).not.toHaveBeenCalled();
    });
  });
});
