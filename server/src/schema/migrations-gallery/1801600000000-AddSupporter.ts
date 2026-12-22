import { Kysely, sql } from 'kysely';

// Supporter programme (specs/2026-12-21-supporter-program-design.md): redeemed supporter keys and each member's
// corner state. Fork tables only. down() drops them: Immich has no column for this data, and the keys also live in
// <media location>/.gallery/supporter-keys.txt, from which a later Gallery restores them.

export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "supporter_key" (
  "keyId" text NOT NULL,
  "key" text NOT NULL,
  "userId" uuid,
  "redeemedAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "supporter_key_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE SET NULL,
  CONSTRAINT "supporter_key_pkey" PRIMARY KEY ("keyId")
);`.execute(db);
  await sql`CREATE INDEX "supporter_key_userId_idx" ON "supporter_key" ("userId");`.execute(db);
  await sql`CREATE TABLE "supporter_view" (
  "userId" uuid NOT NULL,
  "firstSeenAt" timestamp with time zone NOT NULL,
  "notNowAt" timestamp with time zone,
  "design" character varying NOT NULL,
  "flower" smallint NOT NULL,
  "lastOpenedDay" date,
  "lastNudgeAt" timestamp with time zone,
  "gaveSmall" boolean NOT NULL DEFAULT false,
  CONSTRAINT "supporter_view_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "supporter_view_pkey" PRIMARY KEY ("userId")
);`.execute(db);
}

export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE "supporter_view";`.execute(db);
  await sql`DROP TABLE "supporter_key";`.execute(db);
}
