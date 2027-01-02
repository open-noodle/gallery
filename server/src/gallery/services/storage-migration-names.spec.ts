import { Readable } from 'node:stream';
import { text } from 'node:stream/consumers';
import { isDiskPath } from 'src/backends/disk-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { defaults } from 'src/dtos/config.dto.js';
import { AssetFileType, AssetType, JobStatus, SystemMetadataKey } from 'src/enum.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { StorageMigrationService } from 'src/services/storage-migration.service.js';
import { StorageTemplateService } from 'src/services/storage-template.service.js';
import { StorageService } from 'src/services/storage.service.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

type Row = {
  originalPath: string;
  fileCreatedAt: Date;
  files: { id: string; type: AssetFileType; path: string; isEdited: boolean }[];
};

const onDisk = (key: string) => `/data/${key}`;

/** Lets every wait for a lock that has a time limit reach it. */
const passTime = () => vi.advanceTimersByTimeAsync(60_000);

/**
A storage migration that an admin started, beside the storage template: the real code of both, over rows, a disk and a
bucket held in memory. Their locks are held and waited for as the real ones are.
*/
describe('a storage migration beside the storage template', () => {
  let migration: StorageMigrationService;
  let template: StorageTemplateService;
  let mocks: ServiceMocks;

  const previous = { ...storageBackends };

  // what each file holds, by its path or key
  let disk: Map<string, string>;
  let bucket: Map<string, string>;
  let rows: Map<string, Row>;
  let isS3Reachable: boolean;
  /** a test can wait here while a file is being written or renamed */
  let before: (step: 'write' | 'rename', path: string) => Promise<void>;

  // the template gives every photo of 2026 this name, as long as no other one has it
  const name = 'library/user/2026/IMG_1.jpg';
  const nextName = 'library/user/2026/IMG_1+1.jpg';

  const newBackend = (files: Map<string, string>, connect: () => void = () => {}) => {
    const answer = <T>(run: () => T) =>
      Promise.try(() => {
        connect();
        return run();
      });
    return {
      exists: (path: string) => answer(() => files.has(path)),
      stat: (path: string) => answer(() => ({ size: files.get(path)!.length })),
      get: (path: string) => answer(() => ({ stream: Readable.from([Buffer.from(files.get(path)!)]) })),
      readAll: (path: string) => answer(() => Buffer.from(files.get(path)!)),
      copy: (from: string, to: string) => answer(() => void files.set(to, files.get(from)!)),
      delete: (path: string) => answer(() => void files.delete(path)),
      put: async (path: string, source: Readable) => {
        const content = await text(source);
        await before('write', path);
        files.set(path, content);
      },
    };
  };

  const newLocks = () => {
    const held = new Map<string, Promise<void>>();
    return async (name: string): Promise<AsyncDisposable> => {
      while (held.has(name)) {
        await held.get(name);
      }
      const { promise, resolve } = Promise.withResolvers<void>();
      held.set(name, promise);
      return {
        [Symbol.asyncDispose]: () => {
          held.delete(name);
          return Promise.resolve(resolve());
        },
      };
    };
  };

  /** Adds a photo of 2026 whose file is called IMG_1.jpg, and that file. */
  const add = (id: string, originalPath: string, content: string) => {
    rows.set(id, { originalPath, fileCreatedAt: new Date('2026-06-01T00:00:00.000Z'), files: [] });
    (isDiskPath(originalPath) ? disk : bucket).set(originalPath, content);
  };

  const pathOf = (id: string) => rows.get(id)?.originalPath;
  const contentOf = (id: string) => {
    const path = pathOf(id)!;
    return (isDiskPath(path) ? disk : bucket).get(path);
  };

  /** Runs the migration's job for the photo. */
  const migrate = () => {
    const sourcePath = pathOf('photo')!;
    return migration.handleMigration({
      entityType: 'asset',
      entityId: 'photo',
      fileType: 'original',
      sourcePath,
      batchId: 'batch',
      direction: isDiskPath(sourcePath) ? 'toS3' : 'toDisk',
      deleteSource: true,
    });
  };

  const applyTemplate = (id: string) => template.handleMigrationSingle({ id });

  /** Runs `start` until it is about to write or rename a file to `path`, and stops it there. */
  const stopAt = async <T>(step: 'write' | 'rename', path: string, start: () => Promise<T>) => {
    const reached = Promise.withResolvers<void>();
    const { promise: goOn, resolve } = Promise.withResolvers<void>();
    before = (currentStep, currentPath) => {
      if (currentStep !== step || currentPath !== path) {
        return Promise.resolve();
      }
      reached.resolve();
      return goOn;
    };
    const running = start();
    await reached.promise;
    return {
      finish: () => {
        resolve();
        return running;
      },
    };
  };

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    ({ sut: migration, mocks } = newTestService(StorageMigrationService));
    template = newTestService(StorageTemplateService, mocks as never).sut;

    disk = new Map();
    bucket = new Map();
    rows = new Map();
    isS3Reachable = true;
    before = () => Promise.resolve();

    const diskBackend = newBackend(disk);
    const s3Backend = newBackend(bucket, () => {
      if (!isS3Reachable) {
        throw new Error('ECONNREFUSED');
      }
    });
    Object.assign(storageBackends, { diskBackend, s3Backend, writeBackendType: 's3' });
    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue('/data');
    vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue(diskBackend as never);
    vi.spyOn(StorageService, 'getS3Backend').mockReturnValue(s3Backend as never);

    mocks.lock.lock.mockImplementation(newLocks());
    const lockDatabase = newLocks();
    mocks.database.withLock.mockImplementation(async (lock, run) => {
      await using _lock = await lockDatabase(String(lock));
      return await run();
    });

    const storageTemplate = { ...defaults.storageTemplate, enabled: true, template: '{{y}}/{{filename}}' };
    template.onConfigInit({ newConfig: { ...defaults, storageTemplate } });
    mocks.systemMetadata.get.mockImplementation((key) =>
      Promise.resolve((key === SystemMetadataKey.SystemConfig ? { storageTemplate } : null) as never),
    );

    mocks.user.get.mockResolvedValue({ storageLabel: null } as never);
    mocks.assetJob.getForStorageTemplateJob.mockImplementation((id) => {
      const row = rows.get(id);
      const type = AssetType.Image;
      return Promise.resolve(
        (row && { id, ownerId: 'user', type, originalFileName: 'IMG_1.jpg', fileSizeInByte: 7, ...row }) as never,
      );
    });
    mocks.move.getByEntity.mockResolvedValue(undefined);
    mocks.move.create.mockImplementation((move) => Promise.resolve({ id: 'move', ...move } as never));
    mocks.move.delete.mockResolvedValue(undefined as never);
    mocks.asset.update.mockImplementation(({ id, originalPath }) =>
      Promise.resolve(Object.assign(rows.get(id)!, { originalPath }) as never),
    );
    mocks.storage.checkFileExists.mockImplementation((path) => Promise.resolve(disk.has(path)));
    mocks.storage.rename.mockImplementation(async (from, to) => {
      await before('rename', to);
      disk.set(to, disk.get(from)!);
      disk.delete(from);
    });

    mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);
    mocks.storageMigration.isNameInUse.mockImplementation((path, entityId) =>
      Promise.resolve(rows.entries().some(([id, { originalPath }]) => id !== entityId && originalPath === path)),
    );
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as never);
    mocks.storageMigration.updateAssetOriginalPath.mockImplementation((id, from, to) => {
      const row = rows.get(id);
      const isCurrent = row?.originalPath === from;
      if (isCurrent) {
        row.originalPath = to;
      }
      return Promise.resolve(isCurrent);
    });
  });

  afterEach(() => {
    Object.assign(storageBackends, previous);
    vi.restoreAllMocks();
    vi.useRealTimers();
  });

  // usual for RAW files of one camera: both files have the same size, so that says nothing
  it('should not take the file of another photo for its own copy', async () => {
    add('other', name, 'photo B');
    add('photo', '/data/upload/user/photo.jpg', 'photo A');
    isS3Reachable = false;
    storageBackends.writeBackendType = 'disk';
    await applyTemplate('photo');
    expect(pathOf('photo')).toBe(onDisk(name));
    isS3Reachable = true;

    await expect(migrate()).resolves.toBe(JobStatus.Failed);

    expect(contentOf('photo')).toBe('photo A');
    expect(contentOf('other')).toBe('photo B');
  });

  describe.each([
    { direction: 'to S3', from: onDisk(name), to: name, other: 'upload/user/other.jpg', otherName: nextName },
    {
      direction: 'to disk',
      from: name,
      to: onDisk(name),
      other: '/data/upload/user/other.jpg',
      otherName: onDisk(nextName),
    },
  ])('while it sends a photo $direction', ({ from, to, other, otherName }) => {
    beforeEach(() => {
      add('photo', from, 'photo A');
      add('other', other, 'photo B');
    });

    it.each([
      {
        how: 'renamed',
        free: async () => {
          rows.get('photo')!.fileCreatedAt = new Date('2025-06-01T00:00:00.000Z');
          await applyTemplate('photo');
          expect(contentOf('photo')).toBe('photo A');
        },
      },
      {
        how: 'deleted',
        free: () => {
          (isDiskPath(from) ? disk : bucket).delete(from);
          rows.delete('photo');
          return Promise.resolve();
        },
      },
    ])('should not replace another photo, which wants its name once it is $how', async ({ free }) => {
      const sending = await stopAt('write', to, () => migrate());
      await free();
      expect(pathOf('photo')).not.toBe(from);

      const naming = applyTemplate('other');
      await passTime();
      await naming;
      await expect(sending.finish()).resolves.toBe(JobStatus.Skipped);

      expect(contentOf('other')).toBe('photo B');
      expect(pathOf('other')).toBe(otherName);
    });

    it('should let another photo have the name after that', async () => {
      await expect(migrate()).resolves.toBe(JobStatus.Success);
      expect(contentOf('photo')).toBe('photo A');
      (isDiskPath(to) ? disk : bucket).delete(to);
      rows.delete('photo');

      await applyTemplate('other');

      expect(contentOf('other')).toBe('photo B');
      expect(pathOf('other')).toBe(otherName.replace('+1', ''));
    });
  });

  // uploads go to disk then, and the template takes a name on disk as free
  describe('when the template cannot ask S3 on the way to disk', () => {
    beforeEach(() => {
      storageBackends.writeBackendType = 'disk';
      add('photo', name, 'photo A');
      add('other', '/data/upload/user/other.jpg', 'photo B');
    });

    it('should not replace another photo that wants the name while it is sent', async () => {
      const sending = await stopAt('write', onDisk(name), () => migrate());
      isS3Reachable = false;
      const naming = applyTemplate('other');
      await passTime();
      await naming;
      isS3Reachable = true;

      await expect(sending.finish()).resolves.toBe(JobStatus.Success);

      expect(contentOf('photo')).toBe('photo A');
      expect(contentOf('other')).toBe('photo B');
    });

    it('should not replace the photo, which arrives while the template waits for the name', async () => {
      const sending = await stopAt('write', onDisk(name), () => migrate());
      isS3Reachable = false;
      const naming = applyTemplate('other');
      await vi.advanceTimersByTimeAsync(500);
      await expect(sending.finish()).resolves.toBe(JobStatus.Success);
      await naming;

      expect(contentOf('photo')).toBe('photo A');
      expect(contentOf('other')).toBe('photo B');
      expect(pathOf('other')).toBe(onDisk(nextName));
    });

    it('should wait for a photo that is just getting the name', async () => {
      isS3Reachable = false;
      const naming = await stopAt('rename', onDisk(name), () => applyTemplate('other'));
      isS3Reachable = true;
      const sending = migrate();
      await passTime();
      await naming.finish();

      await expect(sending).resolves.toBe(JobStatus.Failed);

      expect(contentOf('photo')).toBe('photo A');
      expect(contentOf('other')).toBe('photo B');
      expect(pathOf('other')).toBe(onDisk(name));
    });
  });
});
