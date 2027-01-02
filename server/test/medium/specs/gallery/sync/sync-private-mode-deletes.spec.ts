import { Kysely, sql } from 'kysely';
import { TransactionHandle } from 'src/database.js';
import { AlbumUserRole, SharedSpaceRole, SyncEntityType, SyncRequestType } from 'src/enum.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { partnerPrivateDeleteArm } from 'src/gallery/utils/private-sync.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

/*
Private mode's mark-time deletes (specs/2026-12-27-private-mode-design.md, "Sync"; src/gallery/utils/private-sync.ts).

- A phone gets a delete only for a photo it could have had: the path it came by (a partnership, an album membership
  and the album link) and the session existed before the photo was marked. A new login, a reset or a later partner
  gets no delete, which would tell it the photo's id and when it was marked.
- An album member who is not the owner gets an asset delete, not only the album link's: Immich's app keeps a photo
  that loses its last album link (its prune at the end of a sync is commented out), with its EXIF and thumbhash.
- The mark stamps the watermarks phones read first (the flag's createId, the asset's updateId) in its last
  statements, so a sync running during the mark cannot ack past them.

Each floor was mutation-checked once (removed: the "never had it" cases below received the delete).
*/

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = async () => {
  const ctx = new SyncTestContext(defaultDatabase);
  const owner = await ctx.newSyncAuthUser();
  const viewer = await ctx.newSyncAuthUser();
  const privateMode = ctx.get(PrivateModeRepository);
  return { ctx, owner, viewer, privateMode };
};

/** Moves a mark an hour back, as if the photo had been private that long. */
const albumsOf = (events: Array<{ data: unknown }>) =>
  events.map(({ data }) => (data as { albumId: string }).albumId).toSorted();

const markedAgo = (db: Kysely<DB>, assetId: string) =>
  sql`UPDATE "asset_private" SET "createId" = immich_uuid_v7(now() - interval '1 hour') WHERE "assetId" = ${assetId}`.execute(
    db,
  );

/** Moves the createdAt of this test's rows three hours back, before every mark. */
const createdAgo = (
  db: Kysely<DB>,
  table: 'partner' | 'session' | 'album_user' | 'album_asset',
  column: string,
  id: string,
) =>
  sql`UPDATE ${sql.table(table)} SET "createdAt" = now() - interval '3 hours' WHERE ${sql.ref(column)} = ${id}`.execute(
    db,
  );

const deletedIds = (events: Array<{ type: string; data: unknown }>, type: SyncEntityType) =>
  events.filter((event) => event.type === type).map(({ data }) => (data as { assetId: string }).assetId);

describe('private mode deletes', () => {
  it('sends a partner no delete for a photo marked before the partnership, and one for a photo marked after', async () => {
    const { ctx, owner, viewer, privateMode } = await setup();
    const { asset: before } = await ctx.newAsset({ ownerId: owner.user.id });
    const { asset: after } = await ctx.newAsset({ ownerId: owner.user.id });
    // The viewer's login is older than both marks, so only the partnership tells them apart.
    await createdAgo(defaultDatabase, 'session', 'id', viewer.auth.session!.id);
    await privateMode.markPrivate([before.id]);
    await markedAgo(defaultDatabase, before.id);
    await ctx.newPartner({ sharedById: owner.user.id, sharedWithId: viewer.user.id });
    await privateMode.markPrivate([after.id]);

    const events = await ctx.syncStream(viewer.auth, [SyncRequestType.PartnerAssetsV2]);
    expect(deletedIds(events, SyncEntityType.PartnerAssetDeleteV1)).toEqual([after.id]);
  });

  it('sends a new login no delete for a photo marked before it, and an older login with no ack one', async () => {
    const { ctx, owner, viewer, privateMode } = await setup();
    await ctx.newPartner({ sharedById: owner.user.id, sharedWithId: viewer.user.id });
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id });
    // The partnership and the viewer's first login are older than the mark.
    await createdAgo(defaultDatabase, 'partner', 'sharedById', owner.user.id);
    await createdAgo(defaultDatabase, 'session', 'id', viewer.auth.session!.id);
    await privateMode.markPrivate([asset.id]);
    await markedAgo(defaultDatabase, asset.id);

    // The older login may have had the photo (a first sync cut short, say): it gets the delete.
    const old = await ctx.syncStream(viewer.auth, [SyncRequestType.PartnerAssetsV2]);
    expect(deletedIds(old, SyncEntityType.PartnerAssetDeleteV1)).toEqual([asset.id]);

    // A login made after the mark never had it.
    const { session } = await ctx.newSession({ userId: viewer.user.id });
    const fresh = { ...viewer.auth, session: { ...viewer.auth.session!, id: session.id } };
    const events = await ctx.syncStream(fresh, [SyncRequestType.PartnerAssetsV2]);
    expect(deletedIds(events, SyncEntityType.PartnerAssetDeleteV1)).toEqual([]);
  });

  it('deletes the photo itself for an album member, not only its link, and sends it back on unmarking', async () => {
    const { ctx, owner, viewer, privateMode } = await setup();
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id });
    await ctx.newExif({ assetId: asset.id, make: 'Canon' });
    const { album } = await ctx.newAlbum({ ownerId: owner.user.id });
    await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
    await ctx.newAlbumUser({ albumId: album.id, userId: viewer.user.id, role: AlbumUserRole.Viewer });
    // Immich's app asks for every stream; the partner stream is where the asset delete travels.
    const types = [
      SyncRequestType.PartnerAssetsV2,
      SyncRequestType.AlbumToAssetsV1,
      SyncRequestType.AlbumAssetsV2,
      SyncRequestType.AlbumAssetExifsV1,
    ];
    for (const receiver of [viewer, owner]) {
      await ctx.syncAckAll(receiver.auth, await ctx.syncStream(receiver.auth, types));
    }

    await privateMode.markPrivate([asset.id]);
    const member = await ctx.syncStream(viewer.auth, types);
    expect(deletedIds(member, SyncEntityType.PartnerAssetDeleteV1)).toEqual([asset.id]);
    expect(deletedIds(member, SyncEntityType.AlbumToAssetDeleteV1)).toEqual([asset.id]);
    // The owner keeps the hidden row (AssetSync): only the link goes.
    const ownerEvents = await ctx.syncStream(owner.auth, types);
    expect(deletedIds(ownerEvents, SyncEntityType.PartnerAssetDeleteV1)).toEqual([]);
    expect(deletedIds(ownerEvents, SyncEntityType.AlbumToAssetDeleteV1)).toEqual([asset.id]);
    await ctx.syncAckAll(viewer.auth, member);
    await ctx.assertSyncIsComplete(viewer.auth, types);

    await privateMode.unmarkPrivate([asset.id]);
    const back = await ctx.syncStream(viewer.auth, types);
    expect(back.map(({ type }) => type)).toEqual(
      expect.arrayContaining([
        SyncEntityType.AlbumAssetCreateV2,
        SyncEntityType.AlbumAssetExifCreateV1,
        SyncEntityType.AlbumToAssetV1,
      ]),
    );
  });

  it('sends no delete to an album member who joined, or through a link made, after the mark', async () => {
    const { ctx, owner, viewer, privateMode } = await setup();
    const late = await ctx.newSyncAuthUser();
    const { asset: joined } = await ctx.newAsset({ ownerId: owner.user.id });
    const { asset: linked } = await ctx.newAsset({ ownerId: owner.user.id });
    const { album } = await ctx.newAlbum({ ownerId: owner.user.id });
    await ctx.newAlbumAsset({ albumId: album.id, assetId: joined.id });
    await ctx.newAlbumUser({ albumId: album.id, userId: viewer.user.id, role: AlbumUserRole.Viewer });
    await createdAgo(defaultDatabase, 'album_asset', 'albumId', album.id);
    await createdAgo(defaultDatabase, 'album_user', 'albumId', album.id);
    await createdAgo(defaultDatabase, 'session', 'id', viewer.auth.session!.id);
    // The late member's login is older than the marks too: only their joining after the marks tells them apart.
    await createdAgo(defaultDatabase, 'session', 'id', late.auth.session!.id);
    await privateMode.markPrivate([joined.id, linked.id]);
    await markedAgo(defaultDatabase, joined.id);
    await markedAgo(defaultDatabase, linked.id);
    // After the marks: a new member, and a link to a photo that was already private.
    await ctx.newAlbumUser({ albumId: album.id, userId: late.user.id, role: AlbumUserRole.Viewer });
    await ctx.newAlbumAsset({ albumId: album.id, assetId: linked.id });

    const types = [SyncRequestType.PartnerAssetsV2, SyncRequestType.AlbumToAssetsV1];
    const lateEvents = await ctx.syncStream(late.auth, types);
    expect(deletedIds(lateEvents, SyncEntityType.PartnerAssetDeleteV1)).toEqual([]);
    expect(deletedIds(lateEvents, SyncEntityType.AlbumToAssetDeleteV1)).toEqual([]);
    // The member from before may have had the photo that was linked then, and not the one linked after.
    const viewerEvents = await ctx.syncStream(viewer.auth, types);
    expect(deletedIds(viewerEvents, SyncEntityType.PartnerAssetDeleteV1)).toEqual([joined.id]);
    expect(deletedIds(viewerEvents, SyncEntityType.AlbumToAssetDeleteV1)).toEqual([joined.id]);
  });

  // Mutation-checked: with no floor when the session is missing, the call without one received the delete.
  it('sends no delete without an ack or a session to put a floor under it', async () => {
    const { ctx, owner, viewer, privateMode } = await setup();
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id });
    await ctx.newPartner({ sharedById: owner.user.id, sharedWithId: viewer.user.id });
    await createdAgo(defaultDatabase, 'partner', 'sharedById', owner.user.id);
    await createdAgo(defaultDatabase, 'session', 'id', viewer.auth.session!.id);
    await privateMode.markPrivate([asset.id]);
    await markedAgo(defaultDatabase, asset.id);

    const trx = new TransactionHandle(await defaultDatabase.startTransaction().execute());
    const { nowId } = await sql<{ nowId: string }>`SELECT immich_uuid_v7() AS "nowId"`
      .execute(trx.unwrap())
      .then(({ rows }) => rows[0]);
    const deletes = (sessionId?: string) =>
      partnerPrivateDeleteArm({ trx, userId: viewer.user.id, nowId, sessionId })
        .execute()
        .then((rows) => rows.map(({ assetId }) => assetId));
    // Control: the viewer's login predates the mark, so with it the delete goes.
    await expect(deletes(viewer.auth.session!.id)).resolves.toEqual([asset.id]);
    await expect(deletes()).resolves.toEqual([]);
    await trx.rollback();
  });

  // Mutation-checked: with the album arm's id the flag's createId alone, the second link's delete was never sent.
  it('gives each album link of a marked photo its own ack, so a sync cut between them sends the rest', async () => {
    const { ctx, owner, viewer, privateMode } = await setup();
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id });
    const albumIds: string[] = [];
    for (let index = 0; index < 3; index++) {
      const { album } = await ctx.newAlbum({ ownerId: owner.user.id }, [asset.id]);
      await ctx.newAlbumUser({ albumId: album.id, userId: viewer.user.id, role: AlbumUserRole.Viewer });
      albumIds.push(album.id);
    }
    const types = [SyncRequestType.AlbumToAssetsV1];
    await ctx.syncAckAll(viewer.auth, await ctx.syncStream(viewer.auth, types));

    await privateMode.markPrivate([asset.id]);
    const events = await ctx.syncStream(viewer.auth, types);
    const [first, ...rest] = events.filter(({ type }) => type === SyncEntityType.AlbumToAssetDeleteV1);
    expect(rest).toHaveLength(2);
    await ctx.syncAckAll(viewer.auth, [first]);
    const resumed = await ctx.syncStream(viewer.auth, types);
    expect(albumsOf(resumed.filter(({ type }) => type === SyncEntityType.AlbumToAssetDeleteV1))).toEqual(
      albumsOf(rest),
    );
    expect(albumsOf([first, ...rest])).toEqual(albumIds.toSorted());
    // Control: once all are acked, nothing more comes.
    await ctx.syncAckAll(viewer.auth, resumed);
    await ctx.assertSyncIsComplete(viewer.auth, types);
  });

  it("stamps the flag's createId and the photo's updateId after every other row the mark writes", async () => {
    const { ctx, owner, viewer, privateMode } = await setup();
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id });
    const { asset: other } = await ctx.newAsset({ ownerId: owner.user.id });
    const { stack } = await ctx.newStack({ ownerId: owner.user.id }, [asset.id, other.id]);
    const { space } = await ctx.newSharedSpace({ createdById: owner.user.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.user.id, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.user.id, role: SharedSpaceRole.Viewer });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.user.id });

    await privateMode.markPrivate([asset.id]);
    const flag = await defaultDatabase
      .selectFrom('asset_private')
      .select('createId')
      .where('assetId', '=', asset.id)
      .executeTakeFirstOrThrow();
    const written = await Promise.all([
      defaultDatabase.selectFrom('stack').select('updateId as id').where('id', '=', stack.id).executeTakeFirstOrThrow(),
      defaultDatabase.selectFrom('asset').select('updateId as id').where('id', '=', other.id).executeTakeFirstOrThrow(),
      defaultDatabase
        .selectFrom('shared_space_asset_audit')
        .select('id')
        .where('assetId', '=', asset.id)
        .executeTakeFirstOrThrow(),
    ]);
    const photo = await defaultDatabase
      .selectFrom('asset')
      .select('updateId')
      .where('id', '=', asset.id)
      .executeTakeFirstOrThrow();
    for (const { id } of written) {
      expect(photo.updateId > id).toBe(true);
      expect(flag.createId > id).toBe(true);
    }
  });
});
