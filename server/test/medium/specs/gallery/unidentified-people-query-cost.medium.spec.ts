import { CompiledQuery, Kysely, KyselyPlugin, RootOperationNode, sql } from 'kysely';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { GallerySearchService } from 'src/gallery/services/gallery-search.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

// The photos of unidentified people are collected once per statement and probed per photo. Once a plan is cached, the
// planner no longer knows the values, and on a library shot with a single camera it expects one photo to pass "has a
// make": joined to that, the collected ids were read again for every photo, over a minute on 60,000 of them
// (specs/2026-12-26-unidentified-people-filter-design.md, "Query cost").

const PHOTOS = 2000;

type PlanNode = { 'Node Type': string; 'Actual Rows': number; 'Actual Loops': number; Plans?: PlanNode[] };

/** Rows read back from the collected ids. */
const collectedRowsRead = (node: PlanNode): number => {
  let total = node['Node Type'] === 'ProjectSet' ? node['Actual Rows'] * node['Actual Loops'] : 0;
  for (const child of node.Plans ?? []) {
    total += collectedRowsRead(child);
  }
  return total;
};

/** Keeps the statements that ran. A subquery passes through transformQuery too, but only a statement has a result. */
class StatementRecorder implements KyselyPlugin {
  private nodes = new WeakMap<object, RootOperationNode>();
  readonly statements: RootOperationNode[] = [];

  transformQuery({ node, queryId }: Parameters<KyselyPlugin['transformQuery']>[0]) {
    this.nodes.set(queryId, node);
    return node;
  }

  transformResult({ result, queryId }: Parameters<KyselyPlugin['transformResult']>[0]) {
    const node = this.nodes.get(queryId);
    if (node) {
      this.statements.push(node);
    }
    return Promise.resolve(result);
  }
}

describe('unidentified people query cost', () => {
  let db: Kysely<DB>;
  let viewerId: string;

  beforeAll(async () => {
    db = await getKyselyDB();
    const { ctx } = newMediumService(BaseService, { database: db, real: [], mock: [LoggingRepository] });
    const { user } = await ctx.newUser();
    viewerId = user.id;
    const { person } = await ctx.newPerson({ ownerId: viewerId, name: '' });

    await sql`
      INSERT INTO asset ("ownerId", type, "originalPath", "fileCreatedAt", "fileModifiedAt", "localDateTime", checksum,
        "checksumAlgorithm", "originalFileName", visibility)
      SELECT ${viewerId}::uuid, 'IMAGE', '/photo/' || i, now(), now(), now(), decode(md5(i::text), 'hex'), 'sha1',
        i || '.jpg', 'timeline'
      FROM generate_series(1, ${PHOTOS}::int) AS i
    `.execute(db);
    await sql`INSERT INTO asset_exif ("assetId", make) SELECT id, 'Canon' FROM asset`.execute(db);
    await sql`
      INSERT INTO asset_face ("assetId", "personGroupId") SELECT id, ${person.personGroupId}::uuid FROM asset
    `.execute(db);
    await sql`ANALYZE`.execute(db);
  }, 60_000);

  it('collects the ids once for every filter panel list, with a cached plan too', async () => {
    const recorder = new StatementRecorder();
    const { ctx } = newMediumService(BaseService, {
      database: db.withPlugin(recorder),
      real: [FilterSuggestionRepository],
      mock: [LoggingRepository],
    });
    const result = await ctx
      .get(FilterSuggestionRepository)
      .getFilterSuggestions([viewerId], { hasUnidentifiedPeople: true });
    expect(result).toMatchObject({ cameraMakes: ['Canon'], hasUnidentifiedPeople: true });

    await expectCollectedOnce(recorder);
  });

  it('collects them once for every list of the phone apps, with a cached plan too', async () => {
    const recorder = new StatementRecorder();
    const { ctx } = newMediumService(BaseService, {
      database: db.withPlugin(recorder),
      real: [
        AccessRepository,
        ConfigRepository,
        PartnerRepository,
        SearchRepository,
        SharedSpaceRepository,
        SmartFacetRepository,
        SystemMetadataRepository,
        UserRepository,
      ],
      mock: [LoggingRepository],
    });
    const auth = factory.auth({ user: { id: viewerId } });
    const service = ctx.getService(GallerySearchService);
    const result = await service.getSearchOptions(auth, {
      hasUnidentifiedPeople: true,
      dimensions: ['availability', 'total', 'time', 'people', 'tags', 'places', 'cameras', 'ratings', 'mediaTypes'],
    });
    expect(result).toMatchObject({ total: PHOTOS, availability: { hasUnidentifiedPeople: true, hasCameras: true } });

    await expectCollectedOnce(recorder);
  });

  const expectCollectedOnce = async (recorder: StatementRecorder) => {
    const statements = recorder.statements
      .map((node) => db.getExecutor().compileQuery(node, { queryId: 'explain' }))
      .filter((statement) => statement.sql.includes('unnest(ARRAY('));
    expect(statements.length).toBeGreaterThan(5);

    await db.connection().execute(async (connection) => {
      await sql`SET plan_cache_mode = force_generic_plan`.execute(connection);
      try {
        for (const [index, { sql: text, parameters }] of statements.entries()) {
          await connection.executeQuery(CompiledQuery.raw(`PREPARE "uip_${index}" AS ${text}`));
          const values = sql.join(parameters.map((value) => sql.lit(toLiteral(value))));
          const { rows } = await sql<{ 'QUERY PLAN': Array<{ Plan: PlanNode }> }>`
            EXPLAIN (ANALYZE, FORMAT JSON) EXECUTE ${sql.ref(`uip_${index}`)} (${values})
          `.execute(connection);
          expect(collectedRowsRead(rows[0]['QUERY PLAN'][0].Plan), text).toBeLessThanOrEqual(PHOTOS);
        }
      } finally {
        await sql`DEALLOCATE ALL`.execute(connection);
        await sql`RESET plan_cache_mode`.execute(connection);
      }
    });
  };
});

const toLiteral = (value: unknown) => (Array.isArray(value) ? `{${value.join(',')}}` : value);
