/**
People name searches ignore diacritics (specs/2026-12-16-people-filter-unaccent-design.md).

Upstream's own person search (`PersonRepository.getByName`) compares through `f_unaccent`, so `roz` finds `Róza`.
Every fork query that filters people by a typed name must answer the same way, or the web drops the person
wherever that query feeds it: the palette and Cmd-K suggestions, the People page search and the merge selectors
(`FaceIdentityRepository`), a space's People page and its header figures (`SharedSpaceRepository`), and the admin
face-repair person picker (`FaceRepairRepository`).

Each case below types a name without its marks, and the marked form of a name stored without them.
*/
import { Kysely } from 'kysely';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FaceRepairRepository } from 'src/repositories/face-repair.repository.js';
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
      FaceRepairRepository,
      PersonRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
    ],
    mock: [JobRepository, LoggingRepository],
  });
  return {
    ctx,
    identities: ctx.get(FaceIdentityRepository),
    spaces: ctx.get(SharedSpaceRepository),
    repair: ctx.get(FaceRepairRepository),
  };
};

type PageRow = { identityId: string | null };

const buildWorld = async (
  ctx: MediumTestContext,
  identities: FaceIdentityRepository,
  spaces: SharedSpaceRepository,
) => {
  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id, faceRecognitionEnabled: true });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });

  // An owner person with one face on a timeline asset shared into the space, its identity, and its space person.
  const person = async (name: string) => {
    const { person: created } = await ctx.newPerson({ ownerId: owner.id, name });
    const identity = await identities.ensurePersonIdentity(created.personGroupId);
    const { asset } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Timeline });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: created.personGroupId });
    await identities.linkFace({ assetFaceId: assetFace.id, identityId: identity.id, source: 'owner-person' });
    await ctx.database.insertInto('face_search').values({ faceId: assetFace.id, embedding: newEmbedding() }).execute();
    const spacePerson = await spaces.createPerson({
      spaceId: space.id,
      name,
      identityId: identity.id,
      representativeFaceId: assetFace.id,
    });
    await spaces.addPersonFaces([{ personId: spacePerson.id, assetFaceId: assetFace.id }]);
    return { personId: created.personGroupId, identityId: identity.id, spacePersonId: spacePerson.id };
  };

  const ids = {
    roza: await person('Róza'),
    beta: await person('Běta'),
    plain: await person('Zofie'),
    lukasz: await person('Łukasz'),
    aliased: await person('Carl'),
  };
  // The member's own alias carries the marks; the stored space-person name does not.
  await ctx.database
    .insertInto('shared_space_person_alias')
    .values({ personId: ids.aliased.spacePersonId, userId: member.id, alias: 'Šárka' })
    .execute();

  return { owner, member, space, ids };
};

let world: Awaited<ReturnType<typeof buildWorld>>;
let context: ReturnType<typeof setup>;

const nameFirst = (userId: string, searchName: string) =>
  context.identities.getAccessiblePeopleIdentityPage({
    userId,
    withHidden: false,
    limit: 50,
    offset: 0,
    minimumFaceCount: 1,
    searchName,
  });
const general = async (userId: string, searchName: string) =>
  (
    (await (context.identities as any).queryAccessiblePeoplePage({
      userId,
      withHidden: false,
      limit: 50,
      offset: 0,
      minimumFaceCount: 1,
      searchName,
      withTotals: false,
    })) as PageRow[]
  ).filter((row) => row.identityId !== null);
const identityIds = (rows: PageRow[]) => rows.map((row) => row.identityId);

describe('people name searches ignore diacritics', () => {
  beforeAll(async () => {
    context = setup();
    world = await buildWorld(context.ctx, context.identities, context.spaces);
  }, 60_000);

  describe('FaceIdentityRepository (palette, Cmd-K, People page, merge selectors)', () => {
    it.each([
      ['roz', 'roza'],
      ['ROZA', 'roza'],
      ['beta', 'beta'],
      ['Zófie', 'plain'],
      ['lukasz', 'lukasz'],
    ] as const)('finds the owner person for %s, on the name-first and the general query', async (term, key) => {
      const expected = [world.ids[key].identityId];
      expect(identityIds(await nameFirst(world.owner.id, term))).toEqual(expected);
      expect(identityIds(await general(world.owner.id, term))).toEqual(expected);
    });

    it("matches a member's alias without its marks", async () => {
      const expected = [world.ids.aliased.identityId];
      expect(identityIds(await nameFirst(world.member.id, 'sarka'))).toEqual(expected);
      expect(identityIds(await general(world.member.id, 'sarka'))).toEqual(expected);
    });

    it('returns the person through the public search the web calls', async () => {
      const people = await context.identities.searchAccessiblePeople(world.member.id, { name: 'roz', limit: 50 });
      expect(people.map((person) => person.name)).toEqual(['Róza']);
    });
  });

  describe('SharedSpaceRepository (space People page)', () => {
    it('lists the space person for a term without marks', async () => {
      const rows = await context.spaces.getPersonsBySpaceId(world.space.id, { name: 'roz', petsEnabled: true });
      expect(rows.map((row) => row.id)).toEqual([world.ids.roza.spacePersonId]);
    });

    it('lists the space person for a marked term against an unmarked name', async () => {
      const rows = await context.spaces.getPersonsBySpaceId(world.space.id, { name: 'žof', petsEnabled: true });
      expect(rows.map((row) => row.id)).toEqual([world.ids.plain.spacePersonId]);
    });

    it('counts the space person in the header figures', async () => {
      const counts = await context.spaces.countPersonsBySpaceId(world.space.id, { name: 'roz', petsEnabled: true });
      expect(counts.total).toBe(1);

      const statistics = await context.spaces.getPeopleFaceStatisticsBySpaceId(world.space.id, { name: 'roz' });
      expect(statistics.assignedVisibleFaceCount).toBe(1);
    });

    it('still escapes pattern characters', async () => {
      const rows = await context.spaces.getPersonsBySpaceId(world.space.id, { name: '%', petsEnabled: true });
      expect(rows).toEqual([]);
    });
  });

  describe('FaceRepairRepository (admin person picker)', () => {
    it("finds the owner's person for a term without marks", async () => {
      const { people } = await context.repair.searchOwnerPeople(
        world.owner.id,
        { query: 'roz', page: 0, size: 50 },
        world.owner.id,
      );
      expect(people.map((person) => person.id)).toEqual([world.ids.roza.personId]);
    });

    it('still escapes pattern characters', async () => {
      const { people } = await context.repair.searchOwnerPeople(
        world.owner.id,
        { query: '_', page: 0, size: 50 },
        world.owner.id,
      );
      expect(people).toEqual([]);
    });
  });
});
