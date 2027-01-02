/**
Private mode and stored covers (specs/2026-12-27-private-mode-design.md, "Counts and covers"): the stored choice is never
changed; a viewer who cannot see it gets a stand-in, the newest photo of the album or Space they can see, or none.
Expectations come from that section, not from the helpers:

| Viewer                          | Album / Space with a private cover | Only private photos |
| ------------------------------- | ---------------------------------- | ------------------- |
| Owner, unlocked (this session)  | the chosen private cover           | the chosen cover    |
| Owner, locked (another session) | newest visible photo               | no cover            |
| Album member / Space member     | newest visible photo               | no cover            |
| Shared link visitor             | newest visible photo               | no cover            |
| Phone streams (album, Space)    | newest visible photo, crop cleared | no cover            |

World: A owns `old`, `newer` and `secret` (newest, private); album X and Space P hold all three with `secret` as their
cover; album `lone` and Space Q hold only `secret`, also as their cover. C is a viewer of X and `lone`, S a viewer of P
and Q, and a link shares each album.

Mutation-checked once: with `coverHidden` always false and `coversHiddenFor` always empty, 12 of the 25 cases fail
(Spaces, the streams, album names); with an empty stand-in falling back to the stored cover (`chosenOrStandIn`,
`spaceCoverFor`, `withAlbumCoverStandIns`, one at a time), every "nothing visible" case fails. With the private check
left out of the album names' count and dates, the three cases for a viewer who cannot see `secret` fail. Without the id
tie-break in the Space mosaic (`getAssetSummary`), the same-date case whose stand-in sorts first by id failed.
*/
import { BadRequestException } from '@nestjs/common';
import { Kysely } from 'kysely';
import {
  AlbumUserRole,
  AssetType,
  SharedLinkType,
  SharedSpaceRole,
  SyncEntityType,
  SyncRequestType,
} from 'src/enum.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { ActivityRepository } from 'src/repositories/activity.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AlbumService } from 'src/services/album.service.js';
import { BaseService } from 'src/services/base.service.js';
import { SharedLinkService } from 'src/services/shared-link.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { unlockSessions } from 'test/gallery/private-mode.js';
import { SyncTestContext, newMediumService } from 'test/medium.factory.js';
import { factory, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const seed = async () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      ActivityRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      PrivateModeRepository,
      SessionRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      SpaceAlbumRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, StorageRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  const sync = new SyncTestContext(defaultDatabase);

  const { user: a } = await ctx.newUser();
  const { user: c } = await ctx.newUser();
  const { user: s } = await ctx.newUser();

  const newPhoto = async (fileCreatedAt: string) => {
    const id = newUuid();
    await ctx.newAsset({
      id,
      ownerId: a.id,
      type: AssetType.Image,
      thumbhash: Buffer.from('thumbhash'),
      fileCreatedAt: new Date(fileCreatedAt),
      localDateTime: new Date(fileCreatedAt),
    });
    return id;
  };
  const old = await newPhoto('2024-01-10T12:00:00.000Z');
  const newer = await newPhoto('2024-02-10T12:00:00.000Z');
  const secret = await newPhoto('2024-03-10T12:00:00.000Z');

  const { album } = await ctx.newAlbum({ ownerId: a.id, albumName: 'X', albumThumbnailAssetId: secret }, [
    old,
    newer,
    secret,
  ]);
  await ctx.newAlbumUser({ albumId: album.id, userId: c.id, role: AlbumUserRole.Viewer });
  const { album: lone } = await ctx.newAlbum({ ownerId: a.id, albumName: 'lone', albumThumbnailAssetId: secret }, [
    secret,
  ]);
  await ctx.newAlbumUser({ albumId: lone.id, userId: c.id, role: AlbumUserRole.Viewer });

  const { space } = await ctx.newSharedSpace({
    name: 'P',
    createdById: a.id,
    thumbnailAssetId: secret,
    thumbnailCropY: 40,
  });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: a.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: s.id, role: SharedSpaceRole.Viewer });
  for (const assetId of [old, newer, secret]) {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: a.id });
  }
  const { space: lonely } = await ctx.newSharedSpace({ name: 'Q', createdById: a.id, thumbnailAssetId: secret });
  await ctx.newSharedSpaceMember({ spaceId: lonely.id, userId: a.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: lonely.id, userId: s.id, role: SharedSpaceRole.Viewer });
  await ctx.newSharedSpaceAsset({ spaceId: lonely.id, assetId: secret, addedById: a.id });

  const { sharedLink } = await ctx.newSharedLink({ userId: a.id, type: SharedLinkType.Album, albumId: album.id });
  const { sharedLink: loneLink } = await ctx.newSharedLink({
    userId: a.id,
    type: SharedLinkType.Album,
    albumId: lone.id,
  });

  const privateMode = ctx.get(PrivateModeRepository);
  await privateMode.markPrivate([secret]);

  const { session: lockedSession } = await ctx.newSession({ userId: a.id });
  const { session: unlockedSession } = await ctx.newSession({ userId: a.id });
  await unlockSessions(ctx.database, unlockedSession.id);
  const { session: cSession } = await ctx.newSession({ userId: c.id });
  const { session: sSession } = await ctx.newSession({ userId: s.id });

  const auths = {
    ownerLocked: factory.auth({ user: { id: a.id }, session: { id: lockedSession.id } }),
    ownerUnlocked: factory.auth({ user: { id: a.id }, session: { id: unlockedSession.id } }),
    albumMember: factory.auth({ user: { id: c.id }, session: { id: cSession.id } }),
    spaceMember: factory.auth({ user: { id: s.id }, session: { id: sSession.id } }),
    linkVisitor: factory.auth({
      user: { id: a.id },
      sharedLink: { id: sharedLink.id, albumId: album.id, userId: a.id },
    }),
    loneLinkVisitor: factory.auth({
      user: { id: a.id },
      sharedLink: { id: loneLink.id, albumId: lone.id, userId: a.id },
    }),
  };

  return {
    ctx,
    sync,
    privateMode,
    auths,
    ids: { old, newer, secret, album: album.id, lone: lone.id, space: space.id, lonely: lonely.id },
    albums: ctx.getService(AlbumService),
    spaces: ctx.getService(SharedSpaceService),
    links: ctx.getService(SharedLinkService),
  };
};

type World = Awaited<ReturnType<typeof seed>>;

const storedCovers = async ({ ctx, ids }: World) => ({
  album: await ctx.database
    .selectFrom('album')
    .select('albumThumbnailAssetId')
    .where('id', '=', ids.album)
    .executeTakeFirstOrThrow()
    .then((row) => row.albumThumbnailAssetId),
  space: await ctx.database
    .selectFrom('shared_space')
    .select(['thumbnailAssetId', 'thumbnailCropY'])
    .where('id', '=', ids.space)
    .executeTakeFirstOrThrow(),
});

const syncedCover = async (world: World, auth: World['auths']['ownerLocked'], types: SyncRequestType[]) => {
  const response = await world.sync.syncStream(auth, types);
  await world.sync.syncAckAll(auth, response);
  return response;
};

const albumRow = (response: Array<{ type: string; data: unknown }>, albumId: string) =>
  response.find((row) => row.type === SyncEntityType.AlbumV2 && (row.data as { id: string }).id === albumId)?.data as
    { thumbnailAssetId: string | null } | undefined;

const spaceRow = (response: Array<{ type: string; data: unknown }>, spaceId: string) =>
  response.find((row) => row.type === SyncEntityType.SharedSpaceV1 && (row.data as { id: string }).id === spaceId)
    ?.data as { thumbnailAssetId: string | null; thumbnailCropY: number | null } | undefined;

describe('private mode cover stand-ins', () => {
  it('marking keeps the stored covers', async () => {
    const world = await seed();
    expect(await storedCovers(world)).toEqual({
      album: world.ids.secret,
      space: { thumbnailAssetId: world.ids.secret, thumbnailCropY: 40 },
    });
  });

  it('the unlocked owner sees the cover they chose', async () => {
    const { albums, spaces, auths, ids } = await seed();
    await expect(albums.get(auths.ownerUnlocked, ids.album)).resolves.toMatchObject({
      albumThumbnailAssetId: ids.secret,
    });
    await expect(albums.get(auths.ownerUnlocked, ids.lone)).resolves.toMatchObject({
      albumThumbnailAssetId: ids.secret,
    });
    const listed = await albums.getAll(auths.ownerUnlocked, {});
    expect(listed.find(({ id }) => id === ids.album)?.albumThumbnailAssetId).toBe(ids.secret);
    const space = await spaces.get(auths.ownerUnlocked, ids.space);
    expect([space.thumbnailAssetId, space.thumbnailCropY]).toEqual([ids.secret, 40]);
    const cards = await spaces.getAll(auths.ownerUnlocked);
    expect(cards.find(({ id }) => id === ids.space)?.thumbnailAssetId).toBe(ids.secret);
  });

  it.each(['ownerLocked', 'albumMember'] as const)('an album shows %s its newest visible photo', async (actor) => {
    const { albums, auths, ids } = await seed();
    await expect(albums.get(auths[actor], ids.album)).resolves.toMatchObject({ albumThumbnailAssetId: ids.newer });
    const listed = await albums.getAll(auths[actor], {});
    expect(listed.find(({ id }) => id === ids.album)?.albumThumbnailAssetId).toBe(ids.newer);
  });

  it.each(['ownerLocked', 'albumMember'] as const)(
    'an album with nothing visible has no cover for %s',
    async (actor) => {
      const { albums, auths, ids } = await seed();
      await expect(albums.get(auths[actor], ids.lone)).resolves.toMatchObject({ albumThumbnailAssetId: null });
    },
  );

  it('a link to an album with nothing visible shows no cover', async () => {
    const { links, auths } = await seed();
    const response = await links.getMine(auths.loneLinkVisitor, []);
    expect(response.album?.albumThumbnailAssetId).toBeNull();
  });

  it.each(['ownerLocked', 'spaceMember'] as const)('a Space shows %s its newest visible photo', async (actor) => {
    const { spaces, auths, ids } = await seed();
    const space = await spaces.get(auths[actor], ids.space);
    expect([space.thumbnailAssetId, space.thumbnailCropY]).toEqual([ids.newer, null]);
    const cards = await spaces.getAll(auths[actor]);
    expect(cards.find(({ id }) => id === ids.space)).toMatchObject({
      thumbnailAssetId: ids.newer,
      thumbnailCropY: null,
    });
  });

  it.each(['first', 'last'] as const)(
    'two photos of the same date: the web and the phones take the same stand-in (%s by id)',
    async (order) => {
      const world = await seed();
      const { ids } = world;
      const [first, last] = [ids.old, ids.newer].toSorted();
      // The other one takes the stand-in's date, so only the id tells them apart.
      const [moved, kept] = order === 'first' ? [first, last] : [last, first];
      const { fileCreatedAt } = await world.ctx.database
        .selectFrom('asset')
        .select('fileCreatedAt')
        .where('id', '=', kept)
        .executeTakeFirstOrThrow();
      await world.ctx.database.updateTable('asset').set({ fileCreatedAt }).where('id', '=', moved).execute();

      const response = await syncedCover(world, world.auths.spaceMember, [SyncRequestType.SharedSpacesV1]);
      const space = await world.spaces.get(world.auths.spaceMember, ids.space);
      expect([space.thumbnailAssetId, spaceRow(response, ids.space)?.thumbnailAssetId]).toEqual([first, first]);
    },
  );

  it.each(['ownerLocked', 'spaceMember'] as const)(
    'a Space with nothing visible has no cover for %s',
    async (actor) => {
      const { spaces, auths, ids } = await seed();
      const space = await spaces.get(auths[actor], ids.lonely);
      expect(space.thumbnailAssetId).toBeNull();
      const cards = await spaces.getAll(auths[actor]);
      expect(cards.find(({ id }) => id === ids.lonely)?.thumbnailAssetId).toBeNull();
    },
  );

  it('a Space detail read by a locked viewer leaves the stored cover alone', async () => {
    const world = await seed();
    await world.spaces.get(world.auths.spaceMember, world.ids.space);
    await expect(storedCovers(world)).resolves.toMatchObject({
      space: { thumbnailAssetId: world.ids.secret, thumbnailCropY: 40 },
    });
  });

  it('a link visitor sees the newest visible photo', async () => {
    const { links, auths, ids } = await seed();
    const response = await links.getMine(auths.linkVisitor, []);
    expect(response.album?.albumThumbnailAssetId).toBe(ids.newer);
    const tags = await links.getMetadataTags(auths.linkVisitor);
    expect(tags?.imageUrl).toContain(`/api/assets/${ids.newer}/thumbnail`);
  });

  it.each(['ownerLocked', 'albumMember'] as const)('the album stream sends %s the stand-in', async (actor) => {
    const world = await seed();
    const response = await syncedCover(world, world.auths[actor], [SyncRequestType.AlbumsV2]);
    expect(albumRow(response, world.ids.album)?.thumbnailAssetId).toBe(world.ids.newer);
    expect(albumRow(response, world.ids.lone)?.thumbnailAssetId).toBeNull();
  });

  it('the Space stream sends the stand-in, uncropped', async () => {
    const world = await seed();
    const response = await syncedCover(world, world.auths.spaceMember, [SyncRequestType.SharedSpacesV1]);
    expect(spaceRow(response, world.ids.space)).toMatchObject({
      thumbnailAssetId: world.ids.newer,
      thumbnailCropY: null,
    });
    expect(spaceRow(response, world.ids.lonely)?.thumbnailAssetId).toBeNull();
  });

  it('unmarking brings the chosen cover back and re-sends the rows', async () => {
    const world = await seed();
    const { auths, ids } = world;
    await syncedCover(world, auths.albumMember, [SyncRequestType.AlbumsV2]);
    await syncedCover(world, auths.spaceMember, [SyncRequestType.SharedSpacesV1]);

    await world.privateMode.unmarkPrivate([ids.secret]);

    await expect(world.albums.get(auths.ownerLocked, ids.album)).resolves.toMatchObject({
      albumThumbnailAssetId: ids.secret,
    });
    await expect(world.spaces.get(auths.spaceMember, ids.space)).resolves.toMatchObject({ thumbnailCropY: 40 });
    const albumsAgain = await syncedCover(world, auths.albumMember, [SyncRequestType.AlbumsV2]);
    expect(albumRow(albumsAgain, ids.album)?.thumbnailAssetId).toBe(ids.secret);
    const spacesAgain = await syncedCover(world, auths.spaceMember, [SyncRequestType.SharedSpacesV1]);
    expect(spaceRow(spacesAgain, ids.space)).toMatchObject({
      thumbnailAssetId: ids.secret,
      thumbnailCropY: 40,
    });
  });

  it('marking a newer photo re-sends a row whose stand-in it was', async () => {
    const world = await seed();
    const { auths, ids } = world;
    await syncedCover(world, auths.albumMember, [SyncRequestType.AlbumsV2]);

    await world.privateMode.markPrivate([ids.newer]);

    const response = await syncedCover(world, auths.albumMember, [SyncRequestType.AlbumsV2]);
    expect(albumRow(response, ids.album)?.thumbnailAssetId).toBe(ids.old);
  });

  // `GET /albums/names` (the command palette): its count, dates and cover are the viewer's, like the other album reads.
  it.each([
    ['ownerUnlocked', false, { assetCount: 3, endDate: '2024-03-10', cover: 'secret' }],
    ['ownerLocked', false, { assetCount: 2, endDate: '2024-02-10', cover: 'newer' }],
    ['albumMember', true, { assetCount: 2, endDate: '2024-02-10', cover: 'newer' }],
  ] as const)('album names count for %s what they can see', async (actor, shared, want) => {
    const { albums, auths, ids } = await seed();
    const names = await albums.getNames(auths[actor]);
    const entry = names.find(({ id, shared: isShared }) => id === ids.album && isShared === shared);
    expect(entry).toMatchObject({
      assetCount: want.assetCount,
      startDate: expect.stringContaining('2024-01-10'),
      endDate: expect.stringContaining(want.endDate),
      albumThumbnailAssetId: ids[want.cover],
    });
  });

  it('album names show an album with nothing visible as empty', async () => {
    const { albums, auths, ids } = await seed();
    const names = await albums.getNames(auths.ownerLocked);
    expect(names.find(({ id }) => id === ids.lone)).toMatchObject({
      assetCount: 0,
      albumThumbnailAssetId: null,
    });
    expect(names.find(({ id }) => id === ids.lone)?.endDate).toBeUndefined();
  });

  it('the unlocked owner can choose a private cover; a locked one cannot', async () => {
    const world = await seed();
    const { albums, spaces, auths, ids } = world;
    await albums.update(auths.ownerUnlocked, ids.album, { albumThumbnailAssetId: ids.old });
    await spaces.update(auths.ownerUnlocked, ids.space, { thumbnailAssetId: ids.old });

    await expect(albums.update(auths.ownerLocked, ids.album, { albumThumbnailAssetId: ids.secret })).rejects.toThrow(
      BadRequestException,
    );
    await expect(spaces.update(auths.ownerLocked, ids.space, { thumbnailAssetId: ids.secret })).rejects.toThrow(
      BadRequestException,
    );
    expect(await storedCovers(world)).toMatchObject({ album: ids.old, space: { thumbnailAssetId: ids.old } });

    const updated = await albums.update(auths.ownerUnlocked, ids.album, { albumThumbnailAssetId: ids.secret });
    expect(updated.albumThumbnailAssetId).toBe(ids.secret);
    const space = await spaces.update(auths.ownerUnlocked, ids.space, { thumbnailAssetId: ids.secret });
    expect(space.thumbnailAssetId).toBe(ids.secret);
    expect(await storedCovers(world)).toMatchObject({ album: ids.secret, space: { thumbnailAssetId: ids.secret } });
  });
});
