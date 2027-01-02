import { Kysely, sql } from 'kysely';
import { AlbumUserRole, AssetVisibility, SharedSpaceRole, SyncEntityType, SyncRequestType } from 'src/enum.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// Private mode in the sync streams (specs/2026-12-27-private-mode-design.md, "Sync"): until the phone apps learn
// private mode, the owner's phones keep the row as hidden, and every other phone drops the photo.
// Mutation-checked: with the owner's projection (`privateOwnerSyncAsset`) sending the thumbhash of a marked photo,
// the first test fails.

let defaultDatabase: Kysely<DB>;

const setup = async () => {
  const ctx = new SyncTestContext(defaultDatabase);
  const owner = await ctx.newSyncAuthUser();
  const viewer = await ctx.newSyncAuthUser();
  const privateMode = ctx.get(PrivateModeRepository);
  return { ctx, owner, viewer, privateMode };
};

const thumbhash = Buffer.from('2225vHcVkZzNp3Q9G+FEA0nu6zUbGb4Tj4UOXkN0wRA=', 'base64');

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe('private mode sync', () => {
  it("sends the owner's private photo as hidden, without thumbhash or stack, and whole again when unmarked", async () => {
    const { ctx, owner, privateMode } = await setup();
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id, thumbhash });
    const { asset: other } = await ctx.newAsset({ ownerId: owner.user.id });
    const { stack } = await ctx.newStack({ ownerId: owner.user.id }, [asset.id, other.id]);

    const first = await ctx.syncStream(owner.auth, [SyncRequestType.AssetsV2]);
    await ctx.syncAckAll(owner.auth, first);

    await privateMode.markPrivate([asset.id]);
    const marked = await ctx.syncStream(owner.auth, [SyncRequestType.AssetsV2]);
    // The marked photo comes last: its updateId is stamped by the mark's last statement (PrivateModeRepository.stampLast).
    expect(marked).toEqual([
      // The stack folds on the phone (one photo left to show), so the other photo comes again without it.
      expect.objectContaining({
        type: SyncEntityType.AssetV2,
        data: expect.objectContaining({ id: other.id, stackId: null }),
      }),
      expect.objectContaining({
        type: SyncEntityType.AssetV2,
        data: expect.objectContaining({
          id: asset.id,
          visibility: AssetVisibility.Hidden,
          thumbhash: null,
          stackId: null,
        }),
      }),
      expect.objectContaining({ type: SyncEntityType.SyncCompleteV1 }),
    ]);
    await ctx.syncAckAll(owner.auth, marked);

    await privateMode.unmarkPrivate([asset.id]);
    const unmarked = await ctx.syncStream(owner.auth, [SyncRequestType.AssetsV2]);
    expect(unmarked).toEqual([
      expect.objectContaining({
        type: SyncEntityType.AssetV2,
        data: expect.objectContaining({ id: other.id, stackId: stack.id }),
      }),
      expect.objectContaining({
        type: SyncEntityType.AssetV2,
        data: expect.objectContaining({
          id: asset.id,
          visibility: AssetVisibility.Timeline,
          thumbhash: thumbhash.toString('base64'),
          stackId: stack.id,
        }),
      }),
      expect.objectContaining({ type: SyncEntityType.SyncCompleteV1 }),
    ]);
  });

  it('keeps a Locked photo locked for the owner', async () => {
    const { ctx, owner, privateMode } = await setup();
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id, visibility: AssetVisibility.Locked });
    await privateMode.markPrivate([asset.id]);
    const response = await ctx.syncStream(owner.auth, [SyncRequestType.AssetsV2]);
    expect(response).toEqual([
      expect.objectContaining({ data: expect.objectContaining({ id: asset.id, visibility: AssetVisibility.Locked }) }),
      expect.objectContaining({ type: SyncEntityType.SyncCompleteV1 }),
    ]);
  });

  it("withholds a partner's private photo, its EXIF and its stack, deletes it once marked, and sends it back", async () => {
    const { ctx, owner, viewer, privateMode } = await setup();
    await ctx.newPartner({ sharedById: owner.user.id, sharedWithId: viewer.user.id });
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id });
    await ctx.newExif({ assetId: asset.id, make: 'Canon' });
    const { asset: other } = await ctx.newAsset({ ownerId: owner.user.id });
    await ctx.newStack({ ownerId: owner.user.id }, [asset.id, other.id]);

    const types = [
      SyncRequestType.PartnerAssetsV2,
      SyncRequestType.PartnerAssetExifsV1,
      SyncRequestType.PartnerStacksV1,
    ];
    const first = await ctx.syncStream(viewer.auth, types);
    expect(first.filter(({ type }) => type === SyncEntityType.PartnerAssetV2)).toHaveLength(2);
    await ctx.syncAckAll(viewer.auth, first);

    await privateMode.markPrivate([asset.id]);
    const marked = await ctx.syncStream(viewer.auth, types);
    expect(marked).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ type: SyncEntityType.PartnerAssetDeleteV1, data: { assetId: asset.id } }),
      ]),
    );
    // The stack folds for the partner (one photo left), so only the other photo comes again, without its stack.
    expect(marked.filter(({ type }) => type === SyncEntityType.PartnerAssetV2).map(({ data }) => data)).toEqual([
      expect.objectContaining({ id: other.id, stackId: null }),
    ]);
    expect(marked.some(({ type }) => type === SyncEntityType.PartnerAssetExifV1)).toBe(false);
    expect(marked.some(({ type }) => type === SyncEntityType.PartnerStackV1)).toBe(false);
    await ctx.syncAckAll(viewer.auth, marked);
    await ctx.assertSyncIsComplete(viewer.auth, types);

    // A new partner (a backfill) gets nothing of it either, not even its delete: the photo was private an hour before
    // the partnership (the delete arm's one-second slack is sync-private-mode-deletes.spec.ts's).
    await sql`UPDATE "asset_private" SET "createId" = immich_uuid_v7(now() - interval '1 hour') WHERE "assetId" = ${asset.id}`.execute(
      ctx.database,
    );
    const late = await ctx.newSyncAuthUser();
    await ctx.newPartner({ sharedById: owner.user.id, sharedWithId: late.user.id });
    const backfill = await ctx.syncStream(late.auth, types);
    expect(backfill.map(({ type }) => type)).toEqual([SyncEntityType.PartnerAssetV2, SyncEntityType.SyncCompleteV1]);
    expect(backfill.find(({ type }) => type === SyncEntityType.PartnerAssetV2)?.data).toEqual(
      expect.objectContaining({ id: other.id, stackId: null }),
    );

    await privateMode.unmarkPrivate([asset.id]);
    const unmarked = await ctx.syncStream(viewer.auth, types);
    expect(unmarked).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          type: SyncEntityType.PartnerAssetV2,
          data: expect.objectContaining({ id: asset.id }),
        }),
        expect.objectContaining({
          type: SyncEntityType.PartnerAssetExifV1,
          data: expect.objectContaining({ assetId: asset.id }),
        }),
        expect.objectContaining({ type: SyncEntityType.PartnerStackV1 }),
      ]),
    );
  });

  it.each([
    ['the album owner (the photo owner)', true],
    ['an album member', false],
  ])('drops the album link for %s, withholds the album rows, and sends them back', async (_label, isOwner) => {
    const { ctx, owner, viewer, privateMode } = await setup();
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id });
    await ctx.newExif({ assetId: asset.id, make: 'Canon' });
    const { album } = await ctx.newAlbum({ ownerId: owner.user.id });
    await ctx.newAlbumAsset({ albumId: album.id, assetId: asset.id });
    await ctx.newAlbumUser({ albumId: album.id, userId: viewer.user.id, role: AlbumUserRole.Viewer });
    const receiver = isOwner ? owner : viewer;

    const types = [SyncRequestType.AlbumToAssetsV1, SyncRequestType.AlbumAssetsV2, SyncRequestType.AlbumAssetExifsV1];
    const first = await ctx.syncStream(receiver.auth, types);
    expect(first.some(({ type }) => type === SyncEntityType.AlbumToAssetV1)).toBe(true);
    await ctx.syncAckAll(receiver.auth, first);

    await privateMode.markPrivate([asset.id]);
    const marked = await ctx.syncStream(receiver.auth, types);
    expect(marked).toEqual([
      expect.objectContaining({
        type: SyncEntityType.AlbumToAssetDeleteV1,
        data: { albumId: album.id, assetId: asset.id },
      }),
      expect.objectContaining({ type: SyncEntityType.SyncCompleteV1 }),
    ]);
    await ctx.syncAckAll(receiver.auth, marked);
    await ctx.assertSyncIsComplete(receiver.auth, types);

    await privateMode.unmarkPrivate([asset.id]);
    const unmarked = await ctx.syncStream(receiver.auth, types);
    expect(unmarked).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          type: SyncEntityType.AlbumToAssetV1,
          data: { albumId: album.id, assetId: asset.id },
        }),
      ]),
    );
    expect(unmarked.map(({ type }) => type)).toEqual(
      expect.arrayContaining([SyncEntityType.AlbumAssetCreateV2, SyncEntityType.AlbumAssetExifCreateV1]),
    );
  });

  it('marks again after an unmark, and deletes again', async () => {
    const { ctx, owner, viewer, privateMode } = await setup();
    await ctx.newPartner({ sharedById: owner.user.id, sharedWithId: viewer.user.id });
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id });
    const types = [SyncRequestType.PartnerAssetsV2];

    await ctx.syncAckAll(viewer.auth, await ctx.syncStream(viewer.auth, types));
    await privateMode.markPrivate([asset.id]);
    await ctx.syncAckAll(viewer.auth, await ctx.syncStream(viewer.auth, types));
    await privateMode.unmarkPrivate([asset.id]);
    await ctx.syncAckAll(viewer.auth, await ctx.syncStream(viewer.auth, types));
    await privateMode.markPrivate([asset.id]);

    await expect(ctx.syncStream(viewer.auth, types)).resolves.toEqual([
      expect.objectContaining({ type: SyncEntityType.PartnerAssetDeleteV1, data: { assetId: asset.id } }),
      expect.objectContaining({ type: SyncEntityType.SyncCompleteV1 }),
    ]);
  });

  it.each([SharedSpaceRole.Owner, SharedSpaceRole.Editor, SharedSpaceRole.Viewer])(
    'drops the photo from a Space for a member with role %s, and from the owner too, and sends it back',
    async (role) => {
      const { ctx, owner, viewer, privateMode } = await setup();
      const { asset } = await ctx.newAsset({ ownerId: owner.user.id });
      const { asset: open } = await ctx.newAsset({ ownerId: owner.user.id });
      const { space } = await ctx.newSharedSpace({ createdById: owner.user.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.user.id, role: SharedSpaceRole.Owner });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.user.id, role });
      for (const { id } of [asset, open]) {
        await ctx.newExif({ assetId: id, make: 'Canon' });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: id, addedById: owner.user.id });
      }

      const types = [
        SyncRequestType.SharedSpaceToAssetsV1,
        SyncRequestType.SharedSpaceAssetsV1,
        SyncRequestType.SharedSpaceAssetExifsV1,
      ];
      for (const receiver of [viewer, owner]) {
        await ctx.syncAckAll(receiver.auth, await ctx.syncStream(receiver.auth, types));
      }

      await privateMode.markPrivate([asset.id]);
      for (const receiver of [viewer, owner]) {
        const marked = await ctx.syncStream(receiver.auth, types);
        expect(marked).toEqual([
          expect.objectContaining({
            type: SyncEntityType.SharedSpaceToAssetDeleteV1,
            data: expect.objectContaining({ spaceId: space.id, assetId: asset.id }),
          }),
          expect.objectContaining({ type: SyncEntityType.SyncCompleteV1 }),
        ]);
        await ctx.syncAckAll(receiver.auth, marked);
        await ctx.assertSyncIsComplete(receiver.auth, types);
      }

      // A member who joins later gets the ordinary photo (the control), and nothing of the private one.
      const late = await ctx.newSyncAuthUser();
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: late.user.id, role });
      const backfill = await ctx.syncStream(late.auth, types);
      // Every row naming a photo, but the private photo's delete (a no-op on phones).
      const named = backfill
        .filter(({ type }) => type !== SyncEntityType.SharedSpaceToAssetDeleteV1)
        .map(({ data }) => {
          const { id, assetId = id } = data as { id?: string; assetId?: string };
          return assetId;
        })
        .filter((id) => id !== undefined);
      expect(new Set(named)).toEqual(new Set([open.id]));

      await privateMode.unmarkPrivate([asset.id]);
      for (const receiver of [viewer, owner]) {
        const unmarked = await ctx.syncStream(receiver.auth, types);
        expect(unmarked).toEqual(
          expect.arrayContaining([
            expect.objectContaining({
              type: SyncEntityType.SharedSpaceToAssetV1,
              data: expect.objectContaining({ spaceId: space.id, assetId: asset.id }),
            }),
          ]),
        );
      }
    },
  );

  it.each([
    ['a member of a Space linking the library', false],
    ['the library owner', true],
  ])('leaves a private library photo out for %s', async (_label, isOwner) => {
    const { ctx, owner, viewer, privateMode } = await setup();
    const { library } = await ctx.newLibrary({ ownerId: owner.user.id });
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id, libraryId: library.id });
    await ctx.newExif({ assetId: asset.id, make: 'Canon' });
    const { space } = await ctx.newSharedSpace({ createdById: owner.user.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.user.id, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.user.id, role: SharedSpaceRole.Viewer });
    await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: library.id, addedById: owner.user.id });
    const receiver = isOwner ? owner : viewer;
    const types = [SyncRequestType.LibraryAssetsV1, SyncRequestType.LibraryAssetExifsV1];

    await ctx.syncAckAll(receiver.auth, await ctx.syncStream(receiver.auth, types));
    await privateMode.markPrivate([asset.id]);
    const marked = await ctx.syncStream(receiver.auth, types);
    // The member's phone deletes it; the owner's keeps the hidden row from AssetSync and gets nothing here.
    expect(marked.map(({ type }) => type)).toEqual(
      isOwner ? [SyncEntityType.SyncCompleteV1] : [SyncEntityType.LibraryAssetDeleteV1, SyncEntityType.SyncCompleteV1],
    );
    await ctx.syncAckAll(receiver.auth, marked);

    await privateMode.unmarkPrivate([asset.id]);
    const unmarked = await ctx.syncStream(receiver.auth, types);
    expect(unmarked.map(({ type }) => type)).toEqual(expect.arrayContaining([SyncEntityType.LibraryAssetCreateV1]));
  });

  it("never sends someone else's private photo as a favourite", async () => {
    const { ctx, owner, viewer, privateMode } = await setup();
    await ctx.newPartner({ sharedById: owner.user.id, sharedWithId: viewer.user.id });
    const { asset } = await ctx.newAsset({ ownerId: owner.user.id });
    const { asset: own } = await ctx.newAsset({ ownerId: viewer.user.id });
    await ctx.database
      .insertInto('asset_favorite')
      .values([
        { userId: viewer.user.id, assetId: asset.id },
        { userId: viewer.user.id, assetId: own.id },
      ])
      .execute();
    await privateMode.markPrivate([asset.id, own.id]);

    const response = await ctx.syncStream(viewer.auth, [SyncRequestType.AssetFavoritesV1]);
    const ids = response.map(({ data }) => (data as { assetId?: string }).assetId).filter(Boolean);
    expect(ids).toEqual([own.id]);
  });
});
