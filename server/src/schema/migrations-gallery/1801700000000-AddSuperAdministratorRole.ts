import { Kysely, sql } from 'kysely';

export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "super_administrator" (
    "userId" uuid PRIMARY KEY,
    "grantedById" uuid,
    "createdAt" timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT "super_administrator_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user"("id") ON DELETE CASCADE
  );`.execute(db);
}

export async function down(db: Kysely<any>): Promise<void> {
  // Earlier builds have no role assignment to move these rows to, and every grant and revocation is already recorded in
  // super_administrator_audit, whose own down() refuses to drop it while it holds rows. Re-grant through the CLI after
  // an upgrade.
  await sql`DROP TABLE IF EXISTS "super_administrator";`.execute(db);
}
