import { Kysely } from 'kysely';
import { AssetFileType, AssetStatus } from 'src/enum.js';
import { LibraryRepository } from 'src/repositories/library.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { StorageMigrationRepository } from 'src/repositories/storage-migration.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

// newRealRepository in the medium factory does not build StorageMigrationRepository, so the spec constructs it on the
// same database the context writes to
const setup = () => {
  const { ctx } = newMediumService(BaseService, { database: defaultDatabase, real: [], mock: [LoggingRepository] });
  return { ctx, sut: new StorageMigrationRepository(defaultDatabase) };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe('StorageMigrationRepository.hasS3Originals', () => {
  // the query looks at every asset in the database, so each case starts from an empty asset table
  beforeEach(async () => {
    await defaultDatabase.deleteFrom('asset_file').execute();
    await defaultDatabase.deleteFrom('asset').execute();
  });

  it('is false without assets', async () => {
    const { sut } = setup();

    await expect(sut.hasS3Originals()).resolves.toBe(false);
  });

  it('is false when every original is a disk path', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await ctx.newAsset({ ownerId: user.id, originalPath: `/data/upload/${user.id}/ab/cd/a.jpg` });
    await ctx.newAsset({ ownerId: user.id, originalPath: `/data/library/${user.id}/2026/b.jpg` });

    await expect(sut.hasS3Originals()).resolves.toBe(false);
  });

  it('is true when an original is an S3 key', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await ctx.newAsset({ ownerId: user.id, originalPath: `/data/upload/${user.id}/ab/cd/a.jpg` });
    await ctx.newAsset({ ownerId: user.id, originalPath: `upload/${user.id}/ab/cd/x.jpg` });

    await expect(sut.hasS3Originals()).resolves.toBe(true);
  });

  it('counts a trashed original stored as a key', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    await ctx.newAsset({
      ownerId: user.id,
      originalPath: `upload/${user.id}/ab/cd/x.jpg`,
      deletedAt: new Date(),
      status: AssetStatus.Trashed,
    });

    await expect(sut.hasS3Originals()).resolves.toBe(true);
  });

  it('ignores keys held only by asset files', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id, originalPath: `/data/upload/${user.id}/ab/cd/x.jpg` });
    await ctx.newAssetFile({
      assetId: asset.id,
      type: AssetFileType.Sidecar,
      path: `upload/${user.id}/ab/cd/x.jpg.xmp`,
      isEdited: false,
    });

    await expect(sut.hasS3Originals()).resolves.toBe(false);
  });
});

const seed = async () => {
  const { ctx, sut } = setup();
  const { user } = await ctx.newUser();
  const { library } = await ctx.newLibrary({ ownerId: user.id });
  const { asset: uploaded } = await ctx.newAsset({
    ownerId: user.id,
    originalPath: `/data/upload/${user.id}/ab/cd/up.jpg`,
  });
  const { asset: external } = await ctx.newAsset({
    ownerId: user.id,
    libraryId: library.id,
    isExternal: true,
    originalPath: '/mnt/photos/2024/IMG_1.jpg',
  });
  await ctx.newExif({ assetId: uploaded.id, fileSizeInByte: 100 });
  await ctx.newExif({ assetId: external.id, fileSizeInByte: 1000 });
  await ctx.newAssetFile({
    assetId: uploaded.id,
    type: AssetFileType.Sidecar,
    path: `/data/upload/${user.id}/ab/cd/up.jpg.xmp`,
    isEdited: false,
  });
  // the sidecar of an external asset sits in the external folder
  await ctx.newAssetFile({
    assetId: external.id,
    type: AssetFileType.Sidecar,
    path: '/mnt/photos/2024/IMG_1.jpg.xmp',
    isEdited: false,
  });
  return { sut, library, uploaded, external };
};

// A migration to S3 sees external libraries only when asked; a migration to disk always sees the ones on S3.
describe('StorageMigrationRepository external libraries', () => {
  beforeEach(async () => {
    await defaultDatabase.deleteFrom('asset_file').execute();
    await defaultDatabase.deleteFrom('asset').execute();
  });

  it('streamOriginals(toS3) leaves out an external library original', async () => {
    const { sut, uploaded } = await seed();

    const rows = await Array.fromAsync(sut.streamOriginals('toS3'));

    expect(rows.map(({ id }) => id)).toEqual([uploaded.id]);
  });

  it('streamAssetFiles(toS3, [Sidecar]) leaves out the sidecar of an external library asset', async () => {
    const { sut, uploaded } = await seed();

    const rows = await Array.fromAsync(sut.streamAssetFiles('toS3', [AssetFileType.Sidecar]));

    expect(rows.map(({ assetId }) => assetId)).toEqual([uploaded.id]);
  });

  it('toDisk still sees an external asset an earlier run moved to S3', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const { library } = await ctx.newLibrary({ ownerId: user.id });
    const { asset } = await ctx.newAsset({
      ownerId: user.id,
      libraryId: library.id,
      isExternal: true,
      originalPath: 'mnt/photos/2024/IMG_1.jpg',
    });
    await ctx.newAssetFile({
      assetId: asset.id,
      type: AssetFileType.Sidecar,
      path: 'mnt/photos/2024/IMG_1.jpg.xmp',
      isEdited: false,
    });

    const originals = await Array.fromAsync(sut.streamOriginals('toDisk'));
    const sidecars = await Array.fromAsync(sut.streamAssetFiles('toDisk', [AssetFileType.Sidecar]));
    const counts = await sut.getFileCounts('toDisk');

    expect(originals.map(({ id }) => id)).toEqual([asset.id]);
    expect(sidecars.map(({ assetId }) => assetId)).toEqual([asset.id]);
    expect(counts.originals).toBe(1);
    expect(counts.sidecars).toBe(1);
  });

  it('getExternalLibrary finds the library of an external asset and its files, and none for anything else', async () => {
    const { sut, uploaded, external } = await seed();
    const externalFile = await defaultDatabase
      .selectFrom('asset_file')
      .select('id')
      .where('assetId', '=', external.id)
      .executeTakeFirstOrThrow();
    const uploadedFile = await defaultDatabase
      .selectFrom('asset_file')
      .select('id')
      .where('assetId', '=', uploaded.id)
      .executeTakeFirstOrThrow();

    await expect(sut.getExternalLibrary('asset', external.id)).resolves.toEqual({
      importPaths: expect.any(Array),
      deletedAt: null,
    });
    await expect(sut.getExternalLibrary('assetFile', externalFile.id)).resolves.toEqual({
      importPaths: expect.any(Array),
      deletedAt: null,
    });
    await expect(sut.getExternalLibrary('asset', uploaded.id)).resolves.toBeUndefined();
    await expect(sut.getExternalLibrary('assetFile', uploadedFile.id)).resolves.toBeUndefined();
    await expect(sut.getExternalLibrary('person', external.id)).resolves.toBeUndefined();
  });

  it('getExternalLibrary says when the library was deleted', async () => {
    const { sut, library, external } = await seed();
    const externalFile = await defaultDatabase
      .selectFrom('asset_file')
      .select('id')
      .where('assetId', '=', external.id)
      .executeTakeFirstOrThrow();
    await new LibraryRepository(defaultDatabase).softDelete(library.id);
    const deleted = { importPaths: library.importPaths, deletedAt: expect.any(Date) };

    await expect(sut.getExternalLibrary('asset', external.id)).resolves.toEqual(deleted);
    await expect(sut.getExternalLibrary('assetFile', externalFile.id)).resolves.toEqual(deleted);
  });

  it('counts and estimates only what the streams return', async () => {
    const { sut } = await seed();

    const counts = await sut.getFileCounts('toS3');

    expect(counts.originals).toBe(1);
    expect(counts.sidecars).toBe(1);
    await expect(sut.getOriginalsSizeEstimate('toS3')).resolves.toBe(100);
  });

  it('streams, counts and estimates external libraries for toS3 when asked', async () => {
    const { sut, uploaded, external } = await seed();
    const both = [uploaded.id, external.id].toSorted();

    const originals = await Array.fromAsync(sut.streamOriginals('toS3', true));
    const sidecars = await Array.fromAsync(sut.streamAssetFiles('toS3', [AssetFileType.Sidecar], true));
    const counts = await sut.getFileCounts('toS3', true);

    expect(originals.map(({ id }) => id).toSorted()).toEqual(both);
    expect(sidecars.map(({ assetId }) => assetId).toSorted()).toEqual(both);
    expect(counts.originals).toBe(2);
    expect(counts.sidecars).toBe(2);
    await expect(sut.getOriginalsSizeEstimate('toS3', true)).resolves.toBe(1100);
  });
});
