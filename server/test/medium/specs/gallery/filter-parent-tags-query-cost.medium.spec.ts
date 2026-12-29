import { CompiledQuery, Kysely, KyselyPlugin, RootOperationNode, sql } from 'kysely';
import { AssetVisibility } from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { upsertTags } from 'src/utils/tag.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// #891: the panel's tag lists name every level above a tag through `tag_closure`. A panel over a few photos must read a
// few tag rows, however many tags the server holds: the levels of the tags on those photos come from
// `tag_closure_id_descendant_idx`, never from a pass over every tag (specs/2026-12-26-parent-tags-in-filters-design.md,
// "Query cost").

/** Roots of another user's library, four levels deep: 10 · 10 · 10 · 5 tags under each, 611 in all. */
const ROOTS = 10;
const UNRELATED_ASSETS = 20_000;
/** Far above the viewer's handful of tags and their levels, far below the server's 6,110 tags and 23,210 closure rows. */
const MAX_TAG_ROWS = 100;
const TAG_RELATIONS = new Set(['tag', 'tag_closure', 'tag_asset']);
const embedding = `[${Array.from({ length: 512 }, () => '0.01').join(',')}]`;

type PlanNode = {
  'Relation Name'?: string;
  'Actual Rows': number;
  'Actual Loops': number;
  'Rows Removed by Filter'?: number;
  Plans?: PlanNode[];
};

const tagRowsRead = (node: PlanNode): number => {
  const read = TAG_RELATIONS.has(node['Relation Name'] ?? '')
    ? node['Actual Rows'] + (node['Rows Removed by Filter'] ?? 0)
    : 0;
  let total = read * node['Actual Loops'];
  for (const child of node.Plans ?? []) {
    total += tagRowsRead(child);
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

const isTagList = (statement: CompiledQuery) => statement.sql.startsWith('select distinct "tag"."id"');
const values = (tags: Array<{ value: string }>) => tags.map(({ value }) => value);

describe('parent tags query cost (#891)', () => {
  let db: Kysely<DB>;
  let viewerId: string;
  let travelId: string;

  beforeAll(async () => {
    db = await getKyselyDB();
    const { ctx } = newMediumService(BaseService, { database: db, real: [TagRepository], mock: [LoggingRepository] });
    const { user: other } = await ctx.newUser();
    const { user: viewer } = await ctx.newUser();
    viewerId = viewer.id;

    // Another user's library: 6,110 tags on 20,000 photos, each photo carrying one leaf.
    await sql`
      INSERT INTO asset ("ownerId", type, "originalPath", "fileCreatedAt", "fileModifiedAt", "localDateTime", checksum,
        "checksumAlgorithm", "originalFileName", visibility)
      SELECT ${other.id}::uuid, 'IMAGE', '/unrelated/' || i, taken, taken, taken, decode(md5(i::text), 'hex'), 'sha1',
        i || '.jpg', 'timeline'
      FROM (
        SELECT i, '2020-01-01T00:00:00Z'::timestamptz + i * interval '1 hour' AS taken
        FROM generate_series(0, ${UNRELATED_ASSETS - 1}::int) AS i
      ) AS series
    `.execute(db);
    await sql`
      INSERT INTO tag (id, "userId", value, "parentId")
      SELECT md5('t' || v)::uuid, ${other.id}::uuid, v, md5('t' || p)::uuid
      FROM (
        SELECT 'R' || a AS v, NULL AS p, 1 AS depth FROM generate_series(0, ${ROOTS - 1}::int) a
        UNION ALL SELECT 'R' || a || '/S' || b, 'R' || a, 2 FROM generate_series(0, ${ROOTS - 1}::int) a, generate_series(0, 9) b
        UNION ALL SELECT 'R' || a || '/S' || b || '/T' || c, 'R' || a || '/S' || b, 3
          FROM generate_series(0, ${ROOTS - 1}::int) a, generate_series(0, 9) b, generate_series(0, 9) c
        UNION ALL SELECT 'R' || a || '/S' || b || '/T' || c || '/U' || d, 'R' || a || '/S' || b || '/T' || c, 4
          FROM generate_series(0, ${ROOTS - 1}::int) a, generate_series(0, 9) b, generate_series(0, 9) c, generate_series(0, 4) d
      ) AS levels
      ORDER BY depth
    `.execute(db);
    await sql`
      INSERT INTO tag_closure (id_ancestor, id_descendant)
      WITH RECURSIVE up (descendant, ancestor) AS (
        SELECT id, id FROM tag WHERE "userId" = ${other.id}::uuid
        UNION ALL
        SELECT up.descendant, tag."parentId" FROM up JOIN tag ON tag.id = up.ancestor WHERE tag."parentId" IS NOT NULL
      )
      SELECT ancestor, descendant FROM up
    `.execute(db);
    await sql`
      INSERT INTO tag_asset ("assetId", "tagId")
      SELECT id, md5('t' || 'R' || (k / 500) || '/S' || ((k / 50) % 10) || '/T' || ((k / 5) % 10) || '/U' || (k % 5))::uuid
      FROM (SELECT id, substring("originalPath" from 12)::int % ${ROOTS * 500}::int AS k FROM asset) AS leaves
    `.execute(db);

    // The viewer: three photos of their own, each tagged one country under Travel/Europe.
    for (const country of ['Greece', 'Italy', 'Spain']) {
      const { asset } = await ctx.newAsset({ ownerId: viewerId, visibility: AssetVisibility.Timeline });
      await ctx.newExif({ assetId: asset.id, country });
      await db.insertInto('smart_search').values({ assetId: asset.id, embedding }).execute();
      const [leaf] = await upsertTags(ctx.get(TagRepository), { userId: viewerId, tags: [`Travel/Europe/${country}`] });
      await ctx.newTagAsset({ tagIds: [leaf.id], assetIds: [asset.id] });
    }
    travelId = (await ctx.get(TagRepository).getByValue(viewerId, 'Travel'))!.id;

    await sql`ANALYZE`.execute(db);
  }, 120_000);

  const record = async <T>(
    read: (repositories: { suggestions: FilterSuggestionRepository; facets: SmartFacetRepository }) => Promise<T>,
  ) => {
    const recorder = new StatementRecorder();
    const { ctx } = newMediumService(BaseService, {
      database: db.withPlugin(recorder),
      real: [FilterSuggestionRepository, SmartFacetRepository],
      mock: [LoggingRepository],
    });
    const result = await read({
      suggestions: ctx.get(FilterSuggestionRepository),
      facets: ctx.get(SmartFacetRepository),
    });
    const statements = recorder.statements
      .map((node) => db.getExecutor().compileQuery(node, { queryId: 'explain' }))
      .filter((statement) => !statement.sql.startsWith('SET LOCAL'));
    return { result, statements };
  };

  const explain = async (executor: Kysely<DB>, statement: CompiledQuery) => {
    const { rows } = await executor.executeQuery<{ 'QUERY PLAN': Array<{ Plan: PlanNode }> }>(
      CompiledQuery.raw(`EXPLAIN (ANALYZE, FORMAT JSON) ${statement.sql}`, [...statement.parameters]),
    );
    return tagRowsRead(rows[0]['QUERY PLAN'][0].Plan);
  };

  /** The most tag rows any statement read. */
  const mostTagRows = async (statements: CompiledQuery[]) => {
    let most = 0;
    for (const statement of statements) {
      most = Math.max(most, await explain(db, statement));
    }
    return most;
  };

  const levels = ['Travel', 'Travel/Europe', 'Travel/Europe/Greece', 'Travel/Europe/Italy', 'Travel/Europe/Spain'];

  it('lists the levels of a few photos’ tags from the closure index', async () => {
    const { result, statements } = await record(({ suggestions }) => suggestions.getFilterSuggestions([viewerId], {}));

    expect(values(result.tags)).toEqual(levels);
    expect(statements.filter((statement) => isTagList(statement))).toHaveLength(1);
    expect(await mostTagRows(statements)).toBeLessThan(MAX_TAG_ROWS);
  });

  it('narrows the other lists by a picked parent from the same index', async () => {
    const { result, statements } = await record(({ suggestions }) =>
      suggestions.getFilterSuggestions([viewerId], { tagIds: [travelId] }),
    );

    expect(result.countries).toEqual(['Greece', 'Italy', 'Spain']);
    expect(statements.some((statement) => statement.sql.includes('"tag_closure"."id_ancestor" = any'))).toBe(true);
    expect(await mostTagRows(statements)).toBeLessThan(MAX_TAG_ROWS);
  });

  it('lists the levels of a smart search’s few photos from the closure index', async () => {
    const { result, statements } = await record(({ facets }) =>
      facets.getSmartSearchFacets({ embedding, userIds: [viewerId], maxDistance: 0.5 }),
    );
    expect(values(result.tags)).toEqual(levels);

    // The facets read a temporary table of candidates that lives as long as their transaction: rebuild it, then explain.
    const index = statements.findIndex((statement) => isTagList(statement));
    expect(index).toBeGreaterThan(0);
    const tagRows = await db.transaction().execute(async (trx) => {
      for (const statement of statements.slice(0, index)) {
        await trx.executeQuery(statement);
      }
      return explain(trx, statements[index]);
    });
    expect(tagRows).toBeLessThan(MAX_TAG_ROWS);
  });
});
