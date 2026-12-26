import { Kysely, sql } from 'kysely';

// Creations: rules, and what they suggest (specs/2026-12-24-creations-design.md).
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "creation_rule" (
  "id" uuid NOT NULL DEFAULT uuid_generate_v4(),
  "ownerId" uuid NOT NULL,
  "fixedKey" character varying,
  "name" character varying NOT NULL DEFAULT '',
  "when" character varying NOT NULL,
  "personId" uuid,
  "words" character varying,
  "make" character varying NOT NULL,
  "look" character varying NOT NULL,
  "often" character varying NOT NULL,
  "isEnabled" boolean NOT NULL DEFAULT true,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "creation_rule_ownerId_fkey" FOREIGN KEY ("ownerId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "creation_rule_ownerId_fixedKey_uq" UNIQUE ("ownerId", "fixedKey"),
  CONSTRAINT "creation_rule_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE TABLE "creation" (
  "id" uuid NOT NULL DEFAULT uuid_generate_v4(),
  "ownerId" uuid NOT NULL,
  "ruleId" uuid,
  "when" character varying NOT NULL,
  "make" character varying NOT NULL,
  "look" character varying NOT NULL,
  "place" character varying,
  "status" character varying NOT NULL DEFAULT 'open',
  "savedAssetId" uuid,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "creation_ownerId_fkey" FOREIGN KEY ("ownerId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "creation_ruleId_fkey" FOREIGN KEY ("ruleId") REFERENCES "creation_rule" ("id") ON UPDATE NO ACTION ON DELETE SET NULL,
  CONSTRAINT "creation_savedAssetId_fkey" FOREIGN KEY ("savedAssetId") REFERENCES "asset" ("id") ON UPDATE CASCADE ON DELETE SET NULL,
  CONSTRAINT "creation_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "creation_ownerId_idx" ON "creation" ("ownerId");`.execute(db);
  await sql`CREATE INDEX "creation_ruleId_idx" ON "creation" ("ruleId");`.execute(db);
  await sql`CREATE INDEX "creation_savedAssetId_idx" ON "creation" ("savedAssetId");`.execute(db);
  await sql`CREATE TABLE "creation_asset" (
  "creationId" uuid NOT NULL,
  "assetId" uuid NOT NULL,
  "position" smallint NOT NULL,
  CONSTRAINT "creation_asset_creationId_fkey" FOREIGN KEY ("creationId") REFERENCES "creation" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "creation_asset_assetId_fkey" FOREIGN KEY ("assetId") REFERENCES "asset" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "creation_asset_pkey" PRIMARY KEY ("creationId", "assetId")
);`.execute(db);
  await sql`CREATE INDEX "creation_asset_assetId_idx" ON "creation_asset" ("assetId");`.execute(db);
}

// An older Gallery and Immich have nowhere to keep rules or suggestions. Saved creations are photos in the library and
// stay; the rules somebody wrote are lost.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE "creation_asset";`.execute(db);
  await sql`DROP TABLE "creation";`.execute(db);
  await sql`DROP TABLE "creation_rule";`.execute(db);
}
