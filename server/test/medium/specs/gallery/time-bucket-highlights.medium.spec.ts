import { CompiledQuery, DummyDriver, Kysely, KyselyConfig, PostgresQueryCompiler, sql } from 'kysely';
import { AssetOrderBy, AssetType, SharedLinkType, TimeBucketSize } from 'src/enum.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const { Month, Year } = TimeBucketSize;

const setup = async () => {
  const { sut, ctx } = newMediumService(TimelineService, {
    database,
    real: [AccessRepository, AssetRepository, GalleryAssetRepository, PartnerRepository, SharedSpaceRepository],
    mock: [LoggingRepository],
  });
  const { user } = await ctx.newUser();
  const auth = factory.auth({ user: { id: user.id } });
  const add = async (date: string, options: { city?: string; type?: AssetType; createdAt?: string } = {}) => {
    const { city, ...rest } = options;
    const taken = new Date(date.length > 10 ? date : `${date}T12:00:00Z`);
    const { asset } = await ctx.newAsset({ ownerId: user.id, fileCreatedAt: taken, localDateTime: taken, ...rest });
    await ctx.newExif({ assetId: asset.id, city: city ?? null });
    return asset.id;
  };
  const read = (timeBuckets: string[], limit = 12, bucketSize = Month) =>
    sut.getTimeBucketHighlights(auth, { timeBuckets, limit, bucketSize });
  return { sut, ctx, auth, user, add, read };
};

/** Photos spread evenly over the days from 2024 on: six in ten from Tokyo, three from Berlin and one from Amalfi. */
const addMany = (ownerId: string, count: number, dayCount: number) =>
  sql`
    with added as (
      insert into asset ("ownerId", type, "originalPath", "fileCreatedAt", "fileModifiedAt", checksum,
        "originalFileName", "localDateTime", "checksumAlgorithm")
      select ${ownerId}::uuid, 'IMAGE', '/' || i, at, at, decode(md5(${ownerId} || i), 'hex'), i || '.jpg', at, 'sha1'
      from generate_series(1, ${count}::int) i,
        lateral (select timestamptz '2024-01-01' + i * ${dayCount}::int * interval '1 day' / ${count}::int as at) t
      returning id, "originalPath"
    )
    insert into asset_exif ("assetId", city)
    select id, case when substr("originalPath", 2)::int % 10 < 6 then 'Tokyo'
      when substr("originalPath", 2)::int % 10 < 9 then 'Berlin' else 'Amalfi' end
    from added
  `.execute(database);

type PlanNode = {
  'Actual Loops': number;
  'Rows Removed by Filter'?: number;
  'Rows Removed by Join Filter'?: number;
  Plans?: PlanNode[];
};

/** How many rows were read, or compared with another row, for nothing. */
const wastedRows = (node: PlanNode): number =>
  ((node['Rows Removed by Filter'] ?? 0) + (node['Rows Removed by Join Filter'] ?? 0)) * node['Actual Loops'] +
  (node.Plans ?? []).reduce((total, child) => total + wastedRows(child), 0);

const days = (assets: { date: string }[]) => assets.map(({ date }) => Number(date.slice(8)));

describe('getTimeBucketHighlights', () => {
  it('returns every photo of a small month, oldest first', async () => {
    const { add, read } = await setup();
    const late = await add('2024-03-31T23:59:59Z', { type: AssetType.Video });
    const early = await add('2024-03-01T00:00:00Z');
    await add('2024-04-01T00:00:00Z');
    await add('2024-02-29T23:59:59Z');

    const [march, ...others] = await read(['2024-03-01']);

    expect(others).toEqual([]);
    expect(march.timeBucket).toBe('2024-03-01');
    expect(march.assets.map(({ id, date, isVideo }) => ({ id, date, isVideo }))).toEqual([
      { id: early, date: '2024-03-01', isVideo: false },
      { id: late, date: '2024-03-31', isVideo: true },
    ]);
  });

  it('spreads over the days when there are more days than photos asked for', async () => {
    const { add, read } = await setup();
    for (let day = 1; day <= 30; day++) {
      await add(`2024-06-${String(day).padStart(2, '0')}`);
    }

    const [june] = await read(['2024-06-01'], 6);

    expect(days(june.assets)).toEqual([1, 6, 11, 16, 21, 26]);
  });

  it('gives a quiet day its photo beside a busy one, and spreads over the busy day', async () => {
    const { add, read } = await setup();
    await add('2024-07-02');
    const busy: string[] = [];
    for (let minute = 0; minute < 40; minute++) {
      busy.push(await add(`2024-07-20T10:${String(minute).padStart(2, '0')}:00Z`));
    }

    const [july] = await read(['2024-07-01'], 8);

    expect(days(july.assets)).toEqual([2, 20, 20, 20, 20]);
    expect(july.assets.slice(1).map(({ id }) => busy.indexOf(id))).toEqual([0, 10, 20, 30]);
  });

  it('answers several months, and whole years, in one read', async () => {
    const { add, read } = await setup();
    await add('2023-01-05');
    await add('2023-12-05');
    await add('2024-05-05');

    const months = await read(['2024-05-01', '2023-01-01']);
    const [year] = await read(['2023-01-01'], 12, Year);

    expect(months.map(({ timeBucket }) => timeBucket).toSorted()).toEqual(['2023-01-01', '2024-05-01']);
    expect(year.assets.map(({ date }) => date)).toEqual(['2023-01-05', '2023-12-05']);
  });

  it('names the two most common cities', async () => {
    const { add, read } = await setup();
    for (const city of ['Berlin', 'Tokyo', 'Tokyo', 'Amalfi', 'Berlin', 'Tokyo', '', undefined]) {
      await add('2024-08-08', { city });
    }

    const [august] = await read(['2024-08-01'], 1);

    expect(august.places).toEqual(['Tokyo', 'Berlin']);
  });

  it('leaves the places out when they are not wanted', async () => {
    const { sut, auth, add } = await setup();
    const id = await add('2024-08-08', { city: 'Berlin' });

    const [august] = await sut.getTimeBucketHighlights(auth, {
      timeBuckets: ['2024-08-01'],
      bucketSize: Month,
      limit: 3,
      withPlaces: false,
    });

    expect(august).toMatchObject({ places: [], assets: [{ id }] });
  });

  it('names the same cities in a bucket so large that it looks at only some of the photos', async () => {
    const { user, add, read } = await setup();
    // A small month beside it is still read in full.
    await add('2023-02-03', { city: 'Oslo' });
    await addMany(user.id, 4000, 360);

    const years = await read(['2023-01-01', '2024-01-01'], 12, Year);
    const [small, large] = years.toSorted((a, b) => a.timeBucket.localeCompare(b.timeBucket));

    expect(small.places).toEqual(['Oslo']);
    expect(large.places).toEqual(['Tokyo', 'Berlin']);
    expect(large.assets).toHaveLength(12);
  });

  it('does not compare every photo with every day, however few photos Postgres expects', async () => {
    const { user } = await setup();
    await addMany(user.id, 2000, 1000);
    const queries: CompiledQuery[] = [];
    const recording = new Kysely<DB>({
      dialect: {
        createAdapter: () => database.getExecutor().adapter,
        createDriver: () => new DummyDriver(),
        createIntrospector: () => database.introspection,
        createQueryCompiler: () => new PostgresQueryCompiler(),
      },
      log: ({ query }) => void queries.push(query),
    } as KyselyConfig);
    await new GalleryAssetRepository(recording).getTimeBucketHighlights(
      { userIds: [user.id], timeBuckets: ['2024-01-01', '2025-01-01', '2026-01-01'], bucketSize: Year },
      { limit: 12, withPlaces: true },
    );
    expect(queries).toHaveLength(1);

    const plan = await database.transaction().execute(async (tx) => {
      // The join that Postgres takes when it expects a handful of rows, as it does before it has counted a new import.
      await sql`set local enable_hashjoin = off`.execute(tx);
      await sql`set local enable_mergejoin = off`.execute(tx);
      const { sql: text, parameters } = queries[0];
      const { rows } = await tx.executeQuery<{ 'QUERY PLAN': Array<{ Plan: PlanNode }> }>(
        CompiledQuery.raw(`explain (analyze, format json) ${text}`, [...parameters]),
      );
      return rows[0]['QUERY PLAN'][0].Plan;
    });

    // With every photo against every day it is two million.
    expect(wastedRows(plan)).toBeLessThan(100_000);
  });

  it('groups by the date added when the timeline does', async () => {
    const { sut, auth, add } = await setup();
    await add('2001-01-01', { createdAt: '2024-09-17T08:00:00Z' });

    const [september] = await sut.getTimeBucketHighlights(auth, {
      timeBuckets: ['2024-09-01'],
      bucketSize: Month,
      orderBy: AssetOrderBy.CreatedAt,
      limit: 12,
    });

    expect(days(september.assets)).toEqual([17]);
  });

  it.each([
    { showExif: true, places: ['Berlin'] },
    { showExif: false, places: [] },
  ])('shares places through a link only when it shows metadata: $showExif', async ({ showExif, places }) => {
    const { sut, ctx, user, add } = await setup();
    const id = await add('2024-10-10', { city: 'Berlin' });
    const { album } = await ctx.newAlbum({ ownerId: user.id }, [id]);
    const link = { userId: user.id, type: SharedLinkType.Album, albumId: album.id };
    const { sharedLink } = await ctx.newSharedLink(link);
    const auth = factory.auth({ user: { id: user.id }, sharedLink: { ...sharedLink, showExif } });

    const result = await sut.getTimeBucketHighlights(auth, {
      albumId: album.id,
      timeBuckets: ['2024-10-01'],
      bucketSize: Month,
      limit: 12,
    });

    expect(result).toEqual([expect.objectContaining({ places, assets: [expect.objectContaining({ id })] })]);
  });
});
