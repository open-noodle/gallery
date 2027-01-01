/**
`GET /tags/overview` (specs/2026-12-30-phone-tags-page-design.md): which photos count for whom. A number must be the
number of photos the tag then opens, so every actor's answer is also compared with the real TimelineService.
*/
import { Kysely } from 'kysely';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { TagOverviewService } from 'src/gallery/services/tag-overview.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { DB } from 'src/schema/index.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { upsertTags } from 'src/utils/tag.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const setup = () => {
  const { sut, ctx } = newMediumService(TagOverviewService, {
    database,
    real: [
      AccessRepository,
      AssetRepository,
      GalleryAssetRepository,
      PartnerRepository,
      SharedSpaceRepository,
      TagRepository,
    ],
    mock: [LoggingRepository],
  });
  return { sut, ctx, timeline: ctx.getService(TimelineService) };
};
type Ctx = ReturnType<typeof setup>['ctx'];

type Actor =
  'owner' | SharedSpaceRole.Editor | SharedSpaceRole.Viewer | 'member hiding the space' | 'stranger' | 'admin';

// Photos per path. The owner has two photos in the space, one archived, and one outside it; Trips has none of its own.
const expected: Record<Actor, Record<string, number>> = {
  owner: { Trips: 3, 'Trips/Ski': 3, Unused: 0 },
  [SharedSpaceRole.Editor]: { Trips: 1, 'Trips/Ski': 1 },
  [SharedSpaceRole.Viewer]: { Trips: 1, 'Trips/Ski': 1 },
  // GET /tags lists the tag all the same; its page shows nothing.
  'member hiding the space': { 'Trips/Ski': 0 },
  stranger: {},
  admin: {},
};

const newPhoto = async (ctx: Ctx, ownerId: string, day: number, visibility = AssetVisibility.Timeline) => {
  const at = new Date(Date.UTC(2024, 0, day));
  const { asset } = await ctx.newAsset({ ownerId, visibility, fileCreatedAt: at, localDateTime: at });
  await ctx.newExif({ assetId: asset.id, timeZone: 'UTC' });
  return asset.id;
};

const seed = async (ctx: Ctx, actor: Actor) => {
  const { user: owner } = await ctx.newUser();
  const { user: other } = await ctx.newUser({ isAdmin: actor === 'admin' });
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  if (actor !== 'owner' && actor !== 'stranger' && actor !== 'admin') {
    const isHiding = actor === 'member hiding the space';
    await ctx.newSharedSpaceMember({
      spaceId: space.id,
      userId: other.id,
      role: isHiding ? SharedSpaceRole.Viewer : actor,
      showInTimeline: !isHiding,
    });
  }
  const shared = await newPhoto(ctx, owner.id, 1);
  const archived = await newPhoto(ctx, owner.id, 2, AssetVisibility.Archive);
  const alone = await newPhoto(ctx, owner.id, 3);
  const locked = await newPhoto(ctx, owner.id, 4, AssetVisibility.Locked);
  for (const assetId of [shared, archived]) {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
  }
  const [ski] = await upsertTags(ctx.get(TagRepository), { userId: owner.id, tags: ['Trips/Ski', 'Unused'] });
  await ctx.newTagAsset({ tagIds: [ski.id], assetIds: [shared, archived, alone, locked] });
  return { owner, other, space, ski, shared, alone, user: actor === 'owner' ? owner : other };
};

describe(TagOverviewService.name, () => {
  it.each(Object.keys(expected) as Actor[])('%s sees each tag with the photos its page lists', async (actor) => {
    const { sut, ctx, timeline } = setup();
    const { user, shared, alone } = await seed(ctx, actor);
    const auth = factory.auth({ user: { id: user.id, isAdmin: actor === 'admin' } });

    const overview = await sut.getOverview(auth);

    expect(Object.fromEntries(overview.map((tag) => [tag.value, tag.assetCount]))).toEqual(expected[actor]);
    for (const { tagIds, assetCount, coverAssetId } of overview) {
      const buckets = await timeline.getTimeBuckets(auth, { tagIds, withSharedSpaces: true });
      expect(buckets.reduce((sum, bucket) => sum + bucket.count, 0)).toBe(assetCount);
      // the newest, never the locked one
      expect(coverAssetId).toBe(assetCount === 0 ? undefined : actor === 'owner' ? alone : shared);
    }
  });

  it('lists a path two people use once, their own tag first, and a photo with both tags once', async () => {
    const { sut, ctx } = setup();
    const { other, space, ski, shared } = await seed(ctx, SharedSpaceRole.Editor);
    const own = await newPhoto(ctx, other.id, 5);
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: own });
    const [mine] = await upsertTags(ctx.get(TagRepository), { userId: other.id, tags: ['Trips/Ski'] });
    await ctx.newTagAsset({ tagIds: [mine.id], assetIds: [own, shared] });

    const overview = await sut.getOverview(factory.auth({ user: { id: other.id } }));

    expect(overview.map(({ value }) => value)).toEqual(['Trips', 'Trips/Ski']);
    expect(overview[1]).toEqual({ value: 'Trips/Ski', tagIds: [mine.id, ski.id], assetCount: 2, coverAssetId: own });
  });
});
