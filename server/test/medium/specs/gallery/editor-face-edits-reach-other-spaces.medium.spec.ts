/**
A face a space editor attaches, draws or takes off reaches the other spaces that show the photo (#1227), and stays as
the editor left it in their own space.

Each case drives the editor's real service and then runs the jobs it queued through their real handlers.
*/
import { Kysely } from 'kysely';
import { JobName, SharedSpaceRole } from 'src/enum.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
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
import { JobItem } from 'src/types.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

/**
An owner's photo with a face on Dad, in two spaces. The owner also has Tom, on another photo of both. `editor` edits
`space` only. Without `ownerIsMember`, the owner is in neither.
*/
const seed = async ({ ownerIsMember = true } = {}) => {
  clearConfigCache();
  const { ctx, sut } = newMediumService(SharedSpaceService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FaceSearchRepository,
      GalleryPersonRepository,
      PersonRepository,
      SharedSpaceRepository,
    ],
    mock: [JobRepository, LoggingRepository, QueueMaintenanceRepository, SystemMetadataRepository],
  });
  ctx.getMock(SystemMetadataRepository).get.mockResolvedValue({
    machineLearning: {
      facialRecognition: { minFaces: 1, maxDistance: 0.5, suggestions: { enabled: true, maxDistance: 0.8 } },
    },
  } as never);
  ctx.getMock(QueueMaintenanceRepository).hasInFlightDedupChain.mockResolvedValue(false);
  const queued: JobItem[] = [];
  const jobs = ctx.getMock(JobRepository);
  jobs.queue.mockImplementation((item) => Promise.resolve(void queued.push(item)));
  jobs.queueAll.mockImplementation((items) => Promise.resolve(void queued.push(...items)));
  /** Runs everything queued, and returns the spaces a match was queued for. */
  const runJobs = async () => {
    const matched: string[] = [];
    for (let job = queued.shift(); job; job = queued.shift()) {
      switch (job.name) {
        case JobName.SharedSpaceFaceMatch: {
          matched.push(job.data.spaceId);
          await sut.handleSharedSpaceFaceMatch(job.data);
          break;
        }
        case JobName.SharedSpacePersonDedup: {
          await sut.handleSharedSpacePersonDedup(job.data);
          break;
        }
        case JobName.SharedSpaceIdentityReconciliation: {
          await sut.handleSharedSpaceIdentityReconciliation(job.data);
          break;
        }
        case JobName.SharedSpacePersonMetadataBackfill: {
          await sut.handleSharedSpacePersonMetadataBackfill(job.data);
          break;
        }
        default: {
          break;
        }
      }
    }
    return matched;
  };

  const { user: owner } = await ctx.newUser();
  const { user: editor } = await ctx.newUser();
  const { user: stranger } = await ctx.newUser();
  const newSpace = async (editorId: string) => {
    const { space } = await ctx.newSharedSpace({ createdById: editorId });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editorId, role: SharedSpaceRole.Editor });
    if (ownerIsMember) {
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Viewer });
    }
    return space;
  };
  const space = await newSpace(editor.id);
  const other = await newSpace(stranger.id);

  const identities = ctx.get(FaceIdentityRepository);
  const newFace = async (assetId: string, personGroupId: string | null, look: number) => {
    const { result: faceId } = await ctx.newAssetFace({ assetId, personGroupId });
    const embedding = Array.from({ length: 512 }, (_, index) => (index % 3 === look ? 1 : 0));
    await ctx.database
      .insertInto('face_search')
      .values({ faceId, embedding: `[${embedding.join(',')}]` })
      .execute();
    if (personGroupId) {
      const identity = await identities.ensurePersonIdentity(personGroupId);
      await identities.linkFace({ assetFaceId: faceId, identityId: identity.id, source: 'owner-person' });
    }
    return faceId;
  };
  const newPhoto = async (personGroupId: string, look: number) => {
    const { asset } = await ctx.newAsset({ ownerId: owner.id, width: 200, height: 200 });
    await ctx.newExif({ assetId: asset.id, exifImageHeight: 200, exifImageWidth: 200 });
    const faceId = await newFace(asset.id, personGroupId, look);
    for (const { id: spaceId } of [space, other]) {
      await ctx.newSharedSpaceAsset({ spaceId, assetId: asset.id, addedById: owner.id });
      queued.push({ name: JobName.SharedSpaceFaceMatch, data: { spaceId, assetId: asset.id } });
    }
    await runJobs();
    return { assetId: asset.id, faceId };
  };
  const { person: dad } = await ctx.newPerson({ ownerId: owner.id, name: 'Dad' });
  const { person: tom } = await ctx.newPerson({ ownerId: owner.id, name: 'Tom' });
  const photo = await newPhoto(dad.personGroupId, 0);
  await newPhoto(dad.personGroupId, 0);
  await newPhoto(tom.personGroupId, 1);

  const spacePersonId = async (person: typeof dad) => {
    const identity = await identities.ensurePersonIdentity(person.personGroupId);
    return (await ctx.get(SharedSpaceRepository).getSpacePersonByIdentity(space.id, identity.id))!.id;
  };
  /** How many photos each of the owner's people has in a space. */
  const photos = async ({ id: spaceId }: { id: string }) => {
    const rows = await ctx.database
      .selectFrom('shared_space_person')
      .innerJoin('person_identity', 'person_identity.identityId', 'shared_space_person.identityId')
      .innerJoin('person', 'person.personGroupId', 'person_identity.personGroupId')
      .select(['person.name', 'shared_space_person.assetCount'])
      .where('shared_space_person.spaceId', '=', spaceId)
      .orderBy('person.name')
      .execute();
    return Object.fromEntries(rows.map(({ name, assetCount }) => [name, assetCount]));
  };
  const auth = factory.auth({ user: { id: editor.id } });
  const before = { Dad: 2, Tom: 1 };
  expect([await photos(space), await photos(other)]).toEqual([before, before]);
  return { ctx, sut, jobs, queued, runJobs, auth, space, other, dad, tom, photo, newFace, spacePersonId, photos };
};

const drawn = { x: 100, y: 100, width: 50, height: 50, imageWidth: 200, imageHeight: 200 };

describe("a space editor's face edits and the other spaces of the photo (#1227)", () => {
  it('moves an attached face everywhere', async () => {
    const { sut, runJobs, auth, space, other, tom, photo, spacePersonId, photos } = await seed();

    await sut.attachFaceToSpacePerson(auth, space.id, await spacePersonId(tom), photo.faceId);

    expect(await runJobs()).toEqual([other.id]);
    expect([await photos(space), await photos(other)]).toEqual([
      { Dad: 1, Tom: 2 },
      { Dad: 1, Tom: 2 },
    ]);
  });

  it('shows a drawn face everywhere', async () => {
    const { sut, runJobs, auth, space, other, tom, photo, spacePersonId, photos } = await seed();

    const spacePersonIdOfTom = await spacePersonId(tom);
    await sut.createSpaceAssetFace(auth, space.id, photo.assetId, { ...drawn, spacePersonId: spacePersonIdOfTom });

    expect(await runJobs()).toEqual([other.id]);
    expect([await photos(space), await photos(other)]).toEqual([
      { Dad: 2, Tom: 2 },
      { Dad: 2, Tom: 2 },
    ]);
  });

  it('gives a confirmed suggestion its person everywhere', async () => {
    const { ctx, sut, runJobs, auth, space, other, tom, photo, newFace, spacePersonId, photos } = await seed();
    const id = await spacePersonId(tom);
    const faceId = await newFace(photo.assetId, null, 1);
    await ctx
      .get(FacePersonVerdictRepository)
      .upsertPendingForSpacePerson([{ spacePersonId: id, assetFaceId: faceId, distance: 0.6 }]);

    await expect(sut.confirmSpacePersonFaceSuggestion(auth, space.id, id, faceId)).resolves.toBe(true);

    expect(await runJobs()).toEqual([other.id]);
    expect([await photos(space), await photos(other)]).toEqual([
      { Dad: 2, Tom: 2 },
      { Dad: 2, Tom: 2 },
    ]);
  });

  it('takes a detached face off everywhere, and it stays off', async () => {
    const { sut, queued, runJobs, auth, space, other, dad, photo, spacePersonId, photos } = await seed();

    await sut.detachFaceFromSpacePerson(auth, space.id, await spacePersonId(dad), photo.faceId);

    expect(await runJobs()).toEqual([other.id]);
    const after = { Dad: 1, Tom: 1 };
    expect([await photos(space), await photos(other)]).toEqual([after, after]);

    for (const { id: spaceId } of [space, other]) {
      queued.push({ name: JobName.SharedSpaceFaceMatch, data: { spaceId, assetId: photo.assetId } });
    }
    await runJobs();
    expect([await photos(space), await photos(other)]).toEqual([after, after]);
  });

  it.each(['attach', 'detach'] as const)(
    'leaves the %s as it is on a photo of someone who is not a member',
    async (edit) => {
      const { sut, runJobs, auth, space, other, dad, tom, photo, spacePersonId, photos } = await seed({
        ownerIsMember: false,
      });

      await (edit === 'attach'
        ? sut.attachFaceToSpacePerson(auth, space.id, await spacePersonId(tom), photo.faceId)
        : sut.detachFaceFromSpacePerson(auth, space.id, await spacePersonId(dad), photo.faceId));

      // The edit says nothing about the owner's library, so there is nothing to tell anybody else.
      expect(await runJobs()).toEqual([]);
      expect(await photos(space)).toEqual({ Dad: 1, Tom: edit === 'attach' ? 2 : 1 });
      expect(await photos(other)).toEqual({ Dad: 2, Tom: 1 });
    },
  );

  it('queues the match only after the edit has committed', async () => {
    const { sut, jobs, auth, space, other, tom, photo, spacePersonId, photos } = await seed();
    jobs.queueAll.mockImplementation(async (items) => {
      for (const item of items) {
        if (item.name === JobName.SharedSpaceFaceMatch) {
          await sut.handleSharedSpaceFaceMatch(item.data);
        }
      }
    });

    await sut.attachFaceToSpacePerson(auth, space.id, await spacePersonId(tom), photo.faceId);
    expect(await photos(other)).toEqual({ Dad: 1, Tom: 2 });
    await sut.detachFaceFromSpacePerson(auth, space.id, await spacePersonId(tom), photo.faceId);
    expect(await photos(other)).toEqual({ Dad: 1, Tom: 1 });
  });

  it('keeps the photos of a person their owner deleted', async () => {
    const { ctx, queued, runJobs, other, dad, photo } = await seed();
    await ctx.get(PersonRepository).delete([dad.personGroupId]);
    await ctx.get(PersonRepository).deleteEmptyGroups();

    queued.push({ name: JobName.SharedSpaceFaceMatch, data: { spaceId: other.id, assetId: photo.assetId } });
    await runJobs();

    const holders = await ctx.get(SharedSpaceRepository).getPersonFaceAssignmentsForSpace(photo.faceId, other.id);
    expect(holders).toHaveLength(1);
  });

  // The match leaves rows of an earlier version alone (specs/2026-04-08-space-face-clustering-design.md).
  it('keeps a face without a person that nobody took off', async () => {
    const { ctx, queued, runJobs, other, photo } = await seed();
    await ctx.database.updateTable('asset_face').set({ personGroupId: null }).where('id', '=', photo.faceId).execute();
    await ctx.database.deleteFrom('face_identity_face').where('assetFaceId', '=', photo.faceId).execute();

    queued.push({ name: JobName.SharedSpaceFaceMatch, data: { spaceId: other.id, assetId: photo.assetId } });
    await runJobs();

    const holders = await ctx.get(SharedSpaceRepository).getPersonFaceAssignmentsForSpace(photo.faceId, other.id);
    expect(holders).toHaveLength(1);
  });
});
