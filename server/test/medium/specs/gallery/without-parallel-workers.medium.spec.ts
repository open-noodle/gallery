import { CompiledQuery, DatabaseConnection, Driver, Kysely, sql } from 'kysely';
import { AssetVisibility } from 'src/enum.js';
import { searchOptionsDimensions } from 'src/gallery/dtos/search.dto.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { DB } from 'src/schema/index.js';
import { getKyselyConfig } from 'src/utils/database.js';
import { newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

// #1639: on Postgres 19 the lists of the filter panel, run at once with parallel workers, need more shared memory than
// the database container has. The failure takes a large library, so check the setting each statement is planned under.

const SETTING = 'max_parallel_workers_per_gather';

let db: Kysely<DB>;
let planned: Array<{ statement: string; workers: string }>;

/** Asks each connection for the setting right before a select runs on it. */
const recordSetting = (connection: DatabaseConnection): DatabaseConnection => ({
  executeQuery: async (query) => {
    if (/^(select|\s*with)\b/i.test(query.sql)) {
      const { rows } = await connection.executeQuery<Record<string, string>>(CompiledQuery.raw(`SHOW ${SETTING}`));
      planned.push({ statement: query.sql, workers: rows[0][SETTING] });
    }
    return connection.executeQuery(query);
  },
  streamQuery: (query, chunkSize) => connection.streamQuery(query, chunkSize),
});

const recordingDriver = (driver: Driver): Driver => {
  const inner = new WeakMap<DatabaseConnection, DatabaseConnection>();
  return {
    init: () => driver.init(),
    destroy: () => driver.destroy(),
    acquireConnection: async () => {
      const connection = await driver.acquireConnection();
      const recorder = recordSetting(connection);
      inner.set(recorder, connection);
      return recorder;
    },
    releaseConnection: (connection) => driver.releaseConnection(inner.get(connection)!),
    beginTransaction: (connection, settings) => driver.beginTransaction(inner.get(connection)!, settings),
    commitTransaction: (connection) => driver.commitTransaction(inner.get(connection)!),
    rollbackTransaction: (connection) => driver.rollbackTransaction(inner.get(connection)!),
  };
};

beforeAll(async () => {
  const plain = await getKyselyDB();
  const { rows } = await sql<{ name: string }>`SELECT current_database() AS name`.execute(plain);
  await plain.destroy();
  const url = new URL(process.env.IMMICH_TEST_POSTGRES_URL!);
  url.pathname = `/${rows[0].name}`;
  const { dialect, ...config } = getKyselyConfig({ connectionType: 'url', url: url.href });
  db = new Kysely<DB>({
    ...config,
    dialect: {
      createAdapter: () => dialect.createAdapter(),
      createDriver: () => recordingDriver(dialect.createDriver()),
      createIntrospector: (db) => dialect.createIntrospector(db),
      createQueryCompiler: () => dialect.createQueryCompiler(),
    },
  });
});

afterAll(() => db.destroy());

beforeEach(() => {
  planned = [];
});

const expectNoWorkers = () => {
  expect(planned.length).toBeGreaterThan(0);
  expect(planned.filter(({ workers }) => workers !== '0')).toEqual([]);
};

const scopes = {
  'own photos': {},
  'a space': { spaceId: newUuid() },
  'own photos and spaces': { timelineSpaceIds: [newUuid()] },
};

// Every public read of the repository, so that a new list is covered too.
const reads = Object.getOwnPropertyNames(FilterSuggestionRepository.prototype).filter(
  (name) => name.startsWith('get') && !name.startsWith('getFiltered'),
) as Array<'getCountries'>;

describe('reads that run many at once get no parallel workers', () => {
  describe.each(Object.entries(scopes))('%s', (_, scope) => {
    it.each(reads)('%s', async (read) => {
      await new FilterSuggestionRepository(db)[read]([newUuid()], scope);
      expectNoWorkers();
    });

    it('search options', async () => {
      const userId = newUuid();
      const timeline = { userIds: [userId], visibility: AssetVisibility.Timeline, ...scope };
      await new SmartFacetRepository(db).getSearchOptions({
        mode: 'browse',
        // The availability probes stop at their first match.
        dimensions: searchOptionsDimensions.filter((dimension) => dimension !== 'availability'),
        callerId: userId,
        timeline,
        favorites: timeline,
        untagged: false,
      });
      expectNoWorkers();
    });
  });

  it('album names of the command palette', async () => {
    const albums = new SpaceAlbumRepository(db);
    await Promise.all([albums.getOwnedNames(newUuid()), albums.getSharedNames(newUuid())]);
    expectNoWorkers();
  });

  it('gives the connection back with its workers', async () => {
    const before = await sql<Record<string, string>>`SHOW ${sql.raw(SETTING)}`.execute(db);
    await new FilterSuggestionRepository(db).getFilterSuggestions([newUuid()], {});
    const after = await Promise.all(
      Array.from({ length: 10 }, () => sql<Record<string, string>>`SHOW ${sql.raw(SETTING)}`.execute(db)),
    );
    expect(before.rows[0][SETTING]).not.toBe('0');
    expect(after.map(({ rows }) => rows[0][SETTING])).toEqual(after.map(() => before.rows[0][SETTING]));
  });
});
