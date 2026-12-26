import { Kysely, sql } from 'kysely';

// Films: how far each one is (specs/2026-12-25-films-design.md).
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "film" (
  "id" uuid NOT NULL DEFAULT uuid_generate_v4(),
  "ownerId" uuid NOT NULL,
  "title" character varying NOT NULL DEFAULT '',
  "status" character varying NOT NULL DEFAULT 'making',
  "assetId" uuid,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "film_ownerId_fkey" FOREIGN KEY ("ownerId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "film_assetId_fkey" FOREIGN KEY ("assetId") REFERENCES "asset" ("id") ON UPDATE CASCADE ON DELETE SET NULL,
  CONSTRAINT "film_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "film_ownerId_idx" ON "film" ("ownerId");`.execute(db);
  await sql`CREATE INDEX "film_assetId_idx" ON "film" ("assetId");`.execute(db);
}

// Finished films are videos in the library and stay. All that goes is how far the unfinished ones were.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE "film";`.execute(db);
}
