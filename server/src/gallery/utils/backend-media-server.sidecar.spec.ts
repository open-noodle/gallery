/**
`BackendMediaServer.writeSidecar` on an S3 key is a read-modify-write: `exists`, then (download or fresh file),
exiftool, then `put`. Two jobs writing one asset's sidecar at once (the Sidecar queue runs several, and nothing keeps
two jobs of one asset apart) would both start from the same object, or from none, and the later `put` would drop what
the earlier one wrote. These tests run two writes of one key at once and assert that the object ends up with both
writers' tags.

The fake backend keeps objects in memory; the fake exiftool (`write`) merges its tags into whatever the local file
holds, the way exiftool merges into an existing XMP and creates a fresh one when there is none.

A storage migration, and the nightly retry with it, moves a sidecar between the disk and S3 and then deletes the file it
copied. The second part runs the real jobs that write and read a sidecar against the real one that moves it.
*/
import type { Stats } from 'node:fs';
import { Readable } from 'node:stream';
import { setTimeout as sleep } from 'node:timers/promises';
import type { Mock } from 'vitest';
import type { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { S3StorageBackend } from 'src/backends/s3-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { AssetFileType, JobStatus } from 'src/enum.js';
import { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { BaseService } from 'src/services/base.service.js';
import { MetadataService } from 'src/services/metadata.service.js';
import { StorageMigrationService } from 'src/services/storage-migration.service.js';
import { StorageService } from 'src/services/storage.service.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const KEY = 'library/user-1/2024/IMG.jpg.xmp';
const USER_SIDECAR = '<user-sidecar/>';
const FIRST_TAGS = '<description>first</description>';
const SECOND_TAGS = '<rating>5</rating>';

/** LockRepository.lock without Redis: one holder per name, the others wait in line */
const newLock = () => {
  const tails = new Map<string, Promise<void>>();
  return async (name: string): Promise<AsyncDisposable> => {
    const previous = tails.get(name) ?? Promise.resolve();
    const held = Promise.withResolvers<void>();
    tails.set(
      name,
      previous.then(() => held.promise),
    );
    await previous;
    return {
      [Symbol.asyncDispose]: () => {
        held.resolve();
        return Promise.resolve();
      },
    };
  };
};

describe(`${BackendMediaServer.name} writeSidecar on S3`, () => {
  let sut: BackendMediaServer;
  let mocks: ServiceMocks;
  /** S3 objects */
  let objects: Map<string, string>;
  /** local temp files */
  let localFiles: Map<string, string>;
  let downloads: number;
  let s3: {
    exists: Mock<(key: string) => Promise<boolean>>;
    downloadToTemp: Mock<(key: string) => Promise<{ tempPath: string; cleanup: () => Promise<void> }>>;
    put: Mock<(key: string, source: Readable) => Promise<void>>;
  };

  /** the fake exiftool: merges `tags` into the local file, creating it when missing */
  const writeTags = (tags: string) => (localPath: string) => {
    localFiles.set(localPath, `${localFiles.get(localPath) ?? ''}${tags}`);
    return Promise.resolve();
  };

  /**
  Runs two writes of KEY at once. The first one's exiftool run starts only once the second write has read the key too,
  or after a moment when the second write is held back until the first one is done.
  */
  const writeTwiceAtOnce = async () => {
    const secondHasRead = Promise.withResolvers<void>();
    const first = sut.writeSidecar('asset-1', KEY, async (localPath) => {
      await Promise.race([secondHasRead.promise, sleep(50)]);
      await writeTags(FIRST_TAGS)(localPath);
    });
    const second = sut.writeSidecar('asset-1', KEY, async (localPath) => {
      secondHasRead.resolve();
      await writeTags(SECOND_TAGS)(localPath);
    });
    await Promise.all([first, second]);
  };

  beforeEach(() => {
    let service: BaseService;
    ({ sut: service, mocks } = newTestService(BaseService));
    sut = (service as any).backendMedia;

    objects = new Map();
    localFiles = new Map();
    downloads = 0;
    s3 = {
      exists: vi.fn((key: string) => Promise.resolve(objects.has(key))),
      downloadToTemp: vi.fn((key: string) => {
        const tempPath = `/tmp/download-${++downloads}-${key.replaceAll('/', '_')}`;
        localFiles.set(tempPath, objects.get(key) ?? '');
        return Promise.resolve({
          tempPath,
          cleanup: () => Promise.resolve(localFiles.delete(tempPath)).then(() => {}),
        });
      }),
      put: vi.fn(async (key: string, source: Readable) => {
        objects.set(key, Buffer.concat(await source.toArray()).toString());
      }),
    };
    vi.spyOn(StorageService, 'backendFor').mockReturnValue(s3 as unknown as S3StorageBackend);
    mocks.storage.createPlainReadStream.mockImplementation((path: string) =>
      Readable.from([Buffer.from(localFiles.get(path) ?? '')]),
    );
    mocks.storage.unlink.mockImplementation((path: string) => Promise.resolve(void localFiles.delete(path)));
    mocks.lock.lock.mockImplementation(newLock());
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('keeps the tags of two writes of an existing sidecar that run at once', async () => {
    objects.set(KEY, USER_SIDECAR);

    await writeTwiceAtOnce();

    expect(objects.get(KEY)).toContain(USER_SIDECAR);
    expect(objects.get(KEY)).toContain(FIRST_TAGS);
    expect(objects.get(KEY)).toContain(SECOND_TAGS);
  });

  it('keeps the tags of two writes that run at once when there is no sidecar yet', async () => {
    await writeTwiceAtOnce();

    expect(objects.get(KEY)).toContain(FIRST_TAGS);
    expect(objects.get(KEY)).toContain(SECOND_TAGS);
  });

  it('holds the lock of the key from before it reads the key until its upload is done', async () => {
    const order: string[] = [];
    mocks.lock.lock.mockImplementation((name: string) => {
      order.push(`lock ${name}`);
      return Promise.resolve({
        [Symbol.asyncDispose]: () => {
          order.push('release');
          return Promise.resolve();
        },
      });
    });
    s3.exists.mockImplementation(() => {
      order.push('exists');
      return Promise.resolve(false);
    });
    s3.put.mockImplementation(() => {
      order.push('put');
      return Promise.resolve();
    });

    await sut.writeSidecar('asset-1', KEY, writeTags(FIRST_TAGS));

    expect(order).toEqual([`lock sidecar:${KEY}`, 'exists', 'put', 'release']);
  });

  it('releases the lock when the upload fails', async () => {
    const release = vi.fn(() => Promise.resolve());
    mocks.lock.lock.mockResolvedValue({ [Symbol.asyncDispose]: release });
    s3.put.mockRejectedValue(new Error('upload failed'));

    await expect(sut.writeSidecar('asset-1', KEY, writeTags(FIRST_TAGS))).rejects.toThrow('upload failed');

    expect(release).toHaveBeenCalledTimes(1);
  });

  it('takes no lock for a sidecar on disk without S3', async () => {
    const write = vi.fn(() => Promise.resolve());

    await sut.writeSidecar('asset-1', '/data/library/user-1/2024/IMG.jpg.xmp', write);

    expect(write).toHaveBeenCalledWith('/data/library/user-1/2024/IMG.jpg.xmp');
    expect(mocks.lock.lock).not.toHaveBeenCalled();
  });

  it('merges into an existing sidecar when nothing else writes (control)', async () => {
    objects.set(KEY, USER_SIDECAR);

    await sut.writeSidecar('asset-1', KEY, writeTags(FIRST_TAGS));

    expect(objects.get(KEY)).toBe(`${USER_SIDECAR}${FIRST_TAGS}`);
  });
});

describe('a sidecar that is written or read while a storage migration moves it', () => {
  const ORIGINAL = '/data/library/user-1/2024/IMG.jpg';
  const DISK_PATH = `${ORIGINAL}.xmp`;
  const EDIT = 'an edited description';
  const EDITED_SIDECAR = `${USER_SIDECAR}${EDIT}`;

  let metadata: MetadataService;
  let migration: StorageMigrationService;
  /** what is stored at each disk path, and at each S3 key */
  let disk: Map<string, string>;
  let bucket: Map<string, string>;
  /** the path that the sidecar's row names, or undefined when there is no row */
  let row: string | undefined;
  /** runs before each file is sent to the other storage */
  let beforePut: () => Promise<unknown>;
  /** runs before exiftool writes, and before it reads the sidecar */
  let beforeWrite: () => Promise<unknown>;
  let beforeTags: () => Promise<unknown>;
  /** runs once a job of the metadata service has read the sidecar's row */
  let afterRead: () => Promise<unknown>;
  /** runs before the row of a first sidecar is saved */
  let beforeSave: () => Promise<unknown>;
  /** the description that the last metadata extraction saved in the database */
  let description: string | undefined;
  let lock: ServiceMocks['lock']['lock'];

  const at = (path: string) => (path.startsWith('/') ? disk : bucket);
  const files = () => (row ? [{ id: 'file-1', type: AssetFileType.Sidecar, path: row, isEdited: false }] : []);

  const newBackend = (files: () => Map<string, string>) => ({
    exists: (path: string) => Promise.resolve(files().has(path)),
    stat: (path: string) => Promise.resolve({ size: files().get(path)!.length }),
    get: (path: string) => Promise.resolve({ stream: Readable.from([Buffer.from(files().get(path)!)]) }),
    put: async (path: string, source: Readable) => {
      const content = Buffer.concat(await source.toArray()).toString();
      await beforePut();
      files().set(path, content);
    },
    delete: (path: string) => Promise.resolve(void files().delete(path)),
    downloadToTemp: (path: string) => {
      const tempPath = `/tmp/${path.replaceAll('/', '_')}`;
      disk.set(tempPath, files().get(path)!);
      return Promise.resolve({ tempPath, cleanup: () => Promise.resolve(void disk.delete(tempPath)) });
    },
  });

  const edit = () => metadata.handleSidecarWrite({ id: 'asset-1' });
  const extract = () => metadata.handleMetadataExtraction({ id: 'asset-1' });
  const move = (direction: 'toS3' | 'toDisk') =>
    migration.handleMigration({
      entityType: 'assetFile',
      entityId: 'file-1',
      fileType: AssetFileType.Sidecar,
      sourcePath: row!,
      batchId: 'batch-1',
      direction,
      deleteSource: true,
    });

  beforeEach(() => {
    let mocks: ServiceMocks;
    ({ sut: metadata, mocks } = newTestService(MetadataService));
    ({ sut: migration } = newTestService(StorageMigrationService, {
      lock: mocks.lock as never,
      storageMigration: mocks.storageMigration as never,
    }));

    disk = new Map();
    bucket = new Map();
    beforePut = () => Promise.resolve();
    beforeWrite = () => Promise.resolve();
    beforeTags = () => Promise.resolve();
    afterRead = () => Promise.resolve();
    beforeSave = () => Promise.resolve();
    description = undefined;

    const s3 = newBackend(() => bucket) as unknown as S3StorageBackend;
    storageBackends.s3Backend = s3;
    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue('/data');
    vi.spyOn(StorageService, 'getS3Backend').mockReturnValue(s3);
    vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue(newBackend(() => disk) as unknown as DiskStorageBackend);

    lock = mocks.lock.lock.mockImplementation(newLock());
    mocks.storage.unlink.mockImplementation((path) => Promise.resolve(void disk.delete(path)));
    mocks.storage.createPlainReadStream.mockImplementation((path) => Readable.from([Buffer.from(disk.get(path)!)]));
    mocks.metadata.writeTags.mockImplementation(async (path, { Description }) => {
      await beforeWrite();
      disk.set(path, `${disk.get(path) ?? ''}${Description}`);
    });

    // as the real one, without an error for a file that is not there
    mocks.metadata.readTags.mockImplementation(async (path) => {
      if (!path.endsWith('.xmp')) {
        return {};
      }
      await beforeTags();
      return { Description: disk.get(path) };
    });
    mocks.storage.stat.mockResolvedValue({ size: 1, mtime: new Date(), birthtimeMs: 1, mtimeMs: 1 } as Stats);
    mocks.asset.upsertExif.mockImplementation(({ exif }) => Promise.resolve(void (description = exif.description)));
    mocks.assetJob.getForMetadataExtraction.mockImplementation(async () => {
      const asset = { ...AssetFactory.create({ id: 'asset-1', originalPath: ORIGINAL }), files: files(), faces: [] };
      await afterRead();
      return asset as never;
    });

    mocks.assetJob.getLockedPropertiesForMetadataExtraction.mockImplementation(async () => {
      await afterRead();
      return ['description'];
    });
    mocks.assetJob.getForSidecarWriteJob.mockImplementation(() =>
      Promise.resolve({
        id: 'asset-1',
        originalPath: ORIGINAL,
        files: files(),
        exifInfo: { description: EDIT },
      } as never),
    );
    mocks.asset.getById.mockImplementation(() => Promise.resolve({ id: 'asset-1', files: files() } as never));
    mocks.asset.upsertFile.mockImplementation(async ({ path }) => {
      await beforeSave();
      row = path;
    });
    mocks.storageMigration.getExternalLibrary.mockResolvedValue(undefined);
    mocks.storageMigration.isLibraryFileInUse.mockResolvedValue(false);
    mocks.storageMigration.createLogEntry.mockResolvedValue({} as never);
    mocks.storageMigration.updateAssetFilePath.mockImplementation((_, from, to) => {
      const isSaved = row === from;
      row = isSaved ? to : row;
      return Promise.resolve(isSaved);
    });
  });

  afterEach(() => {
    storageBackends.s3Backend = undefined;
    vi.restoreAllMocks();
  });

  describe.each([
    { direction: 'toS3' as const, from: DISK_PATH, to: KEY },
    { direction: 'toDisk' as const, from: KEY, to: DISK_PATH },
  ])('$direction', ({ direction, from, to }) => {
    beforeEach(() => {
      row = from;
      at(from).set(from, USER_SIDECAR);
    });

    /** the sidecar is in its new place, nowhere else, and no temporary copy is left */
    const expectMoved = (content: string) => {
      expect(row).toBe(to);
      expect(at(to).get(to)).toBe(content);
      expect([...disk.keys(), ...bucket.keys()]).toEqual([to]);
    };

    it('keeps an edit that is made while the sidecar is copied', async () => {
      let edited: Promise<unknown> | undefined;
      beforePut = () => {
        edited ??= edit();
        return sleep(20);
      };

      await expect(move(direction)).resolves.toBe(JobStatus.Success);
      await expect(edited).resolves.toBe(JobStatus.Success);

      expectMoved(EDITED_SIDECAR);
    });

    // no comparison before and after the copy can see this edit: the sidecar changes once it has been moved
    it('keeps an edit that begins before the move and is written after it', async () => {
      let moved: Promise<unknown> | undefined;
      beforeWrite = () => {
        moved ??= move(direction);
        return sleep(20);
      };

      await expect(edit()).resolves.toBe(JobStatus.Success);
      await expect(moved).resolves.toBe(JobStatus.Success);

      expectMoved(EDITED_SIDECAR);
    });

    it('keeps an edit whose job read the row before the move and gets to write after it', async () => {
      afterRead = () => move(direction);

      await expect(edit()).resolves.toBe(JobStatus.Success);

      expectMoved(EDITED_SIDECAR);
    });

    // the refresh that follows every edit: with no tags it would empty the description in the database
    it('finds a sidecar that has moved since the metadata extraction read the row', async () => {
      afterRead = () => move(direction);

      await extract();

      expectMoved(USER_SIDECAR);
      expect(description).toBe(USER_SIDECAR);
    });

    it('moves a sidecar only once the metadata extraction has read it', async () => {
      let moved: Promise<unknown> | undefined;
      beforeTags = () => {
        moved ??= move(direction);
        return sleep(20);
      };

      await extract();
      await expect(moved).resolves.toBe(JobStatus.Success);

      expectMoved(USER_SIDECAR);
      expect(description).toBe(USER_SIDECAR);
    });
  });

  // the storage template takes no lock for that, and the new path has another one
  it.each(['/data/library/user-1/2025/IMG.jpg.xmp', 'library/user-1/2025/IMG.jpg.xmp'])(
    'keeps two edits at once when the sidecar was renamed before one of them got its lock: %s',
    async (renamed) => {
      row = renamed;
      at(renamed).set(renamed, USER_SIDECAR);
      const { backendMedia } = metadata as unknown as { backendMedia: BackendMediaServer };
      const write = (tags: string) => async (path: string) => {
        const content = disk.get(path);
        await sleep(10);
        disk.set(path, `${content}${tags}`);
      };

      await Promise.all([
        backendMedia.writeSidecar('asset-1', DISK_PATH, write(FIRST_TAGS)),
        backendMedia.writeSidecar('asset-1', renamed, write(SECOND_TAGS)),
      ]);

      expect(at(renamed).get(renamed)).toContain(FIRST_TAGS);
      expect(at(renamed).get(renamed)).toContain(SECOND_TAGS);
      expect(at(renamed).get(renamed)).toContain(USER_SIDECAR);
      expect([...disk.keys(), ...bucket.keys()]).toEqual([renamed]);
    },
  );

  // two jobs that each hold one and wait for the other's would wait for good
  it('holds only one lock at a time', async () => {
    const order: string[] = [];
    lock.mockImplementation((name) => {
      order.push(`lock ${name}`);
      return Promise.resolve({ [Symbol.asyncDispose]: () => Promise.resolve(void order.push(`release ${name}`)) });
    });
    row = '/data/library/user-1/2025/IMG.jpg.xmp';
    disk.set(row, USER_SIDECAR);

    await (metadata as any).backendMedia.writeSidecar('asset-1', DISK_PATH, () => Promise.resolve());

    expect(order).toEqual([
      `lock sidecar:${KEY}`,
      `release sidecar:${KEY}`,
      'lock sidecar:library/user-1/2025/IMG.jpg.xmp',
      'release sidecar:library/user-1/2025/IMG.jpg.xmp',
    ]);
  });

  it('names the sidecar that another job created and moved after this one found none', async () => {
    row = undefined;
    afterRead = () => {
      row = KEY;
      bucket.set(KEY, USER_SIDECAR);
      return Promise.resolve();
    };

    await expect(edit()).resolves.toBe(JobStatus.Success);

    expect(row).toBe(KEY);
    expect([...bucket]).toEqual([[KEY, EDITED_SIDECAR]]);
    expect([...disk]).toEqual([]);
  });

  // or the row of the first edit would name the place on disk that the sidecar has left
  it('keeps two edits at once that both create the sidecar, which is then moved', async () => {
    row = undefined;
    const moved = Promise.withResolvers<void>();
    beforeSave = () => {
      beforeSave = () => Promise.resolve();
      return Promise.race([moved.promise, sleep(50)]);
    };

    const first = edit();
    await expect(edit()).resolves.toBe(JobStatus.Success);
    await expect(move('toS3')).resolves.toBe(JobStatus.Success);
    moved.resolve();
    await expect(first).resolves.toBe(JobStatus.Success);

    expect(row).toBe(KEY);
    expect([...bucket]).toEqual([[KEY, `${EDIT}${EDIT}`]]);
    expect([...disk]).toEqual([]);
  });

  it('saves no row for a sidecar that has one', async () => {
    row = DISK_PATH;
    disk.set(DISK_PATH, USER_SIDECAR);
    const save = vi.fn(() => Promise.resolve());
    beforeSave = save;

    await expect(edit()).resolves.toBe(JobStatus.Success);

    expect(save).not.toHaveBeenCalled();
    expect([...disk]).toEqual([[DISK_PATH, EDITED_SIDECAR]]);
  });

  it('creates a sidecar next to its photo when there is none (control)', async () => {
    row = undefined;

    await expect(edit()).resolves.toBe(JobStatus.Success);

    expect(row).toBe(DISK_PATH);
    expect([...disk]).toEqual([[DISK_PATH, EDIT]]);
    expect([...bucket]).toEqual([]);
  });

  it.each([
    { path: DISK_PATH, key: KEY },
    { path: KEY, key: KEY },
    { path: '/mnt/photos/IMG.jpg.xmp', key: 'mnt/photos/IMG.jpg.xmp' },
    { path: 'mnt/photos/IMG.jpg.xmp', key: 'mnt/photos/IMG.jpg.xmp' },
  ])('locks $path by its place in S3', async ({ path, key }) => {
    await (metadata as any).backendMedia.lockSidecar(path);

    expect(lock).toHaveBeenCalledExactlyOnceWith(`sidecar:${key}`);
  });
});
