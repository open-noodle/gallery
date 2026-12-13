import { Kysely, sql } from 'kysely';

export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "super_administrator" (
    "userId" uuid PRIMARY KEY,
    "grantedById" uuid,
    "createdAt" timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT "super_administrator_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user"("id") ON DELETE CASCADE
  );`.execute(db);
  await sql`CREATE TABLE "super_administrator_activity" (
    "id" uuid PRIMARY KEY DEFAULT uuid_generate_v4(),
    "actorId" uuid NOT NULL,
    "ownerId" uuid,
    "targetId" uuid,
    "operation" text NOT NULL,
    "details" jsonb,
    "createdAt" timestamptz NOT NULL DEFAULT now()
  );`.execute(db);
  await sql`CREATE INDEX "super_administrator_activity_createdAt_idx" ON "super_administrator_activity" ("createdAt");`.execute(
    db,
  );
}

export async function down(db: Kysely<any>): Promise<void> {
  // Earlier builds have no home for role assignments or the audit ledger. Refuse while the ledger holds rows so the
  // operator exports it first; the role is re-granted through the CLI after an upgrade.
  await sql`DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM "super_administrator_activity") THEN
      RAISE EXCEPTION 'Export and clear super_administrator_activity before downgrading';
    END IF;
  END $$;`.execute(db);
  await sql`DROP TABLE "super_administrator_activity", "super_administrator";`.execute(db);
}
