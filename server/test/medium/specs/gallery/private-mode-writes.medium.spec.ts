/**
Private mode on writes and on what a write answers (specs/2026-12-27-private-mode-design.md, "Writes"): a photo the
caller cannot see is as good as absent. It gets the answer a photo that is not there gets, and it is not changed.
Every test has a control on an ordinary photo, which the same call does change. Expectations come from that rule:

| Write                               | Locked owner, key or other user, private photo | Ordinary photo, or unlocked owner |
| ----------------------------------- | ---------------------------------------------- | --------------------------------- |
| Shared link create / edit answer    | not listed (no one sees it on a link)          | listed                            |
| Remove from a shared link           | not found, stays                               | removed                           |
| Restore all / Cleanup trash totals  | stays trashed, not counted                     | restored, counted                 |
| Album, tag, memory: add (in it)     | no permission (not "duplicate")                | duplicate                         |
| Album, tag, memory: remove          | not found, stays                               | removed                           |
| Several albums: add (in them)       | no permission                                  | duplicate                         |
| Remove from a stack                 | "Asset not in stack", stays                    | removed                           |
| Remove from a Space                 | not removed, not returned                      | removed                           |
| Space activity of an add or remove  | not counted, not named; none if nothing else   | counted                           |
| Space last activity of an add       | unchanged when only private photos added       | moved                             |
| "Add all my photos" to a Space      | left out (a job: no session)                   | added                             |
| Dismiss a duplicate group           | keeps its group                                | leaves it                         |
| Album "new photos" notification     | no recipients when only private photos added   | the album's other users           |
| Album email cover                   | the newest photo everyone sees                 | the stored cover                  |

The lock (same file, "the lock"): changing how long an unlock lasts takes an unlocked session (while private mode is
on); an API key gets no private count; another user's photo answers "only the owner" whether it was just marked or
not; a locked Undo unmarks only what it marked; marking and unmarking tell the owner's partners, album users and Space
members, and nobody else.

Mutation-checked once per row: with its hook removed, the row's private expectation fails.
*/
import { BadRequestException, ForbiddenException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { AssetIdErrorReason } from 'src/dtos/asset-ids.response.dto.js';
import {
  AlbumUserRole,
  AssetStatus,
  AssetVisibility,
  SharedLinkType,
  SharedSpaceActivityType,
  SharedSpaceRole,
} from 'src/enum.js';
import { CleanupRepository } from 'src/gallery/repositories/cleanup.repository.js';
import { GalleryDuplicateRepository } from 'src/gallery/repositories/gallery-duplicate.repository.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { CleanupService } from 'src/gallery/services/cleanup.service.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';
import { albumCoverForEveryone } from 'src/gallery/utils/album-private.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { DuplicateRepository } from 'src/repositories/duplicate.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
import { NotificationRepository } from 'src/repositories/notification.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedLinkAssetRepository } from 'src/repositories/shared-link-asset.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StackRepository } from 'src/repositories/stack.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { TrashRepository } from 'src/repositories/trash.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { AlbumService } from 'src/services/album.service.js';
import { BaseService } from 'src/services/base.service.js';
import { DuplicateService } from 'src/services/duplicate.service.js';
import { MemoryService } from 'src/services/memory.service.js';
import { SharedLinkService } from 'src/services/shared-link.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { StackService } from 'src/services/stack.service.js';
import { TagService } from 'src/services/tag.service.js';
import { TrashService } from 'src/services/trash.service.js';
import { sessionAuth, unlockSessions } from 'test/gallery/private-mode.js';
import { MediumTestContext, newMediumService } from 'test/medium.factory.js';
import { factory, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const REAL = [
  AccessRepository,
  AlbumRepository,
  AlbumUserRepository,
  AssetRepository,
  CleanupRepository,
  ConfigRepository,
  CryptoRepository,
  DatabaseRepository,
  DuplicateRepository,
  GalleryDuplicateRepository,
  MemoryRepository,
  NotificationRepository,
  PartnerRepository,
  PrivateModeRepository,
  SessionRepository,
  SharedLinkAssetRepository,
  SharedLinkRepository,
  SharedSpaceRepository,
  SpaceAlbumRepository,
  StackRepository,
  SystemMetadataRepository,
  TagRepository,
  TrashRepository,
  UserRepository,
];

const setup = <S extends typeof BaseService>(Service: S) => {
  const { sut, ctx } = newMediumService(Service, {
    database,
    real: REAL,
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, WebsocketRepository],
  });
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  return { sut, ctx };
};

const markPrivate = (assetId: string) => database.insertInto('asset_private').values({ assetId }).execute();

const ownPhotos = (userId: string) => database.selectFrom('asset').select('id').where('ownerId', '=', userId);

/** The owner with two sessions (one locked, one unlocked), an API key auth, and one ordinary and one private photo. */
const ownerWorld = async (ctx: MediumTestContext) => {
  const { user } = await ctx.newUser();
  const { session: locked } = await ctx.newSession({ userId: user.id });
  const { session: unlocked } = await ctx.newSession({ userId: user.id });
  await unlockSessions(database, unlocked.id);
  const { asset: open } = await ctx.newAsset({ ownerId: user.id });
  const { asset: secret } = await ctx.newAsset({ ownerId: user.id });
  // Shared links read their photos with EXIF (an inner join).
  await ctx.newExif({ assetId: open.id, make: 'open' });
  await ctx.newExif({ assetId: secret.id, make: 'secret' });
  await markPrivate(secret.id);
  return {
    user,
    open,
    secret,
    locked: factory.auth({ user: { id: user.id }, session: { id: locked.id } }),
    unlocked: factory.auth({ user: { id: user.id }, session: { id: unlocked.id } }),
    apiKey: factory.auth({ user: { id: user.id }, apiKey: {} }),
  };
};

describe('shared links', () => {
  it('do not list a private photo in the answer to a create or an edit', async () => {
    const { sut, ctx } = setup(SharedLinkService);
    const { unlocked, open, secret } = await ownerWorld(ctx);

    const created = await sut.create(unlocked, { type: SharedLinkType.Individual, assetIds: [open.id, secret.id] });
    expect(created.assets.map(({ id }) => id)).toEqual([open.id]);

    const edited = await sut.update(unlocked, created.id, { description: 'edited' });
    expect(edited.assets.map(({ id }) => id)).toEqual([open.id]);
    // The link keeps both rows: only what it shows and answers leaves the private one out.
    const rows = await database
      .selectFrom('shared_link_asset')
      .select('assetId')
      .where('sharedLinkId', '=', created.id)
      .execute();
    expect(rows).toHaveLength(2);
  });

  it('answer "duplicate" to the unlocked owner adding a private photo already on the link, and add the rest', async () => {
    const { sut, ctx } = setup(SharedLinkService);
    const { user, unlocked, locked, open, secret } = await ownerWorld(ctx);
    const link = await sut.create(unlocked, { type: SharedLinkType.Individual, assetIds: [secret.id] });
    const { asset: other } = await ctx.newAsset({ ownerId: user.id });

    // Locked, the owner gets what a photo they may not share gets, as before: nothing tells them it is on the link.
    await expect(sut.addAssets(locked, link.id, { assetIds: [secret.id] })).resolves.toEqual([
      { assetId: secret.id, success: false, error: AssetIdErrorReason.NO_PERMISSION },
    ]);

    await expect(sut.addAssets(unlocked, link.id, { assetIds: [secret.id, open.id, other.id] })).resolves.toEqual([
      { assetId: secret.id, success: false, error: AssetIdErrorReason.DUPLICATE },
      { assetId: open.id, success: true },
      { assetId: other.id, success: true },
    ]);
    const rows = await database
      .selectFrom('shared_link_asset')
      .select('assetId')
      .where('sharedLinkId', '=', link.id)
      .execute();
    expect(rows.map(({ assetId }) => assetId).toSorted()).toEqual([secret.id, open.id, other.id].toSorted());
  });

  it('answer "not found" to a locked owner removing a private photo, and keep it', async () => {
    const { sut, ctx } = setup(SharedLinkService);
    const { unlocked, locked, open, secret } = await ownerWorld(ctx);
    const link = await sut.create(unlocked, { type: SharedLinkType.Individual, assetIds: [open.id, secret.id] });

    await expect(sut.removeAssets(locked, link.id, { assetIds: [open.id, secret.id] })).resolves.toEqual([
      { assetId: open.id, success: true },
      { assetId: secret.id, success: false, error: AssetIdErrorReason.NOT_FOUND },
    ]);
    const rows = await database
      .selectFrom('shared_link_asset')
      .select('assetId')
      .where('sharedLinkId', '=', link.id)
      .execute();
    expect(rows.map(({ assetId }) => assetId)).toEqual([secret.id]);
  });

  it("refuse a Space link with another member's private photo, as one not in the Space", async () => {
    const { sut, ctx } = setup(SharedLinkService);
    const { user: member, open, secret } = await ownerWorld(ctx);
    const { user: editor } = await ctx.newUser();
    const { space } = await ctx.newSharedSpace({ createdById: editor.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Editor });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: open.id, addedById: member.id });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: secret.id, addedById: member.id });
    const auth = await sessionAuth(ctx, editor.id);

    const open_ = await sut.create(auth, { type: SharedLinkType.Individual, assetIds: [open.id], spaceId: space.id });
    expect(open_.assets.map(({ id }) => id)).toEqual([open.id]);
    await expect(
      sut.create(auth, { type: SharedLinkType.Individual, assetIds: [secret.id], spaceId: space.id }),
    ).rejects.toThrow(new BadRequestException('Not found or not visible in this space'));
  });
});

const trashBoth = async (ctx: MediumTestContext) => {
  const world = await ownerWorld(ctx);
  await database
    .updateTable('asset')
    .set({ deletedAt: new Date(), status: AssetStatus.Trashed })
    .where('id', 'in', [world.open.id, world.secret.id])
    .execute();
  return world;
};

const status = async (id: string) => {
  const row = await database.selectFrom('asset').select('status').where('id', '=', id).executeTakeFirstOrThrow();
  return row.status;
};

describe('the trash', () => {
  it('restores only what it shows a locked owner', async () => {
    const { sut, ctx } = setup(TrashService);
    const { locked, open, secret } = await trashBoth(ctx);

    await expect(sut.restore(locked)).resolves.toEqual({ count: 1 });
    await expect(status(open.id)).resolves.toBe(AssetStatus.Active);
    await expect(status(secret.id)).resolves.toBe(AssetStatus.Trashed);
  });

  it('restores everything for the unlocked owner', async () => {
    const { sut, ctx } = setup(TrashService);
    const { unlocked, open, secret } = await trashBoth(ctx);

    await expect(sut.restore(unlocked)).resolves.toEqual({ count: 2 });
    await expect(status(open.id)).resolves.toBe(AssetStatus.Active);
    await expect(status(secret.id)).resolves.toBe(AssetStatus.Active);
  });

  it('totals in Cleanup what the trash shows', async () => {
    const { sut, ctx } = setup(CleanupService);
    const { locked, unlocked, apiKey } = await trashBoth(ctx);

    await expect(sut.getTrash(locked)).resolves.toMatchObject({ count: 1 });
    await expect(sut.getTrash(apiKey)).resolves.toMatchObject({ count: 1 });
    await expect(sut.getTrash(unlocked)).resolves.toMatchObject({ count: 2 });
  });
});

describe('albums, tags and memories', () => {
  it('answer an album add of a private photo already in it as no permission, and a remove as not found', async () => {
    const { sut, ctx } = setup(AlbumService);
    const { user, locked, open, secret } = await ownerWorld(ctx);
    const { album } = await ctx.newAlbum({ ownerId: user.id }, [open.id, secret.id]);

    await expect(sut.addAssets(locked, album.id, { ids: [open.id, secret.id] })).resolves.toEqual([
      { id: open.id, success: false, error: 'duplicate' },
      { id: secret.id, success: false, error: 'no_permission' },
    ]);
    await expect(sut.removeAssets(locked, album.id, { ids: [open.id, secret.id] })).resolves.toEqual([
      { id: open.id, success: true },
      { id: secret.id, success: false, error: 'not_found' },
    ]);
    const left = await database.selectFrom('album_asset').select('assetId').where('albumId', '=', album.id).execute();
    expect(left.map(({ assetId }) => assetId)).toEqual([secret.id]);
  });

  it("keep another member's private photo in the album when its owner removes it", async () => {
    const { sut, ctx } = setup(AlbumService);
    const { user: member, open, secret } = await ownerWorld(ctx);
    const { user: owner } = await ctx.newUser();
    const { album } = await ctx.newAlbum({ ownerId: owner.id }, [open.id, secret.id]);
    await ctx.newAlbumUser({ albumId: album.id, userId: member.id, role: AlbumUserRole.Editor });
    const auth = await sessionAuth(ctx, owner.id);

    await expect(sut.removeAssets(auth, album.id, { ids: [open.id, secret.id] })).resolves.toEqual([
      { id: open.id, success: true },
      { id: secret.id, success: false, error: 'not_found' },
    ]);
    const left = await database.selectFrom('album_asset').select('assetId').where('albumId', '=', album.id).execute();
    expect(left.map(({ assetId }) => assetId)).toEqual([secret.id]);
  });

  it('answer the same for several albums at once', async () => {
    const { sut, ctx } = setup(AlbumService);
    const { user, locked, open, secret } = await ownerWorld(ctx);
    const { album } = await ctx.newAlbum({ ownerId: user.id }, [secret.id]);

    await expect(sut.addAssetsToAlbums(locked, { albumIds: [album.id], assetIds: [secret.id] })).resolves.toEqual({
      success: false,
      error: 'no_permission',
    });
    // Control: an ordinary photo already there is a duplicate, as Immich answers.
    await ctx.newAlbumAsset({ albumId: album.id, assetId: open.id });
    await expect(sut.addAssetsToAlbums(locked, { albumIds: [album.id], assetIds: [open.id] })).resolves.toEqual({
      success: false,
      error: 'duplicate',
    });
  });

  it('answer a tag add of a private photo already on it as no permission, and a remove as not found', async () => {
    const { sut, ctx } = setup(TagService);
    const { user, locked, open, secret } = await ownerWorld(ctx);
    const { tag } = await ctx.newTag({ userId: user.id, value: 'tagged' });
    await ctx.newTagAsset({ tagIds: [tag.id], assetIds: [open.id, secret.id] });

    await expect(sut.addAssets(locked, tag.id, { ids: [open.id, secret.id] })).resolves.toEqual([
      { id: open.id, success: false, error: 'duplicate' },
      { id: secret.id, success: false, error: 'no_permission' },
    ]);
    await expect(sut.removeAssets(locked, tag.id, { ids: [open.id, secret.id] })).resolves.toEqual([
      { id: open.id, success: true },
      { id: secret.id, success: false, error: 'not_found' },
    ]);
    const left = await database.selectFrom('tag_asset').select('assetId').where('tagId', '=', tag.id).execute();
    expect(left.map(({ assetId }) => assetId)).toEqual([secret.id]);
  });

  it('answer a memory add of a private photo already in it as no permission, and a remove as not found', async () => {
    const { sut, ctx } = setup(MemoryService);
    const { user, locked, open, secret } = await ownerWorld(ctx);
    const { memory } = await ctx.newMemory({ ownerId: user.id });
    await ctx.newMemoryAsset({ memoryId: memory.id, assetId: open.id });
    await ctx.newMemoryAsset({ memoryId: memory.id, assetId: secret.id });

    await expect(sut.addAssets(locked, memory.id, { ids: [open.id, secret.id] })).resolves.toEqual([
      { id: open.id, success: false, error: 'duplicate' },
      { id: secret.id, success: false, error: 'no_permission' },
    ]);
    await expect(sut.removeAssets(locked, memory.id, { ids: [open.id, secret.id] })).resolves.toEqual([
      { id: open.id, success: true },
      { id: secret.id, success: false, error: 'not_found' },
    ]);
    const left = await database
      .selectFrom('memory_asset')
      .select('assetId')
      .where('memoriesId', '=', memory.id)
      .execute();
    expect(left.map(({ assetId }) => assetId)).toEqual([secret.id]);
  });
});

describe('album notifications', () => {
  it('go to no one, and the change only to the one who added them, when every photo added is private', async () => {
    const { sut, ctx } = setup(AlbumService);
    const { user, unlocked, open, secret } = await ownerWorld(ctx);
    const { user: member } = await ctx.newUser();
    const { album } = await ctx.newAlbum({ ownerId: user.id });
    await ctx.newAlbumUser({ albumId: album.id, userId: member.id, role: AlbumUserRole.Viewer });
    const emit = ctx.getMock(EventRepository).emit;
    const send = ctx.getMock(ResourceRepository).send;

    await sut.addAssets(unlocked, album.id, { ids: [secret.id] });
    expect(emit).toHaveBeenCalledWith('AlbumUpdate', { id: album.id, userIds: [user.id], recipientIds: [] });
    expect(send).toHaveBeenCalledWith({ userIds: [user.id], changed: [`/albums/${album.id}`] });

    emit.mockClear();
    send.mockClear();
    await sut.addAssets(unlocked, album.id, { ids: [open.id] });
    expect(emit).toHaveBeenCalledWith('AlbumUpdate', {
      id: album.id,
      userIds: expect.arrayContaining([user.id, member.id]),
      recipientIds: [member.id],
    });
    expect(send).toHaveBeenCalledWith({
      userIds: expect.arrayContaining([user.id, member.id]),
      changed: [`/albums/${album.id}`],
    });
  });

  it('go the same way when photos are added to several albums at once', async () => {
    const { sut, ctx } = setup(AlbumService);
    const { user, unlocked, open, secret } = await ownerWorld(ctx);
    const { user: member } = await ctx.newUser();
    const { album } = await ctx.newAlbum({ ownerId: user.id });
    await ctx.newAlbumUser({ albumId: album.id, userId: member.id, role: AlbumUserRole.Viewer });
    const emit = ctx.getMock(EventRepository).emit;

    await sut.addAssetsToAlbums(unlocked, { albumIds: [album.id], assetIds: [secret.id] });
    expect(emit).toHaveBeenCalledWith('AlbumUpdate', { id: album.id, userIds: [user.id], recipientIds: [] });

    emit.mockClear();
    await sut.addAssetsToAlbums(unlocked, { albumIds: [album.id], assetIds: [open.id] });
    expect(emit).toHaveBeenCalledWith('AlbumUpdate', {
      id: album.id,
      userIds: expect.arrayContaining([user.id, member.id]),
      recipientIds: [member.id],
    });
  });

  it("swap a private album cover for the newest photo everyone sees, the email's cover", async () => {
    const { ctx } = setup(AlbumService);
    const { user, open, secret } = await ownerWorld(ctx);
    const { asset: older } = await ctx.newAsset({ ownerId: user.id, fileCreatedAt: new Date('2000-01-01') });
    const { album } = await ctx.newAlbum({ ownerId: user.id, albumThumbnailAssetId: secret.id }, [
      older.id,
      open.id,
      secret.id,
    ]);
    const repositories = [ctx.get(AccessRepository), ctx.get(SpaceAlbumRepository)] as const;

    await expect(
      albumCoverForEveryone(...repositories, { id: album.id, albumThumbnailAssetId: secret.id }),
    ).resolves.toBe(open.id);
    await expect(
      albumCoverForEveryone(...repositories, { id: album.id, albumThumbnailAssetId: open.id }),
    ).resolves.toBe(open.id);
  });
});

describe('stacks', () => {
  it('answer "Asset not in stack" to a locked owner removing a private member, and keep it', async () => {
    const { sut, ctx } = setup(StackService);
    const { user, locked, open, secret } = await ownerWorld(ctx);
    const { asset: primary } = await ctx.newAsset({ ownerId: user.id });
    const { stack } = await ctx.newStack({ ownerId: user.id }, [primary.id, open.id, secret.id]);

    await expect(sut.removeAsset(locked, { id: stack.id, assetId: secret.id })).rejects.toThrow(
      new BadRequestException('Asset not in stack'),
    );
    await sut.removeAsset(locked, { id: stack.id, assetId: open.id });
    const members = await database.selectFrom('asset').select('id').where('stackId', '=', stack.id).execute();
    expect(members.map(({ id }) => id).toSorted()).toEqual([primary.id, secret.id].toSorted());
  });

  it('answer the same for a private stored primary as for a photo not in the stack', async () => {
    const { sut, ctx } = setup(StackService);
    const { user, locked, open, secret } = await ownerWorld(ctx);
    const { stack } = await ctx.newStack({ ownerId: user.id }, [secret.id, open.id]);

    await expect(sut.removeAsset(locked, { id: stack.id, assetId: secret.id })).rejects.toThrow(
      new BadRequestException('Asset not in stack'),
    );
  });

  it('refuse removing the primary a locked owner sees in place of a private one, as the primary is', async () => {
    const { sut, ctx } = setup(StackService);
    const { user, locked, open, secret } = await ownerWorld(ctx);
    // The stand-in is the oldest visible member: `open`. `later` is an ordinary member (the control).
    await database
      .updateTable('asset')
      .set({ fileCreatedAt: new Date('2020-01-01') })
      .where('id', '=', open.id)
      .execute();
    const { asset: later } = await ctx.newAsset({ ownerId: user.id, fileCreatedAt: new Date('2024-01-01') });
    const { stack } = await ctx.newStack({ ownerId: user.id }, [secret.id, open.id, later.id]);

    await expect(sut.removeAsset(locked, { id: stack.id, assetId: open.id })).rejects.toThrow(
      new BadRequestException("Cannot remove stack's primary asset"),
    );
    await sut.removeAsset(locked, { id: stack.id, assetId: later.id });
    const members = await database.selectFrom('asset').select('id').where('stackId', '=', stack.id).execute();
    expect(members.map(({ id }) => id).toSorted()).toEqual([open.id, secret.id].toSorted());
  });
});

const spaceWorld = async (ctx: MediumTestContext) => {
  const world = await ownerWorld(ctx);
  const { user: editor } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: world.user.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: world.user.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Editor });
  return { ...world, space, editor: await sessionAuth(ctx, editor.id) };
};

const activities = (spaceId: string) =>
  database
    .selectFrom('shared_space_activity')
    .select(['type', 'data'])
    .where('spaceId', '=', spaceId)
    .orderBy('createdAt')
    .execute();

describe('Spaces', () => {
  it("leave another member's private photo in the Space when an editor removes it", async () => {
    const { sut, ctx } = setup(SharedSpaceService);
    const { space, editor, user, open, secret } = await spaceWorld(ctx);
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: open.id, addedById: user.id });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: secret.id, addedById: user.id });

    await expect(sut.removeAssets(editor, space.id, { assetIds: [open.id, secret.id] })).resolves.toEqual([open.id]);
    const left = await database
      .selectFrom('shared_space_asset')
      .select('assetId')
      .where('spaceId', '=', space.id)
      .execute();
    expect(left.map(({ assetId }) => assetId)).toEqual([secret.id]);
    const logged = await activities(space.id);
    expect(logged.map(({ data }) => data)).toEqual([{ count: 1 }]);
  });

  it('count no private photo in the activity of a removal, even by their unlocked owner', async () => {
    const { sut, ctx } = setup(SharedSpaceService);
    const { space, unlocked, user, open, secret } = await spaceWorld(ctx);
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: open.id, addedById: user.id });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: secret.id, addedById: user.id });

    await expect(sut.removeAssets(unlocked, space.id, { assetIds: [secret.id] })).resolves.toEqual([secret.id]);
    await expect(activities(space.id)).resolves.toEqual([]);
    await expect(sut.removeAssets(unlocked, space.id, { assetIds: [open.id] })).resolves.toEqual([open.id]);
    const logged = await activities(space.id);
    expect(logged.map(({ data }) => data)).toEqual([{ count: 1 }]);
  });

  it('neither count nor name private photos in the activity of an add', async () => {
    const { sut, ctx } = setup(SharedSpaceService);
    const { space, unlocked, open, secret } = await spaceWorld(ctx);

    await sut.addAssets(unlocked, space.id, { assetIds: [secret.id] });
    await expect(activities(space.id)).resolves.toEqual([]);

    await sut.addAssets(unlocked, space.id, { assetIds: [open.id, secret.id] });
    await expect(activities(space.id)).resolves.toEqual([
      { type: SharedSpaceActivityType.AssetAdd, data: { count: 1, assetIds: [open.id] } },
    ]);
  });

  it('leave the last activity alone on an add of private photos only', async () => {
    const { sut, ctx } = setup(SharedSpaceService);
    const { space, unlocked, open, secret } = await spaceWorld(ctx);
    const lastActivity = () =>
      database.selectFrom('shared_space').select('lastActivityAt').where('id', '=', space.id).executeTakeFirstOrThrow();

    await sut.addAssets(unlocked, space.id, { assetIds: [secret.id] });
    await expect(lastActivity()).resolves.toEqual({ lastActivityAt: null });

    await sut.addAssets(unlocked, space.id, { assetIds: [open.id] });
    await expect(lastActivity()).resolves.toEqual({ lastActivityAt: expect.any(Date) });
  });

  it('leave private photos out of "add all my photos"', async () => {
    const { sut, ctx } = setup(SharedSpaceService);
    const { space, user, open } = await spaceWorld(ctx);

    await sut.handleSharedSpaceBulkAddAssets({ spaceId: space.id, userId: user.id });
    const added = await database
      .selectFrom('shared_space_asset')
      .select('assetId')
      .where('spaceId', '=', space.id)
      .execute();
    expect(added.map(({ assetId }) => assetId)).toEqual([open.id]);
  });
});

describe('duplicates', () => {
  it('leave a private photo in its group when a locked owner dismisses the group', async () => {
    const { sut, ctx } = setup(DuplicateService);
    const { locked, open, secret } = await ownerWorld(ctx);
    const duplicateId = newUuid();
    await database.updateTable('asset').set({ duplicateId }).where('id', 'in', [open.id, secret.id]).execute();

    await sut.delete(locked, duplicateId);
    const rows = await database
      .selectFrom('asset')
      .select(['id', 'duplicateId'])
      .where('id', 'in', [open.id, secret.id])
      .execute();
    expect(Object.fromEntries(rows.map(({ id, duplicateId }) => [id, duplicateId]))).toEqual({
      [open.id]: null,
      [secret.id]: duplicateId,
    });
  });
});

const lockWorld = async () => {
  const { sut, ctx } = setup(PrivateModeService);
  const world = await ownerWorld(ctx);
  await ctx.get(PrivateModeRepository).upsertSettings(world.user.id, { enabled: true, unlockMinutes: 15 });
  return { sut, ctx, ...world };
};

describe('the lock', () => {
  it('changes how long an unlock lasts only on an unlocked session', async () => {
    const { sut, locked, unlocked, apiKey } = await lockWorld();

    await expect(sut.update(locked, { unlockMinutes: null })).rejects.toThrow(
      new ForbiddenException('Unlock private mode first'),
    );
    await expect(sut.update(apiKey, { unlockMinutes: null })).rejects.toThrow(
      new BadRequestException('This endpoint can only be used with a session token'),
    );
    // The same choice again changes nothing, so it needs no PIN.
    await expect(sut.update(locked, { unlockMinutes: 15 })).resolves.toMatchObject({ unlockMinutes: 15 });
    await expect(sut.update(unlocked, { unlockMinutes: null })).resolves.toMatchObject({ unlockMinutes: null });
  });

  it('cannot be changed by turning private mode off and on again around it', async () => {
    const { sut, user, locked, apiKey } = await lockWorld();
    await database.deleteFrom('asset_private').where('assetId', 'in', ownPhotos(user.id)).execute();
    // Turning private mode on needs a PIN to exist, not to be typed.
    await database.updateTable('user').set({ pinCode: 'stored-hash' }).where('id', '=', user.id).execute();

    // With no private photos, a locked session may turn private mode off (the control) ...
    await expect(sut.update(locked, { enabled: false })).resolves.toMatchObject({ enabled: false });
    // ... but nothing is unlocked while it is off, so the choice cannot change, alone or while turning it on again.
    for (const [auth, error] of [
      [locked, new ForbiddenException('Unlock private mode first')],
      [apiKey, new BadRequestException('This endpoint can only be used with a session token')],
    ] as const) {
      await expect(sut.update(auth, { unlockMinutes: null })).rejects.toThrow(error);
      await expect(sut.update(auth, { enabled: true, unlockMinutes: null })).rejects.toThrow(error);
    }
    await expect(sut.update(locked, { enabled: true })).resolves.toMatchObject({ enabled: true, unlockMinutes: 15 });
  });

  it("answers another user's photo the same, whether it was just marked or not", async () => {
    const { sut, ctx, user, locked, open, secret } = await lockWorld();
    await database
      .updateTable('asset_private')
      .set({ createdAt: new Date(Date.now() - 3_600_000) })
      .where('assetId', '=', secret.id)
      .execute();
    await sut.setPrivate(locked, { ids: [open.id], isPrivate: true });
    const { user: other } = await ctx.newUser();
    await ctx.get(PrivateModeRepository).upsertSettings(other.id, { enabled: true });
    const otherLocked = await sessionAuth(ctx, other.id);

    // The control: the owner's own locked session tells the two apart (Undo of the new mark, refusal of the old).
    await expect(sut.setPrivate(locked, { ids: [secret.id], isPrivate: false })).rejects.toThrow(
      new ForbiddenException('Unlock private mode first'),
    );
    for (const id of [open.id, secret.id]) {
      await expect(sut.setPrivate(otherLocked, { ids: [id], isPrivate: false })).rejects.toThrow(
        new ForbiddenException('Only the owner can mark a photo private'),
      );
    }
    const flags = await database
      .selectFrom('asset_private')
      .select('assetId')
      .where('assetId', 'in', ownPhotos(user.id))
      .execute();
    expect(flags.map(({ assetId }) => assetId).toSorted()).toEqual([open.id, secret.id].toSorted());
  });

  it('gives an API key no private count', async () => {
    const { sut, locked, apiKey } = await lockWorld();

    await expect(sut.getState(locked)).resolves.toMatchObject({ privateCount: 1 });
    await expect(sut.getState(apiKey)).resolves.toMatchObject({ privateCount: null });
  });

  it('tells everyone who may see the photo, and nobody else', async () => {
    const { sut, ctx, user, unlocked, open } = await lockWorld();
    const [partner, albumUser, spaceMember, stranger] = await Promise.all(
      [0, 1, 2, 3].map(async () => {
        const { user } = await ctx.newUser();
        return user;
      }),
    );
    await ctx.newPartner({ sharedById: user.id, sharedWithId: partner.id });
    const { album } = await ctx.newAlbum({ ownerId: user.id }, [open.id]);
    await ctx.newAlbumUser({ albumId: album.id, userId: albumUser.id, role: AlbumUserRole.Editor });
    const { space } = await ctx.newSharedSpace({ createdById: spaceMember.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: spaceMember.id, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: open.id, addedById: user.id });
    const send = ctx.getMock(ResourceRepository).send;

    for (const isPrivate of [true, false]) {
      send.mockClear();
      await sut.setPrivate(unlocked, { ids: [open.id], isPrivate });

      const told = new Set(send.mock.calls.flatMap(([{ userIds }]) => userIds));
      expect([...told].toSorted()).toEqual([user.id, partner.id, albumUser.id, spaceMember.id].toSorted());
      expect(told.has(stranger.id)).toBe(false);
    }
  });

  it('counts a Live Photo marked as the mark endpoint does once', async () => {
    const { sut, ctx, user, unlocked } = await lockWorld();
    await database.deleteFrom('asset_private').where('assetId', 'in', ownPhotos(user.id)).execute();
    const { asset: video } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Hidden });
    const { asset: still } = await ctx.newAsset({ ownerId: user.id, livePhotoVideoId: video.id });

    await sut.setPrivate(unlocked, { ids: [still.id], isPrivate: true });
    await expect(sut.getState(unlocked)).resolves.toMatchObject({ privateCount: 1 });
  });

  it("marks and unmarks a Live Photo's two halves together, by either one's id", async () => {
    const { sut, ctx, user, unlocked } = await lockWorld();
    const { asset: video } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Hidden });
    const { asset: still } = await ctx.newAsset({ ownerId: user.id, livePhotoVideoId: video.id });
    const flagged = async () => {
      const flags = await database
        .selectFrom('asset_private')
        .select('assetId')
        .where('assetId', 'in', [still.id, video.id])
        .execute();
      return flags.map(({ assetId }) => assetId).toSorted();
    };
    const both = [still.id, video.id].toSorted();

    for (const [mark, unmark] of [
      [still, video],
      [video, still],
    ]) {
      await sut.setPrivate(unlocked, { ids: [mark.id], isPrivate: true });
      await expect(flagged()).resolves.toEqual(both);
      await sut.setPrivate(unlocked, { ids: [unmark.id], isPrivate: false });
      await expect(flagged()).resolves.toEqual([]);
    }
  });
});
