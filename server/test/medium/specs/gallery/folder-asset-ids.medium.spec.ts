import { Kysely } from 'kysely';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { GalleryViewService } from 'src/gallery/services/gallery-view.service.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { ViewRepository } from 'src/repositories/view-repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { ViewService } from 'src/services/view.service.js';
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
  const { ctx } = newMediumService(BaseService, {
    database: db,
    real: [ViewRepository, SharedSpaceRepository, FaceIdentityRepository],
    mock: [LoggingRepository],
  });
  return { ctx, sut: ctx.getService(GalleryViewService), view: ctx.getService(ViewService) };
};

const authFor = (user: { id: string }) => factory.auth({ user: { id: user.id } });

describe('GalleryViewService.getFolderAssetIds', () => {
  it('returns the folder and everything below it, on exact folder boundaries', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const add = async (originalPath: string) => {
      const { asset } = await ctx.newAsset({ ownerId: user.id, originalPath });
      return asset.id;
    };
    const direct = await add('/photos/a_b/1.jpg');
    const nested = await add('/photos/a_b/sub/2.jpg');
    const deep = await add('/photos/a_b/sub/deep/er/3.jpg');
    await add('/photos/a_bc/4.jpg');
    await add('/photos/a-b/5.jpg');
    await add('/photos/A_B/6.jpg');
    await add('/backup/photos/a_b/7.jpg');
    const percent = await add('/photos/100%/8.jpg');
    await add('/photos/100x/9.jpg');
    const relative = await add('upload/a_b/10.jpg');
    const ids = async (path: string) => {
      const assets = await sut.getFolderAssetIds(authFor(user), { path });
      return assets.map(({ id }) => id).toSorted();
    };

    for (const path of ['/photos/a_b', '/photos/a_b/']) {
      await expect(ids(path)).resolves.toEqual([direct, nested, deep].toSorted());
    }
    await expect(ids('/photos/a_b/sub')).resolves.toEqual([nested, deep].toSorted());
    await expect(ids('/photos/100%')).resolves.toEqual([percent]);
    await expect(ids('upload/a_b')).resolves.toEqual([relative]);
    await expect(ids('/photos/missing')).resolves.toEqual([]);
  });

  // Expectations written by hand (label -> who sees it in Folders), then compared with the folder page itself.
  it('shows each viewer exactly what the folder page shows them, folder by folder', async () => {
    const { ctx, sut, view } = setup();
    const { user: admin } = await ctx.newUser({ isAdmin: true });
    const { user: outsider } = await ctx.newUser();
    const { user: partner } = await ctx.newUser();
    await ctx.newPartner({ sharedById: admin.id, sharedWithId: partner.id, inTimeline: true });

    const { library } = await ctx.newLibrary({ ownerId: admin.id });
    const { space } = await ctx.newSharedSpace({ createdById: admin.id });
    await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id });
    const { result: album } = await ctx.newAlbum({ ownerId: admin.id });
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });
    const members: Record<string, { id: string }> = {};
    for (const role of [SharedSpaceRole.Viewer, SharedSpaceRole.Editor, SharedSpaceRole.Owner]) {
      const { user } = await ctx.newUser();
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role });
      members[role] = user;
    }
    const { user: hider } = await ctx.newUser();
    await ctx.newSharedSpaceMember({
      spaceId: space.id,
      userId: hider.id,
      role: SharedSpaceRole.Editor,
      showInTimeline: false,
    });

    const labels = new Map<string, string>();
    const add = async (label: string, folder: string, extra: Parameters<typeof ctx.newAsset>[0] = {}) => {
      const { asset } = await ctx.newAsset({ ownerId: admin.id, originalPath: `${folder}/${label}.jpg`, ...extra });
      labels.set(asset.id, label);
      return asset;
    };
    const libraryId = library.id;
    await add('library', '/ext', { libraryId });
    await add('library-deep', '/ext/2024/trip', { libraryId });
    await add('library-archived', '/ext/2024', { libraryId, visibility: AssetVisibility.Archive });
    await add('library-locked', '/ext/2024', { libraryId, visibility: AssetVisibility.Locked });
    await add('library-hidden', '/ext/2024', { libraryId, visibility: AssetVisibility.Hidden });
    await add('library-trashed', '/ext/2024', { libraryId, deletedAt: new Date() });
    const stacked = [
      await add('stack-1', '/ext/stack', { libraryId }),
      await add('stack-2', '/ext/stack', { libraryId }),
    ];
    await ctx.newStack(
      { ownerId: admin.id },
      stacked.map(({ id }) => id),
    );
    await add('private', '/ext/private');
    const direct = await add('direct', '/ext/direct');
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: direct.id, addedById: admin.id });
    const inAlbum = await add('album', '/ext/album');
    await ctx.newAlbumAsset({ albumId: album.id, assetId: inAlbum.id });
    await add('sibling', '/external', { libraryId });

    const inSpace = ['album', 'direct', 'library', 'library-deep', 'stack-1', 'stack-2'];
    const truth: [string, { id: string }, string[]][] = [
      ['admin', admin, [...inSpace, 'private']],
      ['viewer', members.viewer, inSpace],
      ['editor', members.editor, inSpace],
      ['owner', members.owner, inSpace],
      ['member who hid the space', hider, []],
      ['partner', partner, []],
      ['outsider', outsider, []],
    ];

    for (const [name, user, expected] of truth) {
      const auth = authFor(user);
      const tree = await sut.getFolderAssetIds(auth, { path: '/ext' });
      expect(tree.map(({ id }) => labels.get(id) ?? id).toSorted(), name).toEqual(expected.toSorted());
      expect(
        tree.every(({ ownerId }) => ownerId === admin.id),
        name,
      ).toBe(true);

      const paths = await view.getUniqueOriginalPaths(auth);
      const page: string[] = [];
      const below = paths.filter((path) => path === '/ext' || path.startsWith('/ext/'));
      for (const path of below) {
        const assets = await view.getAssetsByOriginalPath(auth, path);
        page.push(...assets.map(({ id }) => id));
      }
      expect(tree.map(({ id }) => id).toSorted(), name).toEqual(page.toSorted());
    }
  });
});
