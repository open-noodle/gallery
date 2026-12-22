/**
Which tags on a photo a reader may remove, as `removableTagIds` reports them, and what the server does when they try
(specs/2026-12-12-tag-remove-own-on-others-photo-design.md, "Authorization"): ACTOR matrix (AGENTS.md rule 7).

Each actor gets its own world: the photo of owner O in space S, carrying O's tag, a tag of another member of S, and
(for every actor but O) a link of the actor's own tag, seeded directly where the actor could not create one. The real
`AssetService.get` reports `removableTagIds`; the real `TagService.removeAssets` then tries the other member's tag and
the actor's own tag, and `tag_asset` is read afterwards, so a refused removal must leave the link. Expectations are the
design's table written out row by row in TRUTH; the grid is compared with toEqual (CI does not write new snapshots).

Mutation-checked once in CI with the owner filter in `resolveRemovableTagIds` removed: 8 tests failed, the 7 actors
who can read the photo (each now reporting the photo owner's and the other member's tags as removable too) and the
grid; the shared link, non-member and admin non-member rows stayed green.
*/
import { BadRequestException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { AlbumUserRole, SharedLinkType } from 'src/enum.js';
import { SharedSpaceRole } from 'src/gallery/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedLinkAssetRepository } from 'src/repositories/shared-link-asset.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StackRepository } from 'src/repositories/stack.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetService } from 'src/services/asset.service.js';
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

/** Whose tag: the actor's own, the photo owner's, another member's. For O the first two are the same tag. */
const KINDS = ['own', 'photo owner', 'other member'] as const;
type Kind = (typeof KINDS)[number];

type Removal = 'removed' | 'rejected' | 'no_permission' | 'not_found';
type Outcome = {
  /** `removableTagIds` as kinds; `absent` when the field is missing, `unreadable` when the read itself is refused. */
  removable: Kind[] | 'absent' | 'unreadable';
  removeOtherMember: Removal;
  removeOwn: Removal;
};

const reader: Outcome = { removable: ['own'], removeOtherMember: 'rejected', removeOwn: 'removed' };
const TRUTH: Record<Actor, Outcome> = {
  'asset owner': reader,
  'space owner': reader,
  'space editor': reader,
  'space viewer': reader,
  partner: reader,
  'album editor': reader,
  'album viewer': reader,
  'shared link': { removable: 'absent', removeOtherMember: 'rejected', removeOwn: 'rejected' },
  'non-member': { removable: 'unreadable', removeOtherMember: 'rejected', removeOwn: 'removed' },
  'admin non-member': { removable: 'unreadable', removeOtherMember: 'rejected', removeOwn: 'removed' },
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
      AssetEditRepository,
      AssetFavoriteRepository,
      AssetRepository,
      GalleryAssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      PartnerRepository,
      PersonRepository,
      SharedLinkAssetRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      StackRepository,
      SystemMetadataRepository,
      TagRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, StorageRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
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

  const linkedTag = async (userId: string, value: string) => {
    const { tag } = await ctx.newTag({ userId, value });
    await ctx.newTagAsset({ tagIds: [tag.id], assetIds: [asset.id] });
    return tag.id;
  };
  const tagIds = new Map<Kind, string>();
  tagIds.set('photo owner', await linkedTag(owner.id, 'Owner/Kept'));
  tagIds.set('other member', await linkedTag(otherMember.id, 'Member/Kept'));
  tagIds.set('own', actorUserId === owner.id ? tagIds.get('photo owner')! : await linkedTag(actorUserId, 'Actor/Own'));

  return { asset, auth, tagIds };
};

const isLinked = async (ctx: Ctx, tagId: string, assetId: string) => {
  const linked = await ctx.get(TagRepository).getAssetIds(tagId, [assetId]);
  return linked.has(assetId);
};

const removeOne = async (ctx: Ctx, auth: AuthDto, tagId: string, assetId: string): Promise<Removal> => {
  let outcome: Removal;
  try {
    const [result] = await ctx.getService(TagService).removeAssets(auth, tagId, { ids: [assetId] });
    outcome = result.success ? 'removed' : (result.error as Removal);
  } catch (error) {
    if (!(error instanceof BadRequestException)) {
      throw error;
    }
    outcome = 'rejected';
  }
  // The database must agree with the answer: a removed link is gone, every other answer left it in place.
  await expect(isLinked(ctx, tagId, assetId)).resolves.toBe(outcome !== 'removed');
  return outcome;
};

const readRemovable = async (
  ctx: Ctx,
  auth: AuthDto,
  assetId: string,
  tagIds: Map<Kind, string>,
): Promise<Outcome['removable']> => {
  let ids: string[] | undefined;
  try {
    const response = await ctx.getService(AssetService).get(auth, assetId);
    ids = (response as { removableTagIds?: string[] }).removableTagIds;
  } catch (error) {
    // The read itself is refused (AssetRead): the only failure a cell expects.
    if (!(error instanceof BadRequestException)) {
      throw error;
    }
    return 'unreadable';
  }
  if (ids === undefined) {
    return 'absent';
  }
  return KINDS.filter(
    (kind) => ids.includes(tagIds.get(kind)!) && (kind === 'own' || tagIds.get(kind) !== tagIds.get('own')),
  );
};

describe('removableTagIds and removal per actor', () => {
  const grid: Partial<Record<Actor, Outcome>> = {};

  it.each(ACTORS)(
    '%s',
    async (actorLabel) => {
      const ctx = setup();
      const { asset, auth, tagIds } = await buildWorld(ctx, actorLabel);

      const removable = await readRemovable(ctx, auth, asset.id, tagIds);
      const removeOtherMember = await removeOne(ctx, auth, tagIds.get('other member')!, asset.id);
      const removeOwn = await removeOne(ctx, auth, tagIds.get('own')!, asset.id);

      const outcome: Outcome = { removable, removeOtherMember, removeOwn };
      expect(outcome).toEqual(TRUTH[actorLabel]);
      grid[actorLabel] = outcome;
    },
    60_000,
  );

  it('outcome grid', () => {
    expect(grid).toEqual(TRUTH);
  });
});
