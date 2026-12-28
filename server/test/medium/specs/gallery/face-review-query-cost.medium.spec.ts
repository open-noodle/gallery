import { CompiledQuery, Kysely, RootOperationNode, sql } from 'kysely';
import { FaceReviewRepository } from 'src/gallery/repositories/face-review.repository.js';
import { DB } from 'src/schema/index.js';
import { setupFaceReview } from 'test/medium/specs/gallery/face-review.fixture.js';
import { getKyselyDB } from 'test/utils.js';

// The queue compares every unnamed group with every named person once. Reading or sorting anything else per pair took
// from seconds to minutes with a few thousand groups (specs/2026-12-26-face-review-queue-design.md, "Speed"). This
// counts the rows of the plan instead of the time, so a slow machine does not fail it.

const GROUPS = 200;
const PEOPLE = 100;
const FACES = 3;

type PlanNode = {
  'Node Type': string;
  'CTE Name'?: string;
  'Actual Rows': number;
  'Actual Loops': number;
  Plans?: PlanNode[];
};

const flatten = (node: PlanNode): PlanNode[] => [node, ...(node.Plans ?? []).flatMap((child) => flatten(child))];

describe('face review query cost', () => {
  let db: Kysely<DB>;
  let ownerId: string;

  beforeAll(async () => {
    db = await getKyselyDB();
    const { ctx } = setupFaceReview(db);
    const { user } = await ctx.newUser();
    ownerId = user.id;
    const { person } = await ctx.newPerson({ ownerId, name: '', isHidden: true });

    // The first PEOPLE are named; every unnamed group resembles one of them, and every tenth was told it is not them.
    await db.connection().execute(async (connection) => {
      for (const statement of [
        sql`
          CREATE TEMP TABLE library AS
          SELECT n, gen_random_uuid() AS id, n <= ${PEOPLE}::int AS named, (n - 1) % ${PEOPLE}::int + 1 AS looks_like
          FROM generate_series(1, ${PEOPLE + GROUPS}::int) AS n`,
        sql`
          CREATE TEMP TABLE look AS
          SELECT n, (SELECT array_agg(random() - 0.5) FROM generate_series(1, 512) WHERE n = n)::vector AS embedding
          FROM generate_series(1, ${PEOPLE}::int) AS n`,
        sql`
          CREATE TEMP TABLE face AS
          SELECT library.*, gen_random_uuid() AS "assetId", gen_random_uuid() AS "faceId"
          FROM library, generate_series(1, ${FACES}::int)`,
        sql`
          INSERT INTO person_group (id, "clusterGroupId")
          SELECT library.id, person_group."clusterGroupId" FROM library, person_group
          WHERE person_group.id = ${person.personGroupId}`,
        sql`
          INSERT INTO person ("ownerId", "personGroupId", name)
          SELECT ${ownerId}::uuid, id, CASE WHEN named THEN 'Person ' || n ELSE '' END FROM library`,
        sql`
          INSERT INTO asset (id, "ownerId", type, "originalPath", "fileCreatedAt", "fileModifiedAt", "localDateTime",
            checksum, "checksumAlgorithm", "originalFileName", visibility)
          SELECT "assetId", ${ownerId}::uuid, 'IMAGE', '/photo/' || "assetId", now(), now(), now(),
            decode(md5("assetId"::text), 'hex'), 'sha1', 'photo.jpg', 'timeline'
          FROM face`,
        sql`INSERT INTO asset_face (id, "assetId", "personGroupId") SELECT "faceId", "assetId", id FROM face`,
        sql`
          INSERT INTO face_search ("faceId", embedding)
          SELECT face."faceId", look.embedding FROM face INNER JOIN look ON look.n = face.looks_like`,
        sql`
          INSERT INTO face_person_verdict ("personGroupId", "assetFaceId", status, source)
          SELECT known.id, face."faceId", 'rejected', 'suggestion'
          FROM face INNER JOIN library known ON known.n = face.looks_like
          WHERE NOT face.named AND face.n % 10 = 0`,
        sql`ANALYZE`,
      ]) {
        await statement.execute(connection);
      }
    });
  }, 60_000);

  it('reads only the averages of the named people once per group', async () => {
    let query: RootOperationNode | undefined;
    const recorder = db.withPlugin({
      transformQuery: ({ node }) => (query = node),
      transformResult: ({ result }) => Promise.resolve(result),
    });
    const groups = await new FaceReviewRepository(recorder).getUnnamedGroups(ownerId, {
      minimumFaceCount: FACES,
      maxDistance: 0.7,
    });
    expect(groups).toHaveLength(GROUPS);
    expect(groups.filter(({ distance }) => distance !== null)).toHaveLength(GROUPS * 0.9);

    const { sql: text, parameters } = db.getExecutor().compileQuery(query!, { queryId: 'explain' });
    const { rows } = await db.executeQuery<{ 'QUERY PLAN': Array<{ Plan: PlanNode }> }>(
      CompiledQuery.raw(`EXPLAIN (ANALYZE, FORMAT JSON) ${text}`, [...parameters]),
    );

    const perPair = flatten(rows[0]['QUERY PLAN'][0].Plan)
      // a Result only hands on the rows of the node below it
      .filter((node) => node['Node Type'] !== 'Result')
      .filter((node) => node['Actual Rows'] * node['Actual Loops'] > (GROUPS * PEOPLE) / 2)
      .map((node) => node['CTE Name'] ?? node['Node Type']);
    expect(perPair).toEqual(['known_average']);
  });
});
