/**
The circumstances a space name or birthday can be in when migration 1801650000000 runs (#1472, spec
specs/2026-11-22-cross-account-identity-joins-design.md, section 4). `expected` below restates the written rules; it
must not import or copy the migration's conditions.

The world: a value was typed by `typist` in space a and may have been copied to space b. `owner` owns both.
*/
import { Kysely } from 'kysely';
import { randomUUID } from 'node:crypto';
import { SharedSpaceRole, SourceType } from 'src/enum.js';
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
import { getKyselyDB } from 'test/utils.js';

type Value = { name: string; birthDate: string | null };

const COPIED: Value = { name: 'Emma', birthDate: '2015-03-04' };
const OTHER: Value = { name: 'Emily', birthDate: '2016-05-06' };
const PRIVATE: Value = { name: 'Private', birthDate: '1999-01-02' };
const EMPTY: Value = { name: '', birthDate: null };

/** What is left of the value typed in space a. "traced" means the log names who typed it. */
const originals = ['traced', 'untraced', 'traced other', 'untraced other', 'emptied', 'deleted'] as const;
/** The typist in space b. */
const typists = ['shares', 'does not share', 'not a member'] as const;
/** The typist's own private person, linked to the same human. */
const ownPeople = ['none', 'empty', 'same value', 'other value'] as const;

type Case = {
  original: (typeof originals)[number];
  typist: (typeof typists)[number];
  own: (typeof ownPeople)[number];
  /** Who added the photo to space b: a member of space a, or someone who is not. */
  adder: 'in a' | 'not in a';
  alias: boolean;
  copy: boolean;
  /** Whether 5.12 ran, and cleared what it cleared, before this migration. */
  route: 'from 5.11' | 'through 5.12';
};

const plain = { adder: 'in a', alias: false, copy: true, route: 'from 5.11' } as const;
const grid = (only: Partial<{ [K in 'original' | 'typist' | 'own']: readonly Case[K][] }>, rest: Partial<Case>) =>
  (only.original ?? originals).flatMap((original) =>
    (only.typist ?? typists).flatMap((typist) =>
      (only.own ?? ownPeople).map((own): Case => ({ ...plain, ...rest, original, typist, own })),
    ),
  );

/**
Every original x typist x own person for a copy 5.11 left behind, where the rules interact. The other circumstances run
only where they can change the answer; all 1152 combinations passed once (2026-12-21) and took 20 seconds.
*/
const lenders = { typist: ['shares', 'not a member'], own: ['none', 'other value'] } as const;
const cases: Case[] = [
  ...grid({}, {}),
  ...grid(lenders, { copy: false }),
  ...grid(lenders, { route: 'through 5.12' }),
  ...grid({ typist: ['shares'], own: ['none', 'other value'] }, { adder: 'not in a' }),
  ...grid({ original: ['untraced', 'deleted'], own: ['none', 'empty'] }, { alias: true }),
];

const ownValues: Record<Case['own'], Value | null> = {
  none: null,
  empty: EMPTY,
  'same value': COPIED,
  'other value': PRIVATE,
};

/** What space b shows after the upgrade and its backfill, by the written rules. */
const expected = (c: Case, field: 'name' | 'birthDate') => {
  // 1. A copy that 5.11 left behind and nobody can be asked about stays where it is...
  const survivedUntilNow = c.copy && c.route === 'from 5.11';
  const typedByUnknown = c.original === 'untraced';
  // ...or has no original, and nothing else could explain it.
  const outsiderMayExplainIt = c.own !== 'none' && c.typist !== 'shares';
  const unexplained = c.original === 'deleted' && !outsiderMayExplainIt && !(field === 'name' && c.alias);
  // 2. A value that matches a private person is never kept on its own account.
  const matchesPrivatePerson = c.own === 'same value';
  const memberLends = c.typist === 'shares' && (c.own === 'same value' || c.own === 'other value');
  if (survivedUntilNow && !matchesPrivatePerson && (typedByUnknown || (unexplained && !memberLends))) {
    return COPIED[field];
  }

  // 3. Otherwise a value needs someone to lend it: whoever typed it, if they share names here and the photo's adder is
  // in the space it was typed in...
  if (c.typist === 'shares' && c.adder === 'in a') {
    if (c.original === 'traced') {
      return COPIED[field];
    }
    if (c.original === 'traced other') {
      return OTHER[field];
    }
  }
  // ...or a member's own person.
  return memberLends ? ownValues[c.own]![field] : EMPTY[field];
};

let database: Kysely<DB>;
let sut: SharedSpaceService;
let insertOwnPerson: (value: Value) => Promise<string>;
let users: { owner: string; typist: string; adder: string; other: string };
let assetId: string;

const insertSpace = async (members: { userId: string; role: SharedSpaceRole; shares?: boolean }[], adder: string) => {
  const { id } = await database
    .insertInto('shared_space')
    .values({ name: 'matrix', createdById: users.owner })
    .returning('id')
    .executeTakeFirstOrThrow();
  await database
    .insertInto('shared_space_member')
    .values(
      members.map(({ userId, role, shares = true }) => ({ spaceId: id, userId, role, sharePersonMetadata: shares })),
    )
    .execute();
  await database.insertInto('shared_space_asset').values({ spaceId: id, assetId, addedById: adder }).execute();
  return id;
};

const insertIdentity = async () => {
  const { id } = await database
    .insertInto('face_identity')
    .values({ type: 'person' })
    .returning('id')
    .executeTakeFirstOrThrow();
  return id;
};

const insertSpacePerson = async (
  spaceId: string,
  identityId: string,
  origin: 'manual' | 'inherited' | 'none',
  value: Value,
) => {
  const id = randomUUID();
  const profile = origin === 'none' ? null : origin === 'manual' ? id : randomUUID();
  const setAt = origin === 'none' ? null : new Date();
  const type = origin === 'none' ? null : 'space-person';
  await database
    .insertInto('shared_space_person')
    .values({
      id,
      spaceId,
      identityId,
      type: 'person',
      ...value,
      nameSource: origin,
      nameSourceProfileType: type,
      nameSourceProfileId: profile,
      nameSourceUpdatedAt: setAt,
      birthDateSource: origin,
      birthDateSourceProfileType: type,
      birthDateSourceProfileId: profile,
      birthDateSourceUpdatedAt: setAt,
    })
    .execute();
  const { id: assetFaceId } = await database
    .insertInto('asset_face')
    .values({ assetId, sourceType: SourceType.MachineLearning })
    .returning('id')
    .executeTakeFirstOrThrow();
  await database.insertInto('shared_space_person_face').values({ personId: id, assetFaceId }).execute();
  return id;
};

const logEdit = (spaceId: string, personId: string, userId: string | null, offset = 20, type = 'person_update') =>
  database
    .insertInto('shared_space_activity')
    .values({ spaceId, userId, type, data: { personId }, createdAt: new Date(Date.now() + offset) })
    .execute();

const readPerson = async (id: string): Promise<Value> => {
  const row = await database
    .selectFrom('shared_space_person')
    .select(['name', 'birthDate'])
    .where('id', '=', id)
    .executeTakeFirstOrThrow();
  return { name: row.name, birthDate: asDateString(row.birthDate) };
};

const backfillAll = async () => {
  let cursor: string | undefined;
  do {
    ({ nextCursor: cursor } = await sut.backfillSpacePersonMetadata({ cursor, limit: 500 }));
  } while (cursor);
};

beforeAll(async () => {
  database = await getKyselyDB();
  const { sut: service, ctx } = newMediumService(SharedSpaceService, {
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
  sut = service;
  const newUser = async () => {
    const { user } = await ctx.newUser();
    return user.id;
  };
  users = { owner: await newUser(), typist: await newUser(), adder: await newUser(), other: await newUser() };
  const { asset } = await ctx.newAsset({ ownerId: users.owner });
  assetId = asset.id;
  insertOwnPerson = async ({ name, birthDate }) => {
    const { person } = await ctx.newPerson({
      ownerId: users.typist,
      name,
      birthDate: birthDate ? new Date(birthDate) : null,
    });
    return person.personGroupId;
  };
});

afterAll(async () => {
  await database.destroy();
});

describe('the states a copied value can be in at the upgrade (#1472)', () => {
  type World = Case & { identityId: string; a: string | null; b: string; c: string };

  const seed = async (c: Case): Promise<World> => {
    const identityId = await insertIdentity();
    const owner = { userId: users.owner, role: SharedSpaceRole.Owner };
    const typist = { userId: users.typist, role: SharedSpaceRole.Editor };

    const spaceA = await insertSpace([owner, typist], users.owner);
    const typed = c.original === 'emptied' ? EMPTY : c.original.endsWith('other') ? OTHER : COPIED;
    const a = await insertSpacePerson(spaceA, identityId, 'manual', typed);
    if (!c.original.startsWith('untraced')) {
      await logEdit(spaceA, a, users.typist);
    }

    const members = [owner, { userId: users.adder, role: SharedSpaceRole.Editor }];
    const spaceB = await insertSpace(
      c.typist === 'not a member' ? members : [...members, { ...typist, shares: c.typist === 'shares' }],
      c.adder === 'in a' ? users.owner : users.adder,
    );
    const b = await insertSpacePerson(spaceB, identityId, c.copy ? 'inherited' : 'none', c.copy ? COPIED : EMPTY);
    // Neither the typist nor a copy is here, so nothing may ever arrive.
    const spaceC = await insertSpace([owner], users.owner);
    const other = await insertSpacePerson(spaceC, identityId, 'none', EMPTY);

    const own = ownValues[c.own];
    if (own) {
      const personGroupId = await insertOwnPerson(own);
      await database
        .insertInto('person_identity')
        .values({ ownerId: users.typist, personGroupId, identityId })
        .execute();
    }
    if (c.alias) {
      await database
        .insertInto('shared_space_person_alias')
        .values({ personId: b, userId: users.owner, alias: 'Nickname' })
        .execute();
    }
    if (c.original === 'deleted') {
      await database.deleteFrom('shared_space').where('id', '=', spaceA).execute();
    }
    return { ...c, identityId, a: c.original === 'deleted' ? null : a, b, c: other };
  };

  let worlds: World[];
  const describeCase = ({ original, typist, own, adder, alias, copy, route }: World) =>
    `original ${original}, typist ${typist}, own person ${own}, adder ${adder}, alias ${alias}, copy ${copy}, ${route}`;

  const mismatches = async () => {
    const wrong: unknown[] = [];
    for (const world of worlds) {
      const actual = await readPerson(world.b);
      const wanted = { name: expected(world, 'name'), birthDate: expected(world, 'birthDate') };
      if (actual.name !== wanted.name || actual.birthDate !== wanted.birthDate) {
        wrong.push({ case: describeCase(world), wanted, actual });
      }
    }
    return wrong;
  };

  beforeAll(async () => {
    worlds = [];
    for (let i = 0; i < cases.length; i += 8) {
      worlds.push(...(await Promise.all(cases.slice(i, i + 8).map((c) => seed(c)))));
    }
    const cleared = worlds.filter(({ route }) => route === 'through 5.12');
    for (const { identityId } of cleared) {
      await sut.backfillSpacePersonMetadata({ identityId, limit: 1000 });
    }
    await up(database);
    await backfillAll();
  });

  it('shows in the other space exactly what the rules say', async () => {
    await expect(mismatches()).resolves.toEqual([]);
  });

  it('never changes what was typed, and never reaches a space without its author', async () => {
    const wrong: string[] = [];
    for (const world of worlds) {
      const typed = world.original === 'emptied' ? EMPTY : world.original.endsWith('other') ? OTHER : COPIED;
      const a = world.a ? await readPerson(world.a) : typed;
      const c = await readPerson(world.c);
      if (a.name !== typed.name || a.birthDate !== typed.birthDate || c.name !== '' || c.birthDate !== null) {
        wrong.push(describeCase(world));
      }
    }
    expect(wrong).toEqual([]);
  });

  it('has the reviewed outcome grid', async () => {
    const symbols = new Map<string | null, string>([
      [COPIED.name, 'E'],
      [OTHER.name, 'o'],
      [PRIVATE.name, 'p'],
      ['', '.'],
      [COPIED.birthDate, 'E'],
      [OTHER.birthDate, 'o'],
      [PRIVATE.birthDate, 'p'],
      [null, '.'],
    ]);
    const outcomes: Record<string, string> = {};
    for (const world of worlds) {
      const { name, birthDate } = await readPerson(world.b);
      outcomes[describeCase(world)] = `${symbols.get(name)}${symbols.get(birthDate)}`;
    }
    // Name then birthday: E the copied value, o the original's other value, p the private one, . nothing.
    expect(Object.keys(outcomes)).toHaveLength(cases.length);
    expect(outcomes).toMatchSnapshot();
  });

  it('gives the same result when it is undone, run again and backfilled again', async () => {
    await down(database);
    await up(database);
    await backfillAll();

    await expect(mismatches()).resolves.toEqual([]);
  });
});

describe('every set of log entries around the moment a value was set (#1472)', () => {
  const entries = {
    'typist at once': { by: 'typist', offset: 20, inWindow: true },
    'other member at once': { by: 'other', offset: 2000, inWindow: true },
    'deleted account at once': { by: null, offset: 3000, inWindow: true },
    'typist again': { by: 'typist', offset: 30_000, inWindow: true },
    'other member before': { by: 'other', offset: -60_000, inWindow: false },
    'other member after': { by: 'other', offset: 180_000, inWindow: false },
  } as const;
  const names = Object.keys(entries) as (keyof typeof entries)[];
  const subsets = Array.from({ length: 2 ** names.length }, (_, bits) => names.filter((_, i) => bits & (1 << i)));

  it('names an author only when exactly one known member edited the person then', async () => {
    const seeded: { subset: string; id: string; author: string | null }[] = [];
    for (const subset of subsets) {
      const spaceId = await insertSpace([{ userId: users.owner, role: SharedSpaceRole.Owner }], users.owner);
      const id = await insertSpacePerson(spaceId, await insertIdentity(), 'manual', COPIED);
      for (const name of subset) {
        const { by, offset } = entries[name];
        await logEdit(spaceId, id, by && users[by], offset);
      }
      // Noise that must never count: another person's edit and another kind of entry, both at the same moment.
      await logEdit(spaceId, randomUUID(), users.other);
      await logEdit(spaceId, id, users.other, 20, 'asset_add');

      const editors = new Set(subset.filter((name) => entries[name].inWindow).map((name) => entries[name].by));
      const [only] = editors;
      seeded.push({ subset: subset.join(' + '), id, author: editors.size === 1 && only ? users[only] : null });
    }

    await up(database);

    const wrong: unknown[] = [];
    for (const { subset, id, author } of seeded) {
      const row = await database
        .selectFrom('shared_space_person')
        .select(['nameSetById', 'birthDateSetById'])
        .where('id', '=', id)
        .executeTakeFirstOrThrow();
      if (row.nameSetById !== author || row.birthDateSetById !== author) {
        wrong.push({ subset, author, row });
      }
    }
    expect(seeded).toHaveLength(64);
    expect(wrong).toEqual([]);
  });
});

const updateMember = (spaceId: string, userId: string) =>
  database.updateTable('shared_space_member').where('spaceId', '=', spaceId).where('userId', '=', userId);

describe('everything that can happen to a value after the upgrade (#1472)', () => {
  type Ids = { spaceA: string; spaceB: string; a: string };
  /** `lent` is what a copy that follows its author shows afterwards. A settled value never changes. */
  const events: Record<string, { lent: Value; run: (ids: Ids) => Promise<unknown> }> = {
    'nothing happens': { lent: COPIED, run: () => Promise.resolve() },
    'the typist leaves the other space': {
      lent: EMPTY,
      run: ({ spaceB }) =>
        database
          .deleteFrom('shared_space_member')
          .where('spaceId', '=', spaceB)
          .where('userId', '=', users.typist)
          .execute(),
    },
    'the typist stops sharing names there': {
      lent: EMPTY,
      run: ({ spaceB }) => updateMember(spaceB, users.typist).set({ sharePersonMetadata: false }).execute(),
    },
    'the photo adder stops sharing names there': {
      lent: EMPTY,
      run: ({ spaceB }) => updateMember(spaceB, users.owner).set({ sharePersonMetadata: false }).execute(),
    },
    'the photo adder hides the original space': {
      lent: EMPTY,
      run: ({ spaceA }) => updateMember(spaceA, users.owner).set({ showInTimeline: false }).execute(),
    },
    'only someone outside the original space has photos there': {
      lent: EMPTY,
      run: ({ spaceB }) =>
        database
          .updateTable('shared_space_asset')
          .set({ addedById: users.adder })
          .where('spaceId', '=', spaceB)
          .execute(),
    },
    'the original is hidden': {
      lent: EMPTY,
      run: ({ a }) => database.updateTable('shared_space_person').set({ isHidden: true }).where('id', '=', a).execute(),
    },
    'the original is corrected by its typist': {
      lent: OTHER,
      run: ({ a }) =>
        database
          .updateTable('shared_space_person')
          .set({ ...OTHER, nameSetById: users.typist, birthDateSetById: users.typist })
          .where('id', '=', a)
          .execute(),
    },
    'the original space is deleted': {
      lent: EMPTY,
      run: ({ spaceA }) => database.deleteFrom('shared_space').where('id', '=', spaceA).execute(),
    },
  };

  it.each(
    Object.keys(events).flatMap((event) => [
      { event, author: 'known' },
      { event, author: 'unknown' },
    ]),
  )('$event, author $author', async ({ event, author }) => {
    const identityId = await insertIdentity();
    const owner = { userId: users.owner, role: SharedSpaceRole.Owner };
    const typist = { userId: users.typist, role: SharedSpaceRole.Editor };
    const spaceA = await insertSpace([owner, typist], users.owner);
    const a = await insertSpacePerson(spaceA, identityId, 'manual', COPIED);
    if (author === 'known') {
      await logEdit(spaceA, a, users.typist);
    }
    const spaceB = await insertSpace(
      [owner, typist, { userId: users.adder, role: SharedSpaceRole.Editor }],
      users.owner,
    );
    const b = await insertSpacePerson(spaceB, identityId, 'inherited', COPIED);
    const backfill = () => sut.backfillSpacePersonMetadata({ identityId, limit: 1000 });
    await up(database);
    await backfill();
    await expect(readPerson(b)).resolves.toEqual(COPIED);

    await events[event].run({ spaceA, spaceB, a });
    await backfill();

    await expect(readPerson(b)).resolves.toEqual(author === 'known' ? events[event].lent : COPIED);
  });
});
