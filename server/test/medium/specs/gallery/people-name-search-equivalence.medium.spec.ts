/**
People name search, name first (#1234, specs/2026-12-01-people-name-search-performance-design.md).

For a term with a literal character the search runs `queryAccessiblePeopleByName` instead of the general page query.
The new query must return exactly the rows of the general one, in the same order and with the same counts: this
file runs both over one world for every actor, term, hidden setting and face threshold and compares the result
lists. It also pins the outcomes the truth table below expects, so a change that breaks both queries the same
way still fails. No access path is new: who may see an identity is still decided by the accessible_faces
conditions, which the new query applies per identity.

Truth table (term 'ann', withHidden false), written out, not derived from the code:

| actor                          | sees                                                                 |
| ------------------------------ | -------------------------------------------------------------------- |
| owner                          | own named people with an accessible face, own favourites first       |
| member without own assets      | space people of timeline spaces, by the viewer's alias when one is set |
| member with showInTimeline off | nothing                                                              |
| non-member                     | nothing                                                              |
| server admin, not a member     | nothing                                                              |
*/
import { Kysely } from 'kysely';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { MediumTestContext, newMediumService } from 'test/medium.factory.js';
import { newEmbedding } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      PersonRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
    ],
    mock: [JobRepository, LoggingRepository],
  });
  return { ctx, sut: ctx.get(FaceIdentityRepository), spaces: ctx.get(SharedSpaceRepository) };
};

type Ctx = MediumTestContext;
type Sut = FaceIdentityRepository;
type PageRow = { identityId: string; visibleAssetCount: string | number };

type FaceOptions = {
  visibility?: AssetVisibility;
  deleted?: boolean;
  offline?: boolean;
  spaceId?: string;
  faces?: number;
  embedding?: 'face' | 'pet' | 'none';
};

// One asset per face, owned by `ownerId`, optionally shared into a space, linked to the identity.
const addFaces = async (ctx: Ctx, sut: Sut, ownerId: string, identityId: string, options: FaceOptions = {}) => {
  const faceIds: string[] = [];
  for (let index = 0; index < (options.faces ?? 1); index++) {
    const { asset } = await ctx.newAsset({
      ownerId,
      visibility: options.visibility ?? AssetVisibility.Timeline,
      deletedAt: options.deleted ? new Date() : null,
      isOffline: options.offline ?? false,
    });
    if (options.spaceId) {
      await ctx.newSharedSpaceAsset({ spaceId: options.spaceId, assetId: asset.id });
    }
    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id });
    await sut.linkFace({ assetFaceId: assetFace.id, identityId, source: 'owner-person' });
    if ((options.embedding ?? 'face') === 'face') {
      await ctx.database
        .insertInto('face_search')
        .values({ faceId: assetFace.id, embedding: newEmbedding() })
        .execute();
    } else if (options.embedding === 'pet') {
      await ctx.database.insertInto('pet_search').values({ faceId: assetFace.id, embedding: newEmbedding() }).execute();
    }
    faceIds.push(assetFace.id);
  }
  return faceIds;
};

const buildWorld = async (ctx: Ctx, sut: Sut, spaces: SharedSpaceRepository) => {
  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { user: memberOff } = await ctx.newUser();
  const { user: nonMember } = await ctx.newUser();
  const { user: admin } = await ctx.newUser({ isAdmin: true });

  const { space } = await ctx.newSharedSpace({ createdById: owner.id, faceRecognitionEnabled: true });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });
  await ctx.newSharedSpaceMember({
    spaceId: space.id,
    userId: memberOff.id,
    role: SharedSpaceRole.Viewer,
    showInTimeline: false,
  });

  // An owner person, its identity, and its faces. `space` also creates the space person for the identity.
  const person = async (
    name: string,
    options: FaceOptions & {
      hidden?: boolean;
      favorite?: boolean;
      type?: 'person' | 'pet';
      space?: { name: string; hidden?: boolean; type?: 'person' | 'pet' };
    } = {},
  ) => {
    const { person: created } = await ctx.newPerson({
      ownerId: owner.id,
      name,
      isHidden: options.hidden ?? false,
      isFavorite: options.favorite ?? false,
      type: options.type ?? 'person',
    });
    const identity = await sut.ensurePersonIdentity(created.personGroupId);
    const faceIds = await addFaces(ctx, sut, owner.id, identity.id, { spaceId: space.id, ...options });
    let spacePersonId: string | undefined;
    if (options.space) {
      const spacePerson = await spaces.createPerson({
        spaceId: space.id,
        name: options.space.name,
        identityId: identity.id,
        isHidden: options.space.hidden ?? false,
        type: options.space.type ?? 'person',
      });
      await spaces.addPersonFaces(faceIds.map((assetFaceId) => ({ personId: spacePerson.id, assetFaceId })));
      spacePersonId = spacePerson.id;
    }
    return { identityId: identity.id, spacePersonId };
  };

  const alias = (personId: string, userId: string, value: string) =>
    ctx.database.insertInto('shared_space_person_alias').values({ personId, userId, alias: value }).execute();

  const ids = {
    annaAlpha: await person('Anna Alpha', { space: { name: 'Anna Alpha' }, faces: 2 }),
    bert: await person('Bert', { space: { name: 'Bert' } }),
    carl: await person('Carl', { space: { name: 'Carl' } }),
    anton: await person('Anton', { space: { name: 'Anton' } }),
    hanna: await person('Hanna', { hidden: true, space: { name: 'Hanna', hidden: true } }),
    annetteZed: await person('Annette', { hidden: true, space: { name: 'Zed' } }),
    annieBucket: await person('Annie Dog', {
      type: 'pet',
      embedding: 'none',
      space: { name: 'Annie Dog', type: 'pet' },
    }),
    annabelleCat: await person('Annabelle Cat', {
      type: 'pet',
      embedding: 'pet',
      space: { name: 'Annabelle Cat', type: 'pet' },
    }),
    anneFav: await person('Anne Fav', { favorite: true, space: { name: 'Anne Fav' } }),
    andy: await person('Andy', { space: { name: 'Andy' } }),
    ankeDeleted: await person('Anke Deleted', { deleted: true, space: { name: 'Anke Deleted' } }),
    annOffline: await person('Ann Offline', { offline: true, space: { name: 'Ann Offline' } }),
    annLocked: await person('Ann Locked', { visibility: AssetVisibility.Locked, space: { name: 'Ann Locked' } }),
    annArchived: await person('Ann Archived', { visibility: AssetVisibility.Archive, space: { name: 'Ann Archived' } }),
    percent: await person('100% Ann', { space: { name: '100% Ann' } }),
    underscore: await person('A_nn', { space: { name: 'A_nn' } }),
    blankName: await person(' '.repeat(3), { faces: 4, space: { name: ' '.repeat(3) } }),
  };

  // The member's alias renames Bert, another user's alias on Carl stays private to them, an empty alias falls back.
  await alias(ids.bert.spacePersonId!, member.id, 'Annabel');
  await alias(ids.carl.spacePersonId!, owner.id, 'Annika');
  await alias(ids.anton.spacePersonId!, member.id, '');
  // Andy is the member's favourite through the fallback table (the member owns no person for it).
  await ctx.database
    .insertInto('face_identity_favorite')
    .values({ userId: member.id, identityId: ids.andy.identityId })
    .execute();

  // More than one page of matches, with ties on the name broken by identity id.
  for (let index = 1; index <= 55; index++) {
    await person(`Ann ${String(index % 50).padStart(2, '0')}`, {
      space: { name: `Ann ${String(index).padStart(2, '0')}` },
    });
  }

  return { actors: { owner, member, memberOff, nonMember, admin }, ids };
};

type World = Awaited<ReturnType<typeof buildWorld>>;

const normalise = (rows: PageRow[]) =>
  rows.map((row) => ({ identityId: row.identityId, visibleAssetCount: Number(row.visibleAssetCount) }));

const runBoth = async (
  sut: Sut,
  input: { userId: string; withHidden: boolean; searchName: string; minimumFaceCount: number; offset?: number },
) => {
  const query = { limit: 50, offset: input.offset ?? 0, ...input };
  const general = (await (sut as any).queryAccessiblePeoplePage({ ...query, withTotals: false })) as Array<
    PageRow & { identityId: string | null }
  >;
  const nameFirst = (await (sut as any).queryAccessiblePeopleByName(query)) as PageRow[];
  return {
    general: normalise(general.filter((row): row is PageRow => row.identityId !== null)),
    nameFirst: normalise(nameFirst),
  };
};

const searchByName = async (sut: Sut, userId: string, searchName: string, withHidden = false) =>
  (await (sut as any).queryAccessiblePeopleByName({
    userId,
    searchName,
    withHidden,
    limit: 50,
    offset: 0,
  })) as PageRow[];

const has = (rows: PageRow[], identityId: string) => rows.some((row) => row.identityId === identityId);

const TERMS = [
  'a',
  'an',
  'ann',
  'Ann',
  'ANN',
  'anna',
  'n',
  'nn',
  'e',
  'z',
  'zz',
  'x',
  '0%',
  'a_n',
  '%a',
  String.raw`\%`,
  ' an',
  'ann ',
  'é',
  // Marks fold through f_unaccent on both queries (specs/2026-12-16-people-filter-unaccent-design.md).
  'ánn',
  'ÁNNÁ',
  // unaccent turns these into `%`, `_` and `\`, so alone they must stay on the general query.
  '％',
  '＿',
  '＼',
];

describe('people name search, name first (#1234)', () => {
  let world: World;
  let sut: Sut;

  beforeAll(async () => {
    const context = setup();
    sut = context.sut;
    world = await buildWorld(context.ctx, context.sut, context.spaces);
  }, 60_000);

  it(
    'returns the general query rows, order and counts for every actor, term, hidden setting and threshold',
    { timeout: 120_000 },
    async () => {
      const mismatches: string[] = [];
      let compared = 0;
      for (const [actor, user] of Object.entries(world.actors)) {
        for (const searchName of TERMS) {
          for (const withHidden of [false, true]) {
            for (const minimumFaceCount of [1, 3, 5]) {
              const { general, nameFirst } = await runBoth(sut, {
                userId: user.id,
                withHidden,
                searchName,
                minimumFaceCount,
              });
              compared++;
              if (JSON.stringify(general) !== JSON.stringify(nameFirst)) {
                mismatches.push(`${actor} ${JSON.stringify(searchName)} hidden=${withHidden} min=${minimumFaceCount}`);
              }
            }
          }
        }
      }

      expect(compared).toBe(Object.keys(world.actors).length * TERMS.length * 2 * 3);
      expect(mismatches).toEqual([]);
    },
  );

  it('pages past the first 50 the same way', async () => {
    for (const user of [world.actors.owner, world.actors.member]) {
      const { general, nameFirst } = await runBoth(sut, {
        userId: user.id,
        withHidden: false,
        searchName: 'ann',
        minimumFaceCount: 3,
        offset: 50,
      });
      expect(nameFirst).toEqual(general);
      expect(nameFirst.length).toBeGreaterThan(0);
    }
  });

  it('pins the truth table outcomes', async () => {
    const { owner, member, memberOff, nonMember, admin } = world.actors;
    const { ids } = world;

    // Nobody outside the space's timeline sees anything.
    for (const user of [memberOff, nonMember, admin]) {
      expect(await searchByName(sut, user.id, 'ann')).toEqual([]);
    }

    const ownerRows = await searchByName(sut, owner.id, 'ann');
    const memberRows = await searchByName(sut, member.id, 'ann');
    expect(ownerRows).toHaveLength(50);
    expect(memberRows).toHaveLength(50);

    // Favourites first: the owner's own favourite person, the member's fallback-table favourite.
    expect(ownerRows[0].identityId).toBe(ids.anneFav.identityId);
    const memberAnd = await searchByName(sut, member.id, 'and');
    expect(memberAnd[0].identityId).toBe(ids.andy.identityId);

    // Aliases: the member's own alias matches, another user's alias does not, an empty alias falls back to the name.
    expect(has(await searchByName(sut, member.id, 'annabel'), ids.bert.identityId)).toBe(true);
    expect(has(await searchByName(sut, member.id, 'annika'), ids.carl.identityId)).toBe(false);
    expect(has(await searchByName(sut, member.id, 'anton'), ids.anton.identityId)).toBe(true);

    // Hidden: only with withHidden. A matching hidden profile does not lend its name to a visible one.
    expect(has(await searchByName(sut, owner.id, 'hanna'), ids.hanna.identityId)).toBe(false);
    expect(has(await searchByName(sut, owner.id, 'hanna', true), ids.hanna.identityId)).toBe(true);
    expect(has(await searchByName(sut, owner.id, 'annette'), ids.annetteZed.identityId)).toBe(false);
    expect(has(await searchByName(sut, owner.id, 'annette', true), ids.annetteZed.identityId)).toBe(true);

    // Pets: a species bucket without embeddings is not listed, a recognised pet is.
    expect(has(await searchByName(sut, owner.id, 'annie'), ids.annieBucket.identityId)).toBe(false);
    expect(has(await searchByName(sut, owner.id, 'annabelle'), ids.annabelleCat.identityId)).toBe(true);

    // Faces only on deleted, offline, locked or archived assets give no accessible face.
    for (const identity of [ids.ankeDeleted, ids.annOffline, ids.annLocked, ids.annArchived]) {
      expect(has(await searchByName(sut, owner.id, 'an'), identity.identityId)).toBe(false);
      expect(has(await searchByName(sut, member.id, 'an'), identity.identityId)).toBe(false);
    }

    // Pattern characters behave as ILIKE does today.
    expect(has(await searchByName(sut, owner.id, '0%'), ids.percent.identityId)).toBe(true);
    expect(has(await searchByName(sut, owner.id, 'a_nn'), ids.underscore.identityId)).toBe(true);
    expect(has(await searchByName(sut, owner.id, String.raw`\%`), ids.percent.identityId)).toBe(true);

    // Marks on either side do not matter.
    expect(has(await searchByName(sut, owner.id, 'ánná álphá'), ids.annaAlpha.identityId)).toBe(true);

    // Counts are the visible assets of the identity.
    const annaRows = await searchByName(sut, owner.id, 'anna alpha');
    const anna = annaRows.find((row) => row.identityId === ids.annaAlpha.identityId);
    expect(Number(anna?.visibleAssetCount)).toBe(2);
  });

  it('keeps blank and pattern-only terms on the general query', async () => {
    // A limit past the whole world, so the blank-name row (4 faces, sorted last) is on the page: at threshold 5 the
    // general query drops it and the name-first query, which skips the face-count gate, would not.
    // `unaccent` turns `％ ＿ ＼` into pattern characters and deletes combining marks, so terms made only of them
    // must stay here too.
    const terms = ['', ' '.repeat(3), '%', '_', '％', '＿', '＼', '\u{301}', ' \u{301}\u{308} ', '%\u{20DD}'];
    for (const searchName of terms) {
      for (const minimumFaceCount of [3, 5]) {
        const query = { userId: world.actors.owner.id, withHidden: false, limit: 500, offset: 0, minimumFaceCount };
        const rows = await sut.getAccessiblePeopleIdentityPage({ ...query, searchName });
        const general = await (sut as any).queryAccessiblePeoplePage({ ...query, searchName, withTotals: false });
        expect(normalise(rows), `${JSON.stringify(searchName)} min=${minimumFaceCount}`).toEqual(normalise(general));
        // Every term here matches the blank name, except `＼`: it folds to `\`, which escapes the closing `%`.
        const matchesBlank = searchName !== '＼';
        expect(
          has(rows, world.ids.blankName.identityId),
          `blank ${JSON.stringify(searchName)} min=${minimumFaceCount}`,
        ).toBe(matchesBlank && minimumFaceCount === 3);
      }
    }
  });
});
