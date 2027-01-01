import { schemaFromCode } from '@immich/sql-tools';
import {
  DummyDriver,
  Kysely,
  PostgresAdapter,
  PostgresIntrospector,
  PostgresQueryCompiler,
  type CompiledQuery,
} from 'kysely';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import 'src/schema/index.js';
import { down, up } from 'src/schema/migrations-gallery/1800300000000-AddSpacePersonAutoAdd.js';

it('executes each Space person override exactly as declared and removes it on both rollback paths', async () => {
  const queries: CompiledQuery[] = [];
  const db = new Kysely({
    dialect: {
      createAdapter: () => new PostgresAdapter(),
      createDriver: () => new DummyDriver(),
      createIntrospector: (connection) => new PostgresIntrospector(connection),
      createQueryCompiler: () => new PostgresQueryCompiler(),
    },
    log: (event) => {
      if (event.level === 'query') {
        queries.push(event.query);
      }
    },
  });
  try {
    await up(db);
    const forward = queries.splice(0);
    await down(db);
    const revert = readFileSync(join(process.cwd(), '../scripts/revert-to-immich.sql'), 'utf8');
    const { overrides } = schemaFromCode({ overrides: true, namingStrategy: 'default' });
    const expected = overrides.filter(({ name }) => /^(index|trigger|function)_space_person_/.test(name));
    const inserts = forward.filter((query) => query.sql.startsWith('INSERT INTO "migration_overrides"'));
    expect(expected.length).toBeGreaterThan(0);
    expect(inserts).toHaveLength(expected.length);
    for (const { name, value } of expected) {
      const insert = inserts.find((query) => query.parameters[0] === name);
      expect(JSON.parse(String(insert?.parameters[1])), name).toEqual(value);
      expect(forward.map(({ sql }) => sql)).toContain(value.sql);
      expect(
        queries.some(({ sql }) => sql.includes(`'${name}'`)),
        name,
      ).toBe(true);
      expect(revert).toContain(`'${name}'`);
    }
  } finally {
    await db.destroy();
  }
});
