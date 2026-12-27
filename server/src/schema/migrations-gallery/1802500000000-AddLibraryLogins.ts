import { Kysely, sql } from 'kysely';

// Logins that work in another account's library, and who added each asset
// (specs/2026-12-27-library-logins-design.md).
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "library_login" (
  "userId" uuid NOT NULL,
  "ownerId" uuid NOT NULL,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "library_login_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "library_login_ownerId_fkey" FOREIGN KEY ("ownerId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "library_login_pkey" PRIMARY KEY ("userId"),
  CONSTRAINT "library_login_not_own_check" CHECK ("userId" <> "ownerId")
);`.execute(db);
  await sql`CREATE INDEX "library_login_ownerId_idx" ON "library_login" ("ownerId");`.execute(db);
  await sql`CREATE TABLE "asset_added_by" (
  "assetId" uuid NOT NULL,
  "userId" uuid NOT NULL,
  CONSTRAINT "asset_added_by_assetId_fkey" FOREIGN KEY ("assetId") REFERENCES "asset" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "asset_added_by_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "asset_added_by_pkey" PRIMARY KEY ("assetId")
);`.execute(db);
  await sql`CREATE INDEX "asset_added_by_userId_idx" ON "asset_added_by" ("userId");`.execute(db);
}

// An older Gallery has no place for either fact. The photos stay with the library's owner, who sees all of them; a
// login that worked in that library is an ordinary account again.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE "asset_added_by";`.execute(db);
  await sql`DROP TABLE "library_login";`.execute(db);
}
