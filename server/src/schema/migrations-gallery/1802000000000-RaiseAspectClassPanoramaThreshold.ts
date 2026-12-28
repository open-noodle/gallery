import { Kysely, sql } from 'kysely';

// Moves the panorama boundary of asset_aspectClass_idx from 2:1 to 2.5:1 for both orientations
// (specs/2026-11-06-aspect-ratio-filter-design.md, "Classes"). Phone screens reach about 2.45:1, so at 2:1 every
// phone screenshot was a tall panorama. The class lives only in the index, so up() and down() rebuild it and
// rewrite its override row; no data moves. The expressions are written out in full because a migration must not
// follow later edits of src/gallery/utils/aspect-class-sql.ts.
const panoramaAt = (condition: string) =>
  `(CASE WHEN "width" IS NULL OR "height" IS NULL THEN NULL WHEN "width" <= 0 OR "height" <= 0 THEN NULL ` +
  `WHEN 50 * GREATEST("width"::bigint, "height"::bigint) <= 51 * LEAST("width"::bigint, "height"::bigint) THEN 'square' ` +
  `WHEN ${condition} THEN CASE WHEN "width" > "height" THEN 'panorama-wide' ELSE 'panorama-tall' END ` +
  `WHEN "width" > "height" THEN 'landscape' ELSE 'portrait' END)`;

const NEW_EXPRESSION = panoramaAt(
  '2 * GREATEST("width"::bigint, "height"::bigint) >= 5 * LEAST("width"::bigint, "height"::bigint)',
);
const OLD_EXPRESSION = panoramaAt(
  'GREATEST("width"::bigint, "height"::bigint) >= 2 * LEAST("width"::bigint, "height"::bigint)',
);

const createIndex = (expression: string) => `CREATE INDEX "asset_aspectClass_idx" ON "asset" (${expression});`;

const rebuild = async (db: Kysely<any>, expression: string) => {
  await sql`DROP INDEX IF EXISTS "asset_aspectClass_idx";`.execute(db);
  await sql.raw(createIndex(expression)).execute(db);
  // A SQL literal, as 1800800000000 writes it: bound as a parameter, the driver encoded the JSON text a second
  // time and stored a jsonb string instead of the object sql-tools compares against.
  const value = JSON.stringify({ type: 'index', name: 'asset_aspectClass_idx', sql: createIndex(expression) });
  await sql
    .raw(
      `INSERT INTO "migration_overrides" ("name", "value") VALUES ('index_asset_aspectClass_idx', '${value.replaceAll("'", "''")}'::jsonb) ` +
        `ON CONFLICT ("name") DO UPDATE SET "value" = EXCLUDED."value";`,
    )
    .execute(db);
  await sql`ANALYZE "asset";`.execute(db);
};

export async function up(db: Kysely<any>): Promise<void> {
  await rebuild(db, NEW_EXPRESSION);
}

export async function down(db: Kysely<any>): Promise<void> {
  await rebuild(db, OLD_EXPRESSION);
}
