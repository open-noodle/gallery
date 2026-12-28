/**
A scope condition has two forms: one tests each photo, and `wholeScope` collects the ids first, for a read of everything
in scope (#1466). A path added to one form only would show or hide photos depending on the filter, so both forms run here
on the same photos, one per path and per reason to be left out.
*/
import { Expression, ExpressionBuilder, Kysely, SqlBool, sql } from 'kysely';
import { AlbumUserRole, SharedSpaceRole } from 'src/enum.js';
import { inViewerAlbum } from 'src/gallery/utils/viewer-albums.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { accessibleTimelineAssetPredicate, spaceAssetIdIn } from 'src/utils/shared-space-album-scope.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// Lists, not sets, so a photo returned twice shows.
const sorted = (rows: { name: string }[]) => rows.map(({ name }) => name).toSorted();

const timelineScope = async (db: Kysely<DB>, userId: string, wholeScope: boolean) => {
  const { rows } = await sql<{ name: string }>`
    WITH timeline_spaces AS (
      SELECT "spaceId" FROM shared_space_member WHERE "userId" = ${userId} AND "showInTimeline" = true
    )
    SELECT asset."originalFileName" AS name FROM asset
    WHERE ${accessibleTimelineAssetPredicate({ userId, hasTimelineSpaces: true, wholeScope })}
  `.execute(db);
  return sorted(rows);
};

const matching = async (db: Kysely<DB>, condition: (eb: ExpressionBuilder<DB, 'asset'>) => Expression<SqlBool>) =>
  sorted(await db.selectFrom('asset').select('asset.originalFileName as name').where(condition).execute());

describe('whole-scope forms of the scope conditions', () => {
  let db: Kysely<DB>;
  let viewerId: string;
  let spaceId: string;

  beforeAll(async () => {
    db = await getKyselyDB();
    const { ctx } = newMediumService(BaseService, { database: db, real: [], mock: [LoggingRepository] });
    const { user: viewer } = await ctx.newUser();
    const { user: owner } = await ctx.newUser();
    viewerId = viewer.id;

    const add = async (name: string, ownerId = owner.id, dto: object = {}) => {
      const { asset } = await ctx.newAsset({ ownerId, originalFileName: name, ...dto });
      return asset.id;
    };
    const newSpace = async (showInTimeline = true) => {
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      const role = SharedSpaceRole.Viewer;
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewerId, role, showInTimeline });
      return space.id;
    };
    const newAlbum = async (assetIds: string[], ownerId = owner.id) => {
      const { album } = await ctx.newAlbum({ ownerId }, assetIds);
      return album.id;
    };

    spaceId = await newSpace();
    const twice = await add('direct and album');
    for (const assetId of [await add('direct'), twice]) {
      await ctx.newSharedSpaceAsset({ spaceId, assetId });
    }
    const { library } = await ctx.newLibrary({ ownerId: owner.id });
    await add('library', owner.id, { libraryId: library.id });
    await ctx.newSharedSpaceLibrary({ spaceId, libraryId: library.id });
    const linked = await newAlbum([await add('linked album'), twice]);
    await ctx.newSharedSpaceAlbum({ spaceId, albumId: linked });
    await ctx.newAlbumSpaceAsset({ albumId: linked, assetId: await add('contribution'), spaceId });
    const offTab = await newAlbum([await add('album off the tab')]);
    await ctx.newSharedSpaceAlbum({ spaceId, albumId: offTab, showInTimeline: false });
    const deleted = await newAlbum([await add('deleted album')]);
    await ctx.newSharedSpaceAlbum({ spaceId, albumId: deleted });
    await ctx.softDeleteAlbum(deleted);

    // Through a space the album is not linked to.
    const unlinkedSpaceId = await newSpace();
    await ctx.newAlbumSpaceAsset({ albumId: linked, assetId: await add('unlinked space'), spaceId: unlinkedSpaceId });

    await ctx.newSharedSpaceAsset({ spaceId: await newSpace(false), assetId: await add('space off the timeline') });

    await add('own', viewerId);
    await newAlbum([await add('own album', viewerId)], viewerId);
    const shared = await newAlbum([await add('shared album')]);
    await ctx.newAlbumUser({ albumId: shared, userId: viewerId, role: AlbumUserRole.Viewer });
    await newAlbum([await add('album of another member')]);
  }, 60_000);

  it('reaches the same photos of the timeline spaces', async () => {
    const testedOneByOne = await timelineScope(db, viewerId, false);
    expect(testedOneByOne).toEqual([
      'contribution',
      'direct',
      'direct and album',
      'library',
      'linked album',
      'own',
      'own album',
    ]);
    expect(await timelineScope(db, viewerId, true)).toEqual(testedOneByOne);
  });

  it('finds the same photos in the albums the viewer can see', async () => {
    const inAlbum = await matching(db, (eb) => inViewerAlbum(eb, viewerId));
    expect(inAlbum).toEqual([
      'album off the tab',
      'contribution',
      'direct and album',
      'linked album',
      'own album',
      'shared album',
    ]);
    expect(await matching(db, (eb) => inViewerAlbum(eb, viewerId, true))).toEqual(inAlbum);
    expect(await matching(db, (eb) => eb.not(inViewerAlbum(eb, viewerId, true)))).toEqual(
      await matching(db, (eb) => eb.not(inViewerAlbum(eb, viewerId))),
    );
  });

  // In no visible album: the direct and library photos only.
  it.each([
    [true, ['contribution', 'direct and album', 'linked album']],
    [false, ['direct', 'library']],
  ])('narrows a space to the photos in an album (%s) as the two conditions do', async (inAlbum, expected) => {
    const space = { scope: { spaceId }, albumTimelineGate: 'space-tab' } as const;
    const two = await matching(db, (eb) => {
      const filed = inViewerAlbum(eb, viewerId);
      return eb.and([spaceAssetIdIn(eb, space), inAlbum ? filed : eb.not(filed)]);
    });
    expect(two).toEqual(expected);
    expect(await matching(db, (eb) => spaceAssetIdIn(eb, { ...space, albumFilter: { viewerId, inAlbum } }))).toEqual(
      expected,
    );
  });
});
