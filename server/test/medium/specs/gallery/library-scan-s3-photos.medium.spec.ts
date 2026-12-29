import { Kysely } from 'kysely';
import { createHash } from 'node:crypto';
import { mkdtemp, rm, stat, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { StorageCore } from 'src/cores/storage.core.js';
import { JobName } from 'src/enum.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LibraryRepository } from 'src/repositories/library.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { StorageMigrationRepository } from 'src/repositories/storage-migration.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { DB } from 'src/schema/index.js';
import { LibraryService } from 'src/services/library.service.js';
import { JobItem } from 'src/types.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

/**
A storage migration can move an external library's originals to S3 (`includeExternalLibraries`; every migration did up
to v6.0.1). The row then holds a key (`mnt/photos/a.jpg`), which no folder walk returns, so a scan that compared it with
the folder would mark the photo offline and trash it.
*/
let database: Kysely<DB>;
let folder: string;

beforeAll(async () => {
  StorageCore.setMediaLocation('/data');
  database = await getKyselyDB();
});

beforeEach(async () => {
  folder = await mkdtemp(join(tmpdir(), 'gallery-library-s3-'));
});

afterEach(async () => {
  await rm(folder, { recursive: true, force: true });
});

const setup = async () => {
  const { sut, ctx } = newMediumService(LibraryService, {
    database,
    real: [AssetRepository, CryptoRepository, LibraryRepository, StorageRepository],
    mock: [EventRepository, JobRepository, LoggingRepository],
  });
  const queued: JobItem[] = [];
  const jobs = ctx.getMock(JobRepository);
  jobs.queue.mockImplementation((job) => Promise.resolve(void queued.push(job)));
  jobs.queueAll.mockImplementation((items) => Promise.resolve(void queued.push(...items)));
  ctx.getMock(EventRepository).emit.mockResolvedValue();

  const { user } = await ctx.newUser();
  const library = await ctx.get(LibraryRepository).create({
    ownerId: user.id,
    name: 'Library',
    importPaths: [folder],
    exclusionPatterns: [],
  });

  const path = join(folder, 'IMG_1.jpg');
  await writeFile(path, 'photo');
  const { mtime } = await stat(path);

  /** a photo of the library as the scan imports it, with its original at `originalPath` */
  const newPhoto = async (originalPath: string, values: { isOffline?: boolean; deletedAt?: Date } = {}) => {
    const { asset } = await ctx.newAsset({
      ownerId: user.id,
      libraryId: library.id,
      isExternal: true,
      checksum: createHash('sha1').update(`path:${path}`).digest(),
      originalPath,
      fileModifiedAt: mtime,
      createdAt: new Date(Date.now() - 60_000),
      ...values,
    });
    return asset;
  };

  const scan = async () => {
    await sut.queueScan(library.id);
    for (const job of queued) {
      if (job.name === JobName.LibrarySyncFilesQueueAll) {
        await sut.handleQueueSyncFiles(job.data);
      }
      if (job.name === JobName.LibrarySyncFiles) {
        await sut.handleSyncFiles(job.data);
      }
    }
  };

  const rows = () =>
    database
      .selectFrom('asset')
      .select(['id', 'originalPath', 'isOffline', 'deletedAt'])
      .where('libraryId', '=', library.id)
      .execute();

  /** what a migration with "delete source" does last: save the photo's key, then delete its file */
  const moveToS3 = async (id: string) => {
    const migration = new StorageMigrationRepository(database);
    await expect(migration.updateAssetOriginalPath(id, path, path.slice(1))).resolves.toBe(true);
    await rm(path);
  };

  return { sut, ctx, library, path, newPhoto, scan, rows, moveToS3 };
};

describe('library scan with originals on S3', () => {
  it('keeps a photo on S3 whose file is gone from the folder', async () => {
    const { path, newPhoto, scan, rows } = await setup();
    const { id } = await newPhoto(path.slice(1));
    await rm(path);

    await scan();

    await expect(rows()).resolves.toEqual([{ id, originalPath: path.slice(1), isOffline: false, deletedAt: null }]);
  });

  it('keeps a photo on S3 whose file is still in the folder, and does not import it twice', async () => {
    const { path, newPhoto, scan, rows } = await setup();
    const { id } = await newPhoto(path.slice(1));

    await scan();

    await expect(rows()).resolves.toEqual([{ id, originalPath: path.slice(1), isOffline: false, deletedAt: null }]);
  });

  it('brings back a photo an earlier scan trashed, when its file is still in the folder', async () => {
    const { path, newPhoto, scan, rows } = await setup();
    const { id } = await newPhoto(path.slice(1), { isOffline: true, deletedAt: new Date() });

    await scan();

    await expect(rows()).resolves.toEqual([{ id, originalPath: path.slice(1), isOffline: false, deletedAt: null }]);
  });

  it('brings back a trashed photo once a migration to disk has restored its file and path', async () => {
    const { path, newPhoto, scan, rows } = await setup();
    const { id } = await newPhoto(path, { isOffline: true, deletedAt: new Date() });

    await scan();

    await expect(rows()).resolves.toEqual([{ id, originalPath: path, isOffline: false, deletedAt: null }]);
  });

  it('still trashes a photo on disk whose file is gone (control)', async () => {
    const { path, newPhoto, scan, rows } = await setup();
    const { id } = await newPhoto(path);
    await rm(path);

    await scan();

    await expect(rows()).resolves.toEqual([{ id, originalPath: path, isOffline: true, deletedAt: expect.any(Date) }]);
  });
});

describe('a photo that moves to S3 while its library is scanned', () => {
  it('keeps a photo that moves after the scan has read its row and before it reads the folder', async () => {
    const { ctx, path, newPhoto, scan, rows, moveToS3 } = await setup();
    const { id } = await newPhoto(path);
    // the scan starts both reads together, so the folder read waits for the row
    const rowRead = Promise.withResolvers<void>();
    const assets = ctx.get(AssetRepository);
    const getLibraryScanPage = assets.getLibraryScanPage.bind(assets);
    vi.spyOn(assets, 'getLibraryScanPage').mockImplementation(async (libraryId, after) => {
      const page = await getLibraryScanPage(libraryId, after);
      rowRead.resolve();
      return page;
    });
    const storage = ctx.get(StorageRepository);
    const walkOrdered = storage.walkOrdered.bind(storage);
    vi.spyOn(storage, 'walkOrdered').mockImplementation(async function* (options) {
      await rowRead.promise;
      await moveToS3(id);
      yield* walkOrdered(options);
    });

    await scan();

    // without the path check in setOffline the photo is offline and in the trash, where no later scan looks at it
    await expect(rows()).resolves.toEqual([{ id, originalPath: path.slice(1), isOffline: false, deletedAt: null }]);
  });

  it('keeps a photo that moves after the watcher has found it by its path on disk', async () => {
    const { sut, ctx, library, path, newPhoto, rows, moveToS3 } = await setup();
    const { id } = await newPhoto(path);
    const assets = ctx.get(AssetRepository);
    const getByPath = assets.getByLibraryIdAndOriginalPath.bind(assets);
    vi.spyOn(assets, 'getByLibraryIdAndOriginalPath').mockImplementation(async (libraryId, originalPath) => {
      const asset = await getByPath(libraryId, originalPath);
      await moveToS3(id);
      return asset;
    });

    await sut.handleAssetRemoval({ libraryId: library.id, paths: [path] });

    // without the path check in setOffline the photo is offline and in the trash
    await expect(rows()).resolves.toEqual([{ id, originalPath: path.slice(1), isOffline: false, deletedAt: null }]);
  });

  it('brings back a trashed photo that moves after the scan has found its file (control)', async () => {
    const { ctx, path, newPhoto, scan, rows, moveToS3 } = await setup();
    const { id } = await newPhoto(path, { isOffline: true, deletedAt: new Date() });
    const assets = ctx.get(AssetRepository);
    const setOnline = assets.setOnline.bind(assets);
    vi.spyOn(assets, 'setOnline').mockImplementation(async (ids) => {
      await moveToS3(id);
      return setOnline(ids);
    });

    await scan();

    // passes with and without the path check in setOffline: setOnline must not get one, the photo is online on S3
    await expect(rows()).resolves.toEqual([{ id, originalPath: path.slice(1), isOffline: false, deletedAt: null }]);
  });
});
