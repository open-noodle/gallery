/**
Where the photos of a folder can go (#939): PHOTO × ROLE × DESTINATION, with hand-written expectations.

The folder page lists the caller's own photos and those of the spaces they show. This pins what each destination the
web picker offers takes of them, that `getAddTargets` announces the same numbers, and that the rows are written.
No permission changed for #939: a cell that turns red here means a sharing rule moved.
*/
import { Kysely } from 'kysely';
import { SharedSpaceRole } from 'src/enum.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { GalleryAlbumService } from 'src/gallery/services/gallery-album.service.js';
import { GalleryViewService } from 'src/gallery/services/gallery-view.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StackRepository } from 'src/repositories/stack.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { ViewRepository } from 'src/repositories/view-repository.js';
import { DB } from 'src/schema/index.js';
import { AlbumService } from 'src/services/album.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

afterAll(async () => {
  await db?.destroy();
});

const setup = () => {
  const { sut: albums, ctx } = newMediumService(AlbumService, {
    database: db,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      FaceIdentityRepository,
      PartnerRepository,
      SharedSpaceRepository,
      SpaceAlbumRepository,
      StackRepository,
      UserRepository,
      ViewRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  return {
    ctx,
    albums,
    spaces: ctx.getService(SharedSpaceService),
    targets: ctx.getService(GalleryAlbumService),
    folders: ctx.getService(GalleryViewService),
  };
};
type Setup = ReturnType<typeof setup>;

const authFor = (user: { id: string }) => factory.auth({ user: { id: user.id } });

/** What an album holds, whichever of the two tables a photo sits in. */
const storedIn = async (albumId: string) => {
  const own = await db.selectFrom('album_asset').select('assetId').where('albumId', '=', albumId).execute();
  const contributed = await db
    .selectFrom('album_space_asset')
    .select('assetId')
    .where('albumId', '=', albumId)
    .execute();
  return [...own, ...contributed].map(({ assetId }) => assetId);
};

const PHOTOS = ['own', 'library', 'library-offline', 'pool', 'linked-album', 'partner'] as const;
type Photo = (typeof PHOTOS)[number];
const ROLES = [SharedSpaceRole.Viewer, SharedSpaceRole.Editor, SharedSpaceRole.Owner] as const;
type Destination = 'new album' | 'album linked to the space' | 'new album in the space' | 'the space' | 'another space';

/** Photos the caller may share themselves: accepted wherever they may write. */
const SHAREABLE: Photo[] = ['own', 'partner'];
/** All but the offline file of the library: an album of the space takes what the space shows online. */
const THROUGH_SPACE: Photo[] = ['own', 'library', 'pool', 'linked-album', 'partner'];

const TRUTH: Record<(typeof ROLES)[number], Record<Destination, Photo[] | 'refused'>> = {
  [SharedSpaceRole.Viewer]: {
    'new album': SHAREABLE,
    // The album belongs to someone else, so a viewer of the space may not write to it at all.
    'album linked to the space': 'refused',
    'new album in the space': 'refused',
    'the space': 'refused',
    'another space': SHAREABLE,
  },
  [SharedSpaceRole.Editor]: {
    'new album': SHAREABLE,
    'album linked to the space': THROUGH_SPACE,
    'new album in the space': THROUGH_SPACE,
    'the space': SHAREABLE,
    'another space': SHAREABLE,
  },
  [SharedSpaceRole.Owner]: {
    'new album': SHAREABLE,
    'album linked to the space': THROUGH_SPACE,
    'new album in the space': THROUGH_SPACE,
    'the space': SHAREABLE,
    'another space': SHAREABLE,
  },
};

const buildWorld = async ({ ctx }: Setup, role: SharedSpaceRole) => {
  const { user: host } = await ctx.newUser();
  const { user: caller } = await ctx.newUser();
  const { user: partner } = await ctx.newUser();
  await ctx.newPartner({ sharedById: partner.id, sharedWithId: caller.id, inTimeline: true });
  const { space } = await ctx.newSharedSpace({ createdById: host.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: host.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: caller.id, role });
  const { space: otherSpace } = await ctx.newSharedSpace({ createdById: caller.id });
  await ctx.newSharedSpaceMember({ spaceId: otherSpace.id, userId: caller.id, role: SharedSpaceRole.Owner });
  const { library } = await ctx.newLibrary({ ownerId: host.id });
  await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });
  const { result: sourceAlbum } = await ctx.newAlbum({ ownerId: host.id });
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: sourceAlbum.id });
  const { result: linkedAlbum } = await ctx.newAlbum({ ownerId: host.id });
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: linkedAlbum.id });

  const add = async (photo: Photo, ownerId: string, extra: object = {}) => {
    const { asset } = await ctx.newAsset({ ownerId, originalPath: `/family/${photo}/1.jpg`, ...extra });
    return asset.id;
  };
  const ids: Record<Photo, string> = {
    own: await add('own', caller.id),
    library: await add('library', host.id, { libraryId: library.id }),
    'library-offline': await add('library-offline', host.id, { libraryId: library.id, isOffline: true }),
    pool: await add('pool', host.id),
    'linked-album': await add('linked-album', host.id),
    partner: await add('partner', partner.id),
  };
  // A partner's photo is on the folder page only through a space.
  for (const assetId of [ids.pool, ids.partner]) {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: host.id });
  }
  await ctx.newAlbumAsset({ albumId: sourceAlbum.id, assetId: ids['linked-album'] });
  return { host, caller, space, otherSpace, library, linkedAlbum, ids };
};

describe('adding a folder: photo × role × destination', () => {
  it.each(ROLES)('space %s', async (role) => {
    const env = setup();
    const { albums, spaces, targets } = env;
    const { caller, space, otherSpace, linkedAlbum, ids } = await buildWorld(env, role);
    const auth = authFor(caller);
    const assetIds = Object.values(ids);
    const photos = (stored: string[]) => PHOTOS.filter((photo) => stored.includes(ids[photo]));
    const expected = TRUTH[role];

    const announced = await targets.getAddTargets(auth, { albumIds: [linkedAlbum.id], assetIds });
    expect(announced.shareableAssetCount).toBe(expected['new album'].length);

    const addToAlbum = async (albumId: string) => {
      const results = await albums.addAssets(auth, albumId, { ids: assetIds });
      const stored = await storedIn(albumId);
      expect(
        results
          .filter(({ success }) => success)
          .map(({ id }) => id)
          .toSorted(),
      ).toEqual(stored.toSorted());
      return photos(stored);
    };
    const addToSpace = async (spaceId: string) => {
      // One photo the caller may not share refuses the whole request, which is why the web sends the others only.
      await expect(spaces.addAssets(auth, spaceId, { assetIds })).rejects.toThrow();
      await spaces.addAssets(auth, spaceId, { assetIds: SHAREABLE.map((photo) => ids[photo]) });
      const rows = await db
        .selectFrom('shared_space_asset')
        .select('assetId')
        .where('spaceId', '=', spaceId)
        .where('addedById', '=', caller.id)
        .execute();
      return rows.map(({ assetId }) => assetId);
    };

    const { id: newAlbumId } = await albums.create(auth, { albumName: 'plain' });
    await expect(addToAlbum(newAlbumId)).resolves.toEqual(expected['new album']);

    if (expected['album linked to the space'] === 'refused') {
      await expect(addToAlbum(linkedAlbum.id)).rejects.toThrow();
      await expect(storedIn(linkedAlbum.id)).resolves.toEqual([]);
    } else {
      expect(announced.albums).toEqual([
        { albumId: linkedAlbum.id, acceptedAssetCount: expected['album linked to the space'].length },
      ]);
      await expect(addToAlbum(linkedAlbum.id)).resolves.toEqual(expected['album linked to the space']);
    }

    const { id: spaceAlbumId } = await albums.create(auth, { albumName: 'in the space' });
    if (expected['new album in the space'] === 'refused') {
      await expect(spaces.linkAlbum(auth, space.id, spaceAlbumId)).rejects.toThrow();
    } else {
      await spaces.linkAlbum(auth, space.id, spaceAlbumId);
      await expect(addToAlbum(spaceAlbumId)).resolves.toEqual(expected['new album in the space']);
    }

    if (expected['the space'] === 'refused') {
      await expect(spaces.addAssets(auth, space.id, { assetIds: [ids.own] })).rejects.toThrow();
    } else {
      // The partner's photo was in the pool already, so only the caller's own one is a new row of theirs.
      await expect(addToSpace(space.id)).resolves.toEqual([ids.own]);
    }
    const inOther = await addToSpace(otherSpace.id);
    expect(photos(inOther)).toEqual(expected['another space']);
  });
});

describe('adding a folder: whole folder, no partner', () => {
  it('a space editor puts a whole folder of another account library in a new album of the space', async () => {
    const { ctx, albums, spaces, targets, folders } = setup();
    const { user: libraryOwner } = await ctx.newUser({ isAdmin: true });
    const { user: editor } = await ctx.newUser();
    const { library } = await ctx.newLibrary({ ownerId: libraryOwner.id });
    const { space } = await ctx.newSharedSpace({ createdById: libraryOwner.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: libraryOwner.id, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Editor });
    await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });
    const add = async (originalPath: string) => {
      const { asset } = await ctx.newAsset({ ownerId: libraryOwner.id, libraryId: library.id, originalPath });
      return asset.id;
    };
    const wanted = [
      await add('/mnt/family/2024/1.jpg'),
      await add('/mnt/family/2024/summer/2.jpg'),
      await add('/mnt/family/2024/summer/beach/3.jpg'),
    ];
    await add('/mnt/family/2025/4.jpg');
    const auth = authFor(editor);

    const inFolder = await folders.getFolderAssetIds(auth, { path: '/mnt/family/2024' });
    const assetIds = inFolder.map(({ id }) => id);
    expect(assetIds.toSorted()).toEqual(wanted.toSorted());

    const announced = await targets.getAddTargets(auth, { albumIds: [], assetIds });
    expect(announced).toEqual({ albums: [], shareableAssetCount: 0 });

    const { id: albumId } = await albums.create(auth, { albumName: '2024' });
    await spaces.linkAlbum(auth, space.id, albumId);
    const results = await albums.addAssets(auth, albumId, { ids: assetIds });
    expect(results.every(({ success }) => success)).toBe(true);
    const stored = await storedIn(albumId);
    expect(stored.toSorted()).toEqual(wanted.toSorted());

    // Adding the folder again changes nothing and refuses nothing.
    const again = await albums.addAssets(auth, albumId, { ids: assetIds });
    expect(again.map(({ error }) => error)).toEqual(['duplicate', 'duplicate', 'duplicate']);
  });

  it('gives an album of one space only what that space shows when a folder spans two', async () => {
    const { ctx, albums, spaces, folders } = setup();
    const { user: host } = await ctx.newUser();
    const { user: editor } = await ctx.newUser();
    const spaceIds: string[] = [];
    const photos: string[] = [];
    for (const name of ['a', 'b']) {
      const { space } = await ctx.newSharedSpace({ createdById: host.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Editor });
      const { asset } = await ctx.newAsset({ ownerId: host.id, originalPath: `/two/${name}/1.jpg` });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: host.id });
      spaceIds.push(space.id);
      photos.push(asset.id);
    }
    const auth = authFor(editor);
    const inFolder = await folders.getFolderAssetIds(auth, { path: '/two' });
    const assetIds = inFolder.map(({ id }) => id);
    expect(assetIds).toEqual(photos);

    for (const [index, spaceId] of spaceIds.entries()) {
      const { id: albumId } = await albums.create(auth, { albumName: 'two' });
      await spaces.linkAlbum(auth, spaceId, albumId);
      await albums.addAssets(auth, albumId, { ids: assetIds });
      await expect(storedIn(albumId)).resolves.toEqual([photos[index]]);
    }
  });
});
