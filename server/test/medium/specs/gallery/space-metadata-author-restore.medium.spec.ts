/**
Names and birthdays typed before 5.12 recorded their author (#1472, spec
specs/2026-11-22-cross-account-identity-joins-design.md, section 4).

Each case starts from rows as 5.11 left them (no author), runs the real 1801650000000 migration, then the backfill.
*/
import { Kysely } from 'kysely';
import { JobName, SharedSpaceRole, SourceType, SystemMetadataKey } from 'src/enum.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { down, up } from 'src/schema/migrations-gallery/1801650000000-RestoreSpacePersonMetadataAuthors.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { asDateString } from 'src/utils/date.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

afterAll(async () => {
  await database.destroy();
});

type Edit = { name?: string; birthDate?: string };
type State = { name: string; birthDate: string | null };

const BOTH = { name: 'Emma', birthDate: '2015-03-04' };
const EMPTY: State = { name: '', birthDate: null };

/**
One person in spaces a, b and c. `owner` owns all three and added the photo to each. `typist` edits space a, and
belongs to b only when `typistInTarget` is set; never to c.
*/
const buildWorld = async (input: { typistInTarget: boolean }) => {
  const { sut, ctx } = newMediumService(SharedSpaceService, {
    database,
    real: [
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      PersonRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
    ],
    mock: [JobRepository, LoggingRepository],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();

  const { user: owner } = await ctx.newUser();
  const { user: typist } = await ctx.newUser();
  const { person } = await ctx.newPerson({ ownerId: owner.id, name: '' });
  const identity = await ctx.get(FaceIdentityRepository).ensurePersonIdentity(person.personGroupId);
  const { asset } = await ctx.newAsset({ ownerId: owner.id });
  const { assetFace } = await ctx.newAssetFace({
    assetId: asset.id,
    personGroupId: person.personGroupId,
    sourceType: SourceType.MachineLearning,
  });

  const addSpace = async (withTypist: boolean) => {
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
    if (withTypist) {
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: typist.id, role: SharedSpaceRole.Editor });
    }
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
    const { id: personId } = await database
      .insertInto('shared_space_person')
      .values({ spaceId: space.id, identityId: identity.id, representativeFaceId: assetFace.id, type: 'person' })
      .returning('id')
      .executeTakeFirstOrThrow();
    await database.insertInto('shared_space_person_face').values({ personId, assetFaceId: assetFace.id }).execute();
    return { spaceId: space.id, personId };
  };
  type Space = Awaited<ReturnType<typeof addSpace>>;
  const a = await addSpace(true);
  const b = await addSpace(input.typistInTarget);
  const c = await addSpace(false);

  /** An edit as 5.11 stored it: the value and its time, a log entry, no author. */
  const typedOn511 = async (space: Space, user: { id: string; name: string; email: string }, edit: Edit) => {
    await sut.updateSpacePerson(factory.auth({ user }), space.spaceId, space.personId, edit);
    await database
      .updateTable('shared_space_person')
      .set({ nameSetById: null, birthDateSetById: null })
      .where('id', '=', space.personId)
      .execute();
  };
  /** A copy as 5.11 left it, whichever space it came from. */
  const copied = async (space: Space, from: Space, value: State = BOTH) => {
    await database
      .updateTable('shared_space_person')
      .set({
        name: value.name,
        nameSource: 'inherited',
        nameSourceProfileType: 'space-person',
        nameSourceProfileId: from.personId,
        nameSourceUpdatedAt: new Date(),
        birthDate: value.birthDate,
        birthDateSource: 'inherited',
        birthDateSourceProfileType: 'space-person',
        birthDateSourceProfileId: from.personId,
        birthDateSourceUpdatedAt: new Date(),
      })
      .where('id', '=', space.personId)
      .execute();
  };
  const read = async (space: Space): Promise<State> => {
    const row = await database
      .selectFrom('shared_space_person')
      .select(['name', 'birthDate'])
      .where('id', '=', space.personId)
      .executeTakeFirstOrThrow();
    return { name: row.name, birthDate: asDateString(row.birthDate) };
  };
  const authors = (space: Space) =>
    database
      .selectFrom('shared_space_person')
      .select(['nameSetById', 'birthDateSetById'])
      .where('id', '=', space.personId)
      .executeTakeFirstOrThrow();
  const linkOwnPerson = async (user: { id: string }, value: State) => {
    const { person: own } = await ctx.newPerson({
      ownerId: user.id,
      name: value.name,
      birthDate: value.birthDate ? new Date(value.birthDate) : null,
    });
    await database
      .insertInto('person_identity')
      .values({ personGroupId: own.personGroupId, ownerId: user.id, identityId: identity.id })
      .execute();
  };
  const clearLog = (space: Space) =>
    database.deleteFrom('shared_space_activity').where('spaceId', '=', space.spaceId).execute();
  const deleteSpace = (space: Space) => database.deleteFrom('shared_space').where('id', '=', space.spaceId).execute();
  const backfill = () => sut.backfillSpacePersonMetadata({ identityId: identity.id, limit: 1000 });
  const upgrade = async () => {
    await up(database);
    await backfill();
  };

  return {
    sut,
    ctx,
    owner,
    typist,
    person,
    a,
    b,
    c,
    typedOn511,
    copied,
    read,
    authors,
    linkOwnPerson,
    clearLog,
    deleteSpace,
    backfill,
    upgrade,
  };
};

describe('restoring who typed a space name or birthday (#1472)', () => {
  it('records the member whose edit was logged right after the value was set', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.typedOn511(w.a, w.typist, BOTH);

    await up(database);

    await expect(w.authors(w.a)).resolves.toEqual({ nameSetById: w.typist.id, birthDateSetById: w.typist.id });
  });

  it('keeps copies in a space the author is in and removes them from one the author is not in', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.typedOn511(w.a, w.typist, BOTH);
    await w.copied(w.b, w.a);
    await w.copied(w.c, w.a);

    await w.upgrade();

    await expect(w.read(w.a)).resolves.toEqual(BOTH);
    await expect(w.read(w.b)).resolves.toEqual(BOTH);
    await expect(w.read(w.c)).resolves.toEqual(EMPTY);
  });

  it('brings back copies 5.12 already cleared, only where the author is a member', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.typedOn511(w.a, w.typist, BOTH);

    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual(BOTH);
    await expect(w.read(w.c)).resolves.toEqual(EMPTY);
  });

  it('records no author when two members edited the person at the same moment', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.typedOn511(w.a, w.typist, { birthDate: BOTH.birthDate });
    await w.sut.updateSpacePerson(factory.auth({ user: w.owner }), w.a.spaceId, w.a.personId, { isHidden: false });

    await up(database);

    await expect(w.authors(w.a)).resolves.toMatchObject({ birthDateSetById: null });
  });

  it('does not credit an edit logged long after the value was set', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.typedOn511(w.a, w.typist, { birthDate: BOTH.birthDate });
    await database
      .updateTable('shared_space_person')
      .set({ birthDateSourceUpdatedAt: new Date(Date.now() - 3_600_000) })
      .where('id', '=', w.a.personId)
      .execute();

    await up(database);

    await expect(w.authors(w.a)).resolves.toMatchObject({ birthDateSetById: null });
  });

  it.each([
    { offset: -4000, credited: true },
    { offset: -20_000, credited: false },
    { offset: 50_000, credited: true },
    { offset: 90_000, credited: false },
  ])('credits an edit logged $offset ms from the value: $credited', async ({ offset, credited }) => {
    const w = await buildWorld({ typistInTarget: true });
    await w.typedOn511(w.a, w.typist, { birthDate: BOTH.birthDate });
    await database
      .updateTable('shared_space_activity')
      .set({ createdAt: new Date(Date.now() + offset) })
      .where('spaceId', '=', w.a.spaceId)
      .execute();

    await up(database);

    await expect(w.authors(w.a)).resolves.toMatchObject({ birthDateSetById: credited ? w.typist.id : null });
  });

  it('records no author when one of the two editors has since deleted their account', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.typedOn511(w.a, w.typist, { birthDate: BOTH.birthDate });
    await database
      .insertInto('shared_space_activity')
      .values({ spaceId: w.a.spaceId, userId: null, type: 'person_update', data: { personId: w.a.personId } })
      .execute();

    await up(database);

    await expect(w.authors(w.a)).resolves.toMatchObject({ birthDateSetById: null });
  });

  it('does not replace an author that is already recorded', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.typedOn511(w.a, w.typist, BOTH);
    await database
      .updateTable('shared_space_person')
      .set({ nameSetById: w.owner.id, birthDateSetById: w.owner.id })
      .where('id', '=', w.a.personId)
      .execute();

    await up(database);

    await expect(w.authors(w.a)).resolves.toEqual({ nameSetById: w.owner.id, birthDateSetById: w.owner.id });
  });
});

/** Space b shows a copy of a value typed in a, and no log entry names the typist. */
const settled = async (input: { typistInTarget: boolean }) => {
  const w = await buildWorld(input);
  await w.typedOn511(w.a, w.typist, BOTH);
  await w.clearLog(w.a);
  await w.copied(w.b, w.a);
  return w;
};

describe('a value whose author cannot be found (#1472)', () => {
  it('stays where it was already copied and spreads nowhere else', async () => {
    const w = await settled({ typistInTarget: true });

    await w.upgrade();
    await w.backfill();

    await expect(w.read(w.b)).resolves.toEqual(BOTH);
    await expect(w.read(w.c)).resolves.toEqual(EMPTY);
  });

  it('stays when the copy came through another copy', async () => {
    const w = await settled({ typistInTarget: true });
    await w.copied(w.c, w.b);

    await w.upgrade();

    await expect(w.read(w.c)).resolves.toEqual(BOTH);
  });

  it('stays when the original was typed with spaces around the name', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.typedOn511(w.a, w.typist, { name: 'Emma ', birthDate: BOTH.birthDate });
    await w.clearLog(w.a);
    await w.copied(w.b, w.a);

    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual(BOTH);
  });

  it('survives a pass that knows no photo adder, as face matching and dedup run', async () => {
    const w = await settled({ typistInTarget: true });
    await w.upgrade();
    await database
      .updateTable('shared_space_asset')
      .set({ addedById: null })
      .where('spaceId', '=', w.b.spaceId)
      .execute();

    await w.backfill();

    await expect(w.read(w.b)).resolves.toEqual(BOTH);
  });

  it("is not kept when it matches an account's own person who is not in the space", async () => {
    const w = await settled({ typistInTarget: false });
    await w.linkOwnPerson(w.typist, { name: 'Emma ', birthDate: BOTH.birthDate });

    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual(EMPTY);
  });

  it('is not kept when the original has a different one', async () => {
    const w = await settled({ typistInTarget: true });
    await w.copied(w.b, w.a, { name: 'Emily', birthDate: '2016-05-06' });

    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual(EMPTY);
  });

  it('stays when a member typed the same value elsewhere but does not share names in the space', async () => {
    const w = await settled({ typistInTarget: true });
    await database
      .updateTable('shared_space_person')
      .set({
        ...BOTH,
        nameSource: 'manual',
        nameSetById: w.typist.id,
        birthDateSource: 'manual',
        birthDateSetById: w.typist.id,
      })
      .where('id', '=', w.c.personId)
      .execute();
    await database
      .updateTable('shared_space_member')
      .set({ sharePersonMetadata: false })
      .where('spaceId', '=', w.b.spaceId)
      .where('userId', '=', w.typist.id)
      .execute();
    await w.clearLog(w.a);

    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual(BOTH);
  });

  it("does not keep a copy of an account's own person that has the same value", async () => {
    const w = await settled({ typistInTarget: true });
    await database
      .updateTable('shared_space_person')
      .set({ nameSourceProfileType: 'user-person', birthDateSourceProfileType: 'user-person' })
      .where('id', '=', w.b.personId)
      .execute();

    await up(database);

    await expect(
      database
        .selectFrom('shared_space_person')
        .select(['nameSource', 'birthDateSource'])
        .where('id', '=', w.b.personId)
        .executeTakeFirstOrThrow(),
    ).resolves.toEqual({ nameSource: 'inherited', birthDateSource: 'inherited' });
  });

  it('still follows a member who typed the same value elsewhere and is in the space', async () => {
    const w = await settled({ typistInTarget: true });
    await database
      .updateTable('shared_space_person')
      .set({
        ...BOTH,
        nameSource: 'manual',
        nameSetById: w.typist.id,
        birthDateSource: 'manual',
        birthDateSetById: w.typist.id,
      })
      .where('id', '=', w.c.personId)
      .execute();
    await w.upgrade();
    await expect(w.read(w.b)).resolves.toEqual(BOTH);

    await database
      .deleteFrom('shared_space_member')
      .where('spaceId', '=', w.b.spaceId)
      .where('userId', '=', w.typist.id)
      .execute();
    await w.backfill();

    await expect(w.read(w.b)).resolves.toEqual(EMPTY);
  });

  it('is not credited to a later editor when the migration is undone and run again', async () => {
    const w = await settled({ typistInTarget: true });
    await up(database);
    await w.sut.updateSpacePerson(factory.auth({ user: w.owner }), w.b.spaceId, w.b.personId, { isHidden: false });

    await down(database);
    await up(database);

    await expect(w.authors(w.b)).resolves.toEqual({ nameSetById: null, birthDateSetById: null });
    await expect(w.read(w.b)).resolves.toEqual(BOTH);
  });
});

/**
Who sees a value after the upgrade. With a known author, membership and name sharing decide, whether or not a copy
existed. Without one, only a copy that was already there stays.
*/
describe('every combination after the upgrade (#1472)', () => {
  const flags = [true, false];
  const cases = flags.flatMap((known) =>
    flags.flatMap((inTarget) =>
      flags.flatMap((shares) => flags.map((copyExists) => ({ known, inTarget, shares, copyExists }))),
    ),
  );

  it.each(cases)(
    'author known $known, in target $inTarget, shares $shares, copy exists $copyExists',
    async ({ known, inTarget, shares, copyExists }) => {
      const w = await buildWorld({ typistInTarget: inTarget });
      await w.typedOn511(w.a, w.typist, BOTH);
      if (!known) {
        await w.clearLog(w.a);
      }
      if (copyExists) {
        await w.copied(w.b, w.a);
      }
      await database
        .updateTable('shared_space_member')
        .set({ sharePersonMetadata: shares })
        .where('spaceId', '=', w.b.spaceId)
        .where('userId', '=', w.typist.id)
        .execute();

      await w.upgrade();
      await w.backfill();

      const shown = known ? inTarget && shares : copyExists;
      await expect(w.read(w.b)).resolves.toEqual(shown ? BOTH : EMPTY);
      await expect(w.read(w.a)).resolves.toEqual(BOTH);
      await expect(w.read(w.c)).resolves.toEqual(EMPTY);
    },
  );
});

describe('copies whose original was deleted before the upgrade (#1472)', () => {
  it('stay in the spaces that show them', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.copied(w.b, w.a);
    await w.copied(w.c, w.b);
    await w.deleteSpace(w.a);

    await w.upgrade();
    await w.backfill();

    await expect(w.read(w.b)).resolves.toEqual(BOTH);
    await expect(w.read(w.c)).resolves.toEqual(BOTH);
  });

  it('are not vouched for by a settled copy when the migration runs twice', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.linkOwnPerson(w.typist, EMPTY);
    await w.copied(w.b, w.a);
    await w.copied(w.c, w.b);
    await w.deleteSpace(w.a);

    await up(database);
    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual(BOTH);
    await expect(w.read(w.c)).resolves.toEqual(EMPTY);
  });

  it('are left alone when the space person has no identity', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.copied(w.b, w.a);
    await database
      .updateTable('shared_space_person')
      .set({ identityId: null })
      .where('id', '=', w.b.personId)
      .execute();

    await up(database);

    await expect(
      database
        .selectFrom('shared_space_person')
        .select(['nameSource', 'birthDateSource'])
        .where('id', '=', w.b.personId)
        .executeTakeFirstOrThrow(),
    ).resolves.toEqual({ nameSource: 'inherited', birthDateSource: 'inherited' });
  });

  it('do not keep a value someone emptied in its own space', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.typedOn511(w.a, w.typist, BOTH);
    const auth = factory.auth({ user: w.typist });
    await w.sut.updateSpacePerson(auth, w.a.spaceId, w.a.personId, { name: '', birthDate: null });
    await w.copied(w.b, w.a);
    await w.copied(w.c, w.b);

    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual(EMPTY);
    await expect(w.read(w.c)).resolves.toEqual(EMPTY);
  });

  // 5.11 gave a copy a new time whenever it switched source, so an outdated copy can look newer than the correction.
  it('do not keep an outdated value, even one copied again after the original was corrected', async () => {
    const w = await buildWorld({ typistInTarget: true });
    const corrected = { name: 'Emily', birthDate: '2016-05-06' };
    await w.typedOn511(w.a, w.typist, corrected);
    await w.copied(w.b, w.a);
    await w.copied(w.c, w.b);

    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual(corrected);
    await expect(w.read(w.c)).resolves.toEqual(EMPTY);
  });

  it.each([
    { state: 'still holds the value', own: BOTH },
    { state: 'holds another value now', own: { name: 'Emily', birthDate: '2016-05-06' } },
    { state: 'is empty now', own: EMPTY },
  ])('do not keep a value when a person of an account outside the space $state', async ({ own }) => {
    const w = await buildWorld({ typistInTarget: false });
    await w.linkOwnPerson(w.typist, own);
    await w.copied(w.b, w.a);
    await w.copied(w.c, w.b);
    await w.deleteSpace(w.a);

    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual(EMPTY);
    await expect(w.read(w.c)).resolves.toEqual(EMPTY);
  });

  it('do not keep a value when the member whose person it may be does not share names there', async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.linkOwnPerson(w.typist, EMPTY);
    await w.copied(w.b, w.a);
    await w.deleteSpace(w.a);
    await database
      .updateTable('shared_space_member')
      .set({ sharePersonMetadata: false })
      .where('spaceId', '=', w.b.spaceId)
      .where('userId', '=', w.typist.id)
      .execute();

    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual(EMPTY);
  });

  it("take the value of a member's own person", async () => {
    const w = await buildWorld({ typistInTarget: true });
    const own = { name: 'Emily', birthDate: '2016-05-06' };
    await w.linkOwnPerson(w.typist, own);
    await w.copied(w.b, w.a);
    await w.deleteSpace(w.a);

    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual(own);
  });

  it("do not keep a value another space took from an account's own person", async () => {
    const w = await buildWorld({ typistInTarget: true });
    await w.copied(w.b, w.a);
    await database
      .updateTable('shared_space_person')
      .set({ nameSourceProfileType: 'user-person', birthDateSourceProfileType: 'user-person' })
      .where('id', '=', w.b.personId)
      .execute();
    await w.copied(w.c, w.b);

    await w.upgrade();

    await expect(w.read(w.c)).resolves.toEqual(EMPTY);
  });

  it.each(['Private alias', 'A newer alias'])('do not keep a name while the alias "%s" exists', async (alias) => {
    const w = await buildWorld({ typistInTarget: true });
    await database
      .insertInto('shared_space_person_alias')
      .values({ personId: w.a.personId, userId: w.owner.id, alias })
      .execute();
    await w.copied(w.b, w.a, { name: 'Private alias', birthDate: BOTH.birthDate });

    await w.upgrade();

    await expect(w.read(w.b)).resolves.toEqual({ name: '', birthDate: BOTH.birthDate });
  });
});

describe('the one-time backfill after the upgrade (#1472)', () => {
  it('is recorded only when a full run has finished', async () => {
    const w = await buildWorld({ typistInTarget: true });
    const metadata = w.ctx.get(SystemMetadataRepository);
    await metadata.delete(SystemMetadataKey.SpacePersonMetadataRestoreState);

    await w.sut.handleSharedSpacePersonMetadataBackfill({ limit: 1000 });
    await expect(metadata.get(SystemMetadataKey.SpacePersonMetadataRestoreState)).resolves.toBeNull();

    await w.sut.handleSharedSpacePersonMetadataBackfill({ restore: true, limit: 1 });
    await expect(metadata.get(SystemMetadataKey.SpacePersonMetadataRestoreState)).resolves.toBeNull();
    expect(w.ctx.getMock(JobRepository).queue).toHaveBeenCalledWith(
      expect.objectContaining({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: expect.objectContaining({ restore: true, cursor: expect.any(String) }),
      }),
    );

    await w.sut.handleSharedSpacePersonMetadataBackfill({ restore: true, limit: 1000 });
    await expect(metadata.get(SystemMetadataKey.SpacePersonMetadataRestoreState)).resolves.toEqual({
      finishedAt: expect.any(String),
    });
  });

  it('runs again after the migration is undone', async () => {
    const w = await buildWorld({ typistInTarget: true });
    const metadata = w.ctx.get(SystemMetadataRepository);
    await metadata.set(SystemMetadataKey.SpacePersonMetadataRestoreState, { finishedAt: new Date().toISOString() });

    await down(database);

    await expect(metadata.get(SystemMetadataKey.SpacePersonMetadataRestoreState)).resolves.toBeNull();
  });
});
