import { Kysely } from 'kysely';
import { SharedSpaceRole } from 'src/enum.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { ArgOf, EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AlbumService } from 'src/services/album.service.js';
import { BaseService } from 'src/services/base.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory, newEmbedding } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

/** Another member's photo in a space's album: added to the space, contributed to the album, then taken off the space. */
const seed = async () => {
  clearConfigCache();
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      PersonRepository,
      SharedSpaceRepository,
      SpaceAlbumRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, SystemMetadataRepository],
  });
  ctx.getMock(SystemMetadataRepository).get.mockResolvedValue({} as never);
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  const albums = ctx.getService(AlbumService);
  const spaces = ctx.getService(SharedSpaceService);
  ctx
    .getMock(EventRepository)
    .emit.mockImplementation((...[name, args]) =>
      name === 'AlbumAssetsRemove' ? spaces.onAlbumAssetsRemove(args as ArgOf<'AlbumAssetsRemove'>) : Promise.resolve(),
    );

  const { user: owner } = await ctx.newUser();
  const { user: contributor } = await ctx.newUser();
  const ownerAuth = factory.auth({ user: { id: owner.id } });
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: contributor.id, role: SharedSpaceRole.Editor });
  const { result: album } = await ctx.newAlbum({ ownerId: owner.id });
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, addedById: owner.id });

  const identities = ctx.get(FaceIdentityRepository);
  const { person } = await ctx.newPerson({ ownerId: contributor.id, name: 'Person A' });
  const identity = await identities.ensurePersonIdentity(person.personGroupId);
  const newContribution = async () => {
    const { asset } = await ctx.newAsset({ ownerId: contributor.id });
    const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
    await ctx.database.insertInto('face_search').values({ faceId, embedding: newEmbedding() }).execute();
    await identities.linkFace({ assetFaceId: faceId, identityId: identity.id, source: 'owner-person' });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: contributor.id });
    await expect(albums.addAssets(ownerAuth, album.id, { ids: [asset.id] })).resolves.toEqual([
      { id: asset.id, success: true },
    ]);
    await spaces.removeAssets(ownerAuth, space.id, { assetIds: [asset.id] });
    await spaces.handleSharedSpaceFaceMatch({ spaceId: space.id, assetId: asset.id });
    return asset.id;
  };

  /** The space's people and how many faces each has there. */
  const spacePeople = () =>
    ctx.database
      .selectFrom('shared_space_person')
      .leftJoin('shared_space_person_face', 'shared_space_person_face.personId', 'shared_space_person.id')
      .select(({ fn }) => ['shared_space_person.assetCount', fn.count<number>('assetFaceId').as('faces')])
      .where('shared_space_person.spaceId', '=', space.id)
      .groupBy('shared_space_person.id')
      .execute();

  const first = await newContribution();
  const second = await newContribution();
  expect(await spacePeople()).toEqual([{ assetCount: 2, faces: 2 }]);

  return { ctx, albums, owner, ownerAuth, contributor, space, album, first, second, spacePeople };
};

describe('space faces after a contributed photo is removed from an album', () => {
  it('removes the faces with the photo, and the person with their last photo', async () => {
    const { albums, ownerAuth, album, first, second, spacePeople } = await seed();

    await albums.removeAssets(ownerAuth, album.id, { ids: [first] });
    expect(await spacePeople()).toEqual([{ assetCount: 1, faces: 1 }]);

    await albums.removeAssets(ownerAuth, album.id, { ids: [second] });
    expect(await spacePeople()).toEqual([]);
  });

  it('keeps the faces of a photo that is still in the space directly or through another album', async () => {
    const { ctx, albums, owner, ownerAuth, contributor, space, album, first, second, spacePeople } = await seed();
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: first, addedById: contributor.id });
    const { result: other } = await ctx.newAlbum({ ownerId: owner.id });
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: other.id, addedById: owner.id });
    await ctx.newAlbumSpaceAsset({
      albumId: other.id,
      assetId: second,
      spaceId: space.id,
      addedById: contributor.id,
    });

    await albums.removeAssets(ownerAuth, album.id, { ids: [first, second] });

    expect(await spacePeople()).toEqual([{ assetCount: 2, faces: 2 }]);
  });
});
