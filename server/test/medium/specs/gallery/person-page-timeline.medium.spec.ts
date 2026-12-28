import { Kysely } from 'kysely';
import type { TimeBucketDto } from 'src/dtos/time-bucket.dto.js';
import { AssetVisibility, SharedSpaceRole, TimeBucketSize } from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { GallerySearchService } from 'src/gallery/services/gallery-search.service.js';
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

const setup = () => {
  const { sut, ctx } = newMediumService(TimelineService, {
    database,
    real: [
      AccessRepository,
      AssetRepository,
      FaceIdentityRepository,
      FilterSuggestionRepository,
      GalleryAssetRepository,
      PartnerRepository,
      PersonRepository,
      SharedSpaceRepository,
      SmartFacetRepository,
    ],
    mock: [LoggingRepository],
  });
  return { sut, ctx, search: ctx.getService(GallerySearchService), identities: ctx.get(FaceIdentityRepository) };
};

type Ctx = ReturnType<typeof setup>['ctx'];

const newPhoto = async (ctx: Ctx, ownerId: string) => {
  const { asset } = await ctx.newAsset({ ownerId, fileCreatedAt: SPACE_DATE, localDateTime: SPACE_DATE });
  await ctx.newExif({ assetId: asset.id, timeZone: 'UTC' });
  return asset.id;
};

/** A person of `ownerId` with a face on each of `mine`, and the same identity's faces on the photos of `others`. */
const personOn = async (
  ctx: Ctx,
  ownerId: string,
  { mine = [], others = [] }: { mine?: string[]; others?: string[] },
) => {
  const { result: person } = await ctx.newPerson({ ownerId });
  const identities = ctx.get(FaceIdentityRepository);
  const { id: identityId } = await identities.ensurePersonIdentity(person.personGroupId);
  for (const assetId of [...mine, ...others]) {
    const personGroupId = mine.includes(assetId) ? person.personGroupId : null;
    const { result: assetFaceId } = await ctx.newAssetFace({ assetId, personGroupId });
    await identities.linkFace({ assetFaceId, identityId, source: 'manual' });
  }
  return { identityId, token: `person:${person.personGroupId}` };
};

/** What every client sends for a person's photos; the person page adds `isPersonPage`. */
const personFilter = (token: string) => ({
  personIds: [token],
  visibility: AssetVisibility.Timeline,
  withSharedSpaces: true,
  withPartners: true,
});

const listed = async (sut: TimelineService, userId: string, dto: Partial<TimeBucketDto>) => {
  const auth = factory.auth({ user: { id: userId } });
  const ids: string[] = [];
  for (const { timeBucket } of await sut.getTimeBuckets(auth, { ...dto })) {
    ids.push(...(JSON.parse(await sut.getTimeBucket(auth, { ...dto, timeBucket })) as { id: string[] }).id);
  }
  return ids.toSorted();
};

/** One of my photos in a space I hid, and one of mine and one of a member's in a linked album I hid. */
const seedHidden = async (ctx: Ctx) => {
  const { me, space, album, ids, name } = await seedLibraryView(ctx);
  const shared = await newPhoto(ctx, space.createdById);
  await ctx.newAlbumAsset({ albumId: album.id, assetId: shared });
  await ctx.newSharedSpaceAlbumHidden({ spaceId: space.id, albumId: album.id, userId: me.id });
  const mine = [ids.mineInHiddenSpace, ids.mineInAlbum];
  const { token } = await personOn(ctx, me.id, { mine, others: [shared] });
  return { me, ids, name, token, matches: [...mine, shared] };
};

it('lists, counts and covers photos on the person page even when hidden from the timeline (#1150)', async () => {
  const { sut, ctx } = setup();
  const { me, name, token, matches } = await seedHidden(ctx);
  const auth = factory.auth({ user: me });
  const page = { ...personFilter(token), isPersonPage: true, bucketSize: TimeBucketSize.Month };

  expect(await sut.getTimeBuckets(auth, { ...page })).toEqual([{ timeBucket: SPACE_BUCKET, count: matches.length }]);
  const bucket = await sut.getTimeBucket(auth, { ...page, timeBucket: SPACE_BUCKET });
  expect(name((JSON.parse(bucket) as { id: string[] }).id)).toEqual(name(matches));
  const covers = await sut.getTimeBucketCovers(auth, { ...page, timeBuckets: [SPACE_BUCKET] });
  expect(matches).toContain(covers[0]?.representativeAssetId);
});

// The web sends its userId and the apps do not: neither is the person page.
it.each([
  { client: 'the web', withUserId: true },
  { client: 'the apps', withUserId: false },
])('keeps hidden photos out of Photos filtered by person in $client, as its total does', async ({ withUserId }) => {
  const { sut, ctx, search } = setup();
  const { me, token } = await seedHidden(ctx);
  const filter = personFilter(token);

  expect(await listed(sut, me.id, { ...filter, ...(withUserId && { userId: me.id }) })).toEqual([]);
  const { total } = await search.getSearchOptions(factory.auth({ user: me }), { ...filter, dimensions: ['total'] });
  expect(total).toBe(0);
});

it('lists the photos the person is counted with, without an album switched off for the space', async () => {
  const { sut, ctx, identities } = setup();
  const { user: me } = await ctx.newUser();
  const { user: peer } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: peer.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: peer.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: me.id, role: SharedSpaceRole.Viewer });
  const mine = await newPhoto(ctx, me.id);
  const [shown, switchedOff] = [await newPhoto(ctx, peer.id), await newPhoto(ctx, peer.id)];
  const { album: on } = await ctx.newAlbum({ ownerId: peer.id }, [shown]);
  const { album: off } = await ctx.newAlbum({ ownerId: peer.id }, [switchedOff]);
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: on.id });
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: off.id, showInTimeline: false });
  const { identityId, token } = await personOn(ctx, me.id, { mine: [mine], others: [shown, switchedOff] });

  const page = await listed(sut, me.id, { ...personFilter(token), isPersonPage: true });

  expect(page).toEqual([mine, shown].toSorted());
  const statistics = await identities.getAccessiblePersonStatistics(me.id, identityId);
  expect(statistics.assets).toBe(page.length);
});

it('ignores isPersonPage without a person, so the timeline keeps its hides', async () => {
  const { sut, ctx } = setup();
  const { me, ids } = await seedHidden(ctx);
  const timeline = { visibility: AssetVisibility.Timeline, withSharedSpaces: true, withPartners: true };

  const photos = await listed(sut, me.id, { ...timeline, isPersonPage: true });

  expect(photos).toEqual(await listed(sut, me.id, timeline));
  expect(photos).toContain(ids.mine);
  expect(photos).not.toContain(ids.mineInHiddenSpace);
});
