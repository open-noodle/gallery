/**
The upload move's save against real rows. `GalleryAssetRepository.saveUploadMove` points the asset and its sidecar
row at their S3 keys in one transaction, and only while they still name the local files: when either condition fails
nothing changes, the asset's update included.

The unit-level tests of the move with a fake of these rows are in `src/gallery/utils/backend-media-server.spec.ts`.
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
  const { ctx } = newMediumService(MetadataService, {
    database: defaultDatabase,
    real: [AssetRepository, AssetJobRepository, GalleryAssetRepository],
    mock: [EventRepository, LoggingRepository, StorageRepository],
  });
  return { ctx, repository: ctx.get(GalleryAssetRepository) };
};

const rows = async (db: Kysely<DB>, assetId: string) => {
  const asset = await db.selectFrom('asset').select('originalPath').where('id', '=', assetId).executeTakeFirst();
  const sidecars = await db
    .selectFrom('asset_file')
    .select(['path', 'isEdited'])
    .where('assetId', '=', assetId)
    .where('type', '=', AssetFileType.Sidecar)
    .orderBy('isEdited')
    .execute();
  return { originalPath: asset?.originalPath, sidecars };
};

/** An upload's asset at its local path, with a sidecar row when `sidecarPath` is given, and the keys of the move. */
const newUpload = async (ctx: ReturnType<typeof setup>['ctx'], sidecarPath?: string) => {
  const { user } = await ctx.newUser();
  const local = `/data/upload/${user.id}/ab/cd/abcd.jpg`;
  const { asset } = await ctx.newAsset({ ownerId: user.id, originalPath: local });
  if (sidecarPath) {
    await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Sidecar, path: sidecarPath });
  }
  const key = `upload/${user.id}/${asset.id.slice(0, 2)}/${asset.id.slice(2, 4)}/${asset.id}.jpg`;
  const sidecarKey = key.replace(/\.jpg$/, '.xmp');
  return { asset, local, key, sidecarKey };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe(`${GalleryAssetRepository.name} saveUploadMove`, () => {
  it('points both rows at the keys when both still name the local files', async () => {
    const { ctx, repository } = setup();
    const { asset, local, key, sidecarKey } = await newUpload(ctx, '/data/upload/abcd.jpg.xmp');

    await expect(
      repository.saveUploadMove(
        { id: asset.id, from: local, to: key },
        { from: '/data/upload/abcd.jpg.xmp', to: sidecarKey },
      ),
    ).resolves.toBe(true);

    await expect(rows(defaultDatabase, asset.id)).resolves.toEqual({
      originalPath: key,
      sidecars: [{ path: sidecarKey, isEdited: false }],
    });
  });

  it('points the asset at its key when there is no sidecar', async () => {
    const { ctx, repository } = setup();
    const { asset, local, key } = await newUpload(ctx);

    await expect(repository.saveUploadMove({ id: asset.id, from: local, to: key })).resolves.toBe(true);

    await expect(rows(defaultDatabase, asset.id)).resolves.toEqual({ originalPath: key, sidecars: [] });
  });

  it('inserts the sidecar row when the asset has none', async () => {
    const { ctx, repository } = setup();
    const { asset, local, key, sidecarKey } = await newUpload(ctx);

    await expect(
      repository.saveUploadMove({ id: asset.id, from: local, to: key }, { from: `${local}.xmp`, to: sidecarKey }),
    ).resolves.toBe(true);

    await expect(rows(defaultDatabase, asset.id)).resolves.toEqual({
      originalPath: key,
      sidecars: [{ path: sidecarKey, isEdited: false }],
    });
  });

  it('changes nothing when the asset row holds another path', async () => {
    const { ctx, repository } = setup();
    const { asset, local, key, sidecarKey } = await newUpload(ctx, '/data/upload/abcd.jpg.xmp');
    // another writer (a storage-template move) saved first
    await defaultDatabase
      .updateTable('asset')
      .set({ originalPath: '/data/library/IMG_1.jpg' })
      .where('id', '=', asset.id)
      .execute();

    await expect(
      repository.saveUploadMove(
        { id: asset.id, from: local, to: key },
        { from: '/data/upload/abcd.jpg.xmp', to: sidecarKey },
      ),
    ).resolves.toBe(false);

    await expect(rows(defaultDatabase, asset.id)).resolves.toEqual({
      originalPath: '/data/library/IMG_1.jpg',
      sidecars: [{ path: '/data/upload/abcd.jpg.xmp', isEdited: false }],
    });
  });

  it('reports not saved for an asset that is gone, and inserts no sidecar row', async () => {
    const { ctx, repository } = setup();
    const { asset, local, key, sidecarKey } = await newUpload(ctx);
    await defaultDatabase.deleteFrom('asset').where('id', '=', asset.id).execute();

    await expect(
      repository.saveUploadMove({ id: asset.id, from: local, to: key }, { from: `${local}.xmp`, to: sidecarKey }),
    ).resolves.toBe(false);

    await expect(rows(defaultDatabase, asset.id)).resolves.toEqual({ originalPath: undefined, sidecars: [] });
  });

  it("rolls the asset's update back when the sidecar row holds another path", async () => {
    const { ctx, repository } = setup();
    const { asset, local, key, sidecarKey } = await newUpload(ctx, 'upload/other/abcd.xmp');

    await expect(
      repository.saveUploadMove(
        { id: asset.id, from: local, to: key },
        { from: '/data/upload/abcd.jpg.xmp', to: sidecarKey },
      ),
    ).resolves.toBe(false);

    await expect(rows(defaultDatabase, asset.id)).resolves.toEqual({
      originalPath: local,
      sidecars: [{ path: 'upload/other/abcd.xmp', isEdited: false }],
    });
  });

  it('leaves an edited sidecar row alone', async () => {
    const { ctx, repository } = setup();
    const { asset, local, key, sidecarKey } = await newUpload(ctx, '/data/upload/abcd.jpg.xmp');
    await ctx.newAssetFile({
      assetId: asset.id,
      type: AssetFileType.Sidecar,
      path: '/data/upload/abcd.jpg.xmp',
      isEdited: true,
    });

    await expect(
      repository.saveUploadMove(
        { id: asset.id, from: local, to: key },
        { from: '/data/upload/abcd.jpg.xmp', to: sidecarKey },
      ),
    ).resolves.toBe(true);

    await expect(rows(defaultDatabase, asset.id)).resolves.toEqual({
      originalPath: key,
      sidecars: [
        { path: sidecarKey, isEdited: false },
        { path: '/data/upload/abcd.jpg.xmp', isEdited: true },
      ],
    });
  });
});
