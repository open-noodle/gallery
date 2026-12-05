import { Kysely, sql } from 'kysely';

// Shared favorites (specs/2026-12-05-shared-favorites-design.md): a member's opt-in to show their own hearts on a
// Space's photos to the other members. Off by default.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`ALTER TABLE "shared_space_member" ADD "shareFavorites" boolean NOT NULL DEFAULT false;`.execute(db);
}

// A fork-only setting with no Immich equivalent to move it back to, so down() drops it (as 1801400000000 does).
export async function down(db: Kysely<any>): Promise<void> {
  await sql`ALTER TABLE "shared_space_member" DROP COLUMN "shareFavorites";`.execute(db);
}
