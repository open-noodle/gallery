import { Kysely } from 'kysely';
import { existsSync } from 'node:fs';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { Readable } from 'node:stream';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { AssetFileType, JobStatus } from 'src/enum.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { LibraryRepository } from 'src/repositories/library.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { StorageMigrationRepository } from 'src/repositories/storage-migration.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { DB } from 'src/schema/index.js';
import { StorageMigrationService } from 'src/services/storage-migration.service.js';
import { StorageService } from 'src/services/storage.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { automock, getKyselyDB } from 'test/utils.js';

/**
Moves an external library to S3 and back with "delete source" on, on the real service, database and folders, with an
in-memory bucket. Two things must never cost a photo: a library folder that is not there on the way back, and a file
that more than one row names (two libraries on one folder, or a RAW and its JPEG with one sidecar).
*/
let database: Kysely<DB>;
let root: string;
let folder: string;
let bucket: Map<string, Buffer>;

beforeAll(async () => {
  database = await getKyselyDB();
});

beforeEach(async () => {
  // the migration streams look at every asset in the database
  await database.deleteFrom('asset_file').execute();
  await database.deleteFrom('asset').execute();
  root = await mkdtemp(join(tmpdir(), 'gallery-external-migration-'));
  folder = join(root, 'photos');
  await mkdir(folder);
  bucket = new Map();
});

afterEach(async () => {
  vi.restoreAllMocks();
  await rm(root, { recursive: true, force: true });
});

const setup = () => {
  const { sut, ctx } = newMediumService(StorageMigrationService, {
    database,
    real: [DatabaseRepository, LibraryRepository],
    mock: [LoggingRepository],
  });
  const repository = new StorageMigrationRepository(database);

  // one holder per name, as the Redis lock
  const held = new Map<string, Promise<void>>();
  const lock = async (name: string): Promise<AsyncDisposable> => {
    while (held.has(name)) {
      await held.get(name);
    }
    const { promise, resolve } = Promise.withResolvers<void>();
    held.set(name, promise);
    return {
      [Symbol.asyncDispose]: () => {
        held.delete(name);
        resolve();
        return Promise.resolve();
      },
    };
  };

  // The medium factory builds neither of these two. `backendMedia`, which locks the sidecars, took its repositories from
  // the service when that was built, so it needs the lock as well.
  const lockRepository = { lock };
  Object.assign(sut, { storageMigrationRepository: repository, lockRepository });
  Object.assign(sut['backendMedia']['deps'], { lockRepository });

  vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue(join(root, 'data'));
  vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue(
    new DiskStorageBackend(
      join(root, 'data'),
      // eslint-disable-next-line no-sparse-arrays
      new StorageRepository(automock(LoggingRepository, { args: [, { getEnv: () => ({}) }], strict: false })),
    ),
  );
  vi.spyOn(StorageService, 'getS3Backend').mockReturnValue({
    exists: (key: string) => Promise.resolve(bucket.has(key)),
    stat: (key: string) => Promise.resolve({ size: bucket.get(key)!.length }),
    get: (key: string) => Promise.resolve({ stream: Readable.from([bucket.get(key)!]) }),
    readAll: (key: string) => Promise.resolve(bucket.get(key)!),
    put: async (key: string, stream: Readable) => {
      bucket.set(key, Buffer.concat(await stream.toArray()));
    },
    delete: (key: string) => {
      bucket.delete(key);
      return Promise.resolve();
    },
  } as unknown as ReturnType<typeof StorageService.getS3Backend>);

  const newLibrary = async (importPaths = [folder]) => {
    const { user } = await ctx.newUser();
    return ctx.get(LibraryRepository).create({ ownerId: user.id, name: 'Family', importPaths, exclusionPatterns: [] });
  };

  const newPhoto = async (library: { id: string; ownerId: string }, name: string, sidecar?: string) => {
    const { asset } = await ctx.newAsset({
      ownerId: library.ownerId,
      libraryId: library.id,
      isExternal: true,
      originalPath: join(folder, name),
    });
    if (sidecar) {
      const path = join(folder, sidecar);
      await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Sidecar, path, isEdited: false });
    }
    return asset;
  };

  /** runs the jobs a migration with "delete source" queues, one by one or all at once; returns their results */
  const migrate = async (direction: 'toS3' | 'toDisk', concurrent = false) => {
    const originals = await Array.fromAsync(repository.streamOriginals(direction, true));
    const sidecars = await Array.fromAsync(repository.streamAssetFiles(direction, [AssetFileType.Sidecar], true));
    const job = { batchId: crypto.randomUUID(), direction, deleteSource: true, includeExternalLibraries: true };
    const jobs = [
      ...originals.map(({ id, originalPath }) => ({
        ...job,
        entityType: 'asset' as const,
        entityId: id,
        fileType: 'original',
        sourcePath: originalPath,
      })),
      ...sidecars.map(({ id, type, path }) => ({
        ...job,
        entityType: 'assetFile' as const,
        entityId: id,
        fileType: type,
        sourcePath: path,
      })),
    ];
    if (concurrent) {
      return Promise.all(jobs.map((item) => sut.handleMigration(item)));
    }
    const results: JobStatus[] = [];
    for (const item of jobs) {
      results.push(await sut.handleMigration(item));
    }
    return results;
  };

  /** every path the rows name */
  const paths = async () => {
    const originals = await database.selectFrom('asset').select('originalPath as path').execute();
    const files = await database.selectFrom('asset_file').select('path').execute();
    return [...originals, ...files].map(({ path }) => path).toSorted();
  };

  return { sut, ctx, repository, newLibrary, newPhoto, migrate, paths };
};

const newFile = async (name: string) => {
  const path = join(folder, name);
  await mkdir(dirname(path), { recursive: true });
  await writeFile(path, `content of ${name}`);
  return path;
};

const key = (path: string) => path.slice(1);

/**
Replaces the disk with one in memory, for library folders a test cannot create, such as /library; call it after
`setup()`. `folders` are empty folders that are there, with a trailing slash; the folder of a file always is.
*/
const inMemoryDisk = (files: Iterable<[string, Buffer]>, folders: string[] = []) => {
  const disk = new Map(files);
  const isFolder = (path: string) =>
    path.endsWith('/') && [...folders, ...disk.keys()].some((item) => item.startsWith(path));
  vi.spyOn(StorageService, 'getDiskBackend').mockReturnValue({
    exists: (path: string) => Promise.resolve(disk.has(path) || isFolder(path)),
    stat: (path: string) => Promise.resolve({ size: disk.get(path)!.length }),
    get: (path: string) => Promise.resolve({ stream: Readable.from([disk.get(path)!]) }),
    put: async (path: string, stream: Readable) => {
      disk.set(path, Buffer.concat(await stream.toArray()));
    },
    delete: (path: string) => {
      disk.delete(path);
      return Promise.resolve();
    },
  } as unknown as ReturnType<typeof StorageService.getDiskBackend>);
  return disk;
};

describe('moving an external library back to disk', () => {
  it('puts the file back in the folder of its library', async () => {
    const { newLibrary, newPhoto, migrate, paths } = setup();
    const path = await newFile('2024/IMG_1.jpg');
    await newPhoto(await newLibrary(), '2024/IMG_1.jpg');

    await expect(migrate('toS3')).resolves.toEqual([JobStatus.Success]);
    expect(existsSync(path)).toBe(false);
    await expect(migrate('toDisk')).resolves.toEqual([JobStatus.Success]);

    await expect(paths()).resolves.toEqual([path]);
    await expect(readFile(path, 'utf8')).resolves.toBe('content of 2024/IMG_1.jpg');
    expect(bucket.size).toBe(0);
  });

  it('leaves the file on S3 when the import path is not there', async () => {
    const { newLibrary, newPhoto, migrate, paths } = setup();
    const path = await newFile('IMG_1.jpg');
    await newFile('IMG_1.jpg.xmp');
    await newPhoto(await newLibrary(), 'IMG_1.jpg', 'IMG_1.jpg.xmp');
    await migrate('toS3');
    await rm(folder, { recursive: true });

    await expect(migrate('toDisk')).resolves.toEqual([JobStatus.Failed, JobStatus.Failed]);

    expect(existsSync(folder)).toBe(false);
    await expect(paths()).resolves.toEqual([key(path), `${key(path)}.xmp`]);
    expect(bucket.size).toBe(2);
  });

  it.each([
    ['another folder', () => join(root, 'family')],
    ['a folder whose name only starts the same', () => folder.slice(0, -1)],
  ])('leaves the file on S3 when the library now imports %s', async (_, newImportPath) => {
    const { ctx, newLibrary, newPhoto, migrate, paths } = setup();
    const path = await newFile('IMG_1.jpg');
    const library = await newLibrary();
    await newPhoto(library, 'IMG_1.jpg');
    await migrate('toS3');
    await mkdir(newImportPath());
    await ctx.get(LibraryRepository).update(library.id, { importPaths: [newImportPath()] });

    await expect(migrate('toDisk')).resolves.toEqual([JobStatus.Failed]);

    await expect(paths()).resolves.toEqual([key(path)]);
    expect(bucket.size).toBe(1);
  });

  it('accepts an import path with a trailing slash', async () => {
    const { newLibrary, newPhoto, migrate, paths } = setup();
    const path = await newFile('IMG_1.jpg');
    await newPhoto(await newLibrary([`${folder}/`]), 'IMG_1.jpg');
    await migrate('toS3');

    await expect(migrate('toDisk')).resolves.toEqual([JobStatus.Success]);
    await expect(paths()).resolves.toEqual([path]);
  });
});

describe.each([
  ['one by one', false],
  ['all at once', true],
])('a file more than one row names, jobs %s', (_, concurrent) => {
  it('moves the photos of two libraries on one folder, there and back', async () => {
    const { newLibrary, newPhoto, migrate, paths } = setup();
    const path = await newFile('IMG_1.jpg');
    await newFile('IMG_1.jpg.xmp');
    await newPhoto(await newLibrary(), 'IMG_1.jpg', 'IMG_1.jpg.xmp');
    await newPhoto(await newLibrary(), 'IMG_1.jpg', 'IMG_1.jpg.xmp');
    const all = Array.from({ length: 4 }, () => JobStatus.Success);

    await expect(migrate('toS3', concurrent)).resolves.toEqual(all);
    await expect(paths()).resolves.toEqual([key(path), key(path), `${key(path)}.xmp`, `${key(path)}.xmp`]);
    expect(bucket.keys().toArray().toSorted()).toEqual([key(path), `${key(path)}.xmp`]);
    // the last photo to move deletes the source
    expect(existsSync(path)).toBe(false);
    expect(existsSync(`${path}.xmp`)).toBe(false);

    await expect(migrate('toDisk', concurrent)).resolves.toEqual(all);
    await expect(paths()).resolves.toEqual([path, path, `${path}.xmp`, `${path}.xmp`]);
    await expect(readFile(path, 'utf8')).resolves.toBe('content of IMG_1.jpg');
    expect(bucket.size).toBe(0);
  });

  it('moves one sidecar shared by a RAW and its JPEG, there and back', async () => {
    const { newLibrary, newPhoto, migrate, paths } = setup();
    const library = await newLibrary();
    const jpeg = await newFile('IMG_1.jpg');
    const raw = await newFile('IMG_1.nef');
    const sidecar = await newFile('IMG_1.xmp');
    await newPhoto(library, 'IMG_1.jpg', 'IMG_1.xmp');
    await newPhoto(library, 'IMG_1.nef', 'IMG_1.xmp');
    const all = Array.from({ length: 4 }, () => JobStatus.Success);

    await expect(migrate('toS3', concurrent)).resolves.toEqual(all);
    await expect(paths()).resolves.toEqual([key(jpeg), key(raw), key(sidecar), key(sidecar)]);
    expect(existsSync(sidecar)).toBe(false);

    await expect(migrate('toDisk', concurrent)).resolves.toEqual(all);
    await expect(paths()).resolves.toEqual([jpeg, raw, sidecar, sidecar]);
    expect(bucket.size).toBe(0);
  });

  it('keeps the source while a photo that did not move still names it', async () => {
    const { newLibrary, newPhoto, migrate } = setup();
    const path = await newFile('IMG_1.jpg');
    await newPhoto(await newLibrary(), 'IMG_1.jpg');
    await migrate('toS3', concurrent);
    // the other user's library was off when the first one moved to disk
    const other = await newLibrary([join(root, 'gone')]);
    const { id } = await newPhoto(other, 'IMG_1.jpg');
    await database
      .updateTable('asset')
      .set({ originalPath: key(path) })
      .where('id', '=', id)
      .execute();

    const results = await migrate('toDisk', concurrent);

    expect(results.toSorted()).toEqual([JobStatus.Failed, JobStatus.Success]);
    expect(existsSync(path)).toBe(true);
    expect(bucket.has(key(path))).toBe(true);
  });
});

it('copies a file two photos name once, there and back, when their jobs run at the same time', async () => {
  const { newLibrary, newPhoto, migrate } = setup();
  await newFile('IMG_1.jpg');
  await newPhoto(await newLibrary(), 'IMG_1.jpg');
  await newPhoto(await newLibrary(), 'IMG_1.jpg');
  const toS3 = vi.spyOn(StorageService.getS3Backend()!, 'put');
  const toDisk = vi.spyOn(StorageService.getDiskBackend(), 'put');

  await expect(migrate('toS3', true)).resolves.toEqual([JobStatus.Success, JobStatus.Success]);
  expect(toS3).toHaveBeenCalledTimes(1);
  await expect(migrate('toDisk', true)).resolves.toEqual([JobStatus.Success, JobStatus.Success]);
  expect(toDisk).toHaveBeenCalledTimes(1);
});

describe('a library deleted while its jobs wait', () => {
  it('leaves its files in the folder', async () => {
    const { ctx, newLibrary, newPhoto, migrate, paths } = setup();
    const path = await newFile('IMG_1.jpg');
    const sidecar = await newFile('IMG_1.jpg.xmp');
    const library = await newLibrary();
    await newPhoto(library, 'IMG_1.jpg', 'IMG_1.jpg.xmp');
    // what deleting a library does first; its photos keep their rows until their own jobs run
    await ctx.get(LibraryRepository).softDelete(library.id);

    await expect(migrate('toS3')).resolves.toEqual([JobStatus.Skipped, JobStatus.Skipped]);

    await expect(paths()).resolves.toEqual([path, sidecar]);
    expect(existsSync(path)).toBe(true);
    expect(existsSync(sidecar)).toBe(true);
    expect(bucket.size).toBe(0);
  });

  it('still puts files that are already on S3 back in the folder (control)', async () => {
    const { ctx, newLibrary, newPhoto, migrate, paths } = setup();
    const path = await newFile('IMG_1.jpg');
    const sidecar = await newFile('IMG_1.jpg.xmp');
    const library = await newLibrary();
    await newPhoto(library, 'IMG_1.jpg', 'IMG_1.jpg.xmp');
    await expect(migrate('toS3')).resolves.toEqual([JobStatus.Success, JobStatus.Success]);
    await ctx.get(LibraryRepository).softDelete(library.id);

    await expect(migrate('toDisk')).resolves.toEqual([JobStatus.Success, JobStatus.Success]);

    await expect(paths()).resolves.toEqual([path, sidecar]);
    expect(existsSync(path)).toBe(true);
    expect(existsSync(sidecar)).toBe(true);
    expect(bucket.size).toBe(0);
  });
});

describe("a library folder named like one of Gallery's own", () => {
  it('does not take the object of an uploaded photo for the file of a library photo', async () => {
    const { ctx, newLibrary, migrate, paths } = setup();
    const path = '/library/admin/IMG_1.jpg';
    const upload = Buffer.from('uploaded photo');
    const libraryFile = Buffer.from("library's file");
    // a different size would stop the job for another reason
    expect(libraryFile.length).toBe(upload.length);
    // a test cannot create /library, so the disk is in memory too
    const disk = inMemoryDisk([[path, libraryFile]]);
    bucket.set(key(path), upload);
    const library = await newLibrary(['/library']);
    const { ownerId } = library;
    await ctx.newAsset({ ownerId, libraryId: library.id, isExternal: true, originalPath: path });
    await ctx.newAsset({ ownerId, originalPath: key(path) });

    await expect(migrate('toS3')).resolves.toEqual([JobStatus.Failed]);

    await expect(paths()).resolves.toEqual([path, key(path)]);
    expect(bucket).toEqual(new Map([[key(path), upload]]));
    expect(disk).toEqual(new Map([[path, libraryFile]]));
  });
});

describe("a rollback to a key like one of Gallery's own", () => {
  it('leaves the library photo on disk when an uploaded photo has taken its old key', async () => {
    const { sut, ctx, repository, newLibrary, paths } = setup();
    const path = '/library/admin/IMG_1.jpg';
    const library = await newLibrary(['/library']);
    const { ownerId } = library;
    // an earlier batch brought the library photo back to disk, then an uploaded photo was given its key
    const { asset } = await ctx.newAsset({ ownerId, libraryId: library.id, isExternal: true, originalPath: path });
    await ctx.newAsset({ ownerId, originalPath: key(path) });
    const batchId = crypto.randomUUID();
    await repository.createLogEntry({
      entityType: 'asset',
      entityId: asset.id,
      fileType: 'original',
      oldPath: key(path),
      newPath: path,
      direction: 'toDisk',
      batchId,
    });

    await expect(sut.rollback(batchId)).resolves.toEqual({ rolledBack: 0, failed: 1, total: 1 });

    await expect(paths()).resolves.toEqual([path, key(path)]);
    await expect(repository.getLogEntriesByBatch(batchId)).resolves.toHaveLength(1);
  });

  it('still rolls an uploaded photo back to its key (control)', async () => {
    const { sut, ctx, repository, paths } = setup();
    const oldPath = 'library/admin/IMG_2.jpg';
    const newPath = join(root, 'data', oldPath);
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id, originalPath: newPath });
    const batchId = crypto.randomUUID();
    await repository.createLogEntry({
      entityType: 'asset',
      entityId: asset.id,
      fileType: 'original',
      oldPath,
      newPath,
      direction: 'toDisk',
      batchId,
    });

    await expect(sut.rollback(batchId)).resolves.toEqual({ rolledBack: 1, failed: 0, total: 1 });

    await expect(paths()).resolves.toEqual([oldPath]);
    await expect(repository.getLogEntriesByBatch(batchId)).resolves.toEqual([]);
  });
});

describe('a library photo and an uploaded photo on one object', () => {
  it.each([{ first: 'library photo' }, { first: 'uploaded photo' }])(
    'brings both back to disk with their file when the $first goes first',
    async ({ first }) => {
      const { sut, ctx, newLibrary, paths } = setup();
      const libraryPath = '/library/admin/IMG_1.jpg';
      const sourcePath = key(libraryPath);
      const uploadPath = join(root, 'data', sourcePath);
      const disk = inMemoryDisk([], ['/library/']);
      // an earlier release could leave both rows on one object
      bucket.set(sourcePath, Buffer.from('one object'));
      const library = await newLibrary(['/library']);
      const { ownerId } = library;
      const { asset: libraryPhoto } = await ctx.newAsset({
        ownerId,
        libraryId: library.id,
        isExternal: true,
        originalPath: sourcePath,
      });
      const { asset: uploadedPhoto } = await ctx.newAsset({ ownerId, originalPath: sourcePath });
      const isLibraryFirst = first === 'library photo';
      const batchId = crypto.randomUUID();

      const results: JobStatus[] = [];
      for (const { id } of isLibraryFirst ? [libraryPhoto, uploadedPhoto] : [uploadedPhoto, libraryPhoto]) {
        results.push(
          await sut.handleMigration({
            batchId,
            direction: 'toDisk',
            deleteSource: true,
            entityType: 'asset',
            entityId: id,
            fileType: 'original',
            sourcePath,
          }),
        );
      }

      expect(results).toEqual([JobStatus.Success, JobStatus.Success]);
      await expect(paths()).resolves.toEqual([uploadPath, libraryPath].toSorted());
      expect(disk.get(libraryPath)?.toString()).toBe('one object');
      expect(disk.get(uploadPath)?.toString()).toBe('one object');
      // the uploaded photo's job deletes the object unless a library photo still names it; a library photo's job never
      // deletes an object at a key like one of Gallery's own
      expect(bucket.has(sourcePath)).toBe(!isLibraryFirst);
    },
  );
});

describe('a library deleted while one of its files is being sent', () => {
  it('keeps the file in the folder', async () => {
    const { ctx, newLibrary, newPhoto, migrate, paths } = setup();
    const path = await newFile('IMG_1.jpg');
    const library = await newLibrary();
    await newPhoto(library, 'IMG_1.jpg');
    const s3 = StorageService.getS3Backend()!;
    const put = s3.put.bind(s3);
    vi.spyOn(s3, 'put').mockImplementation(async (...args) => {
      await ctx.get(LibraryRepository).softDelete(library.id);
      return put(...args);
    });

    await expect(migrate('toS3')).resolves.toEqual([JobStatus.Success]);

    expect(existsSync(path)).toBe(true);
    await expect(paths()).resolves.toEqual([key(path)]);
    expect(bucket.has(key(path))).toBe(true);
  });
});
