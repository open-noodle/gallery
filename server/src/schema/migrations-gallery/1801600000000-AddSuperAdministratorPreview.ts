import { Kysely, sql } from 'kysely';

export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "super_administrator_context" (
    "sessionId" uuid PRIMARY KEY,
    "actorId" uuid NOT NULL,
    "tokenHash" text NOT NULL,
    "expiresAt" timestamptz NOT NULL
  );`.execute(db);
  await sql`CREATE TABLE "super_administrator_audit" (
    "id" uuid PRIMARY KEY DEFAULT uuid_generate_v4(),
    "actorId" uuid NOT NULL,
    "ownerId" uuid,
    "assetId" uuid,
    "operation" text NOT NULL,
    "createdAt" timestamptz NOT NULL DEFAULT now()
  );`.execute(db);
}

export async function down(db: Kysely<any>): Promise<void> {
  // The old version has no audit destination. Preserve the ledger until the operator exports it.
  await sql`DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM "super_administrator_audit") THEN
      RAISE EXCEPTION 'Export and clear super_administrator_audit before downgrading';
    END IF;
  END $$;`.execute(db);
  await sql`DROP TABLE "super_administrator_audit", "super_administrator_context";`.execute(db);
}
