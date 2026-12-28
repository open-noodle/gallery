import { Kysely, sql } from 'kysely';
import { AlbumUserRole, AssetStatus, SharedSpaceRole, SyncEntityType, SyncRequestType } from 'src/enum.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

/*
Cover stand-ins on phones follow the photos they are chosen from (specs/2026-12-27-private-mode-design.md, "Counts and
covers"; the `asset_private_stand_in_update` and `asset_private_stand_in_delete` triggers). An album or Space whose
stored cover is private shows a stand-in, chosen when read; phones re-read the row only when its updateId moves. So
when the photo standing in is trashed, re-dated or deleted, or another photo of the album or Space changes the pick,
the row is touched, whatever path the photo is in the Space by. Albums and Spaces with a cover that is not private are
Immich's own and are not touched (the controls).

Mutation-checked once each: with the trigger's album arm, its Space library path, the before-delete trigger or the
statement trigger's member touch removed, or the library path removed from `touchCoveredBy`, the case it covers failed;
with the trigger waiting for members another transaction is writing (no SKIP LOCKED), the concurrent case failed.
*/

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const thumbhash = Buffer.from('2225vHcVkZzNp3Q9G+FEA0nu6zUbGb4Tj4UOXkN0wRA=', 'base64');
const at = (day: number) => new Date(Date.UTC(2024, 0, day));

const setup = async () => {
  const ctx = new SyncTestContext(defaultDatabase);
  const owner = await ctx.newSyncAuthUser();
  const viewer = await ctx.newSyncAuthUser();
  const privateMode = ctx.get(PrivateModeRepository);
  const photo = async (day: number, extra: Record<string, unknown> = {}) => {
    const { asset } = await ctx.newAsset({
      ownerId: owner.user.id,
      fileCreatedAt: at(day),
      localDateTime: at(day),
      thumbhash,
      ...extra,
    });
    return asset.id;
  };
  return { ctx, owner, viewer, privateMode, photo };
};

/** The album rows a member's phone gets, as album id to cover. */
const albumCovers = (events: Array<{ type: string; data: unknown }>) =>
  Object.fromEntries(
    events
      .filter(({ type }) => type === SyncEntityType.AlbumV2)
      .map(({ data }) => [(data as { id: string }).id, (data as { thumbnailAssetId: string | null }).thumbnailAssetId]),
  );

/** The Space rows a member's phone gets, as Space id to cover. */
const spaceCovers = (events: Array<{ type: string; data: unknown }>) =>
  Object.fromEntries(
    events
      .filter(({ type }) => type === SyncEntityType.SharedSpaceV1)
      .map(({ data }) => [(data as { id: string }).id, (data as { thumbnailAssetId: string | null }).thumbnailAssetId]),
  );

const albumWith = async (world: Awaited<ReturnType<typeof setup>>, cover: string, others: string[]) => {
  const { ctx, owner, viewer } = world;
  const { album } = await ctx.newAlbum({ ownerId: owner.user.id, albumThumbnailAssetId: cover });
  for (const assetId of [cover, ...others]) {
    await ctx.newAlbumAsset({ albumId: album.id, assetId });
  }
  await ctx.newAlbumUser({ albumId: album.id, userId: viewer.user.id, role: AlbumUserRole.Viewer });
  return album.id;
};

describe('cover stand-ins on phones', () => {
  it("re-sends an album whose stand-in is trashed, re-dated or deleted; an album with a cover that isn't private stays", async () => {
    const world = await setup();
    const { ctx, viewer, privateMode, photo } = world;
    const [p, a, b, c] = [await photo(1), await photo(4), await photo(3), await photo(2)];
    const album = await albumWith(world, p, [a, b, c]);
    const [q, d] = [await photo(1), await photo(4)];
    const control = await albumWith(world, q, [d]);
    await privateMode.markPrivate([p]);
    const types = [SyncRequestType.AlbumsV2];
    const first = await ctx.syncStream(viewer.auth, types);
    expect(albumCovers(first)).toEqual({ [album]: a, [control]: q });
    await ctx.syncAckAll(viewer.auth, first);

    // Trashed: the next newest stands in.
    await defaultDatabase
      .updateTable('asset')
      .set({ deletedAt: new Date(), status: AssetStatus.Trashed })
      .where('id', 'in', [a, d])
      .execute();
    const trashed = await ctx.syncStream(viewer.auth, types);
    expect(albumCovers(trashed)).toEqual({ [album]: b });
    await ctx.syncAckAll(viewer.auth, trashed);

    // Re-dated: an older photo becomes the newest.
    await defaultDatabase
      .updateTable('asset')
      .set({ fileCreatedAt: at(9) })
      .where('id', '=', c)
      .execute();
    const redated = await ctx.syncStream(viewer.auth, types);
    expect(albumCovers(redated)).toEqual({ [album]: c });
    await ctx.syncAckAll(viewer.auth, redated);

    // Deleted outright, as Immich's delete job does.
    await defaultDatabase.deleteFrom('asset').where('id', '=', c).execute();
    const deleted = await ctx.syncStream(viewer.auth, types);
    expect(albumCovers(deleted)).toEqual({ [album]: b });
  });

  it('re-sends a Space whose stand-in comes through a linked library, when it is trashed or marked', async () => {
    const { ctx, owner, viewer, privateMode, photo } = await setup();
    const { library } = await ctx.newLibrary({ ownerId: owner.user.id });
    const spaceFor = async (cover: string, direct: string[]) => {
      const { space } = await ctx.newSharedSpace({ createdById: owner.user.id, thumbnailAssetId: cover });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.user.id, role: SharedSpaceRole.Owner });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.user.id, role: SharedSpaceRole.Viewer });
      for (const assetId of [cover, ...direct]) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: owner.user.id });
      }
      await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: owner.user.id });
      return space.id;
    };
    const [p, m] = [await photo(1), await photo(2)];
    const [l1, l2] = [await photo(6, { libraryId: library.id }), await photo(5, { libraryId: library.id })];
    const space = await spaceFor(p, [m]);
    const [q, n] = [await photo(1), await photo(3)];
    const control = await spaceFor(q, [n]);
    await privateMode.markPrivate([p]);
    const types = [SyncRequestType.SharedSpacesV1];
    const first = await ctx.syncStream(viewer.auth, types);
    expect(spaceCovers(first)).toEqual({ [space]: l1, [control]: q });
    await ctx.syncAckAll(viewer.auth, first);

    await defaultDatabase
      .updateTable('asset')
      .set({ deletedAt: new Date(), status: AssetStatus.Trashed })
      .where('id', '=', l1)
      .execute();
    const trashed = await ctx.syncStream(viewer.auth, types);
    expect(spaceCovers(trashed)).toEqual({ [space]: l2 });
    await ctx.syncAckAll(viewer.auth, trashed);

    // Marking the library photo standing in: the stand-in moves to the Space's own photo.
    await privateMode.markPrivate([l2]);
    const marked = await ctx.syncStream(viewer.auth, types);
    expect(spaceCovers(marked)).toEqual({ [space]: m });
  });

  it('re-sends a Space whose stand-in comes through a Space album, when it is re-dated', async () => {
    const { ctx, owner, viewer, privateMode, photo } = await setup();
    const spaceWithAlbum = async (cover: string, direct: string, albumPhoto: string) => {
      const { space } = await ctx.newSharedSpace({ createdById: owner.user.id, thumbnailAssetId: cover });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.user.id, role: SharedSpaceRole.Owner });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.user.id, role: SharedSpaceRole.Viewer });
      for (const assetId of [cover, direct]) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: owner.user.id });
      }
      const { album } = await ctx.newAlbum({ ownerId: owner.user.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: albumPhoto });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, addedById: owner.user.id });
      return space.id;
    };
    const [p, m, a] = [await photo(1), await photo(3), await photo(5)];
    const space = await spaceWithAlbum(p, m, a);
    const [q, n, b] = [await photo(1), await photo(3), await photo(5)];
    const control = await spaceWithAlbum(q, n, b);
    await privateMode.markPrivate([p]);
    const types = [SyncRequestType.SharedSpacesV1];
    const first = await ctx.syncStream(viewer.auth, types);
    expect(spaceCovers(first)).toEqual({ [space]: a, [control]: q });
    await ctx.syncAckAll(viewer.auth, first);

    await defaultDatabase
      .updateTable('asset')
      .set({ fileCreatedAt: at(2) })
      .where('id', 'in', [a, b])
      .execute();
    const redated = await ctx.syncStream(viewer.auth, types);
    expect(spaceCovers(redated)).toEqual({ [space]: m });
  });

  it('two photos of a stack holding a private photo change at once: neither waits for the other, and the stack comes again', async () => {
    const { ctx, owner, privateMode, photo } = await setup();
    const [p, a, b] = [await photo(1), await photo(2), await photo(3)];
    await ctx.newStack({ ownerId: owner.user.id }, [p, a, b]);
    await privateMode.markPrivate([p]);
    const types = [SyncRequestType.StacksV1, SyncRequestType.AssetsV2];
    await ctx.syncAckAll(owner.auth, await ctx.syncStream(owner.auth, types));

    // b is being written by another transaction, whose trigger will wait for the stack a's trigger touches. Waiting for
    // b in turn would deadlock; the lock timeout turns that wait into a failure here.
    let release!: () => void;
    const released = new Promise<void>((resolve) => (release = resolve));
    let hold!: () => void;
    const held = new Promise<void>((resolve) => (hold = resolve));
    const other = defaultDatabase.transaction().execute(async (tx) => {
      await sql`SELECT 1 FROM "asset" WHERE "id" = ${b} FOR NO KEY UPDATE`.execute(tx);
      hold();
      await released;
      await tx
        .updateTable('asset')
        .set({ fileCreatedAt: at(5) })
        .where('id', '=', b)
        .execute();
    });
    await held;
    const first = defaultDatabase.transaction().execute(async (tx) => {
      await sql`SET LOCAL lock_timeout = '5s'`.execute(tx);
      await tx
        .updateTable('asset')
        .set({ fileCreatedAt: at(6) })
        .where('id', '=', a)
        .execute();
    });
    const results = await Promise.allSettled([first.finally(release), other]);
    expect(results.map(({ status }) => status)).toEqual(['fulfilled', 'fulfilled']);

    const events = await ctx.syncStream(owner.auth, types);
    const assets = events
      .filter(({ type }) => type === SyncEntityType.AssetV2)
      .map(({ data }) => (data as { id: string }).id);
    expect(assets.toSorted()).toEqual([p, a, b].toSorted());
    expect(events.filter(({ type }) => type === SyncEntityType.StackV1)).toHaveLength(1);
  });

  it('deleting photos of a stack holding a private photo re-sends what is left of it; a stack with nothing private stays', async () => {
    const { ctx, owner, privateMode, photo } = await setup();
    const [p, x, y, z] = [await photo(1), await photo(2), await photo(3), await photo(4)];
    await ctx.newStack({ ownerId: owner.user.id }, [p, x, y, z]);
    const [q, u, v] = [await photo(1), await photo(2), await photo(3)];
    await ctx.newStack({ ownerId: owner.user.id }, [q, u, v]);
    await privateMode.markPrivate([p]);
    const types = [SyncRequestType.StacksV1, SyncRequestType.AssetsV2];
    await ctx.syncAckAll(owner.auth, await ctx.syncStream(owner.auth, types));

    // Several photos in one statement (the stand-in among them): Postgres must not refuse it. The stack is left with z
    // alone to show, so it folds: z comes again without its stack, and so does the owner's hidden row of p (Immich keeps
    // the stack row while it has two photos). Nothing of the other stack comes again: u's delete is Immich's own.
    await defaultDatabase.deleteFrom('asset').where('id', 'in', [x, y, u]).execute();
    const events = await ctx.syncStream(owner.auth, types);
    const assets = events.filter(({ type }) => type === SyncEntityType.AssetV2).map(({ data }) => data);
    expect(assets).toHaveLength(2);
    expect(assets).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ id: z, stackId: null }),
        expect.objectContaining({ id: p, stackId: null }),
      ]),
    );
    expect(events.filter(({ type }) => type === SyncEntityType.StackV1)).toEqual([]);
  });
});
