import { Kysely } from 'kysely';
import { AssetVisibility } from 'src/enum.js';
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

/** Anna's only photo is one a member added, through the space, to an album somebody else linked. */
const seed = async (asset: { visibility?: AssetVisibility; isOffline?: boolean; deletedAt?: Date } = {}) => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [SharedSpaceRepository],
    mock: [LoggingRepository],
  });
  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  const { space: other } = await ctx.newSharedSpace({ createdById: owner.id });
  const { album } = await ctx.newAlbum({ ownerId: owner.id });
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id });
  await ctx.newSharedSpaceAlbum({ spaceId: other.id, albumId: album.id });
  const { asset: photo } = await ctx.newAsset({ ownerId: member.id, ...asset });
  const { result: faceId } = await ctx.newAssetFace({ assetId: photo.id });
  const contribute = (spaceId: string) =>
    ctx.newAlbumSpaceAsset({ albumId: album.id, assetId: photo.id, spaceId, addedById: member.id });

  const sut = ctx.get(SharedSpaceRepository);
  const person = await sut.createPerson({ spaceId: space.id, name: 'Anna', representativeFaceId: faceId });
  await sut.addPersonFaces([{ personId: person.id, assetFaceId: faceId }]);

  const read = async () => {
    const people = await sut.getPersonsBySpaceId(space.id, {});
    const count = await sut.countPersonsBySpaceId(space.id, {});
    const faces = await sut.getPeopleFaceStatisticsBySpaceId(space.id, {});
    return {
      people: people.map(({ name }) => name),
      count,
      namedFaces: [faces.detectedFaceCount, faces.assignedVisibleFaceCount, faces.namedVisiblePersonCount],
      person: await sut.getSpacePersonStatistics(space.id, person.id),
      picture: await sut.isFaceInSpace(space.id, faceId),
    };
  };
  return { ctx, space, other, album, contribute, read };
};

const nobody = {
  people: [],
  count: { total: 0, hidden: 0, detectedFaceCount: 0 },
  namedFaces: [0, 0, 0],
  person: { assets: 0, faces: 0 },
  picture: false,
};

describe('people of a space whose photos members added to a linked album', () => {
  it('lists and counts them, and may show their picture', async () => {
    const { space, contribute, read } = await seed();
    await contribute(space.id);

    expect(await read()).toEqual({
      people: ['Anna'],
      count: { total: 1, hidden: 0, detectedFaceCount: 1 },
      namedFaces: [1, 1, 1],
      person: { assets: 1, faces: 1 },
      picture: true,
    });
  });

  it('does not for a photo added to the same album through another space', async () => {
    const { other, contribute, read } = await seed();
    await contribute(other.id);

    expect(await read()).toEqual(nobody);
  });

  it('does not once the album is deleted', async () => {
    const { ctx, space, album, contribute, read } = await seed();
    await contribute(space.id);
    await ctx.database.updateTable('album').set({ deletedAt: new Date() }).where('id', '=', album.id).execute();

    expect(await read()).toEqual(nobody);
  });

  it.each([
    { name: 'locked', asset: { visibility: AssetVisibility.Locked } },
    { name: 'hidden', asset: { visibility: AssetVisibility.Hidden } },
    { name: 'in the trash', asset: { deletedAt: new Date() } },
    { name: 'offline', asset: { isOffline: true } },
  ])('does not when the photo is $name', async ({ asset }) => {
    const { space, contribute, read } = await seed(asset);
    await contribute(space.id);

    expect(await read()).toEqual(nobody);
  });
});
