/**
Private mode on #764 Space album contributions (specs/2026-12-27-private-mode-design.md, "A photo the caller cannot
see is a photo that is not there"). A Space editor may put another member's photo into an album linked to the Space;
the row goes to `album_space_asset`. Another member's private photo is one the editor cannot see, so it is answered
and treated as a photo that is not in the Space:

| Call                                         | Another member's private photo           | Ordinary photo, or its unlocked owner |
| -------------------------------------------- | ---------------------------------------- | ------------------------------------- |
| Add to the album                             | no permission, no row written            | added as a contribution               |
| Add again (contributed before it was marked) | no permission (not "duplicate")          | duplicate                             |
| Remove from the album                        | not found, the row stays                 | removed                               |
| The picker's count (album add targets)       | not counted                              | counted                               |
| Which linked albums hold it (remove help)    | none                                     | the album                             |
| The Space's new-photos count and its last contributor (#1644) | not counted, not the contributor | counted, the contributor |

Mutation-checked: with the check taken out of `contributableAssetsQuery`, the add, "add again" and picker rows fail;
out of `getContributedAssetIds`, the "add again" and remove rows fail; out of `getAssetLinkedAlbums`, the fifth row;
out of the contribution branch of `getNewAssetCount` or of `getLastContributor`, the last row.
*/
import { Kysely } from 'kysely';
import { BulkIdErrorReason } from 'src/dtos/asset-ids.response.dto.js';
import { AlbumUserRole, SharedSpaceRole } from 'src/enum.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { GalleryAlbumService } from 'src/gallery/services/gallery-album.service.js';
import { privateViewer } from 'src/gallery/utils/asset-private.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { AlbumService } from 'src/services/album.service.js';
import { BaseService } from 'src/services/base.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { insertPrivate, sessionAuth } from 'test/gallery/private-mode.js';
import { MediumTestContext, newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const setup = <S extends typeof BaseService>(Service: S) => {
  const { sut, ctx } = newMediumService(Service, {
    database,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      PartnerRepository,
      SessionRepository,
      SharedSpaceRepository,
      SpaceAlbumRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, WebsocketRepository],
  });
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  return { sut, ctx };
};

/**
A Space with a member who shared two photos into it (one ordinary, one marked private) and an editor who owns an
album linked to the Space. `contributedBefore` puts both photos in the album first, as contributions made before the
mark. The member is an editor of the album too, so their unlocked session can act on it.
*/
const world = async (ctx: MediumTestContext, { contributedBefore = false } = {}) => {
  const { user: member } = await ctx.newUser();
  const { user: editor } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: editor.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Editor });
  const { asset: open } = await ctx.newAsset({ ownerId: member.id });
  const { asset: secret } = await ctx.newAsset({ ownerId: member.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: open.id, addedById: member.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: secret.id, addedById: member.id });
  const { album } = await ctx.newAlbum({ ownerId: editor.id });
  await ctx.newAlbumUser({ albumId: album.id!, userId: member.id, role: AlbumUserRole.Editor });
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id!, addedById: editor.id });
  if (contributedBefore) {
    for (const assetId of [open.id, secret.id]) {
      await ctx.newAlbumSpaceAsset({ albumId: album.id!, assetId, spaceId: space.id, addedById: editor.id });
    }
  }
  await insertPrivate(database, secret.id);
  return {
    albumId: album.id!,
    spaceId: space.id,
    open,
    secret,
    editor: await sessionAuth(ctx, editor.id),
    owner: await sessionAuth(ctx, member.id, { unlocked: true }),
  };
};

const contributed = async (albumId: string) => {
  const rows = await database
    .selectFrom('album_space_asset')
    .select('assetId')
    .where('albumId', '=', albumId)
    .execute();
  return rows.map(({ assetId }) => assetId).toSorted();
};

describe('Space album contributions', () => {
  it("do not take another member's private photo", async () => {
    const { sut, ctx } = setup(AlbumService);
    const { albumId, open, secret, editor } = await world(ctx);

    await expect(sut.addAssets(editor, albumId, { ids: [open.id, secret.id] })).resolves.toEqual([
      { id: open.id, success: true },
      { id: secret.id, success: false, error: BulkIdErrorReason.NO_PERMISSION },
    ]);
    await expect(contributed(albumId)).resolves.toEqual([open.id]);
  });

  it('answer a private photo contributed before its mark as no permission, not duplicate', async () => {
    const { sut, ctx } = setup(AlbumService);
    const { albumId, open, secret, editor } = await world(ctx, { contributedBefore: true });

    await expect(sut.addAssets(editor, albumId, { ids: [open.id, secret.id] })).resolves.toEqual([
      { id: open.id, success: false, error: BulkIdErrorReason.DUPLICATE },
      { id: secret.id, success: false, error: BulkIdErrorReason.NO_PERMISSION },
    ]);
  });

  it('answer a remove of it as not found and keep it, but let its unlocked owner remove it', async () => {
    const { sut, ctx } = setup(AlbumService);
    const { albumId, open, secret, editor, owner } = await world(ctx, { contributedBefore: true });

    await expect(sut.removeAssets(editor, albumId, { ids: [open.id, secret.id] })).resolves.toEqual([
      { id: open.id, success: true },
      { id: secret.id, success: false, error: BulkIdErrorReason.NOT_FOUND },
    ]);
    await expect(contributed(albumId)).resolves.toEqual([secret.id]);

    await expect(sut.removeAssets(owner, albumId, { ids: [secret.id] })).resolves.toEqual([
      { id: secret.id, success: true },
    ]);
    await expect(contributed(albumId)).resolves.toEqual([]);
  });

  it('leave it out of the add-to-album picker count', async () => {
    const { sut, ctx } = setup(GalleryAlbumService);
    const { albumId, open, secret, editor } = await world(ctx);

    await expect(sut.getAddTargets(editor, { albumIds: [albumId], assetIds: [open.id, secret.id] })).resolves.toEqual({
      albums: [{ albumId, acceptedAssetCount: 1 }],
      shareableAssetCount: 0,
    });
  });

  it('name no linked album as holding it', async () => {
    const { sut, ctx } = setup(SharedSpaceService);
    const { albumId, spaceId, open, secret, editor, owner } = await world(ctx, { contributedBefore: true });
    const albumName = expect.any(String);

    await expect(sut.getAssetLinkedAlbums(editor, spaceId, { assetIds: [secret.id] })).resolves.toEqual([]);
    await expect(sut.getAssetLinkedAlbums(editor, spaceId, { assetIds: [open.id] })).resolves.toEqual([
      { albumId, albumName },
    ]);
    await expect(sut.getAssetLinkedAlbums(owner, spaceId, { assetIds: [secret.id] })).resolves.toEqual([
      { albumId, albumName },
    ]);
  });

  it("leave it out of the Space's new photos and its last contributor", async () => {
    const { ctx } = setup(SharedSpaceService);
    const { user: editor } = await ctx.newUser();
    const { user: member } = await ctx.newUser();
    const { user: other } = await ctx.newUser();
    const { space } = await ctx.newSharedSpace({ createdById: editor.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Owner });
    // Both photos reach the Space only as contributions to its album; the private one is the newer.
    const { asset: open } = await ctx.newAsset({ ownerId: other.id, createdAt: new Date('2026-01-01T00:00:00.000Z') });
    const { asset: secret } = await ctx.newAsset({
      ownerId: member.id,
      createdAt: new Date('2026-02-01T00:00:00.000Z'),
    });
    const { album } = await ctx.newAlbum({ ownerId: editor.id });
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id!, addedById: editor.id });
    for (const assetId of [open.id, secret.id]) {
      await ctx.newAlbumSpaceAsset({ albumId: album.id!, assetId, spaceId: space.id, addedById: editor.id });
    }
    await insertPrivate(database, secret.id);
    const spaces = ctx.get(SharedSpaceRepository);
    const since = new Date('2025-01-01T00:00:00.000Z');
    const locked = privateViewer(await sessionAuth(ctx, editor.id));
    const unlockedOwner = privateViewer(await sessionAuth(ctx, member.id, { unlocked: true }));

    await expect(spaces.getNewAssetCount(space.id, since, locked)).resolves.toBe(1);
    await expect(spaces.getLastContributor(space.id, since, locked)).resolves.toMatchObject({ id: other.id });
    await expect(spaces.getNewAssetCount(space.id, since, unlockedOwner)).resolves.toBe(2);
    await expect(spaces.getLastContributor(space.id, since, unlockedOwner)).resolves.toMatchObject({ id: member.id });
  });
});
