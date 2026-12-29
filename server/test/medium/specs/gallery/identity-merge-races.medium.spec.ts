import { Kysely, KyselyPlugin, RootOperationNode, sql } from 'kysely';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { FaceRepairDeclineRepository } from 'src/repositories/face-repair-decline.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { IdentityMergePropagationService } from 'src/services/identity-merge-propagation.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

/*
A merge and another save on the same people, in the orders that used to go wrong without an error (#1691).
Each test stops one side right after a named statement, starts the other side on a second connection, and
goes on once that one has finished or is waiting for a lock. Nothing depends on timing.
*/

let db: Kysely<DB>;
beforeAll(async () => {
  db = await getKyselyDB();
});

const build = (database: Kysely<DB>) => {
  const { ctx, sut } = newMediumService(SharedSpaceService, {
    database,
    real: [
      AccessRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FaceSearchRepository,
      FilterSuggestionRepository,
      GalleryAssetRepository,
      FaceRepairDeclineRepository,
      PersonRepository,
      SearchRepository,
      SharedSpaceRepository,
      SmartFacetRepository,
      SystemMetadataRepository,
    ],
    mock: [ResourceRepository, JobRepository, LoggingRepository, QueueMaintenanceRepository],
  });
  const jobs = ctx.getMock(JobRepository);
  jobs.queue.mockResolvedValue();
  jobs.queueAll.mockResolvedValue();
  const faceIdentity = ctx.get(FaceIdentityRepository);
  const merge = new IdentityMergePropagationService({
    databaseRepository: ctx.get(DatabaseRepository),
    faceIdentityRepository: faceIdentity,
    jobRepository: jobs,
    logger: ctx.getMock(LoggingRepository),
    personRepository: ctx.get(PersonRepository),
    galleryPersonRepository: ctx.get(GalleryPersonRepository),
    sharedSpaceRepository: ctx.get(SharedSpaceRepository),
  } as never);
  return { ctx, sut, faceIdentity, merge };
};
type Side = ReturnType<typeof build>;

// Owner A has the person "Dad" with face f2. The Space person "Dad" has B's face g1; g2 is B's unassigned face.
const world = async (start: { personIdentity: boolean; spaceIdentity: boolean }) => {
  const { ctx, faceIdentity } = build(db);
  const { user: a } = await ctx.newUser();
  const { user: b } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: a.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: a.id, role: 'owner' });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: b.id, role: 'editor' });
  const { person } = await ctx.newPerson({ ownerId: a.id, name: 'Dad' });
  const face = async (ownerId: string, personGroupId?: string) => {
    const { asset } = await ctx.newAsset({ ownerId });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
    const { result } = await ctx.newAssetFace({ assetId: asset.id, personGroupId } as never);
    return result as string;
  };
  const f2 = await face(a.id, person.personGroupId);
  const g1 = await face(b.id);
  const g2 = await face(b.id);
  const spacePerson = await ctx
    .get(SharedSpaceRepository)
    .createPerson({ spaceId: space.id, name: 'Dad', type: 'person' });
  await ctx.get(SharedSpaceRepository).addPersonFaces([{ personId: spacePerson.id, assetFaceId: g1 }]);
  if (start.personIdentity) {
    await faceIdentity.ensurePersonIdentity(person.personGroupId);
  }
  if (start.spaceIdentity) {
    const identity = await faceIdentity.ensureSpacePersonIdentity(spacePerson.id);
    await faceIdentity.replaceFaceIdentity({ assetFaceId: g1, identityId: identity.id, source: 'ml' });
  }
  const auth = factory.auth({ user: a as never });
  return { auth, space, personId: person.personGroupId, spacePersonId: spacePerson.id, f2, g2 };
};
type World = Awaited<ReturnType<typeof world>>;

const mergeByHand = ({ merge }: Side, x: World) =>
  merge.mergeScopedProfiles(x.auth, {
    target: { type: 'space-person', id: x.spacePersonId, spaceId: x.space.id },
    sources: [{ type: 'person', id: x.personId }],
  } as never);
const mergeAutomatically = async ({ faceIdentity }: Side, x: World) => {
  const source = await faceIdentity.ensurePersonIdentity(x.personId);
  const target = await faceIdentity.ensureSpacePersonIdentity(x.spacePersonId);
  return faceIdentity.mergeIdentities({
    targetIdentityId: target.id,
    sourceIdentityIds: [source.id],
    source: 'shared-space-evidence',
  });
};
const assignFace = ({ sut }: Side, x: World) =>
  (sut as any).faceAssignmentService.assignFaces({ personGroupId: x.personId, faceIds: [x.f2], strength: 'manual' });
const attachFace = ({ sut }: Side, x: World) => sut.attachFaceToSpacePerson(x.auth, x.space.id, x.spacePersonId, x.g2);

type Statement = { kind: RootOperationNode['kind']; table: string; lock?: 'ForUpdate' | 'ForKeyShare' };
const isStatement = (node: RootOperationNode, { kind, table, lock }: Statement) => {
  const text = JSON.stringify(node);
  return node.kind === kind && text.includes(`"name":"${table}"`) && (!lock || text.includes(`"${lock}"`));
};

/** Resolves once `other` has finished, or one of this database's sessions waits for a lock. */
const finishedOrWaiting = async (other: Promise<unknown>) => {
  let finished = false;
  const done = () => (finished = true);
  void other.then(done).catch(done);
  while (!finished) {
    const { rows } = await sql`
      SELECT 1 FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'
    `.execute(db);
    if (rows.length > 0) {
      return;
    }
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
};

/** Runs `first`; right after its first statement matching `after`, starts `second` on other connections. */
const interleave = async <A, B>(
  first: (side: Side) => Promise<A>,
  after: Statement,
  second: (side: Side) => Promise<B>,
) => {
  const pending = new Set<unknown>();
  let other: Promise<PromiseSettledResult<B>> | undefined;
  const gate: KyselyPlugin = {
    transformQuery: ({ node, queryId }) => {
      if (!other && isStatement(node, after)) {
        pending.add(queryId);
      }
      return node;
    },
    transformResult: async ({ result, queryId }) => {
      if (pending.delete(queryId) && !other) {
        other = Promise.allSettled([second(build(db))]).then(([result]) => result);
        await finishedOrWaiting(other);
      }
      return result;
    },
  };
  const [a] = await Promise.allSettled([first(build(db.withPlugin(gate)))]);
  if (!other) {
    throw new Error(`The first side never ran ${after.kind} on ${after.table}`);
  }
  return [a, await other] as const;
};

const identityOf = async (x: World) => {
  const {
    rows: [row],
  } = await sql<{ person: string | null; space: string | null; f2: string | null; g2: string | null }>`SELECT
    (SELECT "identityId" FROM person_identity WHERE "personGroupId" = ${x.personId}) person,
    (SELECT "identityId" FROM shared_space_person WHERE id = ${x.spacePersonId}) space,
    (SELECT "identityId" FROM face_identity_face WHERE "assetFaceId" = ${x.f2}) f2,
    (SELECT "identityId" FROM face_identity_face WHERE "assetFaceId" = ${x.g2}) g2`.execute(db);
  return row;
};
const linkSource = async (assetFaceId: string) => {
  const row = await db
    .selectFrom('face_identity_face')
    .select('source')
    .where('assetFaceId', '=', assetFaceId)
    .executeTakeFirst();
  return row?.source;
};
const ok = { status: 'fulfilled' };

const countIdentities = async () => {
  const rows = await db.selectFrom('face_identity').select('id').execute();
  return rows.length;
};

// A person of a new owner, with one confirmed face.
const lonePerson = async () => {
  const { ctx, faceIdentity } = build(db);
  const { user } = await ctx.newUser();
  const { person } = await ctx.newPerson({ ownerId: user.id });
  const { asset } = await ctx.newAsset({ ownerId: user.id });
  const { result: face } = await ctx.newAssetFace({
    assetId: asset.id,
    personGroupId: person.personGroupId,
  } as never);
  const identity = await faceIdentity.ensurePersonIdentity(person.personGroupId);
  await faceIdentity.replaceFaceIdentity({ assetFaceId: face, identityId: identity.id, source: 'manual' });
  return { personId: person.personGroupId, face: face as string, identityId: identity.id };
};
const mergeInto = (target: { identityId: string }, source: { identityId: string }) => (side: Side) =>
  side.faceIdentity.mergeIdentities({
    targetIdentityId: target.identityId,
    sourceIdentityIds: [source.identityId],
    source: 'manual',
  });
const currentIdentity = async (p: { personId: string; face: string }) => {
  const link = await db
    .selectFrom('person_identity')
    .select('identityId')
    .where('personGroupId', '=', p.personId)
    .executeTakeFirst();
  const face = await db
    .selectFrom('face_identity_face')
    .select('identityId')
    .where('assetFaceId', '=', p.face)
    .executeTakeFirst();
  return { person: link?.identityId, face: face?.identityId };
};

describe('a merge and another save on the same people (#1691)', () => {
  it('keeps a merge by hand when the identity of the person is asked for before it commits', async () => {
    const x = await world({ personIdentity: false, spaceIdentity: true });

    const [merge, ensure] = await interleave(
      (side) => mergeByHand(side, x),
      { kind: 'InsertQueryNode', table: 'person_identity' },
      ({ faceIdentity }) => faceIdentity.ensurePersonIdentity(x.personId),
    );

    expect([merge, ensure]).toEqual([expect.objectContaining(ok), expect.objectContaining(ok)]);
    const now = await identityOf(x);
    expect(now.person).toBe(now.space);
    expect((ensure as PromiseFulfilledResult<{ id: string }>).value.id).toBe(now.space);
  });

  it('keeps a merge by hand when a face is attached to the Space person before it commits', async () => {
    const x = await world({ personIdentity: true, spaceIdentity: false });

    const [merge, ensure] = await interleave(
      (side) => mergeByHand(side, x),
      { kind: 'UpdateQueryNode', table: 'shared_space_person' },
      ({ faceIdentity }) => faceIdentity.ensureSpacePersonIdentity(x.spacePersonId),
    );

    expect([merge, ensure]).toEqual([expect.objectContaining(ok), expect.objectContaining(ok)]);
    const now = await identityOf(x);
    expect(now.space).toBe(now.person);
    expect((ensure as PromiseFulfilledResult<{ id: string }>).value.id).toBe(now.person);
  });

  it('gives two callers the same new identity', async () => {
    const x = await world({ personIdentity: false, spaceIdentity: false });
    const before = await countIdentities();

    const [first, second] = await interleave(
      ({ faceIdentity }) => faceIdentity.ensurePersonIdentity(x.personId),
      { kind: 'InsertQueryNode', table: 'person_identity' },
      ({ faceIdentity }) => faceIdentity.ensurePersonIdentity(x.personId),
    );

    const now = await identityOf(x);
    expect(first).toEqual({ status: 'fulfilled', value: expect.objectContaining({ id: now.person }) });
    expect(second).toEqual({ status: 'fulfilled', value: expect.objectContaining({ id: now.person }) });
    await expect(countIdentities()).resolves.toBe(before + 1);
  });

  it('keeps a confirmed face when a merge by hand starts before the save commits', async () => {
    const x = await world({ personIdentity: true, spaceIdentity: true });

    const results = await interleave(
      (side) => assignFace(side, x),
      { kind: 'InsertQueryNode', table: 'face_identity_face' },
      (side) => mergeByHand(side, x),
    );

    expect(results).toEqual([expect.objectContaining(ok), expect.objectContaining(ok)]);
    const now = await identityOf(x);
    expect(now).toEqual({ person: now.space, space: now.space, f2: now.space, g2: null });
    await expect(linkSource(x.f2)).resolves.toBe('manual');
  });

  it.each([
    { name: 'by hand', merge: mergeByHand as (side: Side, x: World) => Promise<unknown> },
    { name: 'automatic', merge: mergeAutomatically },
  ])('keeps a confirmed face saved after a $name merge moved the links', async ({ merge }) => {
    const x = await world({ personIdentity: true, spaceIdentity: true });

    const results = await interleave(
      (side) => merge(side, x),
      { kind: 'UpdateQueryNode', table: 'face_identity_face' },
      (side) => assignFace(side, x),
    );

    expect(results).toEqual([expect.objectContaining(ok), expect.objectContaining(ok)]);
    const now = await identityOf(x);
    expect(now).toEqual({ person: now.space, space: now.space, f2: now.space, g2: null });
    await expect(linkSource(x.f2)).resolves.toBe('manual');
  });

  it.each([
    {
      name: 'the identity backfill',
      linked: false,
      save: ({ faceIdentity }: Side): Promise<unknown> => faceIdentity.backfillPersonalIdentities({ limit: 1000 }),
    },
    {
      name: 'the realign of the identity backfill',
      linked: true,
      save: ({ faceIdentity }: Side, x: World) =>
        (faceIdentity as any).realignFacesToPersonIdentity(x.personId, [x.f2]) as Promise<void>,
    },
  ])('makes a merge wait while $name links faces', async ({ save, linked }) => {
    const x = await world({ personIdentity: true, spaceIdentity: true });
    const { faceIdentity } = build(db);
    const source = await faceIdentity.ensurePersonIdentity(x.personId);
    const target = await faceIdentity.ensureSpacePersonIdentity(x.spacePersonId);
    if (linked) {
      // a link to realign, on an identity that is not the person's
      await faceIdentity.replaceFaceIdentity({ assetFaceId: x.f2, identityId: target.id, source: 'ml' });
    }

    const results = await interleave(
      (side) => save(side, x),
      // the save has the identity and has not written yet
      { kind: 'SelectQueryNode', table: 'face_identity', lock: 'ForKeyShare' },
      (side) =>
        side.faceIdentity.mergeIdentities({
          targetIdentityId: target.id,
          sourceIdentityIds: [source.id],
          source: 'shared-space-evidence',
        }),
    );

    expect(results).toEqual([expect.objectContaining(ok), expect.objectContaining(ok)]);
    await expect(identityOf(x)).resolves.toMatchObject({ person: target.id, space: target.id, f2: target.id });
  });

  it('keeps a face attached in a Space on its person during an automatic merge', async () => {
    const x = await world({ personIdentity: true, spaceIdentity: true });
    // the Space person is the one merged away here
    const mergeSpaceIntoPerson = async ({ faceIdentity }: Side) => {
      const target = await faceIdentity.ensurePersonIdentity(x.personId);
      const source = await faceIdentity.ensureSpacePersonIdentity(x.spacePersonId);
      return faceIdentity.mergeIdentities({
        targetIdentityId: target.id,
        sourceIdentityIds: [source.id],
        source: 'shared-space-evidence',
      });
    };

    const results = await interleave(
      (side) => attachFace(side, x),
      { kind: 'InsertQueryNode', table: 'face_identity_face' },
      mergeSpaceIntoPerson,
    );

    expect(results).toEqual([expect.objectContaining(ok), expect.objectContaining(ok)]);
    const { faceIdentity } = build(db);
    await faceIdentity.backfillPersonalIdentities({ limit: 1000 });
    await faceIdentity.backfillSpacePersonIdentities({ limit: 1000 });
    const now = await identityOf(x);
    expect(now.g2).toBe(now.space);
    await expect(linkSource(x.g2)).resolves.toBe('manual');
    await expect(
      db.selectFrom('shared_space_person').select('id').where('spaceId', '=', x.space.id).execute(),
    ).resolves.toEqual([{ id: x.spacePersonId }]);
  });

  it('does not deadlock when a face is attached while a merge by hand plans', async () => {
    const x = await world({ personIdentity: true, spaceIdentity: true });

    const results = await interleave(
      // the Space person is merged away; the plan has locked it and not yet its identity
      ({ merge }) =>
        merge.mergeScopedProfiles(x.auth, {
          target: { type: 'person', id: x.personId },
          sources: [{ type: 'space-person', id: x.spacePersonId, spaceId: x.space.id }],
        } as never),
      { kind: 'SelectQueryNode', table: 'shared_space_person', lock: 'ForUpdate' },
      (side) => attachFace(side, x),
    );

    expect(results).toEqual([expect.objectContaining(ok), expect.objectContaining(ok)]);
    const now = await identityOf(x);
    expect(now).toMatchObject({ person: now.space, g2: now.space });
  });

  it('does not deadlock when a face is attached while the Space person gets an identity that is then merged', async () => {
    const x = await world({ personIdentity: true, spaceIdentity: false });

    const results = await interleave(
      async ({ faceIdentity }) => {
        const target = await faceIdentity.ensurePersonIdentity(x.personId);
        // stops with the new link not committed; the attach then finds the link taken
        const source = await faceIdentity.ensureSpacePersonIdentity(x.spacePersonId);
        return faceIdentity.mergeIdentities({
          targetIdentityId: target.id,
          sourceIdentityIds: [source.id],
          source: 'shared-space-evidence',
        });
      },
      { kind: 'UpdateQueryNode', table: 'shared_space_person' },
      (side) => attachFace(side, x),
    );

    expect(results).toEqual([expect.objectContaining(ok), expect.objectContaining(ok)]);
    const now = await identityOf(x);
    expect(now).toMatchObject({ person: now.space, g2: now.space });
  });

  it('does not deadlock when a face moves between two people while they are merged by hand', async () => {
    const { ctx, faceIdentity } = build(db);
    const { user } = await ctx.newUser();
    const person = async () => {
      const { person } = await ctx.newPerson({ ownerId: user.id });
      const { asset } = await ctx.newAsset({ ownerId: user.id });
      const { result } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId } as never);
      await faceIdentity.ensurePersonIdentity(person.personGroupId);
      return { id: person.personGroupId, face: result as string };
    };
    const [source, target] = [await person(), await person()];

    const results = await interleave(
      // stops with the identities and the people locked, before the faces of the source move
      ({ merge }) => merge.mergePersonalPeople(factory.auth({ user: user as never }), target.id, [source.id]),
      { kind: 'SelectQueryNode', table: 'person', lock: 'ForUpdate' },
      ({ sut }) =>
        (sut as any).faceAssignmentService.assignFaces({
          personGroupId: target.id,
          faceIds: [source.face],
          strength: 'manual',
        }),
    );

    expect(results).toEqual([expect.objectContaining(ok), expect.objectContaining(ok)]);
    const face = await db
      .selectFrom('asset_face')
      .innerJoin('face_identity_face', 'face_identity_face.assetFaceId', 'asset_face.id')
      .innerJoin('person_identity', 'person_identity.identityId', 'face_identity_face.identityId')
      .select(['asset_face.personGroupId', 'person_identity.personGroupId as linkedTo', 'face_identity_face.source'])
      .where('asset_face.id', '=', source.face)
      .executeTakeFirst();
    expect(face).toEqual({ personGroupId: target.id, linkedTo: target.id, source: 'manual' });
  });

  describe('two merges', () => {
    it('keeps the identity of A when A into B and B into C overlap', async () => {
      const [a, b, c] = [await lonePerson(), await lonePerson(), await lonePerson()];

      const results = await interleave(
        mergeInto(b, a),
        { kind: 'UpdateQueryNode', table: 'face_identity_face' },
        mergeInto(c, b),
      );

      expect(results).toEqual([expect.objectContaining(ok), expect.objectContaining(ok)]);
      // B into C waited for A into B, so it took A along
      await expect(currentIdentity(a)).resolves.toEqual({ person: c.identityId, face: c.identityId });
      await expect(currentIdentity(b)).resolves.toEqual({ person: c.identityId, face: c.identityId });
    });

    it('does not deadlock when A into B and B into A overlap', async () => {
      const [a, b] = [await lonePerson(), await lonePerson()];

      const [first, second] = await interleave(
        mergeInto(b, a),
        { kind: 'UpdateQueryNode', table: 'face_identity_face' },
        mergeInto(a, b),
      );

      expect(first).toEqual(expect.objectContaining(ok));
      // the second one waited, and its target is gone: the two are already one
      expect(second).toEqual({ status: 'rejected', reason: new Error('Target face identity not found') });
      await expect(currentIdentity(a)).resolves.toEqual({ person: b.identityId, face: b.identityId });
      await expect(currentIdentity(b)).resolves.toEqual({ person: b.identityId, face: b.identityId });
    });
  });

  it('does not delete an unused identity while a face is being linked to it', async () => {
    const x = await world({ personIdentity: false, spaceIdentity: false });
    const { faceIdentity } = build(db);
    const identity = await db
      .insertInto('face_identity')
      .values({ type: 'person' })
      .returningAll()
      .executeTakeFirstOrThrow();

    let cleanup: Promise<void> | undefined;
    await db.transaction().execute(async (trx) => {
      await faceIdentity.replaceFaceIdentity({ assetFaceId: x.f2, identityId: identity.id, source: 'manual' }, trx);
      cleanup = faceIdentity.deleteUnreferencedIdentities();
      await finishedOrWaiting(cleanup);
    });
    await cleanup;

    await expect(linkSource(x.f2)).resolves.toBe('manual');
  });

  it('does not adopt an identity that a merge is deleting', async () => {
    const x = await world({ personIdentity: true, spaceIdentity: false });
    const { faceIdentity } = build(db);
    const stale = await faceIdentity.ensurePersonIdentity(x.personId);
    const other = await db
      .insertInto('face_identity')
      .values({ type: 'person' })
      .returningAll()
      .executeTakeFirstOrThrow();

    const [merge, ensure] = await interleave(
      (side) =>
        side.faceIdentity.mergeIdentities({
          targetIdentityId: other.id,
          sourceIdentityIds: [stale.id],
          source: 'manual',
        }),
      { kind: 'UpdateQueryNode', table: 'face_identity_face' },
      (side) => side.faceIdentity.ensureSpacePersonIdentity(x.spacePersonId, undefined, { adoptIdentityId: stale.id }),
    );

    expect(merge).toEqual(expect.objectContaining(ok));
    const { space } = await identityOf(x);
    expect(space).not.toBe(stale.id);
    expect(ensure).toEqual({ status: 'fulfilled', value: expect.objectContaining({ id: space }) });
  });
});
