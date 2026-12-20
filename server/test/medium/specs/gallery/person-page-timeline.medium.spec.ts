import { Kysely } from 'kysely';
import { AssetVisibility, TimeBucketSize } from 'src/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { seedLibraryView } from 'test/medium/fixtures/library-view.js';
import { SPACE_BUCKET, SPACE_DATE } from 'test/medium/fixtures/two-owner-space.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

it('lists, counts and covers photos on the person page even when hidden from the timeline (#1150)', async () => {
  const { sut, ctx } = newMediumService(TimelineService, {
    database,
    real: [
      AccessRepository,
      AssetRepository,
      FaceIdentityRepository,
      GalleryAssetRepository,
      PartnerRepository,
      PersonRepository,
      SharedSpaceRepository,
    ],
    mock: [LoggingRepository],
  });
  const { me, space, album, ids, name } = await seedLibraryView(ctx);
  const auth = factory.auth({ user: me });
  const { result: person } = await ctx.newPerson({ ownerId: me.id });
  const identities = ctx.get(FaceIdentityRepository);
  const { id: identityId } = await identities.ensurePersonIdentity(person.personGroupId);
  const { asset: shared } = await ctx.newAsset({
    ownerId: space.createdById,
    fileCreatedAt: SPACE_DATE,
    localDateTime: SPACE_DATE,
  });
  await ctx.newExif({ assetId: shared.id, timeZone: 'UTC' });
  await ctx.newAlbumAsset({ albumId: album.id, assetId: shared.id });
  await ctx.newSharedSpaceAlbumHidden({ spaceId: space.id, albumId: album.id, userId: me.id });
  const matches = [ids.mineInHiddenSpace, ids.mineInAlbum, shared.id];
  for (const assetId of matches) {
    const { result: assetFaceId } = await ctx.newAssetFace({
      assetId,
      personGroupId: assetId === shared.id ? null : person.personGroupId,
    });
    await identities.linkFace({ assetFaceId, identityId, source: 'manual' });
  }

  const page = {
    personIds: [`person:${person.personGroupId}`],
    visibility: AssetVisibility.Timeline,
    withSharedSpaces: true,
    withPartners: true,
    bucketSize: TimeBucketSize.Month,
  };
  const photos = { ...page, userId: me.id };
  expect(await sut.getTimeBuckets(auth, photos)).toEqual([]);
  expect(await sut.getTimeBuckets(auth, { ...page })).toEqual([{ timeBucket: SPACE_BUCKET, count: matches.length }]);
  const bucket = await sut.getTimeBucket(auth, { ...page, timeBucket: SPACE_BUCKET });
  expect(name((JSON.parse(bucket) as { id: string[] }).id)).toEqual(name(matches));
  const covers = await sut.getTimeBucketCovers(auth, { ...page, timeBuckets: [SPACE_BUCKET] });
  expect(matches).toContain(covers[0]?.representativeAssetId);
});
