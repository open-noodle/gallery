import { Kysely } from 'kysely';
import { AssetFileType, AssetStatus, AssetVisibility } from 'src/enum.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { StorageMigrationRepository } from 'src/repositories/storage-migration.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

/** Which assets the nightly retry of uploads that S3 refused takes (S3UploadRetryService). */
let database: Kysely<DB>;

const since = new Date('2026-06-01T00:00:00.000Z');
const before = new Date('2026-06-30T00:00:00.000Z');

const onDisk = '/data/upload/user/photo.jpg';
const inBucket = 'upload/user/photo.jpg';

beforeAll(async () => {
  database = await getKyselyDB();
});

beforeEach(async () => {
  // the query looks at every asset in the database
  await database.deleteFrom('asset_file').execute();
  await database.deleteFrom('asset').execute();
});

type Case = {
  name: string;
  expected: boolean;
  createdAt?: Date;
  originalPath: string;
  /** the asset belongs to a library; `isExternal` is false for the video taken out of its motion photo */
  library?: { isExternal: boolean };
  isTrashed?: boolean;
  /** those in the trash are asked for too */
  withDeleted?: boolean;
  isHidden?: boolean;
  /** S3 had refused it when uploads last went back to disk */
  isListed?: boolean;
  file?: { type: AssetFileType; path: string };
};

const preview = { type: AssetFileType.Preview, path: '/data/thumbs/user/photo_preview.jpeg' };
const sidecar = { type: AssetFileType.Sidecar, path: '/data/upload/user/photo.jpg.xmp' };

const cases: Case[] = [
  { name: 'an upload that S3 refused', expected: true, originalPath: onDisk },
  { name: 'the refused video of a live photo', expected: true, originalPath: onDisk, isHidden: true },
  { name: 'an upload in S3 with a sidecar on disk', expected: true, originalPath: inBucket, file: sidecar },
  { name: 'an upload in S3 with a preview on disk', expected: true, originalPath: inBucket, file: preview },
  { name: 'an upload that is in S3', expected: false, originalPath: inBucket },
  {
    name: 'an upload that is in S3 with its preview',
    expected: false,
    originalPath: inBucket,
    file: { ...preview, path: 'thumbs/user/photo_preview.jpeg' },
  },
  { name: 'an upload from the first moment', expected: true, originalPath: onDisk, createdAt: since },
  {
    name: 'an upload from before uploads went to S3',
    expected: false,
    originalPath: onDisk,
    createdAt: new Date(since.getTime() - 1),
  },
  {
    name: 'an upload from before that, which is on the list',
    expected: true,
    originalPath: onDisk,
    createdAt: new Date(since.getTime() - 1),
    isListed: true,
  },
  { name: 'an upload on the list that is in S3 by now', expected: false, originalPath: inBucket, isListed: true },
  { name: 'an upload that may still be on its way', expected: false, originalPath: onDisk, createdAt: before },
  {
    name: 'an upload on the list that may still be on its way',
    expected: false,
    originalPath: onDisk,
    createdAt: before,
    isListed: true,
  },
  { name: 'an upload in the trash', expected: false, originalPath: onDisk, isTrashed: true },
  {
    name: 'an upload in the trash, with those asked for',
    expected: true,
    originalPath: onDisk,
    isTrashed: true,
    withDeleted: true,
  },
  {
    name: "a library's photo",
    expected: false,
    originalPath: '/mnt/photos/photo.jpg',
    library: { isExternal: true },
  },
  {
    name: "a library's photo with its sidecar",
    expected: false,
    originalPath: '/mnt/photos/photo.jpg',
    library: { isExternal: true },
    file: { ...sidecar, path: '/mnt/photos/photo.jpg.xmp' },
  },
  {
    name: "a library's photo with a preview on disk",
    expected: true,
    originalPath: '/mnt/photos/photo.jpg',
    library: { isExternal: true },
    file: preview,
  },
  {
    name: "the video of a library's motion photo",
    expected: false,
    originalPath: '/data/encoded-video/user/photo-MP.mp4',
    library: { isExternal: false },
    isHidden: true,
  },
];

describe('StorageMigrationRepository.getUploadsOnDisk', () => {
  it.each(cases)(
    '$name: $expected',
    async ({ expected, createdAt, originalPath, library, isTrashed, withDeleted, isHidden, isListed, file }) => {
      const { ctx } = newMediumService(BaseService, { database, real: [], mock: [LoggingRepository] });
      const { user } = await ctx.newUser();
      const owned = library && (await ctx.newLibrary({ ownerId: user.id }));
      const { asset } = await ctx.newAsset({
        ownerId: user.id,
        libraryId: owned?.library.id ?? null,
        isExternal: library?.isExternal ?? false,
        originalPath,
        createdAt: createdAt ?? new Date('2026-06-15T00:00:00.000Z'),
        visibility: isHidden ? AssetVisibility.Hidden : AssetVisibility.Timeline,
        ...(isTrashed && { deletedAt: new Date(), status: AssetStatus.Trashed }),
      });
      if (file) {
        await ctx.newAssetFile({ assetId: asset.id, isEdited: false, ...file });
      }

      const ids = isListed ? [asset.id] : undefined;
      const options = { since, before, ids, withDeleted };
      const found = await new StorageMigrationRepository(database).getUploadsOnDisk(options);

      expect(found).toEqual(expected ? [{ id: asset.id, photoId: null }] : []);
    },
  );

  it('names an asset with several files on disk once', async () => {
    const { ctx } = newMediumService(BaseService, { database, real: [], mock: [LoggingRepository] });
    const { user } = await ctx.newUser();
    const createdAt = new Date('2026-06-15T00:00:00.000Z');
    const { asset } = await ctx.newAsset({ ownerId: user.id, originalPath: onDisk, createdAt });
    await ctx.newAssetFile({ assetId: asset.id, isEdited: false, ...sidecar });
    await ctx.newAssetFile({ assetId: asset.id, isEdited: false, ...preview });

    const found = await new StorageMigrationRepository(database).getUploadsOnDisk({ since, before });

    expect(found).toEqual([{ id: asset.id, photoId: null }]);
  });

  it('names the photo of a live photo with its video', async () => {
    const { ctx } = newMediumService(BaseService, { database, real: [], mock: [LoggingRepository] });
    const { user } = await ctx.newUser();
    const asset = { ownerId: user.id, createdAt: new Date('2026-06-15T00:00:00.000Z') };
    const { asset: video } = await ctx.newAsset({ ...asset, originalPath: onDisk, visibility: AssetVisibility.Hidden });
    const { asset: photo } = await ctx.newAsset({ ...asset, originalPath: inBucket, livePhotoVideoId: video.id });

    const found = await new StorageMigrationRepository(database).getUploadsOnDisk({ since, before });

    expect(found).toEqual([{ id: video.id, photoId: photo.id }]);
  });
});

/** Whether the copy of a file whose row has changed meanwhile may be deleted from S3 (StorageMigrationService). */
describe('StorageMigrationRepository.isPathInUse', () => {
  it.each([
    { name: 'of an original', path: inBucket, expected: true },
    { name: 'of an original in the trash', path: 'upload/user/trashed.jpg', expected: true },
    { name: 'of another file of an asset', path: `${inBucket}.xmp`, expected: true },
    { name: 'that nothing has', path: 'upload/user/other.jpg', expected: false },
    { name: 'that is only the beginning of one', path: 'upload/user/photo.jp', expected: false },
  ])('a path $name: $expected', async ({ path, expected }) => {
    const { ctx } = newMediumService(BaseService, { database, real: [], mock: [LoggingRepository] });
    const { user } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: user.id, originalPath: inBucket });
    await ctx.newAssetFile({ assetId: asset.id, isEdited: false, ...sidecar, path: `${inBucket}.xmp` });
    await ctx.newAsset({
      ownerId: user.id,
      originalPath: 'upload/user/trashed.jpg',
      deletedAt: new Date(),
      status: AssetStatus.Trashed,
    });

    await expect(new StorageMigrationRepository(database).isPathInUse(path)).resolves.toBe(expected);
  });
});

/** Whether another upload has a name that the storage template has given (StorageMigrationService). */
describe('StorageMigrationRepository.isNameInUse', () => {
  const key = 'library/user/2026/IMG_1.jpg';
  const otherKey = 'library/user/2026/IMG_1+1.jpg';

  type Asset = { originalPath: string; sidecarPath?: string; isLibraryPhoto?: boolean; isTrashed?: boolean };
  it.each<{ name: string; path: string; asset: Asset; expected: boolean }>([
    { name: 'its original', path: key, asset: { originalPath: key }, expected: true },
    { name: 'its original on disk', path: `/data/${key}`, asset: { originalPath: `/data/${key}` }, expected: true },
    { name: 'its original, in the trash', path: key, asset: { originalPath: key, isTrashed: true }, expected: true },
    { name: 'not its original', path: key, asset: { originalPath: otherKey }, expected: false },
    { name: 'its original in the other place', path: key, asset: { originalPath: `/data/${key}` }, expected: false },
    // isLibraryFileInUse finds those
    { name: 'a library photo', path: key, asset: { originalPath: key, isLibraryPhoto: true }, expected: false },
    {
      name: 'its sidecar',
      path: `${key}.xmp`,
      asset: { originalPath: key, sidecarPath: `${key}.xmp` },
      expected: true,
    },
    {
      name: 'its sidecar, with the original still on disk',
      path: `${key}.xmp`,
      asset: { originalPath: `/data/${key}`, sidecarPath: `${key}.xmp` },
      expected: true,
    },
    {
      name: 'its sidecar on disk, with the original in S3',
      path: `/data/${key}.xmp`,
      asset: { originalPath: key, sidecarPath: `/data/${key}.xmp` },
      expected: true,
    },
    {
      name: 'its sidecar in the other place, with the original',
      path: `${key}.xmp`,
      asset: { originalPath: `/data/${key}`, sidecarPath: `/data/${key}.xmp` },
      expected: false,
    },
    // it would take the sidecar beside its original for its own
    { name: 'free beside its original', path: `${key}.xmp`, asset: { originalPath: key }, expected: true },
    // not found, because asset_file.path has no index
    {
      name: 'its sidecar, under a name its original no longer has',
      path: `${key}.xmp`,
      asset: { originalPath: otherKey, sidecarPath: `${key}.xmp` },
      expected: false,
    },
  ])('a path that is $name: $expected', async ({ path, asset: { originalPath, ...row }, expected }) => {
    const { ctx } = newMediumService(BaseService, { database, real: [], mock: [LoggingRepository] });
    const { user } = await ctx.newUser();
    const owned = row.isLibraryPhoto && (await ctx.newLibrary({ ownerId: user.id }));
    const { asset } = await ctx.newAsset({
      ownerId: user.id,
      originalPath,
      ...(owned && { libraryId: owned.library.id, isExternal: true }),
      ...(row.isTrashed && { deletedAt: new Date(), status: AssetStatus.Trashed }),
    });
    const sidecarId = crypto.randomUUID();
    await ctx.newAssetFile({
      ...sidecar,
      id: sidecarId,
      assetId: asset.id,
      isEdited: false,
      path: row.sidecarPath ?? 'upload/user/elsewhere.xmp',
    });
    const repository = new StorageMigrationRepository(database);

    await expect(repository.isNameInUse(path, crypto.randomUUID(), '/data')).resolves.toBe(expected);

    // it is not in use for the photo that has it
    const own = path.endsWith('.xmp') ? sidecarId : asset.id;
    await expect(repository.isNameInUse(path, own, '/data')).resolves.toBe(false);
  });
});
