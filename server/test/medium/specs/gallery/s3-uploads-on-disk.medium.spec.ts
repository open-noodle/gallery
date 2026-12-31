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
  isHidden?: boolean;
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
  { name: 'an upload that may still be on its way', expected: false, originalPath: onDisk, createdAt: before },
  { name: 'an upload in the trash', expected: false, originalPath: onDisk, isTrashed: true },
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
    async ({ expected, createdAt, originalPath, library, isTrashed, isHidden, file }) => {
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

      const found = await new StorageMigrationRepository(database).getUploadsOnDisk({ since, before });

      expect(found).toEqual(expected ? [asset.id] : []);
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

    expect(found).toEqual([asset.id]);
  });
});
