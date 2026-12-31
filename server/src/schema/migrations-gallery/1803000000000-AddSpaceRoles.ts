import { Kysely, sql } from 'kysely';

// Proof of concept: custom space roles, per-member delegation, and who trashed another member's photo.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "shared_space_role" (
  "id" uuid NOT NULL DEFAULT uuid_generate_v4(),
  "spaceId" uuid NOT NULL,
  "name" text NOT NULL,
  "capabilities" text[] NOT NULL DEFAULT '{}',
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "shared_space_role_spaceId_fkey" FOREIGN KEY ("spaceId") REFERENCES "shared_space" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "shared_space_role_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "shared_space_role_spaceId_idx" ON "shared_space_role" ("spaceId");`.execute(db);
  await sql`ALTER TABLE "shared_space_member" ADD "roleId" uuid;`.execute(db);
  // Existing members already let editors edit their photos (#734), so that delegation starts on. Trash starts off.
  await sql`ALTER TABLE "shared_space_member" ADD "delegates" text[] NOT NULL DEFAULT '{asset.edit}';`.execute(db);
  await sql`ALTER TABLE "shared_space_member" ADD CONSTRAINT "shared_space_member_roleId_fkey" FOREIGN KEY ("roleId") REFERENCES "shared_space_role" ("id") ON UPDATE NO ACTION ON DELETE SET NULL;`.execute(
    db,
  );
  await sql`CREATE INDEX "shared_space_member_roleId_idx" ON "shared_space_member" ("roleId");`.execute(db);
  await sql`CREATE TABLE "asset_delegated_trash" (
  "assetId" uuid NOT NULL,
  "trashedById" uuid NOT NULL,
  "deletedAt" timestamp with time zone NOT NULL,
  CONSTRAINT "asset_delegated_trash_assetId_fkey" FOREIGN KEY ("assetId") REFERENCES "asset" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "asset_delegated_trash_trashedById_fkey" FOREIGN KEY ("trashedById") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "asset_delegated_trash_pkey" PRIMARY KEY ("assetId")
);`.execute(db);
  await sql`CREATE INDEX "asset_delegated_trash_trashedById_idx" ON "asset_delegated_trash" ("trashedById");`.execute(
    db,
  );
}

// `role` already holds the closest built-in role for every member, so dropping the custom roles needs no data move.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE "asset_delegated_trash";`.execute(db);
  await sql`ALTER TABLE "shared_space_member" DROP COLUMN "delegates";`.execute(db);
  await sql`ALTER TABLE "shared_space_member" DROP COLUMN "roleId";`.execute(db);
  await sql`DROP TABLE "shared_space_role";`.execute(db);
}
