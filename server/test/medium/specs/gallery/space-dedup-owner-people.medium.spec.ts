/**
Space dedup joins people who look alike, but never two people one owner keeps apart (#1227).

An owner with two people on two identities has said, or had recognition decide, that they are different. Joining them in
a space showed every member one person for both, on photos the owner had labelled correctly. The rule is the one
automatic merges already follow: specs/2026-05-05-accessible-identity-merge-cases-design.md, "Non-Merge Cases".

Every face here has the same embedding, so looks alone always say "same person". The real handlers run throughout.
*/
import { Kysely } from 'kysely';
import { JobName, SharedSpaceRole } from 'src/enum.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = async () => {
  clearConfigCache();
  const { ctx, sut } = newMediumService(SharedSpaceService, {
    database: defaultDatabase,
    real: [
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FaceSearchRepository,
      PersonRepository,
      SharedSpaceRepository,
    ],
    mock: [JobRepository, LoggingRepository, QueueMaintenanceRepository, SystemMetadataRepository],
  });
  ctx
    .getMock(SystemMetadataRepository)
    .get.mockResolvedValue({ machineLearning: { facialRecognition: { minFaces: 1, maxDistance: 0.5 } } } as never);
  ctx.getMock(QueueMaintenanceRepository).hasInFlightDedupChain.mockResolvedValue(false);
  const jobs = ctx.getMock(JobRepository);
  jobs.queue.mockResolvedValue();
  jobs.queueAll.mockResolvedValue();

  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Editor });

  const assetIds: string[] = [];
  /** A person of `ownerId` on `photos` space photos, each matched into the space. */
  const newPerson = async (ownerId: string, name: string, photos: number) => {
    const { person } = await ctx.newPerson({ ownerId, name });
    const identities = ctx.get(FaceIdentityRepository);
    const identity = await identities.ensurePersonIdentity(person.personGroupId);
    for (let index = 0; index < photos; index++) {
      const { asset } = await ctx.newAsset({ ownerId });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: ownerId });
      const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId, embedding: `[${Array.from({ length: 512 }, () => 1).join(',')}]` })
        .execute();
      await identities.linkFace({ assetFaceId: faceId, identityId: identity.id, source: 'owner-person' });
      await sut.handleSharedSpaceFaceMatch({ spaceId: space.id, assetId: asset.id });
      assetIds.push(asset.id);
    }
    return identity.id;
  };

  /** The space's people by name, each with the faces they hold. */
  const spacePeople = async () => {
    const rows = await ctx.database
      .selectFrom('shared_space_person')
      .innerJoin('shared_space_person_face', 'shared_space_person_face.personId', 'shared_space_person.id')
      .select(['shared_space_person.name', 'shared_space_person_face.assetFaceId'])
      .where('shared_space_person.spaceId', '=', space.id)
      .orderBy('shared_space_person.name')
      .orderBy('shared_space_person_face.assetFaceId')
      .execute();
    return Object.groupBy(rows, ({ name }) => name);
  };
  const faceCounts = async () =>
    Object.fromEntries(Object.entries(await spacePeople()).map(([name, faces]) => [name, faces!.length]));

  const dedup = async () => {
    jobs.queue.mockClear();
    await sut.handleSharedSpacePersonDedup({ spaceId: space.id });
    return jobs.queue.mock.calls.map(([job]) => job).filter((job) => job.name === JobName.SharedSpacePersonDedup);
  };

  return { ctx, sut, owner, member, space, assetIds, newPerson, spacePeople, faceCounts, dedup };
};

describe('space dedup and the people one owner keeps apart', () => {
  it.each([
    [1, 1],
    [4, 1],
    [1, 4],
  ])('leaves two look-alike people of one owner alone (%i and %i photos)', async (a, b) => {
    const { owner, newPerson, spacePeople, dedup } = await setup();
    await newPerson(owner.id, 'Person A', a);
    await newPerson(owner.id, 'Person B', b);
    const before = await spacePeople();

    await expect(dedup()).resolves.toEqual([]);

    expect(await spacePeople()).toEqual(before);
    expect(before).toEqual({
      'Person A': expect.toSatisfy((faces) => faces.length === a),
      'Person B': expect.toSatisfy((faces) => faces.length === b),
    });
  });

  it('gives the same people when the backfill and dedup run again', async () => {
    const { sut, owner, space, assetIds, newPerson, spacePeople, dedup } = await setup();
    await newPerson(owner.id, 'Person A', 4);
    await newPerson(owner.id, 'Person B', 1);
    const before = await spacePeople();

    for (let run = 0; run < 2; run++) {
      for (const assetId of assetIds) {
        await sut.handleSharedSpaceFaceMatchFromBackfill({ spaceId: space.id, assetId });
      }
      await dedup();
      expect(await spacePeople()).toEqual(before);
    }
  });

  it('still joins the look-alike people of two owners', async () => {
    const { owner, member, newPerson, faceCounts, dedup } = await setup();
    await newPerson(owner.id, 'Person A', 4);
    await newPerson(member.id, 'Person X', 1);

    await expect(dedup()).resolves.toHaveLength(1);

    expect(await faceCounts()).toEqual({ 'Person A': 5 });
  });

  it('still joins a space person that has no identity', async () => {
    const { ctx, owner, space, newPerson, faceCounts, dedup } = await setup();
    await newPerson(owner.id, 'Person A', 4);
    await newPerson(owner.id, 'Person B', 1);
    await ctx.database
      .updateTable('shared_space_person')
      .set({ identityId: null })
      .where('spaceId', '=', space.id)
      .where('name', '=', 'Person B')
      .execute();

    await expect(dedup()).resolves.toHaveLength(1);

    expect(await faceCounts()).toEqual({ 'Person A': 5 });
  });
});
