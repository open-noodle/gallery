import { Kysely, sql } from 'kysely';

// Per-space notification settings and the space producer's watermark
// (specs/2026-12-14-mobile-notifications-design.md, "Server storage"), on the fork table shared_space_member.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`ALTER TABLE "shared_space_member" ADD "notifyNewAssets" boolean NOT NULL DEFAULT true;`.execute(db);
  await sql`ALTER TABLE "shared_space_member" ADD "notifyMutedUntil" timestamp with time zone;`.execute(db);
  await sql`ALTER TABLE "shared_space_member" ADD "notifiedUpTo" timestamp with time zone;`.execute(db);
}

// An older Gallery sends no notifications, so there is nothing to move these settings to.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`ALTER TABLE "shared_space_member" DROP COLUMN "notifiedUpTo";`.execute(db);
  await sql`ALTER TABLE "shared_space_member" DROP COLUMN "notifyMutedUntil";`.execute(db);
  await sql`ALTER TABLE "shared_space_member" DROP COLUMN "notifyNewAssets";`.execute(db);
}
