import { Kysely } from 'kysely';
import { SharedSpaceRole } from 'src/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { PersonService } from 'src/services/person.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory, newEmbedding } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

/** An owner whose named person is on two photos, both in two spaces and matched there by the real face match. */
const seed = async () => {
  clearConfigCache();
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      PersonRepository,
      SharedSpaceRepository,
      UserRepository,
    ],
    mock: [JobRepository, LoggingRepository, ResourceRepository, SystemMetadataRepository],
  });
  ctx.getMock(SystemMetadataRepository).get.mockResolvedValue({} as never);
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  const people = ctx.getService(PersonService);
  const spaces = ctx.getService(SharedSpaceService);
  const identities = ctx.get(FaceIdentityRepository);

  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const spaceIds: string[] = [];
  for (let index = 0; index < 2; index++) {
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });
    spaceIds.push(space.id);
  }

  const { person } = await ctx.newPerson({ ownerId: owner.id, name: 'Person A' });
  const identity = await identities.ensurePersonIdentity(person.personGroupId);
  const faceIds: string[] = [];
  for (let index = 0; index < 2; index++) {
    const { asset } = await ctx.newAsset({ ownerId: owner.id });
    const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
    await ctx.database.insertInto('face_search').values({ faceId, embedding: newEmbedding() }).execute();
    await identities.linkFace({ assetFaceId: faceId, identityId: identity.id, source: 'owner-person' });
    for (const spaceId of spaceIds) {
      await ctx.newSharedSpaceAsset({ spaceId, assetId: asset.id, addedById: owner.id });
      await spaces.handleSharedSpaceFaceMatch({ spaceId, assetId: asset.id });
    }
    faceIds.push(faceId);
  }

  /** The people of each space with their photo count, as the member sees them. */
  const seen = () =>
    Promise.all(
      spaceIds.map(async (spaceId) => {
        const list = await spaces.getSpacePeople(factory.auth({ user: { id: member.id } }), spaceId);
        return list.map(({ name, assetCount, faceCount }) => ({ name, assetCount, faceCount }));
      }),
    );
  const both = [{ name: 'Person A', assetCount: 2, faceCount: 2 }];
  expect(await seen()).toEqual([both, both]);

  return { people, ownerAuth: factory.auth({ user: { id: owner.id } }), faceIds, seen };
};

describe('photo counts of space people after the owner deletes a face', () => {
  it.each([{ force: false }, { force: true }])(
    'lowers the count in every space holding the face (force: $force)',
    async ({ force }) => {
      const { people, ownerAuth, faceIds, seen } = await seed();

      await people.deleteFace(ownerAuth, faceIds[0], { force });

      const one = [{ name: 'Person A', assetCount: 1, faceCount: 1 }];
      expect(await seen()).toEqual([one, one]);
    },
  );

  it.each([{ force: false }, { force: true }])(
    'lists the person no more once their last face is deleted (force: $force)',
    async ({ force }) => {
      const { people, ownerAuth, faceIds, seen } = await seed();

      for (const faceId of faceIds) {
        await people.deleteFace(ownerAuth, faceId, { force });
      }

      expect(await seen()).toEqual([[], []]);
    },
  );
});
