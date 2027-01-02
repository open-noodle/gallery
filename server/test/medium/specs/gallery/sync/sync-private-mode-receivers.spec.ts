import { Kysely } from 'kysely';
import { AlbumUserRole, SyncEntityType, SyncRequestType } from 'src/enum.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

/*
Private mode in the sync streams, across receivers (specs/2026-12-27-private-mode-design.md, "Sync" and "Tests"):

- A stock Immich app and a Gallery app get the same rows: no private-mode rule depends on the client. A request is a
  Gallery one when it names a fork type (`GallerySyncStreams.isForkAwareClient`); the other specs request upstream
  types only, as a stock app does, and here the same request is made both ways and compared.
- Marking twice sends nothing more the second time, to the owner, a partner or an album member.
- No batch holds a row whose photo the phone lacks: a fresh phone of each receiver, after a mark, gets EXIF, album
  links and stacks only for photos the same batch delivers. Immich's app and the Flutter app keep foreign keys on, and
  one such row stops that phone's sync for good.

Mutation-checked: with the private filter taken out of the partner EXIF stream (`PartnerAssetExifsSync`), of
`AlbumToAssetSync.getUpserts` (the owner's own album rows), or with the stored primary in the phones' stack rows
(`syncStackColumns`), the orphan test fails.
*/

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const PARTNER = [SyncRequestType.PartnerAssetsV2, SyncRequestType.PartnerAssetExifsV1, SyncRequestType.PartnerStacksV1];
const ALBUM = [
  SyncRequestType.AlbumsV2,
  SyncRequestType.AlbumUsersV1,
  SyncRequestType.AlbumAssetsV2,
  SyncRequestType.AlbumAssetExifsV1,
  SyncRequestType.AlbumToAssetsV1,
];

/** O's private photo with EXIF, stacked with an ordinary one, both in O's album; a partner and an album member. */
const setup = async () => {
  const ctx = new SyncTestContext(defaultDatabase);
  const owner = await ctx.newSyncAuthUser();
  const partner = await ctx.newSyncAuthUser();
  const member = await ctx.newSyncAuthUser();
  await ctx.newPartner({ sharedById: owner.user.id, sharedWithId: partner.user.id });
  const { asset } = await ctx.newAsset({ ownerId: owner.user.id });
  const { asset: other } = await ctx.newAsset({ ownerId: owner.user.id });
  const { asset: third } = await ctx.newAsset({ ownerId: owner.user.id });
  for (const { id } of [asset, other, third]) {
    await ctx.newExif({ assetId: id, make: 'Canon' });
  }
  await ctx.newStack({ ownerId: owner.user.id }, [other.id, asset.id, third.id]);
  const { album } = await ctx.newAlbum({ ownerId: owner.user.id }, [asset.id, other.id, third.id]);
  await ctx.newAlbumUser({ albumId: album.id, userId: member.user.id, role: AlbumUserRole.Viewer });
  return { ctx, owner, partner, member, asset, other, privateMode: ctx.get(PrivateModeRepository) };
};

const ASSET_ROWS = new Set<string>([
  SyncEntityType.AssetV2,
  SyncEntityType.PartnerAssetV2,
  SyncEntityType.PartnerAssetBackfillV2,
  SyncEntityType.AlbumAssetCreateV2,
  SyncEntityType.AlbumAssetUpdateV2,
  SyncEntityType.AlbumAssetBackfillV2,
]);

/** The rows of a batch that name a photo (EXIF, album links, a stack's primary) the batch does not deliver. */
const orphans = (response: Array<{ type: string; data: unknown }>) => {
  const delivered = new Set(
    response.filter(({ type }) => ASSET_ROWS.has(type)).map(({ data }) => (data as { id: string }).id),
  );
  return response
    .filter(({ type }) => !type.includes('Delete') && !ASSET_ROWS.has(type))
    .map(({ type, data }) => {
      const { assetId, primaryAssetId } = data as { assetId?: string; primaryAssetId?: string };
      return { type, id: assetId ?? primaryAssetId };
    })
    .filter(({ id }) => id !== undefined && !delivered.has(id));
};

describe('private mode sync, per receiver', () => {
  it('sends a stock app and a Gallery app the same rows', async () => {
    const { ctx, owner, partner, member, privateMode, asset } = await setup();
    await privateMode.markPrivate([asset.id]);

    for (const [auth, types] of [
      [owner.auth, [SyncRequestType.AssetsV2, SyncRequestType.StacksV1]],
      [partner.auth, PARTNER],
      [member.auth, ALBUM],
    ] as const) {
      const stock = await ctx.syncStream(auth, [...types]);
      const gallery = await ctx.syncStream(auth, [...types, SyncRequestType.SharedSpacesV1]);
      const strip = (response: typeof stock) =>
        response.filter(({ type }) => type !== SyncEntityType.SyncCompleteV1).map(({ type, data }) => ({ type, data }));
      expect(strip(stock)).not.toEqual([]);
      expect(strip(gallery)).toEqual(strip(stock));
    }
  });

  it('marking twice sends nothing more the second time, to anyone', async () => {
    const { ctx, owner, partner, member, privateMode, asset } = await setup();
    const receivers = [
      [owner.auth, [SyncRequestType.AssetsV2, SyncRequestType.StacksV1]],
      [partner.auth, PARTNER],
      [member.auth, ALBUM],
    ] as const;
    for (const [auth, types] of receivers) {
      await ctx.syncAckAll(auth, await ctx.syncStream(auth, [...types]));
    }
    await expect(privateMode.markPrivate([asset.id])).resolves.toEqual([asset.id]);
    for (const [auth, types] of receivers) {
      await ctx.syncAckAll(auth, await ctx.syncStream(auth, [...types]));
    }

    await expect(privateMode.markPrivate([asset.id])).resolves.toEqual([]);

    for (const [auth, types] of receivers) {
      await ctx.assertSyncIsComplete(auth, [...types]);
    }
  });

  it('a fresh phone gets no row naming a photo it lacks, for any receiver', async () => {
    const { ctx, owner, partner, member, privateMode, asset, other } = await setup();
    // A second stack whose primary is the private photo: the phones get a stand-in primary.
    const { asset: lead } = await ctx.newAsset({ ownerId: owner.user.id });
    const { asset: second } = await ctx.newAsset({ ownerId: owner.user.id });
    const { asset: last } = await ctx.newAsset({ ownerId: owner.user.id });
    const { stack } = await ctx.newStack({ ownerId: owner.user.id }, [lead.id, second.id, last.id]);
    await privateMode.markPrivate([asset.id, lead.id]);

    const batches = {
      owner: await ctx.syncStream(owner.auth, [
        SyncRequestType.AssetsV2,
        SyncRequestType.AssetExifsV1,
        SyncRequestType.StacksV1,
        ...ALBUM,
      ]),
      partner: await ctx.syncStream(partner.auth, PARTNER),
      member: await ctx.syncStream(member.auth, ALBUM),
    };

    // The owner's phone has the private photo (as hidden), so the orphan check cannot see its album rows: none may
    // name it, its owner's included.
    const albumRowsOf = (batch: typeof batches.owner, id: string) =>
      batch.filter(({ type, data }) => {
        const { id: rowId, assetId = rowId } = data as { id?: string; assetId?: string };
        return type.startsWith('Album') && !type.includes('Delete') && assetId === id;
      });
    expect(albumRowsOf(batches.owner, asset.id)).toEqual([]);
    expect(Object.fromEntries(Object.entries(batches).map(([name, batch]) => [name, orphans(batch)]))).toEqual({
      owner: [],
      partner: [],
      member: [],
    });
    // The rows are there for the photos it has: the check would find a leak.
    expect(batches.partner.some(({ type }) => type.startsWith('PartnerAssetExif'))).toBe(true);
    for (const batch of [batches.owner, batches.member]) {
      expect(albumRowsOf(batch, other.id).some(({ type }) => type === SyncEntityType.AlbumToAssetV1)).toBe(true);
    }
    expect(
      batches.partner.filter(
        ({ type, data }) => type === SyncEntityType.PartnerStackV1 && (data as { id: string }).id === stack.id,
      ),
    ).toHaveLength(1);
  });
});
