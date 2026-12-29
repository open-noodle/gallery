import { CompiledQuery, Kysely, KyselyPlugin, RootOperationNode, sql } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetVisibility, LibraryView, SharedSpaceRole, TimeBucketSize } from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { GallerySearchService } from 'src/gallery/services/gallery-search.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { SearchService } from 'src/services/search.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

// #1466: a whole-space read must cost what the space holds, not what the server holds. It used to test every asset on
// the server against the space's paths, and with a cached generic plan rebuilt the space's membership for each one.

/** Assets neither the viewer nor their space reaches. With many fewer, a full scan is the right plan for a LIMIT 1 probe. */
const UNRELATED_ASSETS = 20_000;
/** Far above the handful of assets in scope (times the joins that read them), far below the server's. */
const MAX_ASSET_ROWS = 200;

type PlanNode = {
  'Relation Name'?: string;
  'Actual Rows': number;
  'Actual Loops': number;
  'Rows Removed by Filter'?: number;
  Plans?: PlanNode[];
};

const assetRowsRead = (node: PlanNode): number => {
  const rows = node['Relation Name'] === 'asset' ? node['Actual Rows'] + (node['Rows Removed by Filter'] ?? 0) : 0;
  let total = rows * node['Actual Loops'];
  for (const child of node.Plans ?? []) {
    total += assetRowsRead(child);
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

const repositories = [
  AccessRepository,
  AssetRepository,
  FaceIdentityRepository,
  FilterSuggestionRepository,
  PartnerRepository,
  SearchRepository,
  SharedSpaceRepository,
  SmartFacetRepository,
];

/**
With the viewer's own assets in scope, one pass over the server's assets is a fair plan, so row counts prove nothing. What
made this slow was testing each of them against the space's paths: the planner only goes wrong on a large server with a
cached plan, so check the query's shape. The linked-library path appears in no statement but the scoped ones.
*/
const expectSpaceIdsCollectedOnce = (statements: string[]) => {
  const scoped = statements.filter((statement) => statement.includes('"shared_space_library"'));
  expect(scoped.length).toBeGreaterThan(0);
  for (const statement of scoped) {
    expect(statement).toContain('in (select unnest(array(');
  }
};

const day = (date: number) => ({ timeBucket: `2024-01-0${date}`, count: 1 });

describe('space scope query cost (#1466)', () => {
  let db: Kysely<DB>;
  let auth: AuthDto;
  let viewerId: string;
  let spaceId: string;
  let albumId: string;

  beforeAll(async () => {
    db = await getKyselyDB();
    const { ctx } = newMediumService(BaseService, { database: db, real: [], mock: [LoggingRepository] });
    const { user: viewer } = await ctx.newUser();
    const { user: owner } = await ctx.newUser();
    const { user: contributor } = await ctx.newUser();
    viewerId = viewer.id;
    auth = factory.auth({ user: { id: viewerId } });

    await sql`
      INSERT INTO asset ("ownerId", type, "originalPath", "fileCreatedAt", "fileModifiedAt", "localDateTime", checksum,
        "checksumAlgorithm", "originalFileName", visibility)
      SELECT ${owner.id}::uuid, 'IMAGE', '/unrelated/' || i, taken, taken, taken, decode(md5(i::text), 'hex'), 'sha1',
        i || '.jpg', 'timeline'
      FROM (
        SELECT i, '2020-01-01T00:00:00Z'::timestamptz + i * interval '1 hour' AS taken
        FROM generate_series(1, ${UNRELATED_ASSETS}::int) AS i
      ) AS series
    `.execute(db);
    await sql`INSERT INTO asset_exif ("assetId", country, make, "fileSizeInByte") SELECT id, 'Nowhere', 'Unrelated', 1 FROM asset`.execute(
      db,
    );

    const add = async (ownerId: string, make: string, day: number, dto: object = {}) => {
      const taken = new Date(Date.UTC(2024, 0, day));
      const { asset } = await ctx.newAsset({ ownerId, localDateTime: taken, fileCreatedAt: taken, ...dto });
      await ctx.newExif({ assetId: asset.id, make, fileSizeInByte: 1 });
      return asset.id;
    };

    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    spaceId = space.id;
    await ctx.newSharedSpaceMember({ spaceId, userId: owner.id, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceMember({ spaceId, userId: viewerId, role: SharedSpaceRole.Viewer });

    // Day 1: the direct pool. Day 2: a linked library. Day 3: a linked album. Day 4: a contribution to that album.
    const direct = await add(owner.id, 'Direct', 1);
    await ctx.newSharedSpaceAsset({ spaceId, assetId: direct });
    const { library } = await ctx.newLibrary({ ownerId: owner.id });
    await add(owner.id, 'Library', 2, { libraryId: library.id });
    await ctx.newSharedSpaceLibrary({ spaceId, libraryId: library.id });
    // The direct asset is in the album too: one photo, two paths.
    const { album } = await ctx.newAlbum({ ownerId: owner.id }, [await add(owner.id, 'Album', 3), direct]);
    albumId = album.id;
    await ctx.newSharedSpaceAlbum({ spaceId, albumId });
    const contributed = await add(contributor.id, 'Contributed', 4);
    await ctx.newAlbumSpaceAsset({ albumId: album.id, assetId: contributed, spaceId });

    // Never in the space's answers: another member's hidden asset, a trashed one, an album the space keeps off its tab.
    const hidden = await add(owner.id, 'Hidden', 5, { visibility: AssetVisibility.Hidden });
    const trashed = await add(owner.id, 'Trashed', 6, { deletedAt: new Date() });
    for (const assetId of [hidden, trashed]) {
      await ctx.newSharedSpaceAsset({ spaceId, assetId });
    }
    const { album: offTab } = await ctx.newAlbum({ ownerId: owner.id }, [await add(owner.id, 'OffTab', 7)]);
    await ctx.newSharedSpaceAlbum({ spaceId, albumId: offTab.id, showInTimeline: false });

    await add(viewerId, 'Own', 8);

    const { tag } = await ctx.newTag({ userId: owner.id, value: 'In the space' });
    const { tag: elsewhere } = await ctx.newTag({ userId: owner.id, value: 'Elsewhere' });
    await sql`
      INSERT INTO tag_asset ("tagId", "assetId")
      SELECT ${elsewhere.id}::uuid, id FROM asset WHERE "originalPath" LIKE '/unrelated/%'
    `.execute(db);
    await db.insertInto('tag_asset').values({ tagId: tag.id, assetId: direct }).execute();

    await sql`ANALYZE`.execute(db);
  }, 60_000);

  /** Runs `read`, then explains each statement it ran. Returns the most asset rows any of them read, and their SQL. */
  const measure = async <T>(
    read: (services: {
      timeline: TimelineService;
      search: SearchService;
      options: GallerySearchService;
      spaces: SharedSpaceService;
    }) => Promise<T>,
  ) => {
    const recorder = new StatementRecorder();
    const { ctx, sut: timeline } = newMediumService(TimelineService, {
      database: db.withPlugin(recorder),
      real: repositories,
      mock: [LoggingRepository],
    });
    const result = await read({
      timeline,
      search: ctx.getService(SearchService),
      options: ctx.getService(GallerySearchService),
      spaces: ctx.getService(SharedSpaceService),
    });

    let assetRows = 0;
    const statements: string[] = [];
    for (const node of recorder.statements) {
      const query = db.getExecutor().compileQuery(node, { queryId: 'explain' });
      if (query.sql.startsWith('SET LOCAL')) {
        continue;
      }
      const { rows } = await db.executeQuery<{ 'QUERY PLAN': Array<{ Plan: PlanNode }> }>(
        CompiledQuery.raw(`EXPLAIN (ANALYZE, FORMAT JSON) ${query.sql}`, [...query.parameters]),
      );
      const plan = rows[0]['QUERY PLAN'][0].Plan;
      assetRows = Math.max(assetRows, assetRowsRead(plan));
      statements.push(query.sql);
    }
    expect(recorder.statements.length).toBeGreaterThan(0);
    return { result, assetRows, statements };
  };

  const both = () => ({
    userId: viewerId,
    withSharedSpaces: true,
    visibility: AssetVisibility.Timeline,
    withStacked: true,
    bucketSize: TimeBucketSize.Day,
  });

  it('counts the space timeline from the assets of the space', async () => {
    const { result, assetRows } = await measure(({ timeline }) =>
      timeline.getTimeBuckets(auth, { spaceId, bucketSize: TimeBucketSize.Day, withStacked: true }),
    );

    expect(result).toEqual([day(4), day(3), day(2), day(1)]);
    expect(assetRows).toBeLessThan(MAX_ASSET_ROWS);
  });

  it('counts the Both timeline without testing every asset against the space', async () => {
    const { result, statements } = await measure(({ timeline }) => timeline.getTimeBuckets(auth, both()));

    // The album kept off the space's tab is still on the personal timeline: only the viewer can hide it there.
    expect(result).toEqual([day(8), day(7), day(4), day(3), day(2), day(1)]);
    expectSpaceIdsCollectedOnce(statements);
  });

  it('counts the Spaces view from the assets of the space', async () => {
    const { result, assetRows } = await measure(({ timeline }) =>
      timeline.getTimeBuckets(auth, { ...both(), libraryView: LibraryView.Spaces }),
    );

    expect(result).toEqual([day(7), day(4), day(3), day(2), day(1)]);
    expect(assetRows).toBeLessThan(MAX_ASSET_ROWS);
  });

  it('builds the filter suggestions of a space from the assets of the space', async () => {
    const { result, assetRows } = await measure(({ search }) => search.getFilterSuggestions(auth, { spaceId }));

    expect(result.cameraMakes).toEqual(['Album', 'Contributed', 'Direct', 'Library']);
    expect(assetRows).toBeLessThan(MAX_ASSET_ROWS);
  });

  it('builds the filter suggestions of the Both timeline without testing every asset against the space', async () => {
    const { result, statements } = await measure(({ search }) =>
      search.getFilterSuggestions(auth, { withSharedSpaces: true }),
    );

    expect(result.cameraMakes).toEqual(['Album', 'Contributed', 'Direct', 'Library', 'Own']);
    expectSpaceIdsCollectedOnce(statements);
  });

  it('finds the large files of a space among the assets of the space', async () => {
    const { result, assetRows } = await measure(({ search }) =>
      search.searchLargeAssets(auth, { spaceId, size: 100, minFileSize: 0 }),
    );

    expect(result).toHaveLength(4);
    expect(assetRows).toBeLessThan(MAX_ASSET_ROWS);
  });

  it('lists the tags of a space from the assets of the space', async () => {
    const { result, assetRows } = await measure(({ search }) => search.getTagSuggestions(auth, { spaceId }));

    expect(result.map(({ value }) => value)).toEqual(['In the space']);
    expect(assetRows).toBeLessThan(MAX_ASSET_ROWS);
  });

  it('lists the search options of the Both timeline without testing every asset against the space', async () => {
    const { result, statements } = await measure(({ options }) =>
      options.getSearchOptions(auth, {
        withSharedSpaces: true,
        visibility: AssetVisibility.Timeline,
        dimensions: ['cameras'],
      }),
    );

    expect(result.cameraMakes?.map(({ make }) => make).toSorted()).toEqual([
      'Album',
      'Contributed',
      'Direct',
      'Library',
      'OffTab',
      'Own',
    ]);
    expectSpaceIdsCollectedOnce(statements);
  });

  // The album list and the space's list are both misjudged as a handful of ids. Joined, a cached plan compared every pair
  // of the two and ran over a minute on a 190k-asset space, so the album list has to stay a lookup.
  it.each([
    ['in an album', { isInAlbum: true }, 3],
    ['in no album', { isNotInAlbum: true }, 1],
  ])('looks up the photos %s in a hash', async (_, filter, total) => {
    const { result, statements } = await measure(({ search }) => search.searchStatistics(auth, { spaceId, ...filter }));

    expect(result).toEqual({ total });
    const statement = statements.find((statement) => statement.includes('"album_user"'));
    expect(statement).toMatch(/"asset"\."id" in \(select unnest\(array\([^]+"album_user"[^]+\)\)\)\) is true/);
  });

  // As two lists, Postgres 19 expected them to leave one photo and walked all of a 190k-asset space again for every row
  // it joined. This server is too small to show it, so check that they are one.
  it.each([
    ['in an album', { isInAlbum: true }, 'intersect'],
    ['in no album', { isNotInAlbum: true }, 'except'],
  ])('narrows the space to the photos %s in one list for the suggestions', async (_, filter, operator) => {
    const { statements } = await measure(({ search }) => search.getFilterSuggestions(auth, { spaceId, ...filter }));

    const lists = statements.filter((statement) => /select distinct|^with/i.test(statement));
    expect(lists.length).toBeGreaterThan(0);
    for (const statement of lists) {
      expect(statement).toContain(` ${operator} (select "album_asset"."assetId"`);
      expect(statement.match(/unnest\(array\(/g)).toHaveLength(1);
    }
  });

  // A person's faces or the viewer's favorites leave a few assets to test. Collecting a 60k-asset space first made these
  // reads 10 to 80 times slower.
  it.each([
    ['favorites', () => ({ isFavorite: true })],
    ['a person', () => ({ spacePersonIds: [newUuid()] })],
  ])('does not collect the space for a timeline of %s', async (_, filter) => {
    const { statements } = await measure(({ timeline }) => timeline.getTimeBuckets(auth, { spaceId, ...filter() }));

    expect(statements.filter((statement) => statement.includes('unnest(array('))).toEqual([]);
  });

  // A city leaves a few assets of a large space: 18 ms tested one by one, 1.3 s with the space collected first.
  it.each([
    ['everything', () => ({}), true],
    ['a city', () => ({ city: 'Nowhere' }), false],
    ['a date range', () => ({ takenAfter: new Date('2024-01-02') }), false],
    ['a tag', () => ({ tagIds: [newUuid()] }), false],
  ])('collects the space for the map of %s only when nothing narrows it', async (_, filter, collects) => {
    const { statements } = await measure(({ spaces }) => spaces.getFilteredMapMarkers(auth, { spaceId, ...filter() }));

    expect(statements.some((statement) => statement.includes('unnest(array('))).toBe(collects);
  });

  it('does not collect the space for the suggestions left by a person', async () => {
    const { statements } = await measure(({ search }) =>
      search.getFilterSuggestions(auth, { spaceId, personIds: [newUuid()] }),
    );

    expect(statements.filter((statement) => statement.includes('unnest(array('))).toEqual([]);
  });

  // Each person is checked up to the first matching face, so the list never needs the whole space.
  it('does not collect the space to list its people', async () => {
    const { statements } = await measure(({ search }) => search.getFilterSuggestions(auth, { spaceId }));
    const people = statements.filter((statement) => statement.includes('from "shared_space_person"'));

    expect(people).toHaveLength(1);
    expect(people[0]).not.toContain('unnest(array(');
  });

  // With favorites chosen, only the look for a favorite ignores that filter.
  it('collects the space once for the suggestions left by favorites', async () => {
    const { statements } = await measure(({ search }) =>
      search.getFilterSuggestions(auth, { spaceId, isFavorite: true }),
    );

    expect(statements.filter((statement) => statement.includes('unnest(array('))).toHaveLength(1);
  });

  // With the value as a parameter, a cached plan cannot tell that "not locked" keeps nearly every asset. Where all assets
  // share one visibility it expects a single row, and joins the rest of the query as if there were one.
  describe.each([
    ['a space', () => ({ spaceId }), ['Library']],
    ['the Both timeline', () => ({ withSharedSpaces: true }), ['Library', 'Own']],
  ])('album filter of %s', (_, scope, unfiled) => {
    it.each([
      ['in an album', { isInAlbum: true }, ['Album', 'Contributed', 'Direct']],
      ['in no album', { isNotInAlbum: true }, unfiled],
    ])('lists the suggestions of photos %s, with "not locked" visible to a cached plan', async (_, filter, makes) => {
      const { result, statements } = await measure(({ search }) =>
        search.getFilterSuggestions(auth, { ...scope(), ...filter }),
      );

      expect(result.cameraMakes).toEqual(makes);
      const scoped = statements.filter((statement) => statement.includes('"asset"."visibility" !='));
      expect(scoped.length).toBeGreaterThan(0);
      for (const statement of scoped) {
        expect(statement).toContain(`"asset"."visibility" != 'locked'`);
        expect(statement).not.toContain('"asset"."visibility" != $');
      }
    });
  });

  // Every photo of an album is in an album, so the look for one that is not never stops early.
  it('looks for unfiled photos of an album among the photos of the album', async () => {
    const { result, assetRows, statements } = await measure(({ search }) =>
      search.getFilterSuggestions(auth, { albumId }),
    );

    expect(result).toMatchObject({
      cameraMakes: ['Album', 'Contributed', 'Direct'],
      hasAssetsInAlbum: true,
      hasAssetsNotInAlbum: false,
    });
    expect(assetRows).toBeLessThan(MAX_ASSET_ROWS);
    // The plan that tests every asset on the server only wins on a large one, so check the shape too.
    const probes = statements.filter(
      (statement) =>
        statement.startsWith('select "asset"."id" from "asset"') && statement.includes('"shared_space_member"'),
    );
    expect(probes).toHaveLength(2);
    for (const probe of probes) {
      expect(probe).not.toContain('"asset"."id" in (select "asset"."id" from "asset"');
    }
  });
});
