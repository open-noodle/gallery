/**
Space dedup joins the face identities of the people it joins (#1682).

A face is matched into a space by its identity, so two space people joined without their identities come apart at the
next match of their photos. The identities reach every space and account they are on, so the join follows the rules for
automatic merges in specs/2026-05-05-accessible-identity-merge-cases-design.md.

The real handlers run every job that is queued, in order. Looks are angles: people within 60 degrees are look-alikes.
*/
import { Kysely } from 'kysely';
import { JobName, SharedSpaceRole } from 'src/enum.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { FaceIdentityMaintenanceService } from 'src/gallery/services/face-identity-maintenance.service.js';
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
import { BaseService } from 'src/services/base.service.js';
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

type Space = { id: string };
type Look = {
  ownerId: string;
  of?: { personGroupId: string };
  name?: string;
  look?: number;
  photos?: number;
  spaces: Space[];
};

const setup = () => {
  clearConfigCache();
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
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
    machineLearning: { facialRecognition: { minFaces: 1, maxDistance: 0.5 } },
  } as never);
  ctx.getMock(QueueMaintenanceRepository).hasInFlightDedupChain.mockResolvedValue(false);

  const queued: JobItem[] = [];
  const jobs = ctx.getMock(JobRepository);
  jobs.queue.mockImplementation((item) => Promise.resolve(void queued.push(item)));
  jobs.queueAll.mockImplementation((items) => Promise.resolve(void queued.push(...items)));

  const sut = ctx.getService(SharedSpaceService);
  const maintenance = ctx.getService(FaceIdentityMaintenanceService);
  const runJobs = async () => {
    for (let job = queued.shift(); job; job = queued.shift()) {
      switch (job.name) {
        case JobName.SharedSpaceFaceMatch: {
          await sut.handleSharedSpaceFaceMatch(job.data);
          break;
        }
        case JobName.SharedSpaceFaceMatchFromBackfill: {
          await sut.handleSharedSpaceFaceMatchFromBackfill(job.data);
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

  const shared: { spaceId: string; assetId: string }[] = [];

  const newSpace = async (...memberIds: string[]) => {
    const { space } = await ctx.newSharedSpace({ createdById: memberIds[0] });
    for (const [index, userId] of memberIds.entries()) {
      const role = index === 0 ? SharedSpaceRole.Owner : SharedSpaceRole.Editor;
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId, role });
    }
    return space;
  };

  /** A person of `ownerId`, or more photos `of` one, on photos in `spaces`, matched there. The owner does not have to be a member. */
  const newPerson = async ({ ownerId, of, name = '', look = 0, photos = 1, spaces }: Look) => {
    const { person } = of ? { person: of } : await ctx.newPerson({ ownerId, name });
    const identities = ctx.get(FaceIdentityRepository);
    const identity = await identities.ensurePersonIdentity(person.personGroupId);
    for (let index = 0; index < photos; index++) {
      const { asset } = await ctx.newAsset({ ownerId });
      const { result: faceId } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
      await ctx.database
        .insertInto('face_search')
        .values({ faceId, embedding: embeddingAt(look) })
        .execute();
      await identities.linkFace({ assetFaceId: faceId, identityId: identity.id, source: 'owner-person' });
      for (const space of spaces) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: ownerId });
        shared.push({ spaceId: space.id, assetId: asset.id });
        queued.push({ name: JobName.SharedSpaceFaceMatch, data: { spaceId: space.id, assetId: asset.id } });
      }
    }
    return person;
  };

  /** The space's people, as name and face count, largest first. */
  const people = async (space: Space) => {
    const rows = await ctx.database
      .selectFrom('shared_space_person')
      .innerJoin('shared_space_person_face', 'shared_space_person_face.personId', 'shared_space_person.id')
      .select(['shared_space_person.id', 'shared_space_person.name'])
      .select((eb) => eb.fn.countAll<number>().as('faces'))
      .where('shared_space_person.spaceId', '=', space.id)
      .groupBy(['shared_space_person.id', 'shared_space_person.name'])
      .execute();
    return rows.map(({ name, faces }) => `${name || '(unnamed)'}: ${faces}`).toSorted();
  };

  /** Runs what is queued, then what a new member's arrival and the nightly sweep queue for the whole space. */
  const newMemberArrives = async (space: Space) => {
    queued.push(
      { name: JobName.SharedSpacePersonDedup, data: { spaceId: space.id } },
      { name: JobName.SharedSpaceIdentityReconciliation, data: { spaceId: space.id } },
    );
    await runJobs();
  };

  /** Matches every photo again, then runs both automatic merges and the identity backfill, twice; the people must not change. */
  const expectStable = async (space: Space, expected: string[]) => {
    expect(await people(space)).toEqual(expected);
    for (let round = 0; round < 2; round++) {
      for (const data of shared) {
        queued.push({ name: JobName.SharedSpaceFaceMatch, data });
      }
      await runJobs();
      expect(await people(space)).toEqual(expected);

      await newMemberArrives(space);
      expect(await people(space)).toEqual(expected);

      queued.push({ name: JobName.FaceIdentityBackfill, data: {} });
      await runJobs();
      expect(await people(space)).toEqual(expected);
    }
  };

  const identityOf = async ({ personGroupId }: { personGroupId: string }) => {
    const { id } = await ctx.get(FaceIdentityRepository).ensurePersonIdentity(personGroupId);
    return id;
  };

  const user = async () => {
    const { user } = await ctx.newUser();
    return user.id;
  };
  return { ctx, sut, runJobs, newMemberArrives, newSpace, newPerson, people, expectStable, identityOf, user };
};

describe('space dedup and face identities (#1682)', () => {
  it.each(['a member', 'not a member'])('joins the people of two owners for good, the second %s', async (second) => {
    const { ctx, runJobs, newSpace, newPerson, expectStable, identityOf, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(alice, ...(second === 'a member' ? [bob] : []));
    const a = await newPerson({ ownerId: alice, name: 'Anna', photos: 4, spaces: [space] });
    const x = await newPerson({ ownerId: bob, spaces: [space] });
    await runJobs();

    await expectStable(space, ['Anna: 5']);
    expect(await identityOf(x)).toBe(await identityOf(a));
    // A photo of each is in the space, so the nightly repair of joins between accounts (#1317) keeps this one.
    const repaired = await ctx.get(FaceIdentityRepository).getCrossOwnerRepairCandidates({ limit: 1000 });
    expect(repaired.filter(({ ownerId }) => [alice, bob].includes(ownerId))).toEqual([]);
  });

  it('keeps two people of one owner apart when a third person looks like both', async () => {
    const { runJobs, newSpace, newPerson, expectStable, identityOf, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(alice);
    const a = await newPerson({ ownerId: alice, name: 'Anna', look: 0, spaces: [space] });
    const b = await newPerson({ ownerId: alice, name: 'Bea', look: 100, spaces: [space] });
    const x = await newPerson({ ownerId: bob, look: 50, spaces: [space] });
    await runJobs();

    // Nothing says which of the two X is, so X stays on its own.
    await expectStable(space, ['(unnamed): 1', 'Anna: 1', 'Bea: 1']);
    expect(new Set([await identityOf(a), await identityOf(b), await identityOf(x)]).size).toBe(3);
  });

  it('keeps the second person of an owner apart when it comes after the third was joined with the first', async () => {
    const { runJobs, newSpace, newPerson, expectStable, identityOf, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(alice);
    const a = await newPerson({ ownerId: alice, name: 'Anna', look: 0, spaces: [space] });
    const x = await newPerson({ ownerId: bob, look: 50, spaces: [space] });
    await runJobs();
    const b = await newPerson({ ownerId: alice, name: 'Bea', look: 100, spaces: [space] });
    await runJobs();

    await expectStable(space, ['Anna: 2', 'Bea: 1']);
    expect(await identityOf(x)).toBe(await identityOf(a));
    expect(await identityOf(b)).not.toBe(await identityOf(a));
  });

  it.each(['members', 'not members'])('gives the same people again with three owners, two of them %s', async (rest) => {
    const { runJobs, newSpace, newPerson, people, expectStable, user } = setup();
    const [alice, bob, carol] = [await user(), await user(), await user()];
    const space = await newSpace(alice, ...(rest === 'members' ? [bob, carol] : []));
    await newPerson({ ownerId: alice, name: 'Anna', photos: 3, spaces: [space] });
    await newPerson({ ownerId: bob, spaces: [space] });
    await runJobs();
    await newPerson({ ownerId: carol, spaces: [space] });
    await runJobs();

    expect(await people(space)).toEqual(['Anna: 5']);
    await expectStable(space, ['Anna: 5']);
  });

  // No owner is a member, so nothing but dedup can join the two.
  it('leaves a person alone that their owner hid', async () => {
    const { ctx, runJobs, newSpace, newPerson, expectStable, identityOf, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(await user());
    const a = await newPerson({ ownerId: alice, name: 'Anna', photos: 4, spaces: [space] });
    const x = await newPerson({ ownerId: bob, spaces: [space] });
    await ctx.database
      .updateTable('person')
      .set({ isHidden: true })
      .where('personGroupId', '=', x.personGroupId)
      .execute();
    await runJobs();

    await expectStable(space, ['(unnamed): 1', '(unnamed): 4']);
    expect(await identityOf(x)).not.toBe(await identityOf(a));
  });

  it('leaves a person alone whose copy in another space is hidden', async () => {
    const { ctx, runJobs, newSpace, newPerson, expectStable, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(await user());
    const other = await newSpace(await user());
    const x = await newPerson({ ownerId: bob, spaces: [other] });
    await runJobs();
    await ctx.database
      .updateTable('shared_space_person')
      .set({ isHidden: true })
      .where('spaceId', '=', other.id)
      .execute();
    await newPerson({ ownerId: alice, photos: 4, spaces: [space] });
    await newPerson({ ownerId: bob, of: x, spaces: [space] });
    await runJobs();

    await expectStable(space, ['(unnamed): 1', '(unnamed): 4']);
  });

  // Its typed name follows the faces, once recognition groups them again (#1683), and never a look-alike.
  it('leaves a person alone whose owner deleted theirs', async () => {
    const { ctx, runJobs, newSpace, newPerson, expectStable, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(await user());
    const a = await newPerson({ ownerId: alice, photos: 4, spaces: [space] });
    await runJobs();
    await ctx.database.updateTable('shared_space_person').set({ name: 'Anna', nameSource: 'manual' }).execute();
    await ctx.get(PersonRepository).delete([a.personGroupId]);
    await ctx.get(PersonRepository).deleteEmptyGroups();
    await newPerson({ ownerId: bob, spaces: [space] });
    await runJobs();

    await expectStable(space, ['(unnamed): 1', 'Anna: 4']);
  });

  it('still joins a person that only editors put faces on', async () => {
    const { ctx, runJobs, newSpace, newPerson, people, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(await user());
    const a = await newPerson({ ownerId: alice, photos: 4, spaces: [space] });
    await runJobs();
    await ctx.database.updateTable('shared_space_person').set({ name: 'Anna', nameSource: 'manual' }).execute();
    await ctx.database.updateTable('face_identity_face').set({ source: 'manual' }).execute();
    await ctx.get(PersonRepository).delete([a.personGroupId]);
    await ctx.get(PersonRepository).deleteEmptyGroups();
    await newPerson({ ownerId: bob, spaces: [space] });
    await runJobs();

    expect(await people(space)).toEqual(['Anna: 5']);
  });

  // With both owners in the space, identity reconciliation could join them too.
  it.each(['a member', 'not a member'])('leaves two people alone that editors named apart, bob %s', async (second) => {
    const { ctx, runJobs, newMemberArrives, newSpace, newPerson, expectStable, identityOf, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(alice, ...(second === 'a member' ? [bob] : []));
    const a = await newPerson({ ownerId: alice, photos: 4, look: 0, spaces: [space] });
    await runJobs();
    const x = await newPerson({ ownerId: bob, look: 100, spaces: [space] });
    await runJobs();
    for (const [person, name] of [
      [a, 'Anna'],
      [x, 'Bea'],
    ] as const) {
      await ctx.database
        .updateTable('shared_space_person')
        .set({ name, nameSource: 'manual', nameSetById: alice })
        .where('spaceId', '=', space.id)
        .where('identityId', '=', await identityOf(person))
        .execute();
    }
    // Bea's photo now looks like Anna.
    await ctx.database
      .updateTable('face_search')
      .set({ embedding: embeddingAt(20) })
      .execute();
    await newMemberArrives(space);

    await expectStable(space, ['Anna: 4', 'Bea: 1']);
  });

  // Neither owner is a member and the other space no longer runs recognition, so only this space's dedup can do it.
  it('joins the same two people in the other spaces that show both', async () => {
    const { ctx, runJobs, newSpace, newPerson, people, expectStable, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(await user());
    const other = await newSpace(await user());
    const a = await newPerson({ ownerId: alice, photos: 4, spaces: [other] });
    const x = await newPerson({ ownerId: bob, look: 100, spaces: [other] });
    await runJobs();
    await ctx.database
      .updateTable('shared_space')
      .set({ faceRecognitionEnabled: false })
      .where('id', '=', other.id)
      .execute();
    await ctx.database
      .updateTable('face_search')
      .set({ embedding: embeddingAt(20) })
      .execute();
    await newPerson({ ownerId: alice, of: a, look: 20, photos: 2, spaces: [space] });
    await newPerson({ ownerId: bob, of: x, look: 20, spaces: [space] });
    await runJobs();

    await expectStable(space, ['(unnamed): 3']);
    expect(await people(other)).toEqual(['(unnamed): 5']);
  });

  it('leaves two people alone when a third person looks like both in another space that shows them', async () => {
    const { runJobs, newSpace, newPerson, expectStable, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(await user());
    const other = await newSpace(await user());
    await newPerson({ ownerId: alice, look: 100, spaces: [other] });
    await newPerson({ ownerId: bob, look: 50, spaces: [space, other] });
    await newPerson({ ownerId: alice, look: 0, spaces: [space, other] });
    await runJobs();

    await expectStable(space, ['(unnamed): 1', '(unnamed): 1']);
    await expectStable(other, ['(unnamed): 1', '(unnamed): 1', '(unnamed): 1']);
  });

  it("shows a joined person's name only where its owner is a member", async () => {
    const { ctx, runJobs, newSpace, newPerson, people, user } = setup();
    const [alice, bob, carol] = [await user(), await user(), await user()];
    const space = await newSpace(alice);
    const withAlice = await newSpace(carol, alice);
    const withoutAlice = await newSpace(carol, bob);
    const x = await newPerson({ ownerId: bob, spaces: [space, withAlice, withoutAlice] });
    await newPerson({ ownerId: alice, name: 'Anna', photos: 4, spaces: [space] });
    await runJobs();

    expect(await people(space)).toEqual(['Anna: 5']);
    expect(await people(withAlice)).toEqual(['Anna: 1']);
    expect(await people(withoutAlice)).toEqual(['(unnamed): 1']);
    // Bob's own person keeps what Bob wrote, which is nothing.
    const own = await ctx.database
      .selectFrom('person')
      .select('name')
      .where('personGroupId', '=', x.personGroupId)
      .executeTakeFirstOrThrow();
    expect(own.name).toBe('');
  });

  it('gives a larger person without an identity the identity of the one it takes over', async () => {
    const { ctx, sut, runJobs, newSpace, newPerson, people, identityOf, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(alice);
    const a = await newPerson({ ownerId: alice, look: 0, photos: 4, spaces: [space] });
    const x = await newPerson({ ownerId: bob, name: '', look: 100, spaces: [space] });
    await runJobs();
    await ctx.database
      .updateTable('shared_space_person')
      .set({ identityId: null })
      .where('identityId', '=', await identityOf(a))
      .execute();
    await ctx.database
      .updateTable('face_search')
      .set({ embedding: embeddingAt(20) })
      .execute();

    await sut.handleSharedSpacePersonDedup({ spaceId: space.id });

    expect(await people(space)).toEqual(['(unnamed): 5']);
    const [person] = await ctx.get(SharedSpaceRepository).getSpacePersonsWithEmbeddings(space.id);
    expect(person.identityId).toBe(await identityOf(x));
  });
});

// The other automatic merge, for the members' own people, runs after dedup and would undo what dedup keeps apart.
describe('identity reconciliation keeps apart what space dedup keeps apart (#1682)', () => {
  it('does not give the typed name of a deleted person to a look-alike of the same owner', async () => {
    const { ctx, sut, runJobs, newMemberArrives, newSpace, newPerson, people, expectStable, identityOf, user } =
      setup();
    const [alice, editor] = [await user(), await user()];
    const space = await newSpace(alice, editor);
    const anna = await newPerson({ ownerId: alice, photos: 3, spaces: [space] });
    const ben = await newPerson({ ownerId: alice, name: 'Ben', look: 20, photos: 4, spaces: [space] });
    await runJobs();

    const spacePersonOf = async (person: { personGroupId: string }) =>
      ctx.database
        .selectFrom('shared_space_person')
        .select(['id', 'representativeFaceId'])
        .where('spaceId', '=', space.id)
        .where('identityId', '=', await identityOf(person))
        .executeTakeFirstOrThrow();
    const [spaceAnna, spaceBen] = [await spacePersonOf(anna), await spacePersonOf(ben)];
    await ctx.database
      .updateTable('shared_space_person')
      .set({ name: 'Aunt Anna', nameSource: 'manual', nameSetById: editor })
      .where('id', '=', spaceAnna.id)
      .execute();
    const faces = await ctx.get(SharedSpaceRepository).getFaceIdsForPerson(spaceAnna.id);
    // Not the cover: without its cover a person is not looked at.
    const face = faces.find(({ assetFaceId }) => assetFaceId !== spaceAnna.representativeFaceId)!;
    const auth = factory.auth({ user: { id: editor } });
    await sut.attachFaceToSpacePerson(auth, space.id, spaceBen.id, face.assetFaceId);
    await runJobs();
    expect(await people(space)).toEqual(['Aunt Anna: 2', 'Ben: 5']);

    await ctx.get(PersonRepository).delete([anna.personGroupId]);
    await ctx.get(PersonRepository).deleteEmptyGroups();
    await newMemberArrives(space);

    await expectStable(space, ['Aunt Anna: 2', 'Ben: 5']);
  });

  it("does not join a member's person to one whose owner deleted theirs", async () => {
    const { ctx, runJobs, newMemberArrives, newSpace, newPerson, expectStable, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(alice, bob);
    const a = await newPerson({ ownerId: alice, photos: 4, spaces: [space] });
    await runJobs();
    await ctx.database
      .updateTable('shared_space_person')
      .set({ name: 'Anna', nameSource: 'manual' })
      .where('spaceId', '=', space.id)
      .execute();
    await ctx.get(PersonRepository).delete([a.personGroupId]);
    await ctx.get(PersonRepository).deleteEmptyGroups();
    await newPerson({ ownerId: bob, spaces: [space] });
    await newMemberArrives(space);

    await expectStable(space, ['(unnamed): 1', 'Anna: 4']);
  });

  it("does not join a member's person to one that its owner hid", async () => {
    const { ctx, runJobs, newSpace, newPerson, expectStable, identityOf, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(alice, bob);
    const a = await newPerson({ ownerId: alice, photos: 4, spaces: [space] });
    const x = await newPerson({ ownerId: bob, spaces: [space] });
    await ctx.database
      .updateTable('person')
      .set({ isHidden: true })
      .where('personGroupId', '=', a.personGroupId)
      .execute();
    await runJobs();

    await expectStable(space, ['(unnamed): 1', '(unnamed): 4']);
    expect(await identityOf(x)).not.toBe(await identityOf(a));
  });

  // The merge refuses them at the end, so the two space people must not have been made one before that.
  it('leaves two people alone whose faces do not look alike as a whole', async () => {
    const { runJobs, newSpace, newPerson, expectStable, identityOf, user } = setup();
    const [alice, bob] = [await user(), await user()];
    const space = await newSpace(alice, bob);
    const a = await newPerson({ ownerId: alice, name: 'Anna', look: 0, spaces: [space] });
    await newPerson({ ownerId: alice, of: a, look: 150, photos: 6, spaces: [space] });
    const x = await newPerson({ ownerId: bob, look: 10, spaces: [space] });
    await runJobs();

    await expectStable(space, ['(unnamed): 1', 'Anna: 7']);
    expect(await identityOf(x)).not.toBe(await identityOf(a));
  });
});
