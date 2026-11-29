import { Kysely, sql } from 'kysely';

// Family trees: ids stay taken by the tree that first used them (specs/2026-11-29-family-trees-design.md).
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "family_used_id" (
  "id" uuid NOT NULL,
  "treeId" uuid NOT NULL,
  CONSTRAINT "family_used_id_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`INSERT INTO "family_used_id" ("id", "treeId")
    SELECT "id", "treeId" FROM "family_member"
    UNION ALL
    SELECT "id", "treeId" FROM "family_partnership"
    ON CONFLICT DO NOTHING`.execute(db);
}

// The rows only record which ids were used; the people and partnerships themselves are in their own tables.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE "family_used_id";`.execute(db);
}
