/**
AI stars reach the apps on the asset itself (specs/2026-12-27-ai-stars-design.md, "Sync"): setting or clearing one sends the
asset again on every stream that carries it, and an unchanged star sends nothing.
*/
import { Kysely } from 'kysely';
import { AlbumUserRole, SyncEntityType, SyncRequestType } from 'src/enum.js';
import { SharedSpaceRole } from 'src/gallery/enum.js';
import { AiStarRepository } from 'src/gallery/repositories/ai-star.repository.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { getKyselyDB, wait } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

type Context = SyncTestContext;

/** How a photo reaches the viewer: its owner's id, and what connects the two. */
const paths: Array<{
  type: SyncRequestType;
  entities: SyncEntityType[];
  connect: (ctx: Context, ids: { viewer: string; owner: string; asset: string }) => Promise<void>;
  isOwn?: boolean;
}> = [
  { type: SyncRequestType.AssetsV2, entities: [SyncEntityType.AssetV2], connect: async () => {}, isOwn: true },
  {
    type: SyncRequestType.PartnerAssetsV2,
    entities: [SyncEntityType.PartnerAssetV2, SyncEntityType.PartnerAssetBackfillV2],
    connect: async (ctx, { viewer, owner }) => {
      await ctx.newPartner({ sharedById: owner, sharedWithId: viewer });
    },
  },
  {
    type: SyncRequestType.AlbumAssetsV2,
    entities: [
      SyncEntityType.AlbumAssetCreateV2,
      SyncEntityType.AlbumAssetUpdateV2,
      SyncEntityType.AlbumAssetBackfillV2,
    ],
    connect: async (ctx, { viewer, owner, asset }) => {
      const { album } = await ctx.newAlbum({ ownerId: owner }, [asset]);
      await ctx.newAlbumUser({ albumId: album.id, userId: viewer, role: AlbumUserRole.Viewer });
    },
  },
  {
    type: SyncRequestType.SharedSpaceAssetsV1,
    entities: [
      SyncEntityType.SharedSpaceAssetCreateV1,
      SyncEntityType.SharedSpaceAssetUpdateV1,
      SyncEntityType.SharedSpaceAssetBackfillV1,
    ],
    connect: async (ctx, { viewer, owner, asset }) => {
      const { space } = await ctx.newSharedSpace({ createdById: owner });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner, role: SharedSpaceRole.Owner });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer, role: SharedSpaceRole.Viewer });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset });
    },
  },
];

describe('AI stars in sync', () => {
  it.each(paths)('sends the asset again when its star changes: $type', async ({ type, entities, connect, isOwn }) => {
    const ctx = new SyncTestContext(database);
    const { auth, user } = await ctx.newSyncAuthUser();
    const { user: other } = await ctx.newUser();
    const owner = isOwn ? user.id : other.id;
    const { asset } = await ctx.newAsset({ ownerId: owner });
    await connect(ctx, { viewer: user.id, owner, asset: asset.id });
    const stars = new AiStarRepository(database);

    /** The stars the stream says, and nothing more until something changes. */
    const synced = async () => {
      await wait(2);
      const lines = await ctx.syncStream(auth, [type]);
      const rows = lines.filter((line) => entities.includes(line.type as SyncEntityType));
      await ctx.syncAckAll(auth, lines);
      return rows.map(({ data }) => [
        (data as { id: string }).id === asset.id,
        (data as { isAiStarred?: boolean }).isAiStarred,
      ]);
    };

    await expect(synced()).resolves.toEqual([[true, false]]);
    await stars.addAll([asset.id]);
    await expect(synced()).resolves.toEqual([[true, true]]);
    await stars.addAll([asset.id]);
    await expect(synced()).resolves.toEqual([]);
    await stars.removeAll([asset.id]);
    await expect(synced()).resolves.toEqual([[true, false]]);
    await stars.removeAll([asset.id]);
    await expect(synced()).resolves.toEqual([]);
  });
});
