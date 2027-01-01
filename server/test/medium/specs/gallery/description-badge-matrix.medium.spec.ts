/**
The description badge (specs/2027-01-01-description-badge-design.md), the rule-7 matrix.

One gate, every actor: `GET /timeline/bucket` says which photos have a description to whoever may read the
photos and their metadata, and says nothing at all (no column, not a column of `false`) on a shared link that hides
metadata.

Expectations come from the spec's truth table (`expected` below), never from the production helper. The grid is
snapshotted. Mutation-checked: with the `isMetadataHidden` conditions removed from
`getTimeBucket`, the "link, metadata hidden" rows fail.
*/
import { Kysely } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { TimeBucketAssetDto, TimeBucketAssetResponseDto } from 'src/dtos/time-bucket.dto.js';
import { AlbumUserRole, SharedLinkType, SharedSpaceRole } from 'src/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { MediumTestContext, newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

const WHEN = new Date('2025-06-15T12:00:00.000Z');
const BUCKET = '2025-06-01';

const PHOTOS = { text: 'Lunch by the lake', padded: '\n  Lunch  ', blank: ' \n\t ', empty: '' };
type Photo = keyof typeof PHOTOS;

const LINKS = { 'link, metadata shown': true, 'link, metadata hidden': false } as const;
type Link = keyof typeof LINKS;
const LINK_ACTORS = Object.keys(LINKS) as Link[];

const OUTSIDERS = new Set(['non-member', 'admin-non-member']);
const ALBUM_ACTORS = [...Object.values(AlbumUserRole), ...OUTSIDERS, ...LINK_ACTORS];
const SPACE_ACTORS = [...Object.values(SharedSpaceRole), ...OUTSIDERS];
const TIMELINE_ACTORS = ['owner', 'partner', ...OUTSIDERS];

type Marks = Record<Photo, boolean> | 'no column' | 'denied';

/** The spec's truth table: who reads the photos reads the badge, except where metadata is hidden. */
const expected = (actor: string): Marks => {
  if (OUTSIDERS.has(actor)) {
    return 'denied';
  }
  return actor === 'link, metadata hidden' ? 'no column' : { text: true, padded: true, blank: false, empty: false };
};

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = () =>
  newMediumService(TimelineService, {
    database: defaultDatabase,
    real: [AssetRepository, AccessRepository, PartnerRepository, SharedSpaceRepository],
    mock: [LoggingRepository],
  });

const newPhoto = async (ctx: MediumTestContext, ownerId: string, description: string) => {
  const { asset } = await ctx.newAsset({ ownerId, fileCreatedAt: WHEN, localDateTime: WHEN, width: 400, height: 200 });
  await ctx.newExif({ assetId: asset.id, description });
  return asset.id;
};

const newWorld = async (ctx: MediumTestContext) => {
  const { user: owner } = await ctx.newUser();
  const photos = {} as Record<Photo, string>;
  for (const photo of Object.keys(PHOTOS) as Photo[]) {
    photos[photo] = await newPhoto(ctx, owner.id, PHOTOS[photo]);
  }
  return { owner, photos };
};

/** Everyone but the owner: a new user, who gets what the test grants. */
const newVisitor = async (ctx: MediumTestContext, actor: string) => {
  const { user } = await ctx.newUser({ isAdmin: actor === 'admin-non-member' });
  return user;
};

const read = (sut: TimelineService, auth: AuthDto, scope: Partial<TimeBucketAssetDto>) =>
  sut.getTimeBucket(auth, { ...scope, timeBucket: BUCKET });

const parse = (bucket: string) => {
  // The text itself never leaves, whatever the caller may see.
  expect(bucket).not.toContain('Lunch');
  return JSON.parse(bucket) as TimeBucketAssetResponseDto;
};

const marksOf = async (
  sut: TimelineService,
  auth: AuthDto,
  scope: Partial<TimeBucketAssetDto>,
  photos: Record<Photo, string>,
): Promise<Marks> => {
  let response: string;
  try {
    response = await read(sut, auth, scope);
  } catch {
    return 'denied';
  }
  const bucket = parse(response);
  expect(bucket.id.toSorted()).toEqual(Object.values(photos).toSorted());
  if (!('hasDescription' in bucket)) {
    return 'no column';
  }
  const mark = (photo: Photo) => bucket.hasDescription![bucket.id.indexOf(photos[photo])];
  return { text: mark('text'), padded: mark('padded'), blank: mark('blank'), empty: mark('empty') };
};

describe('description badge: who learns that a photo has a description', () => {
  const grid: Record<string, Marks> = {};
  const check = (surface: string, actor: string, marks: Marks) => {
    grid[`${surface} / ${actor}`] = marks;
    expect(marks).toEqual(expected(actor));
  };

  it.each(ALBUM_ACTORS)('an album, as %s', async (actor) => {
    const { sut, ctx } = setup();
    const { owner, photos } = await newWorld(ctx);
    const { album } = await ctx.newAlbum({ ownerId: owner.id }, Object.values(photos));

    let auth: AuthDto;
    if (actor in LINKS) {
      const { sharedLink } = await ctx.newSharedLink({
        userId: owner.id,
        type: SharedLinkType.Album,
        albumId: album.id,
      });
      auth = factory.auth({
        user: owner,
        sharedLink: { id: sharedLink.id, albumId: album.id, showExif: LINKS[actor as Link] },
      });
    } else if (actor === AlbumUserRole.Owner) {
      auth = factory.auth({ user: owner });
    } else {
      const user = await newVisitor(ctx, actor);
      if (!OUTSIDERS.has(actor)) {
        await ctx.newAlbumUser({ albumId: album.id, userId: user.id, role: actor as AlbumUserRole });
      }
      auth = factory.auth({ user });
    }

    check('album', actor, await marksOf(sut, auth, { albumId: album.id }, photos));
  });

  it.each(SPACE_ACTORS)('a space, as %s', async (actor) => {
    const { sut, ctx } = setup();
    const { owner, photos } = await newWorld(ctx);
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    for (const assetId of Object.values(photos)) {
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
    }

    const user = await newVisitor(ctx, actor);
    if (!OUTSIDERS.has(actor)) {
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: actor as SharedSpaceRole });
    }

    check('space', actor, await marksOf(sut, factory.auth({ user }), { spaceId: space.id }, photos));
  });

  it.each(TIMELINE_ACTORS)("someone's timeline, as %s", async (actor) => {
    const { sut, ctx } = setup();
    const { owner, photos } = await newWorld(ctx);

    const user = actor === 'owner' ? owner : await newVisitor(ctx, actor);
    if (actor === 'partner') {
      await ctx.newPartner({ sharedById: owner.id, sharedWithId: user.id });
    }

    check('timeline', actor, await marksOf(sut, factory.auth({ user }), { userId: owner.id }, photos));
  });

  it('matches the recorded grid', () => {
    expect(grid).toMatchSnapshot();
  });
});

describe('description badge: stacks', () => {
  it.each([
    { cover: PHOTOS.text, other: '', marked: true },
    { cover: '', other: PHOTOS.text, marked: false },
  ])("says what the cover has (cover '$cover', other '$other')", async ({ cover, other, marked }) => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const coverId = await newPhoto(ctx, user.id, cover);
    const otherId = await newPhoto(ctx, user.id, other);
    await ctx.newStack({ ownerId: user.id }, [coverId, otherId]);

    const bucket = parse(await read(sut, factory.auth({ user }), { withStacked: true }));

    expect(bucket.id).toEqual([coverId]);
    expect(bucket.stack?.[0]?.[1]).toBe('2');
    expect(bucket.hasDescription).toEqual([marked]);
  });
});
