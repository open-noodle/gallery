import type { Stats } from 'node:fs';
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
import { ServiceMocks, expectResourceEvents, newTestService } from 'test/utils.js';

type Row = {
  libraryId: string | null;
  visibility: AssetVisibility;
  originalPath: string;
  files: { id: string; type: AssetFileType; path: string }[];
};

/** Runs the job with the real code that moves a file, over rows, a disk and a bucket held in memory. */
describe(S3UploadRetryService.name, () => {
  let sut: S3UploadRetryService;
  let mocks: ServiceMocks;
  const previousType = storageBackends.writeBackendType;

  const now = new Date('2026-12-31T00:00:00.000Z');
  const since = '2026-11-01T10:00:00.000Z';

  let state: { since: string } | null;
  let rows: Map<string, Row>;
  // the size of each file, by its path or key
  let disk: Map<string, number>;
  let bucket: Map<string, number>;
  // when a file on disk was last written, if not long ago
  let written: Map<string, Date>;
  let isRefused: (key: string) => boolean;
  let put: Mock<(key: string, size: number) => Promise<void>>;

  const paths = (id: string) => [rows.get(id)!.originalPath, ...rows.get(id)!.files.map(({ path }) => path)];

  /** An asset whose files are all on disk, as after an upload that S3 refused. */
  const addAsset = (id: string, fileTypes: AssetFileType[] = [], row: Partial<Row> = {}) => {
    const files = fileTypes.map((type) => ({ id: `${id}-${type}`, type, path: `/data/upload/user/${id}.${type}` }));
    rows.set(id, {
      libraryId: null,
      visibility: AssetVisibility.Timeline,
      originalPath: `/data/upload/user/${id}.jpg`,
      files,
      ...row,
    });
    for (const path of paths(id)) {
      disk.set(path, path.length);
    }
  };

  const addAssets = (count: number) => {
    for (let i = 1; i <= count; i++) {
      addAsset(`photo-${i}`);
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
    put = vi.fn((key: string, size: number) =>
      isRefused(key) ? Promise.reject(new Error('AccessDenied')) : Promise.resolve(void bucket.set(key, size)),
    );

    mocks.systemMetadata.get.mockImplementation((key) =>
      Promise.resolve((key === SystemMetadataKey.S3UploadState ? state : null) as any),
    );
    mocks.systemMetadata.set.mockResolvedValue();
    mocks.systemMetadata.delete.mockResolvedValue();

    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue('/data');
    vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue({
      exists: (path: string) => Promise.resolve(disk.has(path)),
      stat: (path: string) => Promise.resolve({ size: disk.get(path) }),
      get: (path: string) => Promise.resolve({ stream: disk.get(path) }),
      delete: (path: string) => Promise.resolve(void disk.delete(path)),
    } as any);
    vi.spyOn(StorageService, 'getS3Backend').mockReturnValue({
      exists: (key: string) => Promise.resolve(bucket.has(key)),
      stat: (key: string) => Promise.resolve({ size: bucket.get(key) }),
      put,
    } as any);

    mocks.storage.stat.mockImplementation((path) => {
      const mtime = written.get(path) ?? new Date('2026-12-01T00:00:00.000Z');
      return disk.has(path)
        ? Promise.resolve({ size: disk.get(path), mtime, mtimeMs: mtime.getTime() } as Stats)
        : Promise.reject(Object.assign(new Error('no such file'), { code: 'ENOENT' }));
    });

    mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as any);
    // the rule of the query, which s3-uploads-on-disk.medium.spec.ts tests on a database
    mocks.storageMigration.getUploadsOnDisk.mockImplementation(() =>
      Promise.resolve(
        rows
          .entries()
          .filter(
            ([, { libraryId, originalPath, files }]) =>
              (!libraryId && isDiskPath(originalPath)) ||
              files.some(({ type, path }) => isDiskPath(path) && (!libraryId || type !== AssetFileType.Sidecar)),
          )
          .map(([id]) => id)
          .toArray(),
      ),
    );
    mocks.asset.getById.mockImplementation((id) => Promise.resolve(rows.get(id) as any));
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
    mocks.user.getAdmin.mockResolvedValue({ id: 'admin' } as any);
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
      expect(mocks.systemMetadata.delete).not.toHaveBeenCalled();
    });

    // what is uploaded from then on belongs on disk, also after S3 is switched on again
    it('should forget it when uploads go to disk again', async () => {
      storageBackends.writeBackendType = 'disk';

      await sut.onBootstrap();

      expect(mocks.systemMetadata.delete).toHaveBeenCalledExactlyOnceWith(SystemMetadataKey.S3UploadState);
      expect(mocks.systemMetadata.set).not.toHaveBeenCalled();
    });

    it('should save nothing on a server that never used S3', async () => {
      storageBackends.writeBackendType = 'disk';
      state = null;

      await sut.onBootstrap();

      expect(mocks.systemMetadata.delete).not.toHaveBeenCalled();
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

    // older assets were on disk before S3, and an upload of the last hour may still be on its way to the bucket
    it('should take uploads made since then, except those of the last hour', async () => {
      await sut.handleRetry();

      expect(mocks.storageMigration.getUploadsOnDisk).toHaveBeenCalledExactlyOnceWith({
        since: new Date(since),
        before: new Date('2026-12-30T23:00:00.000Z'),
      });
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
      expect(bucket.keys().toArray()).toEqual(paths('photo'));
      expect(disk.size).toBe(0);
      expect(mocks.notification.create).not.toHaveBeenCalled();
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

    // lost with the server's disk, for example: the photo is in neither place, so the admin must keep hearing about it
    it('should not count a file that is gone from the disk as moved', async () => {
      addAsset('photo');
      disk.clear();

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

      expect(bucket.size).toBe(0);
      expect(mocks.notification.create).toHaveBeenCalledExactlyOnceWith(
        expect.objectContaining({
          description: expect.stringMatching(/^The files of 1 photo or video could not be moved/),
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
    it('should not ask that for the video of a live photo, nor for a library photo', async () => {
      addAsset('live-video', [], { visibility: AssetVisibility.Hidden });
      addAsset('library-photo', [AssetFileType.Preview], { libraryId: 'library' });

      await sut.handleRetry();

      expect(bucket.keys().toArray()).toEqual(['upload/user/live-video.jpg', 'upload/user/library-photo.preview']);
      expect(templateJobs()).toEqual([]);
    });

    // the template would move the sidecar on disk to a new name, whose key nobody has checked
    it('should not ask that while one of its files cannot be moved', async () => {
      addAsset('photo', [AssetFileType.Sidecar]);
      bucket.set('upload/user/photo.sidecar', 1);

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

      expect(paths('photo')).toEqual(['upload/user/photo.jpg', '/data/upload/user/photo.sidecar']);
      expect(templateJobs()).toEqual([]);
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

      it('should finish an upload of which it took only the original', async () => {
        addAsset('photo', [AssetFileType.Sidecar]);
        isRefused = (key) => key.endsWith('.sidecar');

        await sut.handleRetry();

        expect(paths('photo')).toEqual(['upload/user/photo.jpg', '/data/upload/user/photo.sidecar']);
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
        ['size', () => disk.set(video, 1)],
        ['date', () => written.set(video, now)],
      ])('should keep one on disk whose %s changes while it is copied', async (_, change) => {
        addAsset('video', [AssetFileType.EncodedVideo]);
        put.mockImplementation((key: string, size: number) => {
          bucket.set(key, size);
          if (key.endsWith('.encoded_video')) {
            change();
          }
          return Promise.resolve();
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
        put.mockImplementation((key: string, size: number) => {
          bucket.set(key, size);
          disk.delete(`/data/${key}`);
          return Promise.resolve();
        });

        await expect(sut.handleRetry()).resolves.toBe(JobStatus.Success);

        expect(paths('video')).toEqual(['upload/user/video.jpg', 'upload/user/video.encoded_video']);
      });
    });

    // such a file fails every night, so it says nothing about S3 and must not end the run for the others
    it('should go on after any number of files whose place in the bucket is taken', async () => {
      addAssets(10);
      for (const id of rows.keys()) {
        bucket.set(`upload/user/${id}.jpg`, 1);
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
      mocks.user.getAdmin.mockResolvedValue(undefined);

      await expect(sut.handleRetry()).resolves.toBe(JobStatus.Failed);

      expect(mocks.notification.create).not.toHaveBeenCalled();
    });
  });
});
