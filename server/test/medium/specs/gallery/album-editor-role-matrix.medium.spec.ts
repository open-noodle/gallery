import { BadRequestException, ForbiddenException, NotFoundException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { AlbumUserRole, AssetOrder, SharedLinkType, SharedSpaceRole } from 'src/enum.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AlbumService } from 'src/services/album.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

type AlbumRole = AlbumUserRole | 'none';
type SpaceRole = SharedSpaceRole | 'none';
interface Actor {
  album: AlbumRole;
  space: SpaceRole;
  linked: boolean;
  admin: boolean;
}

const ALBUM_ROLES: AlbumRole[] = [...Object.values(AlbumUserRole), 'none'];
const SPACES: Pick<Actor, 'space' | 'linked'>[] = [
  { space: 'none', linked: true },
  ...Object.values(SharedSpaceRole).flatMap((space) => [
    { space, linked: true },
    { space, linked: false },
  ]),
];
const ACTORS: Actor[] = ALBUM_ROLES.flatMap((album) =>
  SPACES.flatMap((space) => [false, true].map((admin) => ({ album, ...space, admin }))),
);

const expected = ({ album, space, linked }: Actor) => {
  const albumEditor = album === AlbumUserRole.Owner || album === AlbumUserRole.Editor;
  const spaceEditor = linked && (space === SharedSpaceRole.Owner || space === SharedSpaceRole.Editor);
  const contents = albumEditor || spaceEditor;
  const others = contents && album !== 'none';
  return {
    order: albumEditor,
    activity: albumEditor,
    name: albumEditor,
    cover: albumEditor,
    addOwn: contents,
    removeOwn: contents,
    removeOwners: others,
    removeOtherMembers: others,
    removeContributed: contents,
    inviteUser: albumEditor,
    changeRole: albumEditor,
    removeUser: albumEditor,
    deleteAlbum: album === AlbumUserRole.Owner,
  };
};

const buildWorld = async ({ album: albumRole, space: spaceRole, linked, admin }: Actor) => {
  const { sut, ctx } = newMediumService(AlbumService, {
    database,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      SpaceAlbumRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();

  const { user: actor } = await ctx.newUser({ isAdmin: admin });
  const { user: host } = await ctx.newUser();
  const { user: other } = await ctx.newUser();
  const { user: guest } = await ctx.newUser();
  const { user: leaver } = await ctx.newUser();
  const ownerId = albumRole === AlbumUserRole.Owner ? actor.id : host.id;

  const photo = async (userId: string) => {
    const { asset } = await ctx.newAsset({ ownerId: userId });
    return asset.id;
  };
  const photos = {
    own: await photo(actor.id),
    owners: await photo(ownerId),
    others: await photo(other.id),
    contributed: await photo(other.id),
    addition: await photo(actor.id),
  };
  const { album } = await ctx.newAlbum({ ownerId, albumName: 'before', order: AssetOrder.Desc }, [
    photos.own,
    photos.owners,
    photos.others,
  ]);
  await ctx.newAlbumUser({ albumId: album.id, userId: other.id, role: AlbumUserRole.Viewer });
  await ctx.newAlbumUser({ albumId: album.id, userId: leaver.id, role: AlbumUserRole.Viewer });
  if (albumRole === AlbumUserRole.Editor || albumRole === AlbumUserRole.Viewer) {
    await ctx.newAlbumUser({ albumId: album.id, userId: actor.id, role: albumRole });
  }

  const { space } = await ctx.newSharedSpace({ createdById: host.id });
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });
  await ctx.newAlbumSpaceAsset({ albumId: album.id, assetId: photos.contributed, spaceId: space.id });
  if (spaceRole !== 'none') {
    const { space: elsewhere } = await ctx.newSharedSpace({ createdById: host.id });
    const spaceId = linked ? space.id : elsewhere.id;
    await ctx.newSharedSpaceMember({ spaceId, userId: actor.id, role: spaceRole });
  }

  return { sut, ctx, album, photos, actor, users: { other, guest, leaver } };
};
type World = Awaited<ReturnType<typeof buildWorld>>;

const attempt = async (request: () => Promise<unknown>, changed: () => Promise<boolean>) => {
  expect(await changed()).toBe(false);
  let accepted = true;
  try {
    const result = await request();
    if (Array.isArray(result)) {
      expect(result).toHaveLength(1);
      accepted = result[0].success;
    }
  } catch (error) {
    if (
      !(error instanceof BadRequestException) &&
      !(error instanceof ForbiddenException) &&
      !(error instanceof NotFoundException)
    ) {
      throw error;
    }
    accepted = false;
  }
  expect(await changed()).toBe(accepted);
  return accepted;
};

const run = async ({ sut, album, photos, users }: World, auth: ReturnType<typeof factory.auth>) => {
  const { id } = album;
  const row = () => database.selectFrom('album').selectAll().where('id', '=', id).executeTakeFirst();
  const rowHas = async (
    column: 'order' | 'isActivityEnabled' | 'albumName' | 'albumThumbnailAssetId',
    value: unknown,
  ) => {
    const album = await row();
    return album?.[column] === value;
  };
  const role = async (userId: string) => {
    const found = await database
      .selectFrom('album_user')
      .select('role')
      .where('albumId', '=', id)
      .where('userId', '=', userId)
      .executeTakeFirst();
    return found?.role;
  };
  const has = async (assetId: string) => {
    const found = await Promise.all(
      (['album_asset', 'album_space_asset'] as const).map((table) =>
        database.selectFrom(table).select('assetId').where('albumId', '=', id).where('assetId', '=', assetId).execute(),
      ),
    );
    return found.some((rows) => rows.length > 0);
  };
  const remove = (assetId: string) =>
    attempt(
      () => sut.removeAssets(auth, id, { ids: [assetId] }),
      async () => !(await has(assetId)),
    );

  return {
    order: await attempt(
      () => sut.update(auth, id, { order: AssetOrder.Asc }),
      () => rowHas('order', AssetOrder.Asc),
    ),
    activity: await attempt(
      () => sut.update(auth, id, { isActivityEnabled: false }),
      () => rowHas('isActivityEnabled', false),
    ),
    name: await attempt(
      () => sut.update(auth, id, { albumName: 'after' }),
      () => rowHas('albumName', 'after'),
    ),
    cover: await attempt(
      () => sut.update(auth, id, { albumThumbnailAssetId: photos.others }),
      () => rowHas('albumThumbnailAssetId', photos.others),
    ),
    addOwn: await attempt(
      () => sut.addAssets(auth, id, { ids: [photos.addition] }),
      () => has(photos.addition),
    ),
    removeOwn: await remove(photos.own),
    removeOwners: await remove(photos.owners),
    removeOtherMembers: await remove(photos.others),
    removeContributed: await remove(photos.contributed),
    inviteUser: await attempt(
      () => sut.addUsers(auth, id, { albumUsers: [{ userId: users.guest.id, role: AlbumUserRole.Viewer }] }),
      async () => (await role(users.guest.id)) === AlbumUserRole.Viewer,
    ),
    changeRole: await attempt(
      () => sut.updateUser(auth, id, users.other.id, { role: AlbumUserRole.Editor }),
      async () => (await role(users.other.id)) === AlbumUserRole.Editor,
    ),
    removeUser: await attempt(
      () => sut.removeUser(auth, id, users.leaver.id),
      async () => (await role(users.leaver.id)) === undefined,
    ),
    deleteAlbum: await attempt(
      () => sut.delete(auth, id),
      async () => (await row()) === undefined,
    ),
  };
};

const assetsLeft = async ({ photos }: World) => {
  const rows = await database
    .selectFrom('asset')
    .select('id')
    .where('id', 'in', Object.values(photos))
    .where('deletedAt', 'is', null)
    .execute();
  return rows.length;
};

describe('shared album roles', () => {
  const grid: Record<string, string[]> = {};

  it.each(ACTORS)('album $album, space $space (linked: $linked), admin: $admin', async (actor) => {
    const world = await buildWorld(actor);
    const { id, email } = world.actor;
    const allowed = await run(world, factory.auth({ user: { id, email, isAdmin: actor.admin } }));

    const { album, space, linked, admin } = actor;
    grid[`album ${album} / space ${space}${linked ? '' : ' (not linked)'}${admin ? ' / admin' : ''}`] = Object.entries(
      allowed,
    )
      .filter(([, value]) => value)
      .map(([name]) => name);
    expect(allowed).toEqual(expected(actor));
    await expect(assetsLeft(world)).resolves.toBe(5);
  });

  it.each([false, true])('a shared link changes nothing in the album (allowUpload: %s)', async (allowUpload) => {
    const world = await buildWorld({ album: AlbumUserRole.Owner, space: 'none', linked: true, admin: false });
    const { sharedLink } = await world.ctx.newSharedLink({
      userId: world.actor.id,
      type: SharedLinkType.Album,
      albumId: world.album.id,
    });
    const auth = factory.auth({
      user: { id: world.actor.id },
      sharedLink: { id: sharedLink.id, albumId: world.album.id, allowUpload },
    });
    const allowed = await run(world, auth);
    grid[`shared link${allowUpload ? ' with upload' : ''}`] = Object.entries(allowed)
      .filter(([, value]) => value)
      .map(([name]) => name);
    expect(Object.values({ ...allowed, addOwn: false }).some(Boolean)).toBe(false);
    await expect(assetsLeft(world)).resolves.toBe(5);
  });

  it('matches the grid', () => {
    expect(Object.keys(grid)).toHaveLength(ACTORS.length + 2);
    expect(grid).toMatchSnapshot();
  });
});
