import { DummyDriver, Kysely, PostgresAdapter, PostgresIntrospector, PostgresQueryCompiler } from 'kysely';
import { TransactionHandle } from 'src/database.js';
import { GallerySyncRepository } from 'src/gallery/repositories/gallery-sync.repository.js';
import { DB } from 'src/schema/index.js';

const offlineDatabase = new Kysely<DB>({
  dialect: {
    createAdapter: () => new PostgresAdapter(),
    createDriver: () => new DummyDriver(),
    createIntrospector: (db) => new PostgresIntrospector(db),
    createQueryCompiler: () => new PostgresQueryCompiler(),
  },
});

// Every builder entry point fails; `dynamic` only builds table and column references.
const pool = new Proxy({} as Kysely<DB>, {
  get: (_, key) => {
    if (key === 'dynamic') {
      return offlineDatabase.dynamic;
    }
    throw new Error(`Reads \`this.db.${String(key)}\` instead of the stream transaction`);
  },
});

const id = '00000000-0000-4000-8000-000000000000';
const trx = { unwrap: () => offlineDatabase } as unknown as TransactionHandle;
const options = {
  trx,
  nowId: id,
  userId: id,
  afterCreateId: id,
  beforeUpdateId: id,
  afterUpdateId: id,
  ack: { updateId: id },
};

// The sync stream is one repeatable-read transaction (immich-32820). A query on the pool type-checks and returns rows,
// but from another snapshot.
const repository = new GallerySyncRepository(pool);
const streams = Object.entries(repository).filter(([name]) => name !== 'db');
const methods = streams.flatMap(([name, stream]) =>
  Object.getOwnPropertyNames(Object.getPrototypeOf(stream))
    .filter((method) => method !== 'constructor' && !method.startsWith('cleanup'))
    .map((method) => ({ name, method, stream })),
);

describe(GallerySyncRepository.name, () => {
  it('lists every stream', () => {
    expect(streams).toHaveLength(18);
    expect(methods.length).toBeGreaterThan(40);
  });

  it.each(methods)('$name $method reads through the stream transaction', async ({ stream, method }) => {
    const result = stream[method](options, method === 'getUpdates' ? { updateId: id } : id, id);
    await (Symbol.asyncIterator in result ? result.return?.() : result);
  });
});
