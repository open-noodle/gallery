import { Insertable, Kysely, sql } from 'kysely';
import { chunk } from 'lodash-es';
import { JOBS_LIBRARY_PAGINATION_SIZE } from 'src/constants.js';
import {
  AssetFileType,
  AssetOrder,
  AssetOrderBy,
  AssetStatus,
  AssetType,
  AssetVisibility,
  SharedSpaceRole,
  TimeBucketSize,
} from 'src/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { MemoryRuleAssetRepository } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LibraryRepository } from 'src/repositories/library.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetTable } from 'src/schema/tables/asset.table.js';
import { BaseService } from 'src/services/base.service.js';
import { upsertTags } from 'src/utils/tag.js';
import { mediumFactory, newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

interface TimeBucketAssets {
  id: string[];
}

let defaultDatabase: Kysely<DB>;

const POSTGRES_INT_MAX = 2_147_483_647;

const setup = (db?: Kysely<DB>) => {
  const { ctx } = newMediumService(BaseService, {
    database: db || defaultDatabase,
    real: [],
    mock: [LoggingRepository],
  });
  return {
    ctx,
    sut: ctx.get(AssetRepository),
    galleryAsset: ctx.get(GalleryAssetRepository),
    memoryRuleAsset: ctx.get(MemoryRuleAssetRepository),
  };
};

const seedPeriodAsset = async (
  ctx: ReturnType<typeof setup>['ctx'],
  ownerId: string,
  {
    localDateTime,
    country = null,
    city = null,
    isFavorite = false,
    withPreview = true,
    visibility = AssetVisibility.Timeline,
    deleted = false,
    type = AssetType.Image,
    duration = null,
  }: {
    localDateTime: Date;
    country?: string | null;
    city?: string | null;
    isFavorite?: boolean;
    withPreview?: boolean;
    visibility?: AssetVisibility;
    deleted?: boolean;
    type?: AssetType;
    duration?: number | null;
  },
) => {
  const { asset } = await ctx.newAsset({
    ownerId,
    visibility,
    localDateTime,
    isFavorite,
    deletedAt: deleted ? new Date() : null,
    type,
    duration,
  });
  await Promise.all([
    ctx.newExif({ assetId: asset.id, country, city }),
    ctx.newJobStatus({ assetId: asset.id }),
    withPreview ? ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, path: `${asset.id}.jpg` }) : null,
  ]);
  return asset;
};

const seedPerson = async (
  ctx: ReturnType<typeof setup>['ctx'],
  ownerId: string,
  {
    name = 'Test Person',
    type = 'person',
    isHidden = false,
  }: { name?: string; type?: string; isHidden?: boolean } = {},
) => {
  const { person } = await ctx.newPerson({ ownerId, name, type, isHidden });
  return person;
};

const seedFace = async (
  ctx: ReturnType<typeof setup>['ctx'],
  assetId: string,
  personId: string,
  { isVisible = true, deletedAt = null }: { isVisible?: boolean; deletedAt?: Date | null } = {},
) => {
  await ctx.newAssetFace({ assetId, personGroupId: personId, isVisible, deletedAt });
};

const createTimelineAssetWithPeople = async (
  ctx: ReturnType<typeof setup>['ctx'],
  ownerId: string,
  personIds: string[],
  localDateTime = new Date('2026-03-15T12:00:00.000Z'),
) => {
  const { asset } = await ctx.newAsset({
    ownerId,
    visibility: AssetVisibility.Timeline,
    fileCreatedAt: localDateTime,
    localDateTime,
  });
  await ctx.newExif({ assetId: asset.id, timeZone: 'UTC' });
  for (const personId of personIds) {
    await ctx.newAssetFace({ assetId: asset.id, personGroupId: personId, isVisible: true });
  }
  return asset;
};

const createTimelineAsset = async (
  ctx: ReturnType<typeof setup>['ctx'],
  ownerId: string,
  localDateTime: Date,
  options: Partial<Insertable<AssetTable>> = {},
) => {
  const { asset } = await ctx.newAsset({
    ownerId,
    fileCreatedAt: localDateTime,
    localDateTime,
    width: 400,
    height: 200,
    thumbhash: Buffer.from('thumbhash'),
    ...options,
  });
  await ctx.newExif({ assetId: asset.id, timeZone: 'UTC' });
  return asset;
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const newExternalLibrary = async (ctx: ReturnType<typeof setup>['ctx']) => {
  const { user } = await ctx.newUser();
  return ctx
    .get(LibraryRepository)
    .create({ ownerId: user.id, name: 'library', importPaths: [], exclusionPatterns: [] });
};

const collectPaths = async (assets: AsyncIterable<{ originalPath: string }[]>) => {
  const batches: string[][] = [];
  for await (const batch of assets) {
    batches.push(batch.map(({ originalPath }) => originalPath));
  }
  return batches;
};

// Metadata extraction is repeatable: probing improves, files get repaired,
// and a re-run has to be able to correct what an earlier run stored.
const audioRow = (assetId: string, n: number) => ({
  assetId,
  bitrate: 100_000 + n,
  index: n,
  profile: n,
  codecName: `codec-${n}`,
});

const videoRow = (assetId: string, n: number) => ({
  assetId,
  bitrate: 200_000 + n,
  frameCount: 300 + n,
  timeBase: 600 + n,
  timeBaseNum: 1 + n,
  index: n,
  profile: n,
  level: n,
  colorPrimaries: n,
  colorTransfer: n,
  colorMatrix: n,
  dvProfile: n,
  dvLevel: n,
  dvBlSignalCompatibilityId: n,
  codecName: `vcodec-${n}`,
  formatName: `format-${n}`,
  formatLongName: `format long ${n}`,
  pixelFormat: `pixfmt-${n}`,
  isFragmented: n % 2 === 0,
});

const keyframeRow = (assetId: string, n: number) => ({
  assetId,
  pts: [n],
  accDuration: [n],
  ownDuration: [n],
  totalDuration: 1000 + n,
  packetCount: 10 + n,
  outputFrames: 20 + n,
});

describe(AssetRepository.name, () => {
  describe('deleteFile', () => {
    it('should delete only the requested asset and file type', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { asset: other } = await ctx.newAsset({ ownerId: user.id });
      await sut.upsertFiles([
        { assetId: asset.id, type: AssetFileType.Sidecar, path: '/photos/photo.jpg.xmp' },
        { assetId: asset.id, type: AssetFileType.Thumbnail, path: '/photos/thumbnail.jpg' },
        { assetId: other.id, type: AssetFileType.Sidecar, path: '/photos/other.jpg.xmp' },
      ]);

      await sut.deleteFile({ assetId: asset.id, type: AssetFileType.Sidecar });

      await expect(
        ctx.database
          .selectFrom('asset_file')
          .where('assetId', 'in', [asset.id, other.id])
          .select('path')
          .orderBy('path')
          .execute(),
      ).resolves.toEqual([{ path: '/photos/other.jpg.xmp' }, { path: '/photos/thumbnail.jpg' }]);
    });
  });

  describe('getTimeBuckets', () => {
    it('defaults to month grouping when bucketSize is omitted', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();

      await createTimelineAsset(ctx, user.id, new Date('2024-01-01T00:00:00.000Z'));
      await createTimelineAsset(ctx, user.id, new Date('2024-01-31T23:59:59.000Z'));
      await createTimelineAsset(ctx, user.id, new Date('2024-02-01T00:00:00.000Z'));

      await expect(
        sut.getTimeBuckets(
          { userIds: [user.id], visibility: AssetVisibility.Timeline },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([
        expect.objectContaining({ timeBucket: '2024-02-01', count: 1 }),
        expect.objectContaining({ timeBucket: '2024-01-01', count: 2 }),
      ]);
    });

    it('groups assets by year and day bucket sizes', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();

      await createTimelineAsset(ctx, user.id, new Date('2023-12-31T12:00:00.000Z'));
      await createTimelineAsset(ctx, user.id, new Date('2024-01-01T00:00:00.000Z'));
      await createTimelineAsset(ctx, user.id, new Date('2024-01-01T23:59:59.000Z'));

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Year,
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([
        expect.objectContaining({ timeBucket: '2024-01-01', count: 2 }),
        expect.objectContaining({ timeBucket: '2023-01-01', count: 1 }),
      ]);

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Day,
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([
        expect.objectContaining({ timeBucket: '2024-01-01', count: 2 }),
        expect.objectContaining({ timeBucket: '2023-12-31', count: 1 }),
      ]);
    });

    it('applies takenAfter inclusively and takenBefore exclusively to bucket counts', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();

      await createTimelineAsset(ctx, user.id, new Date('2024-01-10T00:00:00.000Z'));
      await createTimelineAsset(ctx, user.id, new Date('2024-01-20T00:00:00.000Z'));
      // Just past the bound: excluded like the asset exactly on it.
      await createTimelineAsset(ctx, user.id, new Date('2024-01-20T00:00:01.000Z'));

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Year,
            takenAfter: '2024-01-10T00:00:00.000Z',
            takenBefore: '2024-01-20T00:00:00.000Z',
            order: AssetOrder.Asc,
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 1 })]);

      const result = await sut.getTimeBuckets(
        {
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          bucketSize: TimeBucketSize.Day,
          takenAfter: '2024-01-10T00:00:00.000Z',
          takenBefore: '2024-01-20T00:00:00.000Z',
        },
        factory.auth({ user: { id: user.id } }),
      );
      expect(result).toEqual([expect.objectContaining({ timeBucket: '2024-01-10', count: 1 })]);
      expect(result[0]).not.toHaveProperty('representativeAssetId');
      expect(result[0]).not.toHaveProperty('representativeThumbhash');
      expect(result[0]).not.toHaveProperty('representativeRatio');
    });

    it('scoped filters apply correctly to bucket counts', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();

      const matching = await createTimelineAsset(ctx, user.id, new Date('2024-02-01T12:00:00.000Z'), {
        thumbhash: Buffer.from('favorite'),
      });
      // #763: isFavorite filters against the caller's asset_favorite overlay (authUserId), not the
      // owner's asset.isFavorite column.
      await ctx.database.insertInto('asset_favorite').values({ userId: user.id, assetId: matching.id }).execute();
      await ctx.newExif({
        assetId: matching.id,
        latitude: 52.5,
        longitude: 13.4,
        city: 'Berlin',
        country: 'Germany',
        make: 'Canon',
        model: 'R5',
        rating: 4,
      });

      const decoy = await createTimelineAsset(ctx, user.id, new Date('2024-02-02T12:00:00.000Z'));
      await ctx.newExif({
        assetId: decoy.id,
        latitude: 48.8,
        longitude: 2.3,
        city: 'Paris',
        country: 'France',
        make: 'Nikon',
        model: 'Z6',
        rating: 2,
      });

      const result = await sut.getTimeBuckets(
        {
          userIds: [user.id],
          authUserId: user.id,
          visibility: AssetVisibility.Timeline,
          bucketSize: TimeBucketSize.Year,
          isFavorite: true,
          city: 'Berlin',
          country: 'Germany',
          make: 'Canon',
          model: 'R5',
          rating: 4,
        },
        factory.auth({ user: { id: user.id } }),
      );
      expect(result).toEqual([expect.objectContaining({ count: 1 })]);
      // representative fields must not appear on getTimeBuckets results
      expect(result[0]).not.toHaveProperty('representativeAssetId');
      expect(result[0]).not.toHaveProperty('representativeThumbhash');
      expect(result[0]).not.toHaveProperty('representativeRatio');
    });

    it('returns only timeBucket and count fields (no representative fields)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();

      await createTimelineAsset(ctx, user.id, new Date('2024-07-01T23:00:00.000Z'), {
        fileCreatedAt: new Date('2024-07-01T10:00:00.000Z'),
      });
      await createTimelineAsset(ctx, user.id, new Date('2024-07-01T01:00:00.000Z'), {
        fileCreatedAt: new Date('2024-07-01T20:00:00.000Z'),
      });

      const result = await sut.getTimeBuckets(
        {
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          bucketSize: TimeBucketSize.Month,
        },
        factory.auth({ user: { id: user.id } }),
      );
      expect(result).toEqual([expect.objectContaining({ timeBucket: '2024-07-01', count: 2 })]);
      expect(result[0]).not.toHaveProperty('representativeAssetId');
      expect(result[0]).not.toHaveProperty('representativeThumbhash');
      expect(result[0]).not.toHaveProperty('representativeRatio');
    });

    it('applies bbox filtering to counts', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();

      const inside = await createTimelineAsset(ctx, user.id, new Date('2024-03-01T12:00:00.000Z'));
      await ctx.newExif({ assetId: inside.id, latitude: 52.52, longitude: 13.405 });

      await createTimelineAsset(ctx, user.id, new Date('2024-03-02T12:00:00.000Z')).then((outside) =>
        ctx.newExif({ assetId: outside.id, latitude: 48.8566, longitude: 2.3522 }),
      );

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Year,
            bbox: { west: 13.3, south: 52.4, east: 13.5, north: 52.6 },
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 1 })]);
    });

    it('counts space assets from direct and library paths without double-counting', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      const directAndLibrary = await createTimelineAsset(ctx, user.id, new Date('2024-04-01T12:00:00.000Z'), {
        libraryId: library.id,
      });
      await createTimelineAsset(ctx, user.id, new Date('2024-04-02T12:00:00.000Z'), {
        libraryId: library.id,
      });
      await createTimelineAsset(ctx, user.id, new Date('2024-04-03T12:00:00.000Z'));

      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: directAndLibrary.id, addedById: user.id });
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: user.id });

      await expect(
        sut.getTimeBuckets(
          {
            spaceId: space.id,
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Year,
          },
          factory.auth(),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 2 })]);
      await expect(
        sut.getTimeBuckets(
          { spaceId: space.id, visibility: AssetVisibility.Timeline, bucketSize: TimeBucketSize.Day },
          factory.auth(),
        ),
      ).resolves.toEqual([
        expect.objectContaining({ timeBucket: '2024-04-02', count: 1 }),
        expect.objectContaining({ timeBucket: '2024-04-01', count: 1 }),
      ]);
    });

    it('filters archive, locked, and trashed buckets independently', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();

      await createTimelineAsset(ctx, user.id, new Date('2024-05-01T12:00:00.000Z'), {
        visibility: AssetVisibility.Archive,
      });
      await createTimelineAsset(ctx, user.id, new Date('2024-06-01T12:00:00.000Z'), {
        visibility: AssetVisibility.Locked,
      });
      await createTimelineAsset(ctx, user.id, new Date('2024-07-01T12:00:00.000Z'), {
        deletedAt: new Date('2024-07-02T00:00:00.000Z'),
      });

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            visibility: AssetVisibility.Archive,
            bucketSize: TimeBucketSize.Year,
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 1 })]);

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            visibility: AssetVisibility.Locked,
            bucketSize: TimeBucketSize.Month,
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 1 })]);

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Day,
            isTrashed: true,
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 1 })]);
    });

    it('filters by video type, album, tag, and stacked state', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();

      const primary = await createTimelineAsset(ctx, user.id, new Date('2024-08-01T12:00:00.000Z'), {
        type: AssetType.Video,
        originalPath: '/videos/primary.mp4',
      });
      const stacked = await createTimelineAsset(ctx, user.id, new Date('2024-08-02T12:00:00.000Z'), {
        type: AssetType.Video,
        originalPath: '/videos/stacked.mp4',
      });
      await createTimelineAsset(ctx, user.id, new Date('2024-08-03T12:00:00.000Z'), { type: AssetType.Image });
      await ctx.newStack({ ownerId: user.id }, [primary.id, stacked.id]);

      const { album } = await ctx.newAlbum({ ownerId: user.id }, [primary.id]);
      const [tag] = await upsertTags(ctx.get(TagRepository), { userId: user.id, tags: ['trip'] });
      await ctx.newTagAsset({ tagIds: [tag.id], assetIds: [primary.id] });

      const commonOptions = {
        userIds: [user.id],
        visibility: AssetVisibility.Timeline,
        bucketSize: TimeBucketSize.Year,
      };

      await expect(
        sut.getTimeBuckets({ ...commonOptions, assetType: AssetType.Video }, factory.auth()),
      ).resolves.toEqual([expect.objectContaining({ count: 2 })]);
      await expect(sut.getTimeBuckets({ ...commonOptions, albumId: album.id }, factory.auth())).resolves.toEqual([
        expect.objectContaining({ count: 1 }),
      ]);
      await expect(sut.getTimeBuckets({ ...commonOptions, tagIds: [tag.id] }, factory.auth())).resolves.toEqual([
        expect.objectContaining({ count: 1 }),
      ]);
      await expect(sut.getTimeBuckets({ ...commonOptions, withStacked: true }, factory.auth())).resolves.toEqual([
        expect.objectContaining({ count: 2 }),
      ]);
    });

    it('filters bucket counts by person, space person, and face identity ids', async () => {
      const { ctx, sut } = setup();
      const faceIdentityRepository = ctx.get(FaceIdentityRepository);
      const sharedSpaceRepo = ctx.get(SharedSpaceRepository);
      const { user } = await ctx.newUser();
      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      const personAsset = await createTimelineAsset(ctx, user.id, new Date('2024-09-01T12:00:00.000Z'));
      const identityAsset = await createTimelineAsset(ctx, user.id, new Date('2024-10-01T12:00:00.000Z'));
      const spacePersonAsset = await createTimelineAsset(ctx, user.id, new Date('2024-11-01T12:00:00.000Z'));
      await createTimelineAsset(ctx, user.id, new Date('2024-12-01T12:00:00.000Z'));

      await ctx.newAssetFace({ assetId: personAsset.id, personGroupId: person.personGroupId, isVisible: true });
      const { assetFace: identityFace } = await ctx.newAssetFace({
        assetId: identityAsset.id,
        personGroupId: person.personGroupId,
        isVisible: true,
      });
      const identity = await faceIdentityRepository.ensurePersonIdentity(person.personGroupId);
      await faceIdentityRepository.linkFace({
        assetFaceId: identityFace.id,
        identityId: identity.id,
        source: 'manual',
      });

      const { assetFace: visibleFace } = await ctx.newAssetFace({ assetId: spacePersonAsset.id, isVisible: true });
      const spacePerson = await sharedSpaceRepo.createPerson({
        spaceId: space.id,
        name: 'Space Alice',
        representativeFaceId: visibleFace.id,
        type: 'person',
      });
      await sharedSpaceRepo.addPersonFaces([{ personId: spacePerson.id, assetFaceId: visibleFace.id }], {
        skipRecount: true,
      });

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Year,
            personIds: [person.personGroupId],
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 2 })]);

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Month,
            identityIds: [identity.id],
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 1 })]);

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Day,
            spacePersonIds: [spacePerson.id],
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 1 })]);
    });

    it('includes owner and shared-space timeline assets when timeline space ids are supplied', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { user: otherUser } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      await createTimelineAsset(ctx, user.id, new Date('2024-12-01T12:00:00.000Z'));
      const sharedAsset = await createTimelineAsset(ctx, otherUser.id, new Date('2024-12-02T12:00:00.000Z'));
      await createTimelineAsset(ctx, otherUser.id, new Date('2024-12-03T12:00:00.000Z'));
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: sharedAsset.id, addedById: user.id });

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            timelineSpaceIds: [space.id],
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Year,
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 2 })]);

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Day,
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 1 })]);
    });

    it.each([TimeBucketSize.Year, TimeBucketSize.Month, TimeBucketSize.Day])(
      'returns an empty list for %s buckets when filters match no assets',
      async (bucketSize) => {
        const { ctx, sut } = setup();
        const { user } = await ctx.newUser();

        await createTimelineAsset(ctx, user.id, new Date('2024-05-01T12:00:00.000Z'), {
          type: AssetType.Image,
        });

        await expect(
          sut.getTimeBuckets(
            {
              userIds: [user.id],
              visibility: AssetVisibility.Timeline,
              bucketSize,
              assetType: AssetType.Video,
            },
            factory.auth({ user: { id: user.id } }),
          ),
        ).resolves.toEqual([]);
      },
    );
  });

  describe('getTimeBucketCovers', () => {
    it('returns an empty list without querying when no buckets are requested', async () => {
      const { galleryAsset } = setup();

      await expect(galleryAsset.getTimeBucketCovers({ timeBuckets: [] })).resolves.toEqual([]);
      await expect(galleryAsset.getTimeBucketCovers({})).resolves.toEqual([]);
    });

    it('picks the latest asset per requested year bucket for descending order', async () => {
      const { ctx, galleryAsset } = setup();
      const { user } = await ctx.newUser();

      await createTimelineAsset(ctx, user.id, new Date('2023-02-01T12:00:00.000Z'), {
        thumbhash: Buffer.from('older-2023'),
      });
      const newer2023 = await createTimelineAsset(ctx, user.id, new Date('2023-11-15T12:00:00.000Z'), {
        thumbhash: Buffer.from('newer-2023'),
      });
      const only2024 = await createTimelineAsset(ctx, user.id, new Date('2024-06-01T12:00:00.000Z'), {
        thumbhash: Buffer.from('only-2024'),
      });

      await expect(
        galleryAsset.getTimeBucketCovers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          bucketSize: TimeBucketSize.Year,
          order: AssetOrder.Desc,
          timeBuckets: ['2023-01-01', '2024-01-01'],
        }),
      ).resolves.toEqual([
        {
          timeBucket: '2024-01-01',
          representativeAssetId: only2024.id,
          representativeThumbhash: Buffer.from('only-2024').toString('base64'),
          representativeRatio: 2,
        },
        {
          timeBucket: '2023-01-01',
          representativeAssetId: newer2023.id,
          representativeThumbhash: Buffer.from('newer-2023').toString('base64'),
          representativeRatio: 2,
        },
      ]);
    });

    it('picks the earliest asset per requested year bucket for ascending order', async () => {
      const { ctx, galleryAsset } = setup();
      const { user } = await ctx.newUser();

      const older2023 = await createTimelineAsset(ctx, user.id, new Date('2023-02-01T12:00:00.000Z'), {
        thumbhash: Buffer.from('older-2023'),
      });
      await createTimelineAsset(ctx, user.id, new Date('2023-11-15T12:00:00.000Z'), {
        thumbhash: Buffer.from('newer-2023'),
      });

      await expect(
        galleryAsset.getTimeBucketCovers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          bucketSize: TimeBucketSize.Year,
          order: AssetOrder.Asc,
          timeBuckets: ['2023-01-01'],
        }),
      ).resolves.toEqual([
        {
          timeBucket: '2023-01-01',
          representativeAssetId: older2023.id,
          representativeThumbhash: Buffer.from('older-2023').toString('base64'),
          representativeRatio: 2,
        },
      ]);
    });

    it('uses fileCreatedAt as a tie-break, matching the bucket representative pick', async () => {
      const { ctx, galleryAsset } = setup();
      const { user } = await ctx.newUser();

      const laterTimeEarlierCreated = await createTimelineAsset(ctx, user.id, new Date('2024-07-01T23:00:00.000Z'), {
        fileCreatedAt: new Date('2024-07-01T10:00:00.000Z'),
      });
      const earlierTimeLaterCreated = await createTimelineAsset(ctx, user.id, new Date('2024-07-01T01:00:00.000Z'), {
        fileCreatedAt: new Date('2024-07-01T20:00:00.000Z'),
      });

      // Same day in DESC: latest localDate ties (both 2024-07-01), so latest fileCreatedAt wins.
      await expect(
        galleryAsset.getTimeBucketCovers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          bucketSize: TimeBucketSize.Day,
          order: AssetOrder.Desc,
          timeBuckets: ['2024-07-01'],
        }),
      ).resolves.toEqual([
        expect.objectContaining({ timeBucket: '2024-07-01', representativeAssetId: earlierTimeLaterCreated.id }),
      ]);

      // ASC tie-break: earliest fileCreatedAt wins.
      await expect(
        galleryAsset.getTimeBucketCovers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          bucketSize: TimeBucketSize.Day,
          order: AssetOrder.Asc,
          timeBuckets: ['2024-07-01'],
        }),
      ).resolves.toEqual([
        expect.objectContaining({ timeBucket: '2024-07-01', representativeAssetId: laterTimeEarlierCreated.id }),
      ]);
    });

    it('omits requested buckets that have no matching assets', async () => {
      const { ctx, galleryAsset } = setup();
      const { user } = await ctx.newUser();

      const only2024 = await createTimelineAsset(ctx, user.id, new Date('2024-06-01T12:00:00.000Z'));

      await expect(
        galleryAsset.getTimeBucketCovers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          bucketSize: TimeBucketSize.Year,
          order: AssetOrder.Desc,
          timeBuckets: ['2023-01-01', '2024-01-01', '2025-01-01'],
        }),
      ).resolves.toEqual([expect.objectContaining({ timeBucket: '2024-01-01', representativeAssetId: only2024.id })]);
    });

    it('honours owner and visibility filters', async () => {
      const { ctx, galleryAsset } = setup();
      const { user } = await ctx.newUser();
      const { user: otherUser } = await ctx.newUser();

      const owned = await createTimelineAsset(ctx, user.id, new Date('2024-06-01T12:00:00.000Z'));
      await createTimelineAsset(ctx, user.id, new Date('2024-07-01T12:00:00.000Z'), {
        visibility: AssetVisibility.Archive,
      });
      await createTimelineAsset(ctx, otherUser.id, new Date('2024-08-01T12:00:00.000Z'));

      await expect(
        galleryAsset.getTimeBucketCovers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          bucketSize: TimeBucketSize.Year,
          order: AssetOrder.Desc,
          timeBuckets: ['2024-01-01'],
        }),
      ).resolves.toEqual([expect.objectContaining({ timeBucket: '2024-01-01', representativeAssetId: owned.id })]);
    });

    it('picks the representative for a month bucket spanning a year boundary', async () => {
      const { ctx, galleryAsset } = setup();
      const { user } = await ctx.newUser();

      const decAsset = await createTimelineAsset(ctx, user.id, new Date('2023-12-15T12:00:00.000Z'));
      await createTimelineAsset(ctx, user.id, new Date('2024-01-10T12:00:00.000Z')); // must be excluded

      await expect(
        galleryAsset.getTimeBucketCovers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          bucketSize: TimeBucketSize.Month,
          order: AssetOrder.Desc,
          timeBuckets: ['2023-12-01'],
        }),
      ).resolves.toEqual([expect.objectContaining({ timeBucket: '2023-12-01', representativeAssetId: decAsset.id })]);
    });

    // A corrupt EXIF date puts an asset past year 9999 — Postgres timestamps run to 294276, and
    // getTimeBuckets hands the client that bucket as `12345-01-01`, UNSIGNED, because that is how
    // Postgres renders it. The web then asks for its cover with the same string. JS is the odd one
    // out: `Date` demands the ISO 8601 expanded-year sign to parse it and emits that sign back,
    // which Postgres reads as a timezone displacement and rejects. So nothing on this path may
    // round-trip a bucket start through `Date`.
    // Every bucket size, because each takes a different branch of addBucketInterval to build the
    // range bound and they must all come back through formatUtcDate intact.
    it.each([
      [TimeBucketSize.Year, '12345-01-01'],
      [TimeBucketSize.Month, '12345-06-01'],
      [TimeBucketSize.Day, '12345-06-01'],
    ])('resolves %s covers for expanded-year buckets, which Postgres renders unsigned', async (bucketSize, bucket) => {
      const { ctx, galleryAsset } = setup();
      const { user } = await ctx.newUser();

      const asset = await createTimelineAsset(ctx, user.id, new Date('2024-06-01T12:00:00.000Z'), {
        thumbhash: Buffer.from('far-future'),
      });
      // Seeded through SQL on purpose: passing a year-12345 `Date` to the driver would fail here
      // too, for the very reason this test pins.
      await defaultDatabase
        .updateTable('asset')
        .set({ localDateTime: sql<Date>`timestamptz '12345-06-01 12:00:00+00'` })
        .where('id', '=', asset.id)
        .execute();

      await expect(
        galleryAsset.getTimeBucketCovers({
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          bucketSize,
          order: AssetOrder.Desc,
          timeBuckets: [bucket],
        }),
      ).resolves.toEqual([
        {
          timeBucket: bucket,
          representativeAssetId: asset.id,
          representativeThumbhash: Buffer.from('far-future').toString('base64'),
          representativeRatio: 2,
        },
      ]);
    });
  });

  describe('getForThumbnail', () => {
    it('should fall back to the preview file when the thumbnail file is missing', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({
        ownerId: user.id,
        originalFileName: 'IMG_001.jpg',
        originalPath: '/uploads/IMG_001.jpg',
      });
      await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, path: 'preview.jpg' });

      await expect(sut.getForThumbnail(asset.id, AssetFileType.Thumbnail, true)).resolves.toMatchObject({
        path: 'preview.jpg',
      });
    });

    it('should prefer the requested thumbnail file when thumbnail and preview files exist', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({
        ownerId: user.id,
        originalFileName: 'IMG_002.jpg',
        originalPath: '/uploads/IMG_002.jpg',
      });
      await Promise.all([
        ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, path: 'preview.jpg' }),
        ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Thumbnail, path: 'thumbnail.jpg' }),
      ]);

      await expect(sut.getForThumbnail(asset.id, AssetFileType.Thumbnail, true)).resolves.toMatchObject({
        path: 'thumbnail.jpg',
      });
    });
  });

  describe('getMemoryLocationClusters', () => {
    it('should group previewable timeline assets by country and city within the requested window', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();

      const addAsset = async ({
        localDateTime,
        country,
        city,
        withPreview = true,
      }: {
        localDateTime: Date;
        country: string | null;
        city: string | null;
        withPreview?: boolean;
      }) => {
        const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline, localDateTime });
        await Promise.all([
          ctx.newExif({ assetId: asset.id, country, city }),
          ctx.newJobStatus({ assetId: asset.id }),
          withPreview
            ? ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, path: `${asset.id}.jpg` })
            : null,
        ]);
      };

      await addAsset({ localDateTime: new Date('2026-04-15T10:00:00Z'), country: 'France', city: 'Paris' });
      await addAsset({ localDateTime: new Date('2026-04-16T10:00:00Z'), country: 'France', city: 'Paris' });
      await addAsset({ localDateTime: new Date('2026-04-17T10:00:00Z'), country: 'France', city: 'Lyon' });
      await addAsset({ localDateTime: new Date('2026-04-18T10:00:00Z'), country: null, city: null });
      await addAsset({
        localDateTime: new Date('2026-04-19T10:00:00Z'),
        country: 'France',
        city: 'Paris',
        withPreview: false,
      });

      const result = await memoryRuleAsset.getMemoryLocationClusters(user.id, {
        takenAfter: new Date('2026-04-01T00:00:00Z'),
        takenBefore: new Date('2026-04-30T23:59:59Z'),
      });

      expect(result).toEqual(
        expect.arrayContaining([
          expect.objectContaining({ country: 'France', city: 'Paris', assetCount: 2, dayCount: 2 }),
          expect.objectContaining({ country: 'France', city: 'Lyon', assetCount: 1, dayCount: 1 }),
        ]),
      );
      expect(result).toHaveLength(2);
    });
  });

  describe('getMemoryAssetsForLocation', () => {
    it('should return previewable timeline assets for the requested country and city, including city=null', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      const takenAfter = new Date('2026-04-01T00:00:00Z');
      const takenBefore = new Date('2026-04-30T23:59:59Z');

      const { asset: parisAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        localDateTime: new Date('2026-04-15T10:00:00Z'),
      });
      const { asset: countryOnlyAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        localDateTime: new Date('2026-04-16T10:00:00Z'),
      });
      const { asset: berlinAsset } = await ctx.newAsset({
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        localDateTime: new Date('2026-04-17T10:00:00Z'),
      });

      await Promise.all([
        ctx.newExif({ assetId: parisAsset.id, country: 'France', city: 'Paris' }),
        ctx.newExif({ assetId: countryOnlyAsset.id, country: 'France', city: null }),
        ctx.newExif({ assetId: berlinAsset.id, country: 'Germany', city: 'Berlin' }),
        ctx.newAssetFile({ assetId: parisAsset.id, type: AssetFileType.Preview, path: 'paris.jpg' }),
        ctx.newAssetFile({ assetId: countryOnlyAsset.id, type: AssetFileType.Preview, path: 'france.jpg' }),
        ctx.newAssetFile({ assetId: berlinAsset.id, type: AssetFileType.Preview, path: 'berlin.jpg' }),
      ]);

      await expect(
        memoryRuleAsset.getMemoryAssetsForLocation(user.id, {
          country: 'France',
          city: 'Paris',
          takenAfter,
          takenBefore,
        }),
      ).resolves.toEqual([expect.objectContaining({ id: parisAsset.id })]);

      await expect(
        memoryRuleAsset.getMemoryAssetsForLocation(user.id, {
          country: 'France',
          city: null,
          takenAfter,
          takenBefore,
        }),
      ).resolves.toEqual([expect.objectContaining({ id: countryOnlyAsset.id })]);
    });
  });

  describe('getMemoryAssetsForPeriod', () => {
    it('filters by month across years and returns the correct UTC year', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-07-10T12:00:00Z') });
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2022-07-20T12:00:00Z') });
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-06-10T12:00:00Z') }); // wrong month

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [7],
        takenBefore: new Date('2026-01-01T00:00:00Z'),
      });

      expect(result).toHaveLength(2);
      expect(result.map((r) => r.year).toSorted((left, right) => left - right)).toEqual([2022, 2023]);
    });

    it('unions multiple months', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-06-10T12:00:00Z') });
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-07-10T12:00:00Z') });
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-08-10T12:00:00Z') });
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-09-10T12:00:00Z') }); // excluded

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [6, 7, 8],
        takenBefore: new Date('2026-01-01T00:00:00Z'),
      });

      expect(result).toHaveLength(3);
    });

    it('narrows to a day-of-month across years', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-07-15T12:00:00Z') });
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2022-07-15T12:00:00Z') });
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-07-16T12:00:00Z') }); // wrong day

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [7],
        day: 15,
        takenBefore: new Date('2026-01-01T00:00:00Z'),
      });

      expect(result).toHaveLength(2);
    });

    it('returns only favorites when favoritesOnly is set', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      const fav = await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-10T12:00:00Z'),
        isFavorite: true,
      });
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-07-11T12:00:00Z'), isFavorite: false });

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [7],
        favoritesOnly: true,
        takenBefore: new Date('2026-01-01T00:00:00Z'),
      });

      expect(result.map((r) => r.id)).toEqual([fav.id]);
      expect(result[0].isFavorite).toBe(true);
    });

    it('excludes assets taken after takenBefore', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-07-10T12:00:00Z') });
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2025-07-10T12:00:00Z') }); // after cutoff

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [7],
        takenBefore: new Date('2024-01-01T00:00:00Z'),
      });

      expect(result).toHaveLength(1);
      expect(result[0].year).toBe(2023);
    });

    it('returns city and country for geotagged assets and nulls for ungeotagged', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-10T12:00:00Z'),
        country: 'France',
        city: 'Paris',
      });
      await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-11T12:00:00Z'),
        country: null,
        city: null,
      });

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [7],
        takenBefore: new Date('2026-01-01T00:00:00Z'),
      });

      expect(result).toEqual(
        expect.arrayContaining([
          expect.objectContaining({ country: 'France', city: 'Paris' }),
          expect.objectContaining({ country: null, city: null }),
        ]),
      );
    });

    it('excludes assets without a preview, deleted, non-timeline, and other owners; orders by localDateTime asc', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      const { user: other } = await ctx.newUser();
      const first = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-07-05T12:00:00Z') });
      const second = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-07-25T12:00:00Z') });
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-07-10T12:00:00Z'), withPreview: false });
      await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-07-10T12:00:00Z'), deleted: true });
      await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-10T12:00:00Z'),
        visibility: AssetVisibility.Archive,
      });
      await seedPeriodAsset(ctx, other.id, { localDateTime: new Date('2023-07-10T12:00:00Z') });

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [7],
        takenBefore: new Date('2026-01-01T00:00:00Z'),
      });

      expect(result.map((r) => r.id)).toEqual([first.id, second.id]);
    });

    it('returns type and duration on each row', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      const image = await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-10T12:00:00Z'),
        type: AssetType.Image,
        duration: null,
      });
      const video = await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-11T12:00:00Z'),
        type: AssetType.Video,
        duration: 5000,
      });

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [7],
        takenBefore: new Date('2026-01-01T00:00:00Z'),
      });

      expect(result).toEqual(
        expect.arrayContaining([
          expect.objectContaining({ id: image.id, type: AssetType.Image, duration: null }),
          expect.objectContaining({ id: video.id, type: AssetType.Video, duration: 5000 }),
        ]),
      );
    });

    it('type: AssetType.Video returns only videos', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-10T12:00:00Z'),
        type: AssetType.Image,
        duration: null,
      });
      const video1 = await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-11T12:00:00Z'),
        type: AssetType.Video,
        duration: 5000,
      });
      const video2 = await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-12T12:00:00Z'),
        type: AssetType.Video,
        duration: 8000,
      });

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [7],
        type: AssetType.Video,
        takenBefore: new Date('2026-01-01T00:00:00Z'),
      });

      expect(result).toHaveLength(2);
      expect(result.map((r) => r.id).toSorted()).toEqual([video1.id, video2.id].toSorted());
      for (const row of result) {
        expect(row.type).toBe(AssetType.Video);
      }
    });

    it('omitting type returns both images and videos', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-10T12:00:00Z'),
        type: AssetType.Image,
        duration: null,
      });
      await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-11T12:00:00Z'),
        type: AssetType.Video,
        duration: 5000,
      });
      await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-12T12:00:00Z'),
        type: AssetType.Video,
        duration: 8000,
      });

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [7],
        takenBefore: new Date('2026-01-01T00:00:00Z'),
      });

      expect(result).toHaveLength(3);
    });

    it('returns a video with a null duration', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      const video = await seedPeriodAsset(ctx, user.id, {
        localDateTime: new Date('2023-07-10T12:00:00Z'),
        type: AssetType.Video,
        duration: null,
      });

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [7],
        takenBefore: new Date('2026-01-01T00:00:00Z'),
      });

      expect(result.map((r) => r.id)).toEqual([video.id]);
      expect(result[0].type).toBe(AssetType.Video);
      expect(result[0].duration).toBeNull();
    });

    it('includes an asset exactly on takenBefore', async () => {
      const { ctx, memoryRuleAsset } = setup();
      const { user } = await ctx.newUser();
      const takenBefore = new Date('2023-07-10T12:00:00Z');
      const asset = await seedPeriodAsset(ctx, user.id, { localDateTime: takenBefore });

      const result = await memoryRuleAsset.getMemoryAssetsForPeriod(user.id, {
        months: [7],
        takenBefore,
      });

      expect(result.map((r) => r.id)).toEqual([asset.id]);
    });
  });

  describe('getMemoryFacesForPeriod', () => {
    describe('given assets in and out of the requested months', () => {
      it('then returns only rows in the requested months, unioning multi-month filters', async () => {
        const { ctx, memoryRuleAsset } = setup();
        const { user } = await ctx.newUser();
        const person = await seedPerson(ctx, user.id, { name: 'Anna' });

        const june = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-06-10T12:00:00Z') });
        await seedFace(ctx, june.id, person.personGroupId);
        const july = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-07-10T12:00:00Z') });
        await seedFace(ctx, july.id, person.personGroupId);
        const august = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-08-10T12:00:00Z') });
        await seedFace(ctx, august.id, person.personGroupId);
        const september = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-09-10T12:00:00Z') });
        await seedFace(ctx, september.id, person.personGroupId); // excluded — wrong month

        const result = await memoryRuleAsset.getMemoryFacesForPeriod(user.id, {
          months: [6, 7, 8],
          takenBefore: new Date('2026-01-01T00:00:00Z'),
        });

        expect(result.map((r) => r.assetId).toSorted()).toEqual([june.id, july.id, august.id].toSorted());
      });
    });

    describe('given an asset with two named subjects', () => {
      it('then returns one row per (asset, person)', async () => {
        const { ctx, memoryRuleAsset } = setup();
        const { user } = await ctx.newUser();
        const asset = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-06-10T12:00:00Z') });
        const anna = await seedPerson(ctx, user.id, { name: 'Anna' });
        const ben = await seedPerson(ctx, user.id, { name: 'Ben' });
        await seedFace(ctx, asset.id, anna.personGroupId);
        await seedFace(ctx, asset.id, ben.personGroupId);

        const result = await memoryRuleAsset.getMemoryFacesForPeriod(user.id, {
          months: [6],
          takenBefore: new Date('2026-01-01T00:00:00Z'),
        });

        expect(result).toHaveLength(2);
        expect(result.map((r) => r.personName).toSorted()).toEqual(['Anna', 'Ben']);
        expect(result.every((r) => r.assetId === asset.id)).toBe(true);
      });
    });

    describe('given an asset taken after takenBefore', () => {
      it('then excludes that asset', async () => {
        const { ctx, memoryRuleAsset } = setup();
        const { user } = await ctx.newUser();
        const person = await seedPerson(ctx, user.id, { name: 'Anna' });
        const early = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-06-10T12:00:00Z') });
        await seedFace(ctx, early.id, person.personGroupId);
        const late = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2025-06-10T12:00:00Z') });
        await seedFace(ctx, late.id, person.personGroupId);

        const result = await memoryRuleAsset.getMemoryFacesForPeriod(user.id, {
          months: [6],
          takenBefore: new Date('2024-01-01T00:00:00Z'),
        });

        expect(result.map((r) => r.assetId)).toEqual([early.id]);
        expect(result[0].year).toBe(2023);
      });
    });

    describe('given an asset at a UTC month/year boundary', () => {
      it('then extracts the year in UTC', async () => {
        const { ctx, memoryRuleAsset } = setup();
        const { user } = await ctx.newUser();
        const person = await seedPerson(ctx, user.id, { name: 'Anna' });
        // Local time is Dec 31 23:30 in UTC-1, but the stored localDateTime column (interpreted
        // as a naive UTC wall-clock reading) falls on Jan 1 the next year.
        const asset = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2024-01-01T00:30:00Z') });
        await seedFace(ctx, asset.id, person.personGroupId);

        const result = await memoryRuleAsset.getMemoryFacesForPeriod(user.id, {
          months: [1],
          takenBefore: new Date('2026-01-01T00:00:00Z'),
        });

        expect(result.map((r) => r.year)).toEqual([2024]);
      });
    });

    describe('given exclusion cases', () => {
      it('excludes unnamed people, hidden people, invisible faces, soft-deleted faces, assets without a preview, soft-deleted assets, non-timeline assets, and another owner entirely; includes pets; orders by localDateTime asc', async () => {
        const { ctx, memoryRuleAsset } = setup();
        const { user } = await ctx.newUser();
        const { user: other } = await ctx.newUser();

        const unnamed = await seedPerson(ctx, user.id, { name: '' });
        const hidden = await seedPerson(ctx, user.id, { name: 'Hidden', isHidden: true });
        const normal = await seedPerson(ctx, user.id, { name: 'Zoe' });
        const pet = await seedPerson(ctx, user.id, { name: 'Rex', type: 'pet' });
        const otherOwnersPerson = await seedPerson(ctx, other.id, { name: 'Stranger' });

        // unnamed person
        const unnamedAsset = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-06-05T12:00:00Z') });
        await seedFace(ctx, unnamedAsset.id, unnamed.personGroupId);

        // hidden person
        const hiddenAsset = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-06-06T12:00:00Z') });
        await seedFace(ctx, hiddenAsset.id, hidden.personGroupId);

        // invisible face
        const invisibleFaceAsset = await seedPeriodAsset(ctx, user.id, {
          localDateTime: new Date('2023-06-07T12:00:00Z'),
        });
        await seedFace(ctx, invisibleFaceAsset.id, normal.personGroupId, { isVisible: false });

        // soft-deleted face
        const deletedFaceAsset = await seedPeriodAsset(ctx, user.id, {
          localDateTime: new Date('2023-06-08T12:00:00Z'),
        });
        await seedFace(ctx, deletedFaceAsset.id, normal.personGroupId, { deletedAt: new Date() });

        // asset without a preview file
        const noPreviewAsset = await seedPeriodAsset(ctx, user.id, {
          localDateTime: new Date('2023-06-09T12:00:00Z'),
          withPreview: false,
        });
        await seedFace(ctx, noPreviewAsset.id, normal.personGroupId);

        // soft-deleted asset
        const deletedAsset = await seedPeriodAsset(ctx, user.id, {
          localDateTime: new Date('2023-06-10T12:00:00Z'),
          deleted: true,
        });
        await seedFace(ctx, deletedAsset.id, normal.personGroupId);

        // non-timeline (archived) asset
        const archivedAsset = await seedPeriodAsset(ctx, user.id, {
          localDateTime: new Date('2023-06-11T12:00:00Z'),
          visibility: AssetVisibility.Archive,
        });
        await seedFace(ctx, archivedAsset.id, normal.personGroupId);

        // another owner's asset + person entirely
        const otherAsset = await seedPeriodAsset(ctx, other.id, { localDateTime: new Date('2023-06-12T12:00:00Z') });
        await seedFace(ctx, otherAsset.id, otherOwnersPerson.personGroupId);

        // qualifying rows, seeded out of chronological order to prove ordering
        const later = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-06-20T12:00:00Z') });
        await seedFace(ctx, later.id, normal.personGroupId);
        const earlier = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-06-15T12:00:00Z') });
        await seedFace(ctx, earlier.id, normal.personGroupId);
        const petAsset = await seedPeriodAsset(ctx, user.id, { localDateTime: new Date('2023-06-16T12:00:00Z') });
        await seedFace(ctx, petAsset.id, pet.personGroupId);

        const result = await memoryRuleAsset.getMemoryFacesForPeriod(user.id, {
          months: [6],
          takenBefore: new Date('2026-01-01T00:00:00Z'),
        });

        expect(result.map((r) => ({ assetId: r.assetId, personName: r.personName }))).toEqual([
          { assetId: earlier.id, personName: 'Zoe' },
          { assetId: petAsset.id, personName: 'Rex' },
          { assetId: later.id, personName: 'Zoe' },
        ]);
      });
    });
  });

  describe('getTimeBucket', () => {
    it('should order assets by local day first and fileCreatedAt within each day', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });

      const [{ asset: previousLocalDayAsset }, { asset: nextLocalDayEarlierAsset }, { asset: nextLocalDayLaterAsset }] =
        await Promise.all([
          ctx.newAsset({
            ownerId: user.id,
            fileCreatedAt: new Date('2026-03-09T00:30:00.000Z'),
            localDateTime: new Date('2026-03-08T22:30:00.000Z'),
          }),
          ctx.newAsset({
            ownerId: user.id,
            fileCreatedAt: new Date('2026-03-08T23:30:00.000Z'),
            localDateTime: new Date('2026-03-09T01:30:00.000Z'),
          }),
          ctx.newAsset({
            ownerId: user.id,
            fileCreatedAt: new Date('2026-03-08T23:45:00.000Z'),
            localDateTime: new Date('2026-03-09T01:45:00.000Z'),
          }),
        ]);

      await Promise.all([
        ctx.newExif({ assetId: previousLocalDayAsset.id, timeZone: 'UTC-2' }),
        ctx.newExif({ assetId: nextLocalDayEarlierAsset.id, timeZone: 'UTC+2' }),
        ctx.newExif({ assetId: nextLocalDayLaterAsset.id, timeZone: 'UTC+2' }),
      ]);

      const descendingBucket = await sut.getTimeBucket(
        '2026-03-01',
        { order: AssetOrder.Desc, userIds: [user.id], visibility: AssetVisibility.Timeline },
        auth,
      );
      expect(JSON.parse(descendingBucket.assets)).toEqual(
        expect.objectContaining({
          id: [nextLocalDayLaterAsset.id, nextLocalDayEarlierAsset.id, previousLocalDayAsset.id],
        }),
      );

      const ascendingBucket = await sut.getTimeBucket(
        '2026-03-01',
        { order: AssetOrder.Asc, userIds: [user.id], visibility: AssetVisibility.Timeline },
        auth,
      );
      expect(JSON.parse(ascendingBucket.assets)).toEqual(
        expect.objectContaining({
          id: [previousLocalDayAsset.id, nextLocalDayEarlierAsset.id, nextLocalDayLaterAsset.id],
        }),
      );
    });

    it('should order assets by originalFileName when fileCreatedAt is the same (takenAt)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });

      // create all the fake photos
      const [
        { asset: time1DSC0001Asset },
        { asset: time1DSC0002Asset },
        { asset: time2DSC0003Asset },
        { asset: time2DSC0004Asset },
      ] = await Promise.all([
        // both at 12:30AM
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-09T00:30:00.000Z'),
          localDateTime: new Date('2026-03-09T00:30:00.000Z'),
          originalFileName: 'DSC0001.jpg',
        }),
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-09T00:30:00.000Z'),
          localDateTime: new Date('2026-03-09T00:30:00.000Z'),
          originalFileName: 'DSC0002.jpg',
        }),
        // both at 1:45AM
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-09T01:45:00.000Z'),
          localDateTime: new Date('2026-03-09T01:45:00.000Z'),
          originalFileName: 'DSC0003.jpg',
        }),
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-09T01:45:00.000Z'),
          localDateTime: new Date('2026-03-09T01:45:00.000Z'),
          originalFileName: 'DSC0004.jpg',
        }),
      ]);

      // even though im not gonna do anything with these it's required!
      await Promise.all([
        ctx.newExif({ assetId: time1DSC0001Asset.id, timeZone: 'UTC+2' }),
        ctx.newExif({ assetId: time1DSC0002Asset.id, timeZone: 'UTC+2' }),
        ctx.newExif({ assetId: time2DSC0003Asset.id, timeZone: 'UTC+2' }),
        ctx.newExif({ assetId: time2DSC0004Asset.id, timeZone: 'UTC+2' }),
      ]);

      // check the values given by the bucket when descending
      const descendingBucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          order: AssetOrder.Desc,
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          orderBy: AssetOrderBy.TakenAt,
        },
        auth,
      );
      // make sure they're ordered correctly
      expect(JSON.parse(descendingBucket.assets)).toEqual(
        expect.objectContaining({
          id: [time2DSC0004Asset.id, time2DSC0003Asset.id, time1DSC0002Asset.id, time1DSC0001Asset.id],
        }),
      );

      // now do the same when ascending
      const ascendingBucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          order: AssetOrder.Asc,
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          orderBy: AssetOrderBy.TakenAt,
        },
        auth,
      );
      expect(JSON.parse(ascendingBucket.assets)).toEqual(
        expect.objectContaining({
          id: [time1DSC0001Asset.id, time1DSC0002Asset.id, time2DSC0003Asset.id, time2DSC0004Asset.id],
        }),
      );
    });

    it('should order assets by originalFileName when fileCreatedAt is the same (createdAt)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });

      // create all the fake photos
      const [
        { asset: time1DSC0001Asset },
        { asset: time1DSC0002Asset },
        { asset: time2DSC0003Asset },
        { asset: time2DSC0004Asset },
      ] = await Promise.all([
        // createdAt = uploadedAt, fileCreatedAt = file metadata
        // both at 12:30AM
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-09T00:30:00.000Z'),
          localDateTime: new Date('2026-03-09T00:30:00.000Z'),
          createdAt: new Date('2026-03-09T00:30:00.000Z'),
          originalFileName: 'DSC0001.jpg',
        }),
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-09T00:30:00.000Z'),
          localDateTime: new Date('2026-03-09T00:30:00.000Z'),
          createdAt: new Date('2026-03-09T00:30:00.000Z'),
          originalFileName: 'DSC0002.jpg',
        }),
        // both at 1:45AM
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-09T01:45:00.000Z'),
          localDateTime: new Date('2026-03-09T01:45:00.000Z'),
          createdAt: new Date('2026-03-09T01:45:00.000Z'),
          originalFileName: 'DSC0003.jpg',
        }),
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-09T01:45:00.000Z'),
          localDateTime: new Date('2026-03-09T01:45:00.000Z'),
          createdAt: new Date('2026-03-09T01:45:00.000Z'),
          originalFileName: 'DSC0004.jpg',
        }),
      ]);

      // even though im not gonna do anything with these it's required!
      await Promise.all([
        ctx.newExif({ assetId: time1DSC0001Asset.id, timeZone: 'UTC+2' }),
        ctx.newExif({ assetId: time1DSC0002Asset.id, timeZone: 'UTC+2' }),
        ctx.newExif({ assetId: time2DSC0003Asset.id, timeZone: 'UTC+2' }),
        ctx.newExif({ assetId: time2DSC0004Asset.id, timeZone: 'UTC+2' }),
      ]);

      // check the values given by the bucket when descending
      const descendingBucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          order: AssetOrder.Desc,
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          orderBy: AssetOrderBy.CreatedAt,
        },
        auth,
      );
      // make sure they're ordered correctly
      expect(JSON.parse(descendingBucket.assets)).toEqual(
        expect.objectContaining({
          id: [time2DSC0004Asset.id, time2DSC0003Asset.id, time1DSC0002Asset.id, time1DSC0001Asset.id],
        }),
      );

      // now do the same when ascending
      const ascendingBucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          order: AssetOrder.Asc,
          userIds: [user.id],
          visibility: AssetVisibility.Timeline,
          orderBy: AssetOrderBy.CreatedAt,
        },
        auth,
      );
      expect(JSON.parse(ascendingBucket.assets)).toEqual(
        expect.objectContaining({
          id: [time1DSC0001Asset.id, time1DSC0002Asset.id, time2DSC0003Asset.id, time2DSC0004Asset.id],
        }),
      );
    });

    it('filters bucket assets by description (accent/case-insensitive substring)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });

      const [{ asset: match }, { asset: other }] = await Promise.all([
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-08T12:00:00.000Z'),
          localDateTime: new Date('2026-03-08T12:00:00.000Z'),
        }),
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-08T13:00:00.000Z'),
          localDateTime: new Date('2026-03-08T13:00:00.000Z'),
        }),
      ]);
      await Promise.all([
        ctx.newExif({ assetId: match.id, description: 'A lovely beach sunset', timeZone: 'UTC' }),
        ctx.newExif({ assetId: other.id, description: 'Mountain hike', timeZone: 'UTC' }),
      ]);

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        { userIds: [user.id], visibility: AssetVisibility.Timeline, description: 'BEACH' },
        auth,
      );
      expect(JSON.parse(bucket.assets).id).toEqual([match.id]);
    });

    it('filters bucket assets by originalFileName (accent/case-insensitive substring)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });

      const [{ asset: match }, { asset: other }] = await Promise.all([
        ctx.newAsset({
          ownerId: user.id,
          originalFileName: 'IMG_beach_0001.jpg',
          fileCreatedAt: new Date('2026-03-08T12:00:00.000Z'),
          localDateTime: new Date('2026-03-08T12:00:00.000Z'),
        }),
        ctx.newAsset({
          ownerId: user.id,
          originalFileName: 'IMG_forest_0002.jpg',
          fileCreatedAt: new Date('2026-03-08T13:00:00.000Z'),
          localDateTime: new Date('2026-03-08T13:00:00.000Z'),
        }),
      ]);
      await Promise.all([
        ctx.newExif({ assetId: match.id, timeZone: 'UTC' }),
        ctx.newExif({ assetId: other.id, timeZone: 'UTC' }),
      ]);

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        { userIds: [user.id], visibility: AssetVisibility.Timeline, originalFileName: 'BEACH' },
        auth,
      );
      expect(JSON.parse(bucket.assets).id).toEqual([match.id]);
    });

    it('filters bucket assets by ocr text', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });

      const [{ asset: match }, { asset: other }] = await Promise.all([
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-08T12:00:00.000Z'),
          localDateTime: new Date('2026-03-08T12:00:00.000Z'),
        }),
        ctx.newAsset({
          ownerId: user.id,
          fileCreatedAt: new Date('2026-03-08T13:00:00.000Z'),
          localDateTime: new Date('2026-03-08T13:00:00.000Z'),
        }),
      ]);
      await Promise.all([
        ctx.newExif({ assetId: match.id, timeZone: 'UTC' }),
        ctx.newExif({ assetId: other.id, timeZone: 'UTC' }),
      ]);
      await ctx.database
        .insertInto('ocr_search')
        .values({ assetId: match.id, text: 'Total amount due invoice receipt' })
        .execute();

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        { userIds: [user.id], visibility: AssetVisibility.Timeline, ocr: 'invoice receipt' },
        auth,
      );
      expect(JSON.parse(bucket.assets).id).toEqual([match.id]);
    });

    it('projects isImage and ratio for matched assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });

      const { asset } = await ctx.newAsset({
        ownerId: user.id,
        type: AssetType.Image,
        fileCreatedAt: new Date('2026-03-08T12:00:00.000Z'),
        localDateTime: new Date('2026-03-08T12:00:00.000Z'),
      });
      await ctx.newExif({ assetId: asset.id, timeZone: 'UTC' });

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        { userIds: [user.id], visibility: AssetVisibility.Timeline },
        auth,
      );
      const parsed = JSON.parse(bucket.assets);
      expect(parsed.id).toEqual([asset.id]);
      expect(parsed.isImage).toEqual([true]);
    });

    it('reports isFavorite from the asset_favorite overlay for the requesting user (#763, E24)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });

      const { asset } = await ctx.newAsset({
        ownerId: user.id,
        type: AssetType.Image,
        fileCreatedAt: new Date('2026-03-08T12:00:00.000Z'),
        localDateTime: new Date('2026-03-08T12:00:00.000Z'),
      });
      await ctx.newExif({ assetId: asset.id, timeZone: 'UTC' });

      // Insert the overlay row directly (bypassing the write path, which is unchanged in this
      // slice) so the read is exercised against the overlay in isolation from asset.isFavorite,
      // which is never set here and stays at its default `false`.
      await ctx.database.insertInto('asset_favorite').values({ userId: user.id, assetId: asset.id }).execute();

      const withFavorite = await sut.getTimeBucket(
        '2026-03-01',
        { userIds: [user.id], visibility: AssetVisibility.Timeline },
        auth,
      );
      expect(JSON.parse(withFavorite.assets).isFavorite).toEqual([true]);

      // Flip via the overlay only, and confirm the projection follows it (not a stale column read).
      await ctx.database
        .deleteFrom('asset_favorite')
        .where('userId', '=', user.id)
        .where('assetId', '=', asset.id)
        .execute();

      const withoutFavorite = await sut.getTimeBucket(
        '2026-03-01',
        { userIds: [user.id], visibility: AssetVisibility.Timeline },
        auth,
      );
      expect(JSON.parse(withoutFavorite.assets).isFavorite).toEqual([false]);
    });
  });

  describe('getStatistics', () => {
    it('counts only the callers own asset_favorite overlay rows (#763, E22)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();

      const { asset: assetX } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
      await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });

      await ctx.database.insertInto('asset_favorite').values({ userId: user.id, assetId: assetX.id }).execute();

      const stats = await sut.getStatistics(user.id, { isFavorite: true });
      expect(stats[AssetType.Image]).toEqual(1);

      const nonFavoriteStats = await sut.getStatistics(user.id, { isFavorite: false });
      expect(nonFavoriteStats[AssetType.Image]).toEqual(1);
    });
  });

  describe('upsertExif', () => {
    it('should replace stored audio metadata on a second extraction', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });

      await sut.upsertExif({
        exif: { assetId: asset.id, description: 'first' },
        audio: audioRow(asset.id, 2),
        lockedPropertiesBehavior: 'skip',
      });
      await sut.upsertExif({
        exif: { assetId: asset.id, description: 'second' },
        audio: audioRow(asset.id, 1),
        lockedPropertiesBehavior: 'skip',
      });

      await expect(
        ctx.database.selectFrom('asset_audio').selectAll().where('assetId', '=', asset.id).executeTakeFirstOrThrow(),
      ).resolves.toEqual(audioRow(asset.id, 1));
    });

    it('should replace stored video metadata on a second extraction', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });

      await sut.upsertExif({
        exif: { assetId: asset.id, description: 'first' },
        video: videoRow(asset.id, 2),
        lockedPropertiesBehavior: 'skip',
      });
      await sut.upsertExif({
        exif: { assetId: asset.id, description: 'second' },
        video: videoRow(asset.id, 1),
        lockedPropertiesBehavior: 'skip',
      });

      await expect(
        ctx.database.selectFrom('asset_video').selectAll().where('assetId', '=', asset.id).executeTakeFirstOrThrow(),
      ).resolves.toEqual(videoRow(asset.id, 1));
    });

    it('should replace stored keyframe metadata on a second extraction', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });

      await sut.upsertExif({
        exif: { assetId: asset.id, description: 'first' },
        keyframes: keyframeRow(asset.id, 2),
        lockedPropertiesBehavior: 'skip',
      });
      await sut.upsertExif({
        exif: { assetId: asset.id, description: 'second' },
        keyframes: keyframeRow(asset.id, 1),
        lockedPropertiesBehavior: 'skip',
      });

      await expect(
        ctx.database.selectFrom('asset_keyframe').selectAll().where('assetId', '=', asset.id).executeTakeFirstOrThrow(),
      ).resolves.toEqual(keyframeRow(asset.id, 1));
    });

    it('should store a video bitrate above the signed 32-bit integer range', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const video = { ...videoRow(asset.id, 1), bitrate: POSTGRES_INT_MAX + 1 };

      await sut.upsertExif({
        exif: { assetId: asset.id, description: 'first' },
        video,
        lockedPropertiesBehavior: 'skip',
      });

      await expect(
        ctx.database.selectFrom('asset_video').selectAll().where('assetId', '=', asset.id).executeTakeFirstOrThrow(),
      ).resolves.toEqual(video);
    });

    it.each([
      { pts: [POSTGRES_INT_MAX + 1] },
      { accDuration: [POSTGRES_INT_MAX + 1] },
      { ownDuration: [POSTGRES_INT_MAX + 1] },
      { totalDuration: POSTGRES_INT_MAX + 1 },
    ])('should store keyframe %j above the signed 32-bit integer range', async (columnAboveIntegerRange) => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const keyframes = { ...keyframeRow(asset.id, 1), ...columnAboveIntegerRange };

      await sut.upsertExif({
        exif: { assetId: asset.id, description: 'first' },
        keyframes,
        lockedPropertiesBehavior: 'skip',
      });

      await expect(
        ctx.database.selectFrom('asset_keyframe').selectAll().where('assetId', '=', asset.id).executeTakeFirstOrThrow(),
      ).resolves.toEqual(keyframes);
    });

    // A probe that could not read a stream sends no object at all, and that must
    // not be read as "delete what is already known".
    it('should leave stored media metadata alone when an extraction omits it', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });

      await sut.upsertExif({
        exif: { assetId: asset.id, description: 'first' },
        audio: audioRow(asset.id, 2),
        lockedPropertiesBehavior: 'skip',
      });
      await sut.upsertExif({
        exif: { assetId: asset.id, description: 'second' },
        lockedPropertiesBehavior: 'skip',
      });

      await expect(
        ctx.database.selectFrom('asset_audio').selectAll().where('assetId', '=', asset.id).executeTakeFirstOrThrow(),
      ).resolves.toEqual(audioRow(asset.id, 2));
    });
    it('should append to locked columns', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({
        assetId: asset.id,
        dateTimeOriginal: '2023-11-19T18:11:00',
        lockedProperties: ['dateTimeOriginal'],
      });

      await expect(
        ctx.database
          .selectFrom('asset_exif')
          .select('lockedProperties')
          .where('assetId', '=', asset.id)
          .executeTakeFirstOrThrow(),
      ).resolves.toEqual({ lockedProperties: ['dateTimeOriginal'] });

      await sut.upsertExif({
        exif: { assetId: asset.id, lockedProperties: ['description'] },
        lockedPropertiesBehavior: 'append',
      });

      await expect(
        ctx.database
          .selectFrom('asset_exif')
          .select('lockedProperties')
          .where('assetId', '=', asset.id)
          .executeTakeFirstOrThrow(),
      ).resolves.toEqual({ lockedProperties: ['description', 'dateTimeOriginal'] });
    });

    it('should deduplicate locked columns', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({
        assetId: asset.id,
        dateTimeOriginal: '2023-11-19T18:11:00',
        lockedProperties: ['dateTimeOriginal', 'description'],
      });

      await expect(
        ctx.database
          .selectFrom('asset_exif')
          .select('lockedProperties')
          .where('assetId', '=', asset.id)
          .executeTakeFirstOrThrow(),
      ).resolves.toEqual({ lockedProperties: ['dateTimeOriginal', 'description'] });

      await sut.upsertExif({
        exif: { assetId: asset.id, lockedProperties: ['description'] },
        lockedPropertiesBehavior: 'append',
      });

      await expect(
        ctx.database
          .selectFrom('asset_exif')
          .select('lockedProperties')
          .where('assetId', '=', asset.id)
          .executeTakeFirstOrThrow(),
      ).resolves.toEqual({ lockedProperties: ['description', 'dateTimeOriginal'] });
    });
  });

  describe('stale asset job writes', () => {
    it('should ignore job status upserts for assets deleted by another worker', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });

      await sut.remove(asset);

      await expect(sut.upsertJobStatus({ assetId: asset.id, metadataExtractedAt: new Date() })).resolves.toBe(
        undefined,
      );
      await expect(
        ctx.database
          .selectFrom('asset_job_status')
          .select('assetId')
          .where('assetId', '=', asset.id)
          .executeTakeFirst(),
      ).resolves.toBeUndefined();
    });

    it('should ignore file upserts for assets deleted by another worker', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });

      await sut.remove(asset);

      await expect(
        sut.upsertFile({ assetId: asset.id, type: AssetFileType.Preview, path: 'preview.jpg' }),
      ).resolves.toBe(undefined);
      await expect(
        ctx.database.selectFrom('asset_file').select('assetId').where('assetId', '=', asset.id).executeTakeFirst(),
      ).resolves.toBeUndefined();
    });

    it('should keep valid job status upserts when a bulk write includes a deleted asset', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset: deletedAsset } = await ctx.newAsset({ ownerId: user.id });
      const { asset: existingAsset } = await ctx.newAsset({ ownerId: user.id });
      const metadataExtractedAt = new Date();

      await sut.remove(deletedAsset);

      await expect(
        sut.upsertJobStatus(
          { assetId: deletedAsset.id, metadataExtractedAt },
          { assetId: existingAsset.id, metadataExtractedAt },
        ),
      ).resolves.toBe(undefined);
      await expect(
        ctx.database
          .selectFrom('asset_job_status')
          .select(['assetId', 'metadataExtractedAt'])
          .where('assetId', '=', existingAsset.id)
          .executeTakeFirst(),
      ).resolves.toEqual({ assetId: existingAsset.id, metadataExtractedAt });
    });

    it('should keep valid file upserts when a bulk write includes a deleted asset', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset: deletedAsset } = await ctx.newAsset({ ownerId: user.id });
      const { asset: existingAsset } = await ctx.newAsset({ ownerId: user.id });

      await sut.remove(deletedAsset);

      await expect(
        sut.upsertFiles([
          { assetId: deletedAsset.id, type: AssetFileType.Preview, path: 'deleted-preview.jpg' },
          { assetId: existingAsset.id, type: AssetFileType.Preview, path: 'existing-preview.jpg' },
        ]),
      ).resolves.toBe(undefined);
      await expect(
        ctx.database
          .selectFrom('asset_file')
          .select(['assetId', 'path'])
          .where('assetId', '=', existingAsset.id)
          .executeTakeFirst(),
      ).resolves.toEqual({ assetId: existingAsset.id, path: 'existing-preview.jpg' });
    });
  });

  describe('unlockProperties', () => {
    it('should unlock one property', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({
        assetId: asset.id,
        dateTimeOriginal: '2023-11-19T18:11:00',
        lockedProperties: ['dateTimeOriginal', 'description'],
      });

      await expect(
        ctx.database
          .selectFrom('asset_exif')
          .select('lockedProperties')
          .where('assetId', '=', asset.id)
          .executeTakeFirstOrThrow(),
      ).resolves.toEqual({ lockedProperties: ['dateTimeOriginal', 'description'] });

      await sut.unlockProperties(asset.id, { dateTimeOriginal: '2023-11-19T18:11:00' });

      await expect(
        ctx.database
          .selectFrom('asset_exif')
          .select('lockedProperties')
          .where('assetId', '=', asset.id)
          .executeTakeFirstOrThrow(),
      ).resolves.toEqual({ lockedProperties: ['description'] });
    });

    it('should unlock all properties', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.newExif({
        assetId: asset.id,
        dateTimeOriginal: '2023-11-19T18:11:00',
        lockedProperties: ['dateTimeOriginal', 'description'],
      });

      await expect(
        ctx.database
          .selectFrom('asset_exif')
          .select('lockedProperties')
          .where('assetId', '=', asset.id)
          .executeTakeFirstOrThrow(),
      ).resolves.toEqual({ lockedProperties: ['dateTimeOriginal', 'description'] });

      await sut.unlockProperties(asset.id, { description: '', dateTimeOriginal: '2023-11-19T18:11:00' });

      await expect(
        ctx.database
          .selectFrom('asset_exif')
          .select('lockedProperties')
          .where('assetId', '=', asset.id)
          .executeTakeFirstOrThrow(),
      ).resolves.toEqual({ lockedProperties: null });
    });
  });

  describe('findLivePhotoMatch', () => {
    type LibraryKind = 'upload' | 'external' | 'other external';

    const setupLivePhoto = async ({ still, motion }: { still: LibraryKind; motion: LibraryKind }) => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const newLibrary = () =>
        ctx
          .get(LibraryRepository)
          .create({ ownerId: user.id, name: 'library', importPaths: [], exclusionPatterns: [] });
      const [external, otherExternal] = await Promise.all([newLibrary(), newLibrary()]);
      const libraryIds = { upload: null, external: external.id, 'other external': otherExternal.id };
      const livePhotoCID = 'live-photo-cid';

      const [{ asset: stillAsset }, { asset: motionAsset }] = await Promise.all([
        ctx.newAsset({ ownerId: user.id, type: AssetType.Image, libraryId: libraryIds[still] }),
        ctx.newAsset({ ownerId: user.id, type: AssetType.Video, libraryId: libraryIds[motion] }),
      ]);
      await Promise.all([
        ctx.newExif({ assetId: stillAsset.id, livePhotoCID }),
        ctx.newExif({ assetId: motionAsset.id, livePhotoCID }),
      ]);

      const match = await sut.findLivePhotoMatch({
        ownerId: user.id,
        libraryId: libraryIds[still],
        livePhotoCID,
        otherAssetId: stillAsset.id,
        type: AssetType.Video,
      });

      return { match, motionAsset };
    };

    it.each<LibraryKind>(['upload', 'external'])(
      'should match a motion video in the same %s library',
      async (library) => {
        const { match, motionAsset } = await setupLivePhoto({ still: library, motion: library });

        expect(match).toEqual({ id: motionAsset.id, ownerId: motionAsset.ownerId });
      },
    );

    it.each<{ still: LibraryKind; motion: LibraryKind }>([
      { still: 'upload', motion: 'external' },
      { still: 'external', motion: 'upload' },
      { still: 'external', motion: 'other external' },
    ])('should not match a still in the $still library to a motion video in the $motion library', async (libraries) => {
      const { match } = await setupLivePhoto(libraries);

      expect(match).toBeUndefined();
    });
  });

  describe('createAll', () => {
    it('should return an empty array when given an empty input', async () => {
      const { sut } = setup();
      await expect(sut.createAll([])).resolves.toStrictEqual([]);
    });
  });

  describe('people filters use AND semantics', () => {
    it('requires every selected person for time bucket assets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });
      const { person: alice } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
      const { person: bob } = await ctx.newPerson({ ownerId: user.id, name: 'Bob' });

      await createTimelineAssetWithPeople(ctx, user.id, [alice.personGroupId]);
      await createTimelineAssetWithPeople(ctx, user.id, [bob.personGroupId]);
      const both = await createTimelineAssetWithPeople(ctx, user.id, [alice.personGroupId, bob.personGroupId]);

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          userIds: [user.id],
          personIds: [alice.personGroupId, bob.personGroupId],
          visibility: AssetVisibility.Timeline,
        },
        auth,
      );

      const assets = JSON.parse(bucket.assets) as TimeBucketAssets;
      expect(assets.id).toEqual([both.id]);
    });

    it('treats duplicate selected person ids as one selected person', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });
      const { person: alice } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
      const asset = await createTimelineAssetWithPeople(ctx, user.id, [alice.personGroupId]);

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          userIds: [user.id],
          personIds: [alice.personGroupId, alice.personGroupId],
          visibility: AssetVisibility.Timeline,
        },
        auth,
      );

      const assets = JSON.parse(bucket.assets) as TimeBucketAssets;
      expect(assets.id).toEqual([asset.id]);
    });

    it('requires every selected space person for time bucket assets', async () => {
      const { ctx, sut } = setup();
      const sharedSpaceRepo = ctx.get(SharedSpaceRepository);
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const bucketDate = new Date('2026-03-15T12:00:00.000Z');

      const aliceOnly = await createTimelineAssetWithPeople(ctx, user.id, [], bucketDate);
      const bobOnly = await createTimelineAssetWithPeople(ctx, user.id, [], bucketDate);
      const both = await createTimelineAssetWithPeople(ctx, user.id, [], bucketDate);

      const { assetFace: aliceOnlyFace } = await ctx.newAssetFace({ assetId: aliceOnly.id, isVisible: true });
      const { assetFace: bobOnlyFace } = await ctx.newAssetFace({ assetId: bobOnly.id, isVisible: true });
      const { assetFace: bothAliceFace } = await ctx.newAssetFace({ assetId: both.id, isVisible: true });
      const { assetFace: bothBobFace } = await ctx.newAssetFace({ assetId: both.id, isVisible: true });

      const alice = await sharedSpaceRepo.createPerson({
        spaceId: space.id,
        name: 'Alice',
        representativeFaceId: aliceOnlyFace.id,
        type: 'person',
      });
      const bob = await sharedSpaceRepo.createPerson({
        spaceId: space.id,
        name: 'Bob',
        representativeFaceId: bobOnlyFace.id,
        type: 'person',
      });
      await sharedSpaceRepo.addPersonFaces(
        [
          { personId: alice.id, assetFaceId: aliceOnlyFace.id },
          { personId: bob.id, assetFaceId: bobOnlyFace.id },
          { personId: alice.id, assetFaceId: bothAliceFace.id },
          { personId: bob.id, assetFaceId: bothBobFace.id },
        ],
        { skipRecount: true },
      );

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          userIds: [user.id],
          spacePersonIds: [alice.id, bob.id],
          visibility: AssetVisibility.Timeline,
        },
        auth,
      );

      const assets = JSON.parse(bucket.assets) as TimeBucketAssets;
      expect(assets.id).toEqual([both.id]);
    });

    it('treats duplicate selected space person ids as one selected space person', async () => {
      const { ctx, sut } = setup();
      const sharedSpaceRepo = ctx.get(SharedSpaceRepository);
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });
      const { space } = await ctx.newSharedSpace({ createdById: user.id });
      const asset = await createTimelineAssetWithPeople(ctx, user.id, []);
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, isVisible: true });
      const alice = await sharedSpaceRepo.createPerson({
        spaceId: space.id,
        name: 'Alice',
        representativeFaceId: assetFace.id,
        type: 'person',
      });
      await sharedSpaceRepo.addPersonFaces([{ personId: alice.id, assetFaceId: assetFace.id }], { skipRecount: true });

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          userIds: [user.id],
          spacePersonIds: [alice.id, alice.id],
          visibility: AssetVisibility.Timeline,
        },
        auth,
      );

      const assets = JSON.parse(bucket.assets) as TimeBucketAssets;
      expect(assets.id).toEqual([asset.id]);
    });

    it('requires every selected identity for time bucket assets', async () => {
      const { ctx, sut } = setup();
      const faceIdentityRepository = ctx.get(FaceIdentityRepository);
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });
      const { person: alice } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
      const { person: bob } = await ctx.newPerson({ ownerId: user.id, name: 'Bob' });
      const aliceIdentity = await faceIdentityRepository.ensurePersonIdentity(alice.personGroupId);
      const bobIdentity = await faceIdentityRepository.ensurePersonIdentity(bob.personGroupId);

      const aliceOnly = await createTimelineAssetWithPeople(ctx, user.id, [], new Date('2026-03-15T12:00:00.000Z'));
      const bobOnly = await createTimelineAssetWithPeople(ctx, user.id, [], new Date('2026-03-15T12:00:00.000Z'));
      const both = await createTimelineAssetWithPeople(ctx, user.id, [], new Date('2026-03-15T12:00:00.000Z'));

      const { assetFace: aliceOnlyFace } = await ctx.newAssetFace({
        assetId: aliceOnly.id,
        personGroupId: alice.personGroupId,
      });
      const { assetFace: bobOnlyFace } = await ctx.newAssetFace({
        assetId: bobOnly.id,
        personGroupId: bob.personGroupId,
      });
      const { assetFace: bothAliceFace } = await ctx.newAssetFace({
        assetId: both.id,
        personGroupId: alice.personGroupId,
      });
      const { assetFace: bothBobFace } = await ctx.newAssetFace({ assetId: both.id, personGroupId: bob.personGroupId });

      await faceIdentityRepository.linkFace({
        assetFaceId: aliceOnlyFace.id,
        identityId: aliceIdentity.id,
        source: 'manual',
      });
      await faceIdentityRepository.linkFace({
        assetFaceId: bobOnlyFace.id,
        identityId: bobIdentity.id,
        source: 'manual',
      });
      await faceIdentityRepository.linkFace({
        assetFaceId: bothAliceFace.id,
        identityId: aliceIdentity.id,
        source: 'manual',
      });
      await faceIdentityRepository.linkFace({
        assetFaceId: bothBobFace.id,
        identityId: bobIdentity.id,
        source: 'manual',
      });

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          userIds: [user.id],
          identityIds: [aliceIdentity.id, bobIdentity.id],
          visibility: AssetVisibility.Timeline,
        },
        auth,
      );

      const assets = JSON.parse(bucket.assets) as TimeBucketAssets;
      expect(assets.id).toEqual([both.id]);
    });

    it('treats duplicate selected identity ids as one selected identity', async () => {
      const { ctx, sut } = setup();
      const faceIdentityRepository = ctx.get(FaceIdentityRepository);
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });
      const { person: alice } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
      const identity = await faceIdentityRepository.ensurePersonIdentity(alice.personGroupId);
      const asset = await createTimelineAssetWithPeople(ctx, user.id, []);
      const { assetFace } = await ctx.newAssetFace({
        assetId: asset.id,
        personGroupId: alice.personGroupId,
        isVisible: true,
      });
      await faceIdentityRepository.linkFace({ assetFaceId: assetFace.id, identityId: identity.id, source: 'manual' });

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          userIds: [user.id],
          identityIds: [identity.id, identity.id],
          visibility: AssetVisibility.Timeline,
        },
        auth,
      );

      const assets = JSON.parse(bucket.assets) as TimeBucketAssets;
      expect(assets.id).toEqual([asset.id]);
    });

    it('counts multiple visible faces for the same person as one selected person', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });
      const { person: alice } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
      const { person: bob } = await ctx.newPerson({ ownerId: user.id, name: 'Bob' });
      const asset = await createTimelineAssetWithPeople(ctx, user.id, [
        alice.personGroupId,
        alice.personGroupId,
        bob.personGroupId,
      ]);

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          userIds: [user.id],
          personIds: [alice.personGroupId, bob.personGroupId],
          visibility: AssetVisibility.Timeline,
        },
        auth,
      );

      const assets = JSON.parse(bucket.assets) as TimeBucketAssets;
      expect(assets.id).toEqual([asset.id]);
    });

    it('requires every selected person when counting time buckets', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { person: alice } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
      const { person: bob } = await ctx.newPerson({ ownerId: user.id, name: 'Bob' });

      await createTimelineAssetWithPeople(ctx, user.id, [alice.personGroupId]);
      await createTimelineAssetWithPeople(ctx, user.id, [bob.personGroupId]);
      await createTimelineAssetWithPeople(ctx, user.id, [alice.personGroupId, bob.personGroupId]);

      await expect(
        sut.getTimeBuckets(
          {
            userIds: [user.id],
            personIds: [alice.personGroupId, bob.personGroupId],
            visibility: AssetVisibility.Timeline,
          },
          factory.auth({ user: { id: user.id } }),
        ),
      ).resolves.toEqual([expect.objectContaining({ count: 1, timeBucket: '2026-03-01' })]);
    });
  });

  describe('getTimeBucket — tag navigation with shared-space access (issue #647)', () => {
    it('returns an owner-tagged asset to a member only when the shared-space scope is included', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const memberAuth = factory.auth({ user: { id: member.id } });
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });

      // Owner tags their own asset and shares it into the space the member belongs to.
      const asset = await createTimelineAssetWithPeople(ctx, owner.id, []);
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
      // upsertValue (not create) so tag_closure is populated — the tag-id timeline filter
      // (withAnyTagId) joins through tag_closure, matching production's tag creation path.
      const tag = await ctx.get(TagRepository).upsertValue({ userId: owner.id, value: 'family' });
      await ctx.newTagAsset({ tagIds: [tag.id], assetIds: [asset.id] });

      // Mirrors what the tags page now sends for a non-admin member (own + shared-space
      // assets, tag-filtered): the owner's tagged asset must show up.
      const withSpace = await sut.getTimeBucket(
        '2026-03-01',
        {
          userIds: [member.id],
          timelineSpaceIds: [space.id],
          tagIds: [tag.id],
          visibility: AssetVisibility.Timeline,
        },
        memberAuth,
      );
      expect((JSON.parse(withSpace.assets) as TimeBucketAssets).id).toEqual([asset.id]);

      // Without the shared-space scope the member only sees their own assets — none here.
      const ownOnly = await sut.getTimeBucket(
        '2026-03-01',
        { userIds: [member.id], tagIds: [tag.id], visibility: AssetVisibility.Timeline },
        memberAuth,
      );
      expect((JSON.parse(ownOnly.assets) as TimeBucketAssets).id ?? []).not.toContain(asset.id);
    });
  });

  // C5 investigation resolved SAFE: the album arm is not a divergence surface for trash/stack —
  // both are filtered/collapsed once at the `asset` root (withTimeBucketAssetFilters), uniformly
  // across every arm (direct / library / album), matching the normal (non-space) album grid which
  // uses the same getTimeBucket `albumId` path. Pin it so a future album-arm rewrite can't silently
  // start over/under-surfacing trashed or stacked album assets in the space timeline.
  describe('getTimeBucket — C5 album-arm trash + stack parity', () => {
    it('a soft-deleted album asset drops out of the space timeline bucket (album-linked-into-space path)', async () => {
      const { ctx, sut } = setup();
      const sharedSpaceRepo = ctx.get(SharedSpaceRepository);
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const memberAuth = factory.auth({ user: { id: member.id } });
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });

      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'C5TrashParityAlbum' });
      const bucketDate = new Date('2026-04-15T12:00:00.000Z');
      const alive = await createTimelineAsset(ctx, owner.id, bucketDate);
      const trashed = await createTimelineAsset(ctx, owner.id, bucketDate, { deletedAt: new Date() });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: alive.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: trashed.id });
      await sharedSpaceRepo.addAlbum({ spaceId: space.id, albumId: album.id, addedById: owner.id });

      const bucket = await sut.getTimeBucket(
        '2026-04-01',
        {
          userIds: [member.id],
          timelineSpaceIds: [space.id],
          visibility: AssetVisibility.Timeline,
        },
        memberAuth,
      );

      const ids = (JSON.parse(bucket.assets) as TimeBucketAssets).id ?? [];
      expect(ids).toContain(alive.id);
      expect(ids).not.toContain(trashed.id);
    });

    it('collapses a stacked child album asset in the space timeline bucket, matching the normal album grid', async () => {
      const { ctx, sut } = setup();
      const sharedSpaceRepo = ctx.get(SharedSpaceRepository);
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const ownerAuth = factory.auth({ user: { id: owner.id } });
      const memberAuth = factory.auth({ user: { id: member.id } });
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });

      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'C5StackParityAlbum' });
      const bucketDate = new Date('2026-04-15T12:00:00.000Z');
      const primary = await createTimelineAsset(ctx, owner.id, bucketDate);
      const child = await createTimelineAsset(ctx, owner.id, bucketDate);
      await ctx.newAlbumAsset({ albumId: album.id, assetId: primary.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: child.id });
      await ctx.newStack({ ownerId: owner.id }, [primary.id, child.id]);
      await sharedSpaceRepo.addAlbum({ spaceId: space.id, albumId: album.id, addedById: owner.id });

      // Space timeline bucket (album-linked-into-space path), requested by a non-owner member —
      // isolates the album arm since the member owns nothing directly.
      const spaceBucket = await sut.getTimeBucket(
        '2026-04-01',
        {
          userIds: [member.id],
          timelineSpaceIds: [space.id],
          visibility: AssetVisibility.Timeline,
          withStacked: true,
        },
        memberAuth,
      );
      const spaceIds = (JSON.parse(spaceBucket.assets) as TimeBucketAssets).id ?? [];

      // Normal (non-space) album grid for the identical fixture.
      const albumBucket = await sut.getTimeBucket(
        '2026-04-01',
        {
          userIds: [owner.id],
          albumId: album.id,
          visibility: AssetVisibility.Timeline,
          withStacked: true,
        },
        ownerAuth,
      );
      const albumIds = (JSON.parse(albumBucket.assets) as TimeBucketAssets).id ?? [];

      expect(spaceIds).toEqual([primary.id]);
      expect(spaceIds).not.toContain(child.id);
      expect(albumIds).toEqual(spaceIds);
    });
  });

  // H1 belt-and-suspenders: timeline.service.ts's timeBucketChecks already rejects
  // isTrashed=true on an albumId browse at the service boundary (Slice 1 / H1). This test calls
  // the repository directly with an options shape that can only reach it if that guard is
  // bypassed, proving the album arm's own `deletedAt IS NULL` gate holds independently.
  describe('getTimeBucket — album arm trash gate belt-and-suspenders (Slice 1 / H1)', () => {
    it('never surfaces a trashed album asset via the explicit albumId arm, even with isTrashed=true', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { result: album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'H1BeltAlbum' });
      const bucketDate = new Date('2026-04-15T12:00:00.000Z');
      const alive = await createTimelineAsset(ctx, owner.id, bucketDate);
      const trashed = await createTimelineAsset(ctx, owner.id, bucketDate, { deletedAt: new Date() });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: alive.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: trashed.id });

      const ownerAuth = factory.auth({ user: { id: owner.id } });

      const bucket = await sut.getTimeBucket(
        '2026-04-01',
        {
          userIds: [owner.id],
          albumId: album.id,
          visibility: AssetVisibility.Timeline,
          isTrashed: true,
        },
        ownerAuth,
      );

      const ids = (JSON.parse(bucket.assets) as TimeBucketAssets).id ?? [];
      // The top-level isTrashed ternary already excludes `alive` (no deletedAt); the album arm's
      // own gate must ALSO exclude `trashed` — pre-fix, the album arm had no deletedAt condition,
      // so `trashed` alone satisfied `deletedAt IS NOT NULL AND album_asset match`, leaking it.
      expect(ids).toEqual([]);
    });
  });

  // #867: the Explore "Places" strip is fed by getAssetIdByCity, which only ever looked at
  // `asset.ownerId`. A space viewer therefore got no tile for a city that exists only on assets
  // shared with them, even though the same city showed up in the location filter and the filtered
  // timeline returned those assets. Each test runs on its own database because the `cities` CTE
  // and the `maxFields` limit are global — a city left behind by another test in this file would
  // otherwise compete for the limited slots.
  describe('getAssetIdByCity — shared-space scope (issue #867)', () => {
    const exploreOptions = { minAssetsPerField: 1, maxFields: 12 };

    it('surfaces a city that only exists on an asset shared directly into a timeline-enabled space', async () => {
      const { ctx, sut } = setup(await getKyselyDB());
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });

      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newExif({ assetId: asset.id, city: 'Reykjavik' });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });

      const withSpace = await sut.getAssetIdByCity(member.id, {
        ...exploreOptions,
        timelineSpaceIds: [space.id],
      });
      expect(withSpace.items).toEqual([{ value: 'Reykjavik', data: asset.id }]);

      // Without the space scope the member is back to their own (empty) library.
      const ownOnly = await sut.getAssetIdByCity(member.id, exploreOptions);
      expect(ownOnly.items).toEqual([]);
    });

    it('surfaces a city from an album linked into the space, and hides it when the link is off-timeline', async () => {
      const { ctx, sut } = setup(await getKyselyDB());
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });

      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newExif({ assetId: asset.id, city: 'Reykjavik' });
      const { result: album } = await ctx.newAlbum({ ownerId: owner.id }, [asset.id]);
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, showInTimeline: true });

      const shown = await sut.getAssetIdByCity(member.id, { ...exploreOptions, timelineSpaceIds: [space.id] });
      expect(shown.items).toEqual([{ value: 'Reykjavik', data: asset.id }]);

      // A member who hid this album from their timeline must not get its cities back on Explore.
      await ctx.database
        .updateTable('shared_space_album')
        .set({ showInTimeline: false })
        .where('spaceId', '=', space.id)
        .where('albumId', '=', album.id)
        .execute();

      const hidden = await sut.getAssetIdByCity(member.id, { ...exploreOptions, timelineSpaceIds: [space.id] });
      expect(hidden.items).toEqual([]);
    });

    it('does not leak a city from a space the viewer does not belong to', async () => {
      const { ctx, sut } = setup(await getKyselyDB());
      const { user: owner } = await ctx.newUser();
      const { user: outsider } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });

      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newExif({ assetId: asset.id, city: 'Reykjavik' });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });

      // The outsider resolves no timeline spaces, so the space arm is never armed for them.
      const result = await sut.getAssetIdByCity(outsider.id, exploreOptions);
      expect(result.items).toEqual([]);
    });

    it('excludes hidden and archived space assets from the strip', async () => {
      const { ctx, sut } = setup(await getKyselyDB());
      const { user: owner } = await ctx.newUser();
      const { user: member } = await ctx.newUser();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });

      const { asset: archived } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Archive });
      await ctx.newExif({ assetId: archived.id, city: 'Reykjavik' });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: archived.id, addedById: owner.id });

      const result = await sut.getAssetIdByCity(member.id, { ...exploreOptions, timelineSpaceIds: [space.id] });
      expect(result.items).toEqual([]);
    });
  });

  describe('getTimeBucket with spacePersonIds', () => {
    it('should only return assets whose matching face is visible and not deleted when filtering by spacePersonId', async () => {
      const { ctx, sut } = setup();
      const sharedSpaceRepo = ctx.get(SharedSpaceRepository);

      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });
      const { space } = await ctx.newSharedSpace({ createdById: user.id });

      const bucketDate = new Date('2026-03-15T12:00:00.000Z');
      const assetInput = {
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        fileCreatedAt: bucketDate,
        localDateTime: bucketDate,
      };

      const { asset: assetVisible } = await ctx.newAsset(assetInput);
      const { asset: assetInvisibleFace } = await ctx.newAsset(assetInput);
      const { asset: assetDeletedFace } = await ctx.newAsset(assetInput);

      await Promise.all([
        ctx.newExif({ assetId: assetVisible.id, timeZone: 'UTC' }),
        ctx.newExif({ assetId: assetInvisibleFace.id, timeZone: 'UTC' }),
        ctx.newExif({ assetId: assetDeletedFace.id, timeZone: 'UTC' }),
      ]);

      const { assetFace: visibleFace } = await ctx.newAssetFace({ assetId: assetVisible.id, isVisible: true });
      const { assetFace: invisibleFace } = await ctx.newAssetFace({
        assetId: assetInvisibleFace.id,
        isVisible: false,
      });
      const { assetFace: deletedFace } = await ctx.newAssetFace({
        assetId: assetDeletedFace.id,
        isVisible: true,
        deletedAt: new Date(),
      });

      const spacePerson = await sharedSpaceRepo.createPerson({
        spaceId: space.id,
        name: 'Test',
        representativeFaceId: visibleFace.id,
        type: 'person',
      });
      await sharedSpaceRepo.addPersonFaces(
        [
          { personId: spacePerson.id, assetFaceId: visibleFace.id },
          { personId: spacePerson.id, assetFaceId: invisibleFace.id },
          { personId: spacePerson.id, assetFaceId: deletedFace.id },
        ],
        { skipRecount: true },
      );

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          userIds: [user.id],
          spacePersonIds: [spacePerson.id],
          visibility: AssetVisibility.Timeline,
        },
        auth,
      );

      const assets = JSON.parse(bucket.assets) as TimeBucketAssets;
      expect(assets.id.toSorted()).toEqual([assetVisible.id]);
    });

    it('should filter time bucket assets by face identity ids', async () => {
      const { ctx, sut } = setup();
      const faceIdentityRepository = ctx.get(FaceIdentityRepository);

      const { user } = await ctx.newUser();
      const auth = factory.auth({ user: { id: user.id } });

      const bucketDate = new Date('2026-03-15T12:00:00.000Z');
      const assetInput = {
        ownerId: user.id,
        visibility: AssetVisibility.Timeline,
        fileCreatedAt: bucketDate,
        localDateTime: bucketDate,
      };

      const { asset: matchingAsset } = await ctx.newAsset(assetInput);
      const { asset: nonMatchingAsset } = await ctx.newAsset(assetInput);
      await Promise.all([
        ctx.newExif({ assetId: matchingAsset.id, timeZone: 'UTC' }),
        ctx.newExif({ assetId: nonMatchingAsset.id, timeZone: 'UTC' }),
      ]);

      const { person } = await ctx.newPerson({ ownerId: user.id, name: 'Alice' });
      const { assetFace } = await ctx.newAssetFace({
        assetId: matchingAsset.id,
        personGroupId: person.personGroupId,
        isVisible: true,
      });
      const identity = await faceIdentityRepository.ensurePersonIdentity(person.personGroupId);
      await faceIdentityRepository.linkFace({ assetFaceId: assetFace.id, identityId: identity.id, source: 'manual' });

      const bucket = await sut.getTimeBucket(
        '2026-03-01',
        {
          userIds: [user.id],
          identityIds: [identity.id],
          visibility: AssetVisibility.Timeline,
        },
        auth,
      );

      const assets = JSON.parse(bucket.assets) as TimeBucketAssets;
      expect(assets.id).toEqual([matchingAsset.id]);
    });
  });

  describe('streamLibraryScan', () => {
    it('should stream the external assets of the library in UTF-8 byte order', async () => {
      const { ctx, sut } = setup();
      const [library, otherLibrary] = await Promise.all([newExternalLibrary(ctx), newExternalLibrary(ctx)]);
      const paths = [
        '/lib/a.jpg',
        '/lib/B.jpg',
        '/lib/a-b.jpg',
        '/lib/a/b.jpg',
        '/lib/\u{1F4F7}.jpg',
        '/lib/\u{FFFD}.jpg',
      ];
      for (const originalPath of paths) {
        await ctx.newAsset({ ownerId: library.ownerId, libraryId: library.id, isExternal: true, originalPath });
      }
      await ctx.newAsset({
        ownerId: otherLibrary.ownerId,
        libraryId: otherLibrary.id,
        isExternal: true,
        originalPath: '/lib/other.jpg',
      });
      await ctx.newAsset({
        ownerId: library.ownerId,
        libraryId: library.id,
        isExternal: false,
        originalPath: '/upload/motion.mp4',
      });

      await expect(collectPaths(sut.streamLibraryScan(library.id))).resolves.toEqual([
        paths.toSorted((a, b) => Buffer.compare(Buffer.from(a), Buffer.from(b))),
      ]);
    });

    it('should stream the assets in batches of 10000', async () => {
      const { ctx, sut } = setup();
      const library = await newExternalLibrary(ctx);
      const assets = Array.from({ length: JOBS_LIBRARY_PAGINATION_SIZE + 1 }, (_, index) =>
        mediumFactory.assetInsert({
          ownerId: library.ownerId,
          libraryId: library.id,
          isExternal: true,
          originalPath: `/lib/${index}.jpg`,
        }),
      );
      for (const batch of chunk(assets, 1000)) {
        await sut.createAll(batch);
      }

      const batches = await collectPaths(sut.streamLibraryScan(library.id));

      expect(batches.map((batch) => batch.length)).toEqual([10_000, 1]);
    }, 60_000);

    it('should stream an asset created after the batch before it was read', async () => {
      const { ctx, sut } = setup();
      const library = await newExternalLibrary(ctx);
      const newExternalAsset = (originalPath: string) =>
        ctx.newAsset({ ownerId: library.ownerId, libraryId: library.id, isExternal: true, originalPath });
      await newExternalAsset('/lib/a.jpg');

      const paths: string[] = [];
      for await (const batch of sut.streamLibraryScan(library.id)) {
        if (paths.length === 0) {
          await newExternalAsset('/lib/b.jpg');
        }
        paths.push(...batch.map(({ originalPath }) => originalPath));
      }

      expect(paths).toEqual(['/lib/a.jpg', '/lib/b.jpg']);
    });
  });

  describe('setOffline', () => {
    it('should offline assets and keep the trash date of a trashed asset', async () => {
      const { ctx, sut } = setup();
      const library = await newExternalLibrary(ctx);
      const deletedAt = new Date('2020-01-01T00:00:00.000Z');
      const newExternalAsset = (originalPath: string, dto: Partial<Insertable<AssetTable>> = {}) =>
        ctx.newAsset({ ownerId: library.ownerId, libraryId: library.id, isExternal: true, originalPath, ...dto });
      const [{ asset: kept }, { asset: rejected }, { asset: trashed }, { asset: alreadyOffline }] = await Promise.all([
        newExternalAsset('/keep/a.jpg'),
        newExternalAsset('/reject/b.jpg'),
        newExternalAsset('/reject/c.jpg', { status: AssetStatus.Trashed, deletedAt }),
        newExternalAsset('/reject/d.jpg', { isOffline: true, deletedAt }),
      ]);

      await sut.setOffline([rejected.id, trashed.id, alreadyOffline.id], new Date(Date.now() + 60_000));

      await expect(sut.getById(kept.id)).resolves.toMatchObject({ isOffline: false, deletedAt: null });
      await expect(sut.getById(rejected.id)).resolves.toMatchObject({ isOffline: true, deletedAt: expect.any(Date) });
      await expect(sut.getById(trashed.id)).resolves.toMatchObject({
        isOffline: true,
        status: AssetStatus.Trashed,
        deletedAt,
      });
      await expect(sut.getById(alreadyOffline.id)).resolves.toMatchObject({ isOffline: true, deletedAt });
    });

    it('should leave an asset created after the given time online', async () => {
      const { ctx, sut } = setup();
      const library = await newExternalLibrary(ctx);
      const { asset } = await ctx.newAsset({
        ownerId: library.ownerId,
        libraryId: library.id,
        isExternal: true,
        originalPath: '/lib/a.jpg',
      });

      await sut.setOffline([asset.id], new Date(Date.now() - 60_000));

      await expect(sut.getById(asset.id)).resolves.toMatchObject({ isOffline: false, deletedAt: null });
    });
  });

  describe('setOnline', () => {
    it('should bring assets online and keep a trashed asset in the trash', async () => {
      const { ctx, sut } = setup();
      const library = await newExternalLibrary(ctx);
      const deletedAt = new Date('2020-01-01T00:00:00.000Z');
      const newOfflineAsset = (originalPath: string, dto: Partial<Insertable<AssetTable>> = {}) =>
        ctx.newAsset({
          ownerId: library.ownerId,
          libraryId: library.id,
          isExternal: true,
          isOffline: true,
          deletedAt,
          originalPath,
          ...dto,
        });
      const [{ asset: restored }, { asset: trashed }, { asset: untouched }] = await Promise.all([
        newOfflineAsset('/lib/a.jpg'),
        newOfflineAsset('/lib/b.jpg', { status: AssetStatus.Trashed }),
        newOfflineAsset('/lib/c.jpg'),
      ]);

      await sut.setOnline([restored.id, trashed.id]);

      await expect(sut.getById(restored.id)).resolves.toMatchObject({ isOffline: false, deletedAt: null });
      await expect(sut.getById(trashed.id)).resolves.toMatchObject({
        isOffline: false,
        status: AssetStatus.Trashed,
        deletedAt,
      });
      await expect(sut.getById(untouched.id)).resolves.toMatchObject({ isOffline: true, deletedAt });
    });
  });

  describe('getExternalAssetIds', () => {
    it('returns only assets belonging to an external library', async () => {
      const { ctx, galleryAsset } = setup();
      const { user } = await ctx.newUser();
      const { library } = await ctx.newLibrary({ ownerId: user.id });
      const { asset: external } = await ctx.newAsset({ ownerId: user.id, libraryId: library.id });
      await ctx.newAsset({ ownerId: user.id });

      await expect(galleryAsset.getExternalAssetIds(user.id)).resolves.toEqual(new Set([external.id]));
    });

    it('returns an empty set for a user with no external library', async () => {
      const { ctx, galleryAsset } = setup();
      const { user } = await ctx.newUser();
      await ctx.newAsset({ ownerId: user.id });

      await expect(galleryAsset.getExternalAssetIds(user.id)).resolves.toEqual(new Set());
    });
  });

  // #763 slice 1b Task 2 — mapAsset now reads `isFavoriteForUser` exclusively (slice 1b Task 1).
  // These queries must project the per-user asset_favorite overlay onto the returned row, keyed
  // to the CALLER (authUserId), not to the asset owner.
  describe('getById (#763)', () => {
    it('projects isFavoriteForUser for the requesting user, independent of the owner', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: owner.id });

      await ctx.database.insertInto('asset_favorite').values({ userId: viewer.id, assetId: asset.id }).execute();

      const asOwner = await sut.getById(asset.id, {}, owner.id);
      expect(asOwner?.isFavoriteForUser).toBe(false);

      const asViewer = await sut.getById(asset.id, {}, viewer.id);
      expect(asViewer?.isFavoriteForUser).toBe(true);
    });

    it('leaves isFavoriteForUser unset when no authUserId is supplied (fail-safe)', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.database.insertInto('asset_favorite').values({ userId: user.id, assetId: asset.id }).execute();

      const result = await sut.getById(asset.id);
      expect(result?.isFavoriteForUser).toBeUndefined();
    });
  });

  describe('getByIdsWithAllRelationsButStacks (#763)', () => {
    it('projects isFavoriteForUser for the requesting user, independent of the owner', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: owner.id });

      await ctx.database.insertInto('asset_favorite').values({ userId: viewer.id, assetId: asset.id }).execute();

      const [asOwner] = await sut.getByIdsWithAllRelationsButStacks([asset.id], owner.id, owner.id);
      expect(asOwner.isFavoriteForUser).toBe(false);

      const [asViewer] = await sut.getByIdsWithAllRelationsButStacks([asset.id], viewer.id, viewer.id);
      expect(asViewer.isFavoriteForUser).toBe(true);
    });

    it('leaves isFavoriteForUser unset without an authUserId, matching background-job callers', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.database.insertInto('asset_favorite').values({ userId: user.id, assetId: asset.id }).execute();

      const [result] = await sut.getByIdsWithAllRelationsButStacks([asset.id]);
      expect(result.isFavoriteForUser).toBeUndefined();
    });
  });

  describe('update (#763)', () => {
    it('projects isFavoriteForUser for the supplied authUserId after writing a column', async () => {
      const { ctx, sut } = setup();
      const { user: owner } = await ctx.newUser();
      const { user: viewer } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: owner.id, isOffline: false });
      await ctx.database.insertInto('asset_favorite').values({ userId: viewer.id, assetId: asset.id }).execute();

      const asOwner = await sut.update({ id: asset.id, isOffline: false }, owner.id);
      expect(asOwner?.isFavoriteForUser).toBe(false);

      const asViewer = await sut.update({ id: asset.id, isOffline: false }, viewer.id);
      expect(asViewer?.isFavoriteForUser).toBe(true);
    });

    it('projects isFavoriteForUser via the getById fallback when there is nothing to set', async () => {
      const { ctx, sut } = setup();
      const { user } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      await ctx.database.insertInto('asset_favorite').values({ userId: user.id, assetId: asset.id }).execute();

      const result = await sut.update({ id: asset.id }, user.id);
      expect(result?.isFavoriteForUser).toBe(true);
    });
  });
});
