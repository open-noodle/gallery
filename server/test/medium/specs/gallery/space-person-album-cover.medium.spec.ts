import { Kysely } from 'kysely';
import { AssetVisibility } from 'src/enum.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

/** An owner's person whose picture is cut from a photo that is in an album, and a space with another member. */
const seed = async (asset: { visibility?: AssetVisibility; isOffline?: boolean; deletedAt?: Date } = {}) => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [FaceIdentityRepository, SharedSpaceRepository],
    mock: [LoggingRepository],
  });
  const { user: owner } = await ctx.newUser();
  const { user: viewer } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id });
  const { asset: photo } = await ctx.newAsset({ ownerId: owner.id, ...asset });
  const { person } = await ctx.newPerson({ ownerId: owner.id, thumbnailPath: '/owner-thumb.jpg' });
  const { result: faceId } = await ctx.newAssetFace({ assetId: photo.id, personGroupId: person.personGroupId });
  await ctx.database
    .updateTable('person')
    .set({ faceAssetId: faceId })
    .where('personGroupId', '=', person.personGroupId)
    .execute();
  const identity = await ctx.get(FaceIdentityRepository).ensurePersonIdentity(person.personGroupId);
  const picture = () =>
    ctx.get(SharedSpaceRepository).getPersonalThumbnailForSpacePerson({
      userId: viewer.id,
      spaceId: space.id,
      identityId: identity.id,
    });
  return { ctx, owner, viewer, space, photo, person, picture };
};

describe("a space person's picture from a photo in a linked album", () => {
  it("shows the owner's picture of the person", async () => {
    const { ctx, owner, space, photo, person, picture } = await seed();
    const { album } = await ctx.newAlbum({ ownerId: owner.id }, [photo.id]);
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });

    expect(await picture()).toEqual({ personId: person.personGroupId, thumbnailPath: '/owner-thumb.jpg' });
  });

  it('shows it for an album that is kept out of the Photos of the space, as its people are listed too', async () => {
    const { ctx, owner, space, photo, picture } = await seed();
    const { album } = await ctx.newAlbum({ ownerId: owner.id }, [photo.id]);
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, showInTimeline: false });

    expect(await picture()).toMatchObject({ thumbnailPath: '/owner-thumb.jpg' });
  });

  it('shows it for a photo added to the album through this space, and not through another one', async () => {
    const { ctx, owner, viewer, space, photo, picture } = await seed();
    const { album } = await ctx.newAlbum({ ownerId: viewer.id });
    const { space: other } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });
    await ctx.newSharedSpaceAlbum({ spaceId: other.id, albumId: album.id });
    await ctx.newAlbumSpaceAsset({ albumId: album.id, assetId: photo.id, spaceId: other.id, addedById: owner.id });
    expect(await picture()).toBeUndefined();

    await ctx.database
      .updateTable('album_space_asset')
      .set({ spaceId: space.id })
      .where('albumId', '=', album.id)
      .execute();
    expect(await picture()).toMatchObject({ thumbnailPath: '/owner-thumb.jpg' });
  });

  it('does not show it once the album is deleted', async () => {
    const { ctx, owner, space, photo, picture } = await seed();
    const { album } = await ctx.newAlbum({ ownerId: owner.id }, [photo.id]);
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });
    await ctx.database.updateTable('album').set({ deletedAt: new Date() }).where('id', '=', album.id).execute();

    expect(await picture()).toBeUndefined();
  });

  it('does not show it for an album that is not linked, or linked to another space', async () => {
    const { ctx, owner, photo, picture } = await seed();
    const { album } = await ctx.newAlbum({ ownerId: owner.id }, [photo.id]);
    expect(await picture()).toBeUndefined();

    const { space: other } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceAlbum({ spaceId: other.id, albumId: album.id });
    expect(await picture()).toBeUndefined();
  });

  it.each([
    { name: 'locked', asset: { visibility: AssetVisibility.Locked } },
    { name: 'hidden', asset: { visibility: AssetVisibility.Hidden } },
    { name: 'in the trash', asset: { deletedAt: new Date() } },
    { name: 'offline', asset: { isOffline: true } },
  ])('does not show it when the photo is $name', async ({ asset }) => {
    const { ctx, owner, space, photo, picture } = await seed(asset);
    const { album } = await ctx.newAlbum({ ownerId: owner.id }, [photo.id]);
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });

    expect(await picture()).toBeUndefined();
  });
});
