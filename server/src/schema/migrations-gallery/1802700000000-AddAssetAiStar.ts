import { Kysely, sql } from 'kysely';

// The photos a model picked as the best (specs/2026-12-27-ai-stars-design.md).
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "asset_ai_star" (
  "assetId" uuid NOT NULL,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "asset_ai_star_assetId_fkey" FOREIGN KEY ("assetId") REFERENCES "asset" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "asset_ai_star_pkey" PRIMARY KEY ("assetId")
);`.execute(db);
}

// An older Gallery has no place for a model's picks, and a person's favorites must not receive them.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE "asset_ai_star";`.execute(db);
}
