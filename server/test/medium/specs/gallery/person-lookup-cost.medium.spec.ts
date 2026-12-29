import { CompiledQuery, Kysely, sql } from 'kysely';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { getKyselyConfig } from 'src/utils/database.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// A person's faces are found by person or by identity. Asked as one OR, neither index applies and each person costs every
// face of the library: the check at every start took 50 s with 400k photos and 300 people.

const OTHER_FACES = 20_000;
const PEOPLE = 10;
/** Far above the faces of the people times the ways to find them, far below the library's. */
const MAX_FACE_ROWS = 500;

type PlanNode = {
  'Relation Name'?: string;
  'Actual Rows': number;
  'Actual Loops': number;
  'Rows Removed by Filter'?: number;
  Plans?: PlanNode[];
};

const faceRowsRead = (node: PlanNode): number => {
  const own = node['Relation Name'] === 'asset_face' || node['Relation Name'] === 'face_identity_face';
  const rows = own ? (node['Actual Rows'] + (node['Rows Removed by Filter'] ?? 0)) * node['Actual Loops'] : 0;
  let total = rows;
  for (const child of node.Plans ?? []) {
    total += faceRowsRead(child);
  }
  return total;
};

describe('finding the faces of a person', () => {
  let db: Kysely<DB>;
  let recorded: Kysely<DB>;
  let ownerId: string;
  let personId: string;
  let faceIds: string[];
  const queries: CompiledQuery[] = [];

  beforeAll(async () => {
    db = await getKyselyDB();
    const { ctx } = newMediumService(BaseService, { database: db, real: [], mock: [LoggingRepository] });
    const { user } = await ctx.newUser();
    ownerId = user.id;

    const newIdentity = async (personGroupId: string) => {
      const identity = await db.insertInto('face_identity').defaultValues().returning('id').executeTakeFirstOrThrow();
      await db
        .insertInto('person_identity')
        .values({ personGroupId, ownerId, identityId: identity.id })
        .onConflict((oc) => oc.column('personGroupId').doUpdateSet({ identityId: identity.id }))
        .execute();
      return identity.id;
    };

    await sql`
      INSERT INTO asset ("ownerId", type, "originalPath", "fileCreatedAt", "fileModifiedAt", "localDateTime", checksum,
        "checksumAlgorithm", "originalFileName", visibility)
      SELECT ${ownerId}::uuid, 'IMAGE', '/other/' || i, now(), now(), now(), decode(md5(i::text), 'hex'), 'sha1',
        i || '.jpg', 'timeline'
      FROM generate_series(1, ${OTHER_FACES}::int) AS i
    `.execute(db);
    await sql`INSERT INTO asset_face ("assetId") SELECT id FROM asset`.execute(db);

    // Three faces: by person, by identity only (what a merge across accounts leaves), and by both.
    const { person } = await ctx.newPerson({ ownerId, name: 'Rare' });
    personId = person.personGroupId;
    const identityId = await newIdentity(personId);
    const { space } = await ctx.newSharedSpace({ createdById: ownerId });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: ownerId, role: 'owner' });
    faceIds = [];
    for (const [byPerson, byIdentity] of [
      [true, false],
      [false, true],
      [true, true],
    ]) {
      const { asset } = await ctx.newAsset({ ownerId });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, personGroupId: byPerson ? personId : null });
      if (byIdentity) {
        await db.insertInto('face_identity_face').values({ assetFaceId: assetFace.id, identityId }).execute();
      }
      faceIds.push(assetFace.id);
    }
    await db.insertInto('shared_space_person').values({ spaceId: space.id, identityId, name: 'Rare' }).execute();
    for (let n = 1; n < PEOPLE; n++) {
      const { person } = await ctx.newPerson({ ownerId, name: `Rare ${n}` });
      const identityId = await newIdentity(person.personGroupId);
      const { asset } = await ctx.newAsset({ ownerId });
      await ctx.newAssetFace({ assetId: asset.id, personGroupId: person.personGroupId });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      await db.insertInto('shared_space_person').values({ spaceId: space.id, identityId, name: person.name }).execute();
    }
    await sql`ANALYZE`.execute(db);

    const { rows } = await sql<{ name: string }>`SELECT current_database() AS name`.execute(db);
    const url = new URL(process.env.IMMICH_TEST_POSTGRES_URL!);
    url.pathname = `/${rows[0].name}`;
    recorded = new Kysely<DB>({
      ...getKyselyConfig({ connectionType: 'url', url: url.href }),
      log: ({ query }) => void queries.push(query as CompiledQuery),
    });
  }, 60_000);

  afterAll(() => recorded.destroy());

  const faceRows = async <T>(read: () => Promise<T>) => {
    queries.length = 0;
    const result = await read();
    let total = 0;
    for (const { sql: text, parameters } of queries) {
      const { rows } = await db.executeQuery<{ 'QUERY PLAN': Array<{ Plan: PlanNode }> }>(
        CompiledQuery.raw(`EXPLAIN (ANALYZE, FORMAT JSON) ${text}`, [...parameters]),
      );
      total += faceRowsRead(rows[0]['QUERY PLAN'][0].Plan);
    }
    expect(queries.length).toBeGreaterThan(0);
    return { result, total };
  };

  it('lists them for the face picker', async () => {
    const { result, total } = await faceRows(() =>
      new GalleryPersonRepository(recorded).getRepresentativeFaces({ personId, take: 50, skip: 0, viewerId: ownerId }),
    );

    expect(result.map(({ id }) => id).toSorted()).toEqual(faceIds.toSorted());
    expect(total).toBeLessThan(MAX_FACE_ROWS);
  });

  it('looks for a shared photo of each person in the repair check', async () => {
    const sut = new FaceIdentityRepository(recorded);
    const { result, total } = await faceRows(() => sut.hasCrossOwnerRepairWork());
    expect(result).toBe(false);
    expect(total).toBeLessThan(MAX_FACE_ROWS);

    // Either way of belonging to the person is enough, and neither is not.
    await db.deleteFrom('shared_space_person').where('name', '!=', 'Rare').execute();
    const inSpace = await db.selectFrom('shared_space_asset').select(['assetId', 'spaceId', 'addedById']).execute();
    const faces = await db.selectFrom('asset_face').select(['id', 'assetId']).where('id', 'in', faceIds).execute();
    const assetOf = (index: number) => faces.find(({ id }) => id === faceIds[index])!.assetId;
    await db.deleteFrom('shared_space_asset').execute();
    await expect(sut.hasCrossOwnerRepairWork()).resolves.toBe(true);
    for (const index of [0, 1]) {
      await db
        .insertInto('shared_space_asset')
        .values(inSpace.filter(({ assetId }) => assetId === assetOf(index)))
        .execute();
      await expect(sut.hasCrossOwnerRepairWork()).resolves.toBe(false);
      await db.deleteFrom('shared_space_asset').execute();
    }
  });
});
