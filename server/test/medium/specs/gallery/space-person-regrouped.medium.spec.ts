/**
What editors gave a space person outlives recognition making a new person of the same faces (#1683).

An owner deletes their person, recognition groups the faces again, and the new person has a new identity. The space
person follows it, with its name, aliases, birth date, cover and hidden state, but only when nothing speaks against the
new person being the old one: a wrong name on somebody is worse than a missing one.
*/
import { Kysely, sql } from 'kysely';
import { JobName, SharedSpaceRole } from 'src/enum.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { PersonCoverRepository } from 'src/gallery/repositories/person-cover.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { FaceIdentityMaintenanceService } from 'src/gallery/services/face-identity-maintenance.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { PersonService } from 'src/services/person.service.js';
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

const embeddingAt = (degrees: number) => {
  const angle = (degrees * Math.PI) / 180;
  return `[${[Math.cos(angle), Math.sin(angle), ...Array.from({ length: 510 }, () => 0)].join(',')}]`;
};

const setup = () => {
  clearConfigCache();
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FaceSearchRepository,
      PersonCoverRepository,
      PersonRepository,
      SearchRepository,
      SharedSpaceRepository,
    ],
    mock: [JobRepository, LoggingRepository, QueueMaintenanceRepository, ResourceRepository, SystemMetadataRepository],
  });
  ctx.getMock(SystemMetadataRepository).get.mockResolvedValue({
    machineLearning: { facialRecognition: { minFaces: 2, maxDistance: 0.5 } },
  } as never);
  ctx.getMock(QueueMaintenanceRepository).hasInFlightDedupChain.mockResolvedValue(false);

  const queued: JobItem[] = [];
  const jobs = ctx.getMock(JobRepository);
  jobs.queue.mockImplementation((item) => Promise.resolve(void queued.push(item)));
  jobs.queueAll.mockImplementation((items) => Promise.resolve(void queued.push(...items)));

  const spaces = ctx.getService(SharedSpaceService);
  const people = ctx.getService(PersonService);
  const maintenance = ctx.getService(FaceIdentityMaintenanceService);
  const runJobs = async () => {
    for (let job = queued.shift(); job; job = queued.shift()) {
      switch (job.name) {
        case JobName.FacialRecognition: {
          await people.handleRecognizeFaces(job.data);
          break;
        }
        case JobName.SharedSpaceFaceMatch: {
          await spaces.handleSharedSpaceFaceMatch(job.data);
          break;
        }
        case JobName.SharedSpaceFaceMatchFromBackfill: {
          await spaces.handleSharedSpaceFaceMatchFromBackfill(job.data);
          break;
        }
        case JobName.SharedSpacePersonDedup: {
          await spaces.handleSharedSpacePersonDedup(job.data);
          break;
        }
        case JobName.SharedSpaceIdentityReconciliation: {
          await spaces.handleSharedSpaceIdentityReconciliation(job.data);
          break;
        }
        case JobName.SharedSpacePersonMetadataBackfill: {
          await spaces.handleSharedSpacePersonMetadataBackfill(job.data);
          break;
        }
        case JobName.FaceIdentityBackfill: {
          await maintenance.handleFaceIdentityBackfill(job.data);
          break;
        }
        default: {
          break;
        }
      }
    }
  };
  return { ctx, queued, runJobs, people, spaces };
};

type Face = { faceId: string; assetId: string };

const seed = async () => {
  const world = setup();
  const { ctx, queued, runJobs, people, spaces } = world;
  const { user: owner } = await ctx.newUser();
  const { user: editor } = await ctx.newUser();
  const newSpace = async () => {
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Editor });
    return space;
  };
  const space = await newSpace();
  const auth = factory.auth({ user: { id: editor.id } });
  const identities = ctx.get(FaceIdentityRepository);

  const share = async ({ assetId }: Face, spaceId = space.id) => {
    await ctx.newSharedSpaceAsset({ spaceId, assetId, addedById: owner.id });
    queued.push({ name: JobName.SharedSpaceFaceMatch, data: { spaceId, assetId } });
  };
  const newFace = async (look: number): Promise<Face> => {
    const { asset } = await ctx.newAsset({ ownerId: owner.id });
    const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: null });
    await ctx.database
      .insertInto('face_search')
      .values({ faceId, embedding: embeddingAt(look) })
      .execute();
    return { faceId, assetId: asset.id };
  };
  /** Puts faces on a person as recognition does; `match` false leaves the space's match for later. */
  const group = async (faces: Face[], personGroupId?: string, name = '') => {
    let id = personGroupId;
    if (!id) {
      const { person } = await ctx.newPerson({ ownerId: owner.id, name });
      id = person.personGroupId;
    }
    const identity = await identities.ensurePersonIdentity(id);
    const faceIds = faces.map(({ faceId }) => faceId);
    await ctx.get(PersonRepository).reassignFaces({ faceIds, newPersonGroupId: id });
    for (const assetFaceId of faceIds) {
      await identities.replaceFaceIdentity({ assetFaceId, identityId: identity.id, source: 'owner-person' });
    }
    return id;
  };
  const match = async (faces: Face[], spaceId = space.id) => {
    for (const { assetId } of faces) {
      queued.push({ name: JobName.SharedSpaceFaceMatch, data: { spaceId, assetId } });
      await runJobs();
    }
  };
  /** An owner's person on `count` new photos of the space, with a name an editor typed there. */
  const newNamedPerson = async (typedName: string, look: number, count: number) => {
    const faces: Face[] = [];
    for (let index = 0; index < count; index++) {
      faces.push(await newFace(look));
    }
    const personGroupId = await group(faces);
    for (const face of faces) {
      await share(face);
    }
    await runJobs();
    const identity = await identities.ensurePersonIdentity(personGroupId);
    const person = (await ctx.get(SharedSpaceRepository).getSpacePersonByIdentity(space.id, identity.id))!;
    await spaces.updateSpacePerson(auth, space.id, person.id, { name: typedName });
    await runJobs();
    return { faces, personGroupId, id: person.id };
  };
  const deletePerson = async (personGroupId: string) => {
    await people.deleteAll(factory.auth({ user: { id: owner.id } }), { ids: [personGroupId] });
    await runJobs();
  };
  /** The space's people, as name and face count. */
  const inSpace = async (spaceId = space.id) => {
    const rows = await ctx.database
      .selectFrom('shared_space_person')
      .innerJoin('shared_space_person_face', 'shared_space_person_face.personId', 'shared_space_person.id')
      .select('shared_space_person.name')
      .select((eb) => eb.fn.countAll<number>().as('faces'))
      .where('shared_space_person.spaceId', '=', spaceId)
      .groupBy(['shared_space_person.id', 'shared_space_person.name'])
      .execute();
    return rows.map(({ name, faces }) => `${name || '(unnamed)'}: ${faces}`).toSorted();
  };
  return {
    ...world,
    owner,
    editor,
    auth,
    space,
    newSpace,
    newFace,
    share,
    group,
    match,
    newNamedPerson,
    deletePerson,
    inSpace,
  };
};

describe('a space person whose owner person was regrouped (#1683)', () => {
  it('keeps everything editors gave it after recognition runs again', async () => {
    const { ctx, queued, runJobs, spaces, auth, space, newNamedPerson, deletePerson, inSpace } = await seed();
    const { faces, personGroupId, id } = await newNamedPerson('Anna', 0, 4);
    await spaces.setSpacePersonAlias(auth, space.id, id, { alias: 'Nana' });
    await spaces.updateSpacePerson(auth, space.id, id, { birthDate: '1950-02-03' });
    await spaces.updateSpacePersonRepresentativeFace(auth, space.id, id, { assetFaceId: faces[1].faceId });
    await spaces.updateSpacePerson(auth, space.id, id, { isHidden: true });
    await runJobs();

    await deletePerson(personGroupId);
    queued.push(
      ...faces.map(({ faceId }) => ({
        name: JobName.FacialRecognition as const,
        data: { id: faceId, deferred: false },
      })),
    );
    await runJobs();

    expect(await inSpace()).toEqual(['Anna: 4']);
    const repository = ctx.get(SharedSpaceRepository);
    expect(await repository.getPersonById(id)).toMatchObject({
      name: 'Anna',
      nameSource: 'manual',
      isHidden: true,
      representativeFaceId: faces[1].faceId,
      representativeFaceSource: 'manual',
      faceCount: 4,
    });
    const kept = await repository.getPersonById(id);
    expect(kept?.birthDate).toEqual(new Date('1950-02-03T00:00:00.000Z'));
    expect(await repository.getAlias(id, auth.user.id)).toMatchObject({ alias: 'Nana' });

    queued.push({ name: JobName.FaceIdentityBackfill, data: {} });
    await runJobs();
    expect(await inSpace()).toEqual(['Anna: 4']);
  });

  it('keeps the name when it happens a second time', async () => {
    const { group, match, newNamedPerson, deletePerson, inSpace } = await seed();
    const { faces, personGroupId } = await newNamedPerson('Anna', 0, 3);
    let current = personGroupId;
    for (let round = 0; round < 2; round++) {
      await deletePerson(current);
      current = await group(faces);
      await match(faces);
    }

    expect(await inSpace()).toEqual(['Anna: 3']);
  });

  it('keeps a face an editor is putting on the space person at the same moment', async () => {
    const { ctx, group, newFace, newNamedPerson, deletePerson, inSpace } = await seed();
    const { faces, personGroupId, id } = await newNamedPerson('Anna', 0, 3);
    await deletePerson(personGroupId);
    const newPersonGroupId = await group(faces);
    const identities = ctx.get(FaceIdentityRepository);
    const { id: newIdentityId } = await identities.ensurePersonIdentity(newPersonGroupId);
    const { faceId } = await newFace(0);

    let carryOver: Promise<boolean> | undefined;
    await ctx.database.transaction().execute(async (trx) => {
      const { id: oldIdentityId } = await identities.ensureSpacePersonIdentity(id, trx);
      carryOver = identities.carryOverRegroupedPerson(oldIdentityId, newIdentityId);
      await vi.waitFor(
        async () => {
          const { rows } = await sql`
            SELECT FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'
          `.execute(ctx.database);
          expect(rows).toHaveLength(1);
        },
        { timeout: 3000 },
      );
      await identities.replaceFaceIdentity({ assetFaceId: faceId, identityId: oldIdentityId, source: 'manual' }, trx);
    });

    await expect(carryOver).resolves.toBe(true);
    const link = await ctx.database
      .selectFrom('face_identity_face')
      .select(['identityId', 'source'])
      .where('assetFaceId', '=', faceId)
      .executeTakeFirst();
    expect(link).toEqual({ identityId: newIdentityId, source: 'manual' });
    expect(await inSpace()).toEqual(['Anna: 3']);
  });

  it('keeps the name when the identity backfill gets there first', async () => {
    const { queued, runJobs, group, newNamedPerson, deletePerson, inSpace } = await seed();
    const { faces, personGroupId } = await newNamedPerson('Anna', 0, 3);
    await deletePerson(personGroupId);
    await group(faces);

    queued.push({ name: JobName.FaceIdentityBackfill, data: {} });
    await runJobs();

    expect(await inSpace()).toEqual(['Anna: 3']);
  });

  it('keeps the name when a photo new to the space is matched first', async () => {
    const { runJobs, newFace, share, group, match, newNamedPerson, deletePerson, inSpace } = await seed();
    const { faces, personGroupId } = await newNamedPerson('Anna', 0, 3);
    await deletePerson(personGroupId);
    // Unlike the others, so dedup has no part in this.
    const added = await newFace(100);
    await group([...faces, added]);
    await share(added);
    await runJobs();
    expect(await inSpace()).toEqual(['(unnamed): 1', 'Anna: 3']);

    await match(faces);

    expect(await inSpace()).toEqual(['Anna: 4']);
  });

  it('keeps the name each of two spaces gave the person', async () => {
    const { ctx, runJobs, spaces, auth, newSpace, share, group, match, newNamedPerson, deletePerson, inSpace } =
      await seed();
    const { faces, personGroupId } = await newNamedPerson('Anna', 0, 3);
    const other = await newSpace();
    for (const face of faces) {
      await share(face, other.id);
    }
    await runJobs();
    const [copy] = await ctx.get(SharedSpaceRepository).getSpacePersonsWithEmbeddings(other.id);
    await spaces.updateSpacePerson(auth, other.id, copy.id, { name: 'Aunt Anna' });
    await runJobs();

    await deletePerson(personGroupId);
    await group(faces);
    await match(faces);

    expect(await inSpace()).toEqual(['Anna: 3']);
    expect(await inSpace(other.id)).toEqual(['Aunt Anna: 3']);
  });

  it.each([
    ['one after the other', (a: Face[], b: Face[]) => [...a, ...b]],
    ['in turn', (a: Face[], b: Face[]) => [a[0], b[0], a[1], b[1], b[2]]],
  ])('names neither when the faces became two people, matched %s', async (_, order) => {
    const { group, match, newNamedPerson, deletePerson, inSpace } = await seed();
    const { faces, personGroupId } = await newNamedPerson('Anna', 0, 5);
    await deletePerson(personGroupId);
    const [first, second] = [faces.slice(0, 2), faces.slice(2)];
    await group(first);
    await match(first);
    await group(second);

    await match(order(first, second));

    const people = await inSpace();
    expect(people.filter((person) => person.startsWith('Anna'))).toEqual([]);
  });

  it('names nobody when two named people became one', async () => {
    const { group, match, newNamedPerson, deletePerson, inSpace } = await seed();
    const anna = await newNamedPerson('Anna', 0, 3);
    const bea = await newNamedPerson('Bea', 100, 2);
    await deletePerson(anna.personGroupId);
    await deletePerson(bea.personGroupId);
    await group([...anna.faces, ...bea.faces]);

    await match([...anna.faces, ...bea.faces]);

    expect(await inSpace()).toEqual(['(unnamed): 5']);
  });

  it('leaves the name with the faces that stay when only a few were regrouped', async () => {
    const { group, match, newNamedPerson, deletePerson, inSpace } = await seed();
    const { faces, personGroupId } = await newNamedPerson('Anna', 0, 5);
    await deletePerson(personGroupId);
    await group(faces.slice(0, 2));

    await match(faces);

    expect(await inSpace()).toEqual(['(unnamed): 2', 'Anna: 3']);
  });

  it('does not put the typed name on a person the owner named', async () => {
    const { group, match, newNamedPerson, deletePerson, inSpace } = await seed();
    const { faces, personGroupId } = await newNamedPerson('Anna', 0, 3);
    await deletePerson(personGroupId);
    await group(faces, undefined, 'Bob');

    await match(faces);

    expect(await inSpace()).toEqual(['Bob: 3']);
  });

  it('does not follow faces the owner moves to another person while the old one still exists', async () => {
    const { group, match, newNamedPerson, inSpace } = await seed();
    const { faces } = await newNamedPerson('Anna', 0, 3);
    await group(faces);

    await match(faces);

    expect(await inSpace()).toEqual(['(unnamed): 3']);
  });

  it.each([1, 4])('does not name a person the owner already had, with %i photos in the space', async (count) => {
    const { runJobs, newFace, share, group, match, newNamedPerson, deletePerson, inSpace } = await seed();
    const own: Face[] = [];
    for (let index = 0; index < count; index++) {
      own.push(await newFace(100));
    }
    const existing = await group(own);
    for (const face of own) {
      await share(face);
    }
    await runJobs();
    const { faces, personGroupId } = await newNamedPerson('Anna', 0, 3);
    await deletePerson(personGroupId);
    await group(faces, existing);

    await match(faces);

    expect(await inSpace()).toEqual([`(unnamed): ${count + 3}`]);
  });

  it('does not put the typed name on a person the owner hid', async () => {
    const { ctx, group, match, newNamedPerson, deletePerson, inSpace } = await seed();
    const { faces, personGroupId } = await newNamedPerson('Anna', 0, 3);
    await deletePerson(personGroupId);
    const next = await group(faces);
    await ctx.database.updateTable('person').set({ isHidden: true }).where('personGroupId', '=', next).execute();

    await match(faces);

    expect(await inSpace()).toEqual(['(unnamed): 3']);
  });

  it('does not take over from a person an editor already named', async () => {
    const { ctx, runJobs, spaces, auth, space, newFace, share, group, match, newNamedPerson, deletePerson, inSpace } =
      await seed();
    const { faces, personGroupId } = await newNamedPerson('Anna', 0, 3);
    await deletePerson(personGroupId);
    // Unlike the others, so dedup has no part in this.
    const added = await newFace(100);
    const next = await group([...faces, added]);
    await share(added);
    await runJobs();
    const identity = await ctx.get(FaceIdentityRepository).ensurePersonIdentity(next);
    const person = (await ctx.get(SharedSpaceRepository).getSpacePersonByIdentity(space.id, identity.id))!;
    await spaces.updateSpacePerson(auth, space.id, person.id, { name: 'Bea' });

    await match(faces);

    expect(await inSpace()).toEqual(['Bea: 4']);
  });
});
