/**
What the three endpoints behind the tag dialog do on a member's photo
(specs/2026-08-14-space-editor-asset-permissions-design.md, section 4.8): ACTOR x OPERATION matrix (AGENTS.md rule 7).

`TagService.getAllForAssets` (read), `bulkTagAssets` (tag) and `bulkUntagAssets` (untag) follow one rule: the photos the
caller owns plus those a space Owner or Editor role lets them edit, and only the caller's own tags.

Each actor gets its own world: the photo of owner O in space S and a photo of a stranger outside S, both carrying a tag
of the actor, O's photo also a tag of O and one of another member. Every tag and untag request names both photos and,
in the "foreign" operations, a tag the actor does not own. All links of both photos are read before and after each
request and compared as a whole, so a refused part must leave no write. Expectations are the design's table written out
row by row in TRUTH.

Mutation-checked once in CI with both edit checks put back to `Permission.AssetUpdate`: 3 of 11 tests failed. The space
owner and space editor rows had `read` rejected and `untagOwn` kept, and with them the grid; their other four cells and
the other eight rows stayed as they are here.
*/
import { BadRequestException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { TagBulkAssetsDto } from 'src/dtos/tag.dto.js';
import { AlbumUserRole, SharedLinkType } from 'src/enum.js';
import { SharedSpaceRole } from 'src/gallery/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { TagService } from 'src/services/tag.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

const ACTORS = [
  'asset owner',
  'space owner',
  'space editor',
  'space viewer',
  'partner',
  'album editor',
  'album viewer',
  'shared link',
  'non-member',
  'admin non-member',
] as const;
type Actor = (typeof ACTORS)[number];

type Outcome = {
  /** Read the assignments of O's photo. */
  read: 'listed' | 'rejected';
  /** The same read with the stranger's photo in the selection. */
  readWithStranger: 'listed' | 'rejected';
  /** Tag with a tag of the actor, and with O's tag or, for O, the other member's. */
  tagOwn: 'linked' | 'skipped';
  tagForeign: 'linked' | 'skipped';
  untagOwn: 'removed' | 'kept';
  untagForeign: 'removed' | 'kept';
};

const editor: Outcome = {
  read: 'listed',
  readWithStranger: 'rejected',
  tagOwn: 'linked',
  tagForeign: 'skipped',
  untagOwn: 'removed',
  untagForeign: 'kept',
};
const none: Outcome = {
  read: 'rejected',
  readWithStranger: 'rejected',
  tagOwn: 'skipped',
  tagForeign: 'skipped',
  untagOwn: 'kept',
  untagForeign: 'kept',
};
const TRUTH: Record<Actor, Outcome> = {
  'asset owner': editor,
  'space owner': editor,
  'space editor': editor,
  'space viewer': none,
  partner: none,
  'album editor': none,
  'album viewer': none,
  'shared link': none,
  'non-member': none,
  'admin non-member': none,
};

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      DatabaseRepository,
      PartnerRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      TagRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, StorageRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  return ctx;
};

type Ctx = ReturnType<typeof setup>;

const authOf = (user: { id: string }) => factory.auth({ user: { id: user.id } });

const buildWorld = async (ctx: Ctx, actorLabel: Actor) => {
  const { user: owner } = await ctx.newUser();
  const { user: host } = await ctx.newUser();
  const { user: otherMember } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: host.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: host.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Editor });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: otherMember.id, role: SharedSpaceRole.Editor });

  const { asset } = await ctx.newAsset({ ownerId: owner.id });
  await ctx.newExif({ assetId: asset.id, make: 'Canon' });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });

  const newMember = async (role: SharedSpaceRole) => {
    const { user } = await ctx.newUser();
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role });
    return user;
  };
  const newAlbumMember = async (role: AlbumUserRole) => {
    const { user } = await ctx.newUser();
    const { album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'album' }, [asset.id]);
    await ctx.newAlbumUser({ albumId: album.id, userId: user.id, role });
    return user;
  };

  let actorUserId: string;
  let auth: AuthDto;
  switch (actorLabel) {
    case 'asset owner': {
      actorUserId = owner.id;
      auth = authOf(owner);
      break;
    }
    case 'space owner': {
      actorUserId = host.id;
      auth = authOf(host);
      break;
    }
    case 'space editor': {
      const user = await newMember(SharedSpaceRole.Editor);
      actorUserId = user.id;
      auth = authOf(user);
      break;
    }
    case 'space viewer': {
      const user = await newMember(SharedSpaceRole.Viewer);
      actorUserId = user.id;
      auth = authOf(user);
      break;
    }
    case 'partner': {
      const { user } = await ctx.newUser();
      await ctx.newPartner({ sharedById: owner.id, sharedWithId: user.id });
      actorUserId = user.id;
      auth = authOf(user);
      break;
    }
    case 'album editor': {
      const user = await newAlbumMember(AlbumUserRole.Editor);
      actorUserId = user.id;
      auth = authOf(user);
      break;
    }
    case 'album viewer': {
      const user = await newAlbumMember(AlbumUserRole.Viewer);
      actorUserId = user.id;
      auth = authOf(user);
      break;
    }
    case 'shared link': {
      // A link a space Editor made for the photo; the session acts as that Editor.
      const editor = await newMember(SharedSpaceRole.Editor);
      // Made from the space, as the app does: a link only serves another member's photo while it is tied to a space.
      const { sharedLink } = await ctx.newSharedLink({
        userId: editor.id,
        type: SharedLinkType.Individual,
        assetIds: [asset.id],
        spaceId: space.id,
      });
      actorUserId = editor.id;
      auth = factory.auth({ user: { id: editor.id }, sharedLink: { id: sharedLink.id, showExif: true } });
      break;
    }
    case 'non-member': {
      const { user } = await ctx.newUser();
      actorUserId = user.id;
      auth = authOf(user);
      break;
    }
    case 'admin non-member': {
      const { user } = await ctx.newUser({ isAdmin: true });
      actorUserId = user.id;
      auth = factory.auth({ user: { id: user.id, isAdmin: true } });
      break;
    }
  }

  const { user: stranger } = await ctx.newUser();
  const { asset: strangerAsset } = await ctx.newAsset({ ownerId: stranger.id });
  await ctx.newExif({ assetId: strangerAsset.id, make: 'Canon' });

  const newTag = async (userId: string, value: string, assetIds: string[]) => {
    const { tag } = await ctx.newTag({ userId, value });
    if (assetIds.length > 0) {
      await ctx.newTagAsset({ tagIds: [tag.id], assetIds });
    }
    return tag.id;
  };
  const ownersTag = await newTag(owner.id, 'Owner/Kept', [asset.id]);
  const membersTag = await newTag(otherMember.id, 'Member/Kept', [asset.id]);

  return {
    auth,
    photo: asset.id,
    strangerPhoto: strangerAsset.id,
    // On both photos: a tag's owner may have linked it while they still had access.
    linkedTag: await newTag(actorUserId, 'Actor/Linked', [asset.id, strangerAsset.id]),
    newTag: await newTag(actorUserId, 'Actor/New', []),
    foreignLinkedTag: actorUserId === owner.id ? membersTag : ownersTag,
    foreignNewTag: await newTag(otherMember.id, 'Member/New', []),
  };
};

type World = Awaited<ReturnType<typeof buildWorld>>;

/** Every link of both photos as `<tag> <photo>`, sorted. */
const readLinks = async ({ photo, strangerPhoto }: World) => {
  const rows = await defaultDatabase
    .selectFrom('tag_asset')
    .select(['tagId', 'assetId'])
    .where('assetId', 'in', [photo, strangerPhoto])
    .execute();
  return rows.map(({ tagId, assetId }) => `${tagId} ${assetId}`).sort();
};

const read = async (ctx: Ctx, world: World, requested: string[]): Promise<Outcome['read']> => {
  try {
    const assignments = await ctx.getService(TagService).getAllForAssets(world.auth, requested);
    // Exactly the tags on the photo, and no asset that was not asked for.
    const listed = assignments
      .flatMap(({ tagId, assetIds }) => assetIds!.map((assetId) => `${tagId} ${assetId}`))
      .sort();
    const links = await readLinks(world);
    expect(listed).toEqual(links.filter((link) => requested.some((id) => link.endsWith(id))));
    return 'listed';
  } catch (error) {
    if (!(error instanceof BadRequestException)) {
      throw error;
    }
    return 'rejected';
  }
};

/** Runs a write naming both photos and checks that it changed at most the one expected link. */
const linkChange = async (world: World, tagId: string, write: (dto: TagBulkAssetsDto) => Promise<unknown>) => {
  const link = `${tagId} ${world.photo}`;
  const before = await readLinks(world);
  await write({ tagIds: [tagId], assetIds: [world.photo, world.strangerPhoto] });
  const after = await readLinks(world);
  expect(after.filter((item) => item !== link)).toEqual(before.filter((item) => item !== link));
  return { before: before.includes(link), after: after.includes(link) };
};

describe('tag dialog endpoints per actor', () => {
  const grid: Partial<Record<Actor, Outcome>> = {};

  it.each(ACTORS)(
    '%s',
    async (actorLabel) => {
      const ctx = setup();
      const world = await buildWorld(ctx, actorLabel);
      const sut = ctx.getService(TagService);

      const tag = async (tagId: string) => {
        const change = await linkChange(world, tagId, (dto) => sut.bulkTagAssets(world.auth, dto));
        expect(change.before).toBe(false);
        return change.after ? 'linked' : 'skipped';
      };
      const untag = async (tagId: string) => {
        const change = await linkChange(world, tagId, (dto) => sut.bulkUntagAssets(world.auth, dto));
        expect(change.before).toBe(true);
        return change.after ? 'kept' : 'removed';
      };

      const outcome: Outcome = {
        read: await read(ctx, world, [world.photo]),
        readWithStranger: await read(ctx, world, [world.photo, world.strangerPhoto]),
        tagOwn: await tag(world.newTag),
        tagForeign: await tag(world.foreignNewTag),
        untagOwn: await untag(world.linkedTag),
        untagForeign: await untag(world.foreignLinkedTag),
      };

      expect(outcome).toEqual(TRUTH[actorLabel]);
      grid[actorLabel] = outcome;
    },
    60_000,
  );

  it('outcome grid', () => {
    expect(grid).toEqual(TRUTH);
  });
});
