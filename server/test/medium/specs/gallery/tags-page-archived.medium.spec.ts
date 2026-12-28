/**
The Tags page's timeline request (#1530): `tagId` + `withSharedSpaces`, visibility unset. The caller's own archived
photos stay under their tags, as in stock Immich; a space member still sees the owner's photos under the owner's tag
(#647), but never the owner's archived ones. The full actor matrix is the RBAC oracle (`tagPageSpaceAnyVisibility`,
`sharedAnyVisibility`); this file replays the issue's steps, parent tags included.
*/
import { Kysely } from 'kysely';
import type { TimeBucketDto } from 'src/dtos/time-bucket.dto.js';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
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
import { SPACE_DATE } from 'test/medium/fixtures/two-owner-space.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const setup = () =>
  newMediumService(TimelineService, {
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

type Ctx = ReturnType<typeof setup>['ctx'];

const newPhoto = async (ctx: Ctx, ownerId: string, visibility = AssetVisibility.Timeline) => {
  const { asset } = await ctx.newAsset({ ownerId, visibility, fileCreatedAt: SPACE_DATE, localDateTime: SPACE_DATE });
  await ctx.newExif({ assetId: asset.id, timeZone: 'UTC' });
  return asset.id;
};

/** Every photo the timeline lists for the request, over all its buckets. */
const listed = async (sut: TimelineService, userId: string, dto: Partial<TimeBucketDto>) => {
  const auth = factory.auth({ user: { id: userId } });
  const ids: string[] = [];
  for (const { timeBucket } of await sut.getTimeBuckets(auth, { ...dto })) {
    ids.push(...(JSON.parse(await sut.getTimeBucket(auth, { ...dto, timeBucket })) as { id: string[] }).id);
  }
  return ids.toSorted();
};

/** What the Tags page sends (`+page.svelte`); before #1530 it also pinned `visibility: timeline`. */
const tagsPage = (tagId: string) => ({ tagId, withSharedSpaces: true });

/**
The issue's steps: the owner tags two photos `Travel/Brooklyn` and archives one. Both are in a space; the member has
an archived photo of their own in it too, which the owner must not see.
*/
const seed = async (ctx: Ctx) => {
  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });

  const shown = await newPhoto(ctx, owner.id);
  const archived = await newPhoto(ctx, owner.id, AssetVisibility.Archive);
  const membersArchived = await newPhoto(ctx, member.id, AssetVisibility.Archive);
  for (const assetId of [shown, archived, membersArchived]) {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
  }

  const tags = ctx.get(TagRepository);
  const [brooklyn] = await upsertTags(tags, { userId: owner.id, tags: ['Travel/Brooklyn'] });
  await ctx.newTagAsset({ tagIds: [brooklyn.id], assetIds: [shown, archived, membersArchived] });
  const travel = await tags.getByValue(owner.id, 'Travel');

  return { owner, member, brooklyn: brooklyn.id, travel: travel!.id, shown, archived, membersArchived };
};

it('lists the caller’s archived photo under its tag and under its parent tags', async () => {
  const { sut, ctx } = setup();
  const { owner, brooklyn, travel, shown, archived } = await seed(ctx);
  const both = [shown, archived].toSorted();

  expect(await listed(sut, owner.id, tagsPage(brooklyn))).toEqual(both);
  expect(await listed(sut, owner.id, tagsPage(travel))).toEqual(both);
  // The request before #1530 left the archived photo out.
  expect(await listed(sut, owner.id, { ...tagsPage(brooklyn), visibility: AssetVisibility.Timeline })).toEqual([shown]);
});

it('still shows a member the owner’s photos under the owner’s tag (#647), not the owner’s archive', async () => {
  const { sut, ctx } = setup();
  const { member, brooklyn, shown, membersArchived } = await seed(ctx);

  // The member's own archived photo carries the tag too, so it is theirs to see; the owner's archived one is not.
  // (Only the tag on the photo: a member cannot open the owner's parent tag, which tags no shared photo itself.)
  expect(await listed(sut, member.id, tagsPage(brooklyn))).toEqual([shown, membersArchived].toSorted());
});

it('still refuses an explicit archive with shared spaces, which would be every member’s archive', async () => {
  const { sut, ctx } = setup();
  const { owner, brooklyn } = await seed(ctx);

  await expect(listed(sut, owner.id, { ...tagsPage(brooklyn), visibility: AssetVisibility.Archive })).rejects.toThrow(
    'withSharedSpaces is only supported for non-archived, non-trashed assets',
  );
});
