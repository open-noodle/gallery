// Fork test: the stored aspect class must be the same expression in the schema helper, the newest migration and
// its override row, or PostgreSQL stops using asset_aspectClass_idx and the schema check reports drift.
import { DummyDriver, Kysely, PostgresAdapter, PostgresIntrospector, PostgresQueryCompiler } from 'kysely';
import { describe, expect, it } from 'vitest';
import { ASPECT_CLASS_SQL } from 'src/gallery/utils/aspect-class-sql.js';
import * as addIndex from 'src/schema/migrations-gallery/1800800000000-AddAssetAspectClassIndex.js';
import * as raiseThreshold from 'src/schema/migrations-gallery/1802000000000-RaiseAspectClassPanoramaThreshold.js';

type Migration = { up: (db: Kysely<any>) => Promise<void>; down: (db: Kysely<any>) => Promise<void> };

/** Runs a migration step against a driver that executes nothing and returns every statement with its parameters. */
const record = async (step: (db: Kysely<any>) => Promise<void>) => {
  const statements: Array<{ sql: string; parameters: readonly unknown[] }> = [];
  const db = new Kysely<any>({
    dialect: {
      createAdapter: () => new PostgresAdapter(),
      createDriver: () => new DummyDriver(),
      createIntrospector: (kysely) => new PostgresIntrospector(kysely),
      createQueryCompiler: () => new PostgresQueryCompiler(),
    },
    log: (event) => {
      if (event.level === 'query') {
        statements.push({ sql: event.query.sql, parameters: event.query.parameters });
      }
    },
  });
  await step(db);
  return statements;
};

const createIndex = (expression: string) => `CREATE INDEX "asset_aspectClass_idx" ON "asset" (${expression});`;

const indexStatement = async (step: Migration['up']) => {
  const statements = await record(step);
  const create = statements.find(({ sql }) => sql.startsWith('CREATE INDEX "asset_aspectClass_idx"'));
  expect(create).toBeDefined();
  return { statements, create: create!.sql };
};

const overrideSql = (statements: Array<{ sql: string; parameters: readonly unknown[] }>) => {
  const upsert = statements.find(({ sql }) => sql.includes('"migration_overrides"'));
  expect(upsert).toBeDefined();
  const value = JSON.parse(String(upsert!.parameters[0])) as { type: string; name: string; sql: string };
  expect(value.type).toBe('index');
  expect(value.name).toBe('asset_aspectClass_idx');
  return value.sql;
};

describe('aspect class expression', () => {
  it('marks a panorama at 2.5:1 for both orientations', () => {
    expect(ASPECT_CLASS_SQL).toContain(
      `WHEN 2 * GREATEST("width"::bigint, "height"::bigint) >= 5 * LEAST("width"::bigint, "height"::bigint) THEN CASE WHEN "width" > "height" THEN 'panorama-wide' ELSE 'panorama-tall' END`,
    );
    expect(ASPECT_CLASS_SQL).not.toContain('>= 2 * LEAST');
  });
});

describe('1802000000000-RaiseAspectClassPanoramaThreshold', () => {
  const migration: Migration = raiseThreshold;

  it('up() builds the index from exactly the schema expression and records it as the override', async () => {
    const { statements, create } = await indexStatement(migration.up);

    expect(statements[0].sql).toContain('DROP INDEX IF EXISTS "asset_aspectClass_idx"');
    expect(create).toBe(createIndex(ASPECT_CLASS_SQL));
    expect(overrideSql(statements)).toBe(createIndex(ASPECT_CLASS_SQL));
    expect(statements.at(-1)!.sql).toContain('ANALYZE "asset"');
  });

  it('down() restores exactly the index and override of 1800800000000-AddAssetAspectClassIndex', async () => {
    const original = await indexStatement(addIndex.up);
    const restored = await indexStatement(migration.down);

    expect(restored.create).toBe(original.create);
    expect(overrideSql(restored.statements)).toBe(original.create);
    expect(restored.create).toContain('WHEN GREATEST("width"::bigint, "height"::bigint) >= 2 * LEAST(');
  });
});
