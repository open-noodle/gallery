/**
The sidecar check's save against real `asset_file` rows. `GalleryAssetRepository.saveSidecarCheck` changes the
asset's sidecar row only while it is still the one the check read: each branch (delete, update, insert) is run once
with the row unchanged and once after another writer saved a newer path, which must survive. The last two cases run
the real `MetadataService.handleSidecarCheck` with the other writer's save forced between its read and its write.

The unit-level tests with a fake row are in `src/services/metadata.service.gallery.spec.ts`.
*/
import { Kysely } from 'kysely';
import { AssetFileType } from 'src/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { DB } from 'src/schema/index.js';
import { MetadataService } from 'src/services/metadata.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const setup = () => {
  const { sut, ctx } = newMediumService(MetadataService, {
    database: defaultDatabase,
    real: [AssetRepository, AssetJobRepository, GalleryAssetRepository],
    mock: [EventRepository, LoggingRepository, StorageRepository],
  });
  return { sut, ctx, repository: ctx.get(GalleryAssetRepository) };
};

const sidecarRows = (db: Kysely<DB>, assetId: string) =>
  db
    .selectFrom('asset_file')
    .select(['path', 'isEdited'])
    .where('assetId', '=', assetId)
    .where('type', '=', AssetFileType.Sidecar)
    .execute();

const newAssetWithSidecar = async (ctx: ReturnType<typeof setup>['ctx'], sidecarPath: string | null) => {
  const { user } = await ctx.newUser();
  const originalPath = `/data/library/${user.id}/old/IMG.jpg`;
  const { asset } = await ctx.newAsset({ ownerId: user.id, originalPath });
  if (sidecarPath) {
    await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Sidecar, path: sidecarPath });
  }
  return { asset, originalPath };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe(`${GalleryAssetRepository.name} saveSidecarCheck`, () => {
  const readPath = '/data/library/old/IMG.jpg.xmp';
  const foundPath = '/data/library/old/IMG.xmp';
  const newerPath = 'library/new/IMG.jpg.xmp';

  it('deletes the row it read', async () => {
    const { ctx, repository } = setup();
    const { asset } = await newAssetWithSidecar(ctx, readPath);

    await expect(repository.saveSidecarCheck({ assetId: asset.id, readPath, foundPath: null })).resolves.toBe(true);

    await expect(sidecarRows(ctx.database, asset.id)).resolves.toEqual([]);
  });

  it('keeps a row saved since the read instead of deleting it', async () => {
    const { ctx, repository } = setup();
    const { asset } = await newAssetWithSidecar(ctx, newerPath);

    await expect(repository.saveSidecarCheck({ assetId: asset.id, readPath, foundPath: null })).resolves.toBe(false);

    await expect(sidecarRows(ctx.database, asset.id)).resolves.toEqual([{ path: newerPath, isEdited: false }]);
  });

  it('moves the row it read to the found path', async () => {
    const { ctx, repository } = setup();
    const { asset } = await newAssetWithSidecar(ctx, readPath);

    await expect(repository.saveSidecarCheck({ assetId: asset.id, readPath, foundPath })).resolves.toBe(true);

    await expect(sidecarRows(ctx.database, asset.id)).resolves.toEqual([{ path: foundPath, isEdited: false }]);
  });

  it('keeps a row saved since the read instead of moving it', async () => {
    const { ctx, repository } = setup();
    const { asset } = await newAssetWithSidecar(ctx, newerPath);

    await expect(repository.saveSidecarCheck({ assetId: asset.id, readPath, foundPath })).resolves.toBe(false);

    await expect(sidecarRows(ctx.database, asset.id)).resolves.toEqual([{ path: newerPath, isEdited: false }]);
  });

  it('inserts a row when it read none', async () => {
    const { ctx, repository } = setup();
    const { asset } = await newAssetWithSidecar(ctx, null);

    await expect(repository.saveSidecarCheck({ assetId: asset.id, readPath: null, foundPath })).resolves.toBe(true);

    await expect(sidecarRows(ctx.database, asset.id)).resolves.toEqual([{ path: foundPath, isEdited: false }]);
  });

  it('keeps a row inserted since the read instead of overwriting it', async () => {
    const { ctx, repository } = setup();
    const { asset } = await newAssetWithSidecar(ctx, newerPath);

    await expect(repository.saveSidecarCheck({ assetId: asset.id, readPath: null, foundPath })).resolves.toBe(false);

    await expect(sidecarRows(ctx.database, asset.id)).resolves.toEqual([{ path: newerPath, isEdited: false }]);
  });

  it('leaves an edited sidecar row alone', async () => {
    const { ctx, repository } = setup();
    const { asset } = await newAssetWithSidecar(ctx, null);
    await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Sidecar, path: readPath, isEdited: true });

    await expect(repository.saveSidecarCheck({ assetId: asset.id, readPath, foundPath: null })).resolves.toBe(false);

    await expect(sidecarRows(ctx.database, asset.id)).resolves.toEqual([{ path: readPath, isEdited: true }]);
  });

  it('returns false for an asset deleted since the read', async () => {
    const { ctx, repository } = setup();
    const { asset } = await newAssetWithSidecar(ctx, null);
    await ctx.database.deleteFrom('asset').where('id', '=', asset.id).execute();

    await expect(repository.saveSidecarCheck({ assetId: asset.id, readPath: null, foundPath })).resolves.toBe(false);
  });
});

describe(`${MetadataService.name} handleSidecarCheck against a concurrent sidecar save`, () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('keeps a sidecar row the upload move saved at its S3 key after the check read the asset', async () => {
    const { sut, ctx } = setup();
    const { asset, originalPath } = await newAssetWithSidecar(ctx, null);
    await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Sidecar, path: `${originalPath}.xmp` });
    const sidecarKey = `upload/${asset.ownerId}/aa/bb/${asset.id}.xmp`;

    // No candidate is on disk any more (FileDelete removed the local sidecar). The first probe stands for the moment
    // after the check's read at which moveUploadToBackend saved the sidecar row at its key.
    let moved = false;
    ctx.getMock(StorageRepository).checkFileExists.mockImplementation(async () => {
      if (!moved) {
        moved = true;
        await ctx.get(AssetRepository).upsertFile({ assetId: asset.id, type: AssetFileType.Sidecar, path: sidecarKey });
      }
      return false;
    });

    await sut.handleSidecarCheck({ id: asset.id });

    await expect(sidecarRows(ctx.database, asset.id)).resolves.toEqual([{ path: sidecarKey, isEdited: false }]);
  });

  it('does not write an old candidate over a sidecar row saved after the check read the asset', async () => {
    const { sut, ctx } = setup();
    const { asset, originalPath } = await newAssetWithSidecar(ctx, null);
    const newSidecar = `/data/library/${asset.ownerId}/new/IMG.jpg.xmp`;

    // The check read the asset with no sidecar row and finds `<original>.xmp`; while it probes, another writer
    // records the sidecar at its new path.
    let saved = false;
    ctx.getMock(StorageRepository).checkFileExists.mockImplementation(async (path: string) => {
      if (!saved) {
        saved = true;
        await ctx.get(AssetRepository).upsertFile({ assetId: asset.id, type: AssetFileType.Sidecar, path: newSidecar });
      }
      return path === `${originalPath}.xmp`;
    });

    await sut.handleSidecarCheck({ id: asset.id });

    await expect(sidecarRows(ctx.database, asset.id)).resolves.toEqual([{ path: newSidecar, isEdited: false }]);
  });
});
