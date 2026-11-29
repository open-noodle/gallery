import { Kysely, sql } from 'kysely';

// Family trees (specs/2026-11-29-family-trees-design.md).
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE TABLE "family_tree" (
  "id" uuid NOT NULL DEFAULT uuid_generate_v4(),
  "name" character varying NOT NULL,
  "ownerId" uuid,
  "revision" integer NOT NULL DEFAULT 0,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  "updatedAt" timestamp with time zone NOT NULL DEFAULT now(),
  "updateId" uuid NOT NULL DEFAULT immich_uuid_v7(),
  CONSTRAINT "family_tree_ownerId_fkey" FOREIGN KEY ("ownerId") REFERENCES "user" ("id") ON UPDATE NO ACTION ON DELETE SET NULL,
  CONSTRAINT "family_tree_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "family_tree_ownerId_idx" ON "family_tree" ("ownerId");`.execute(db);
  await sql`CREATE INDEX "family_tree_updateId_idx" ON "family_tree" ("updateId");`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "family_tree_updatedAt"
  BEFORE UPDATE ON "family_tree"
  FOR EACH ROW
  EXECUTE FUNCTION updated_at();`.execute(db);
  await sql`CREATE TABLE "family_member" (
  "id" uuid NOT NULL DEFAULT uuid_generate_v4(),
  "treeId" uuid NOT NULL,
  "name" character varying NOT NULL DEFAULT '',
  "isPlaceholder" boolean NOT NULL DEFAULT false,
  "born" character varying,
  "died" character varying,
  "bornApprox" boolean NOT NULL DEFAULT false,
  "diedApprox" boolean NOT NULL DEFAULT false,
  "isDeceased" boolean NOT NULL DEFAULT false,
  "notes" text NOT NULL DEFAULT '',
  "version" integer NOT NULL DEFAULT 0,
  CONSTRAINT "family_member_treeId_fkey" FOREIGN KEY ("treeId") REFERENCES "family_tree" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_member_treeId_id_uq" UNIQUE ("treeId", "id"),
  CONSTRAINT "family_member_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE TABLE "family_member_photo" (
  "memberId" uuid NOT NULL,
  "identityId" uuid,
  "linkedById" uuid,
  "viaSpace" boolean NOT NULL,
  "spaceId" uuid,
  CONSTRAINT "family_member_photo_memberId_fkey" FOREIGN KEY ("memberId") REFERENCES "family_member" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_member_photo_identityId_fkey" FOREIGN KEY ("identityId") REFERENCES "face_identity" ("id") ON UPDATE NO ACTION ON DELETE SET NULL,
  CONSTRAINT "family_member_photo_linkedById_fkey" FOREIGN KEY ("linkedById") REFERENCES "user" ("id") ON UPDATE NO ACTION ON DELETE SET NULL,
  CONSTRAINT "family_member_photo_spaceId_fkey" FOREIGN KEY ("spaceId") REFERENCES "shared_space" ("id") ON UPDATE NO ACTION ON DELETE SET NULL,
  CONSTRAINT "family_member_photo_pkey" PRIMARY KEY ("memberId")
);`.execute(db);
  await sql`CREATE INDEX "family_member_photo_identityId_idx" ON "family_member_photo" ("identityId");`.execute(db);
  await sql`CREATE TABLE "family_self" (
  "userId" uuid NOT NULL,
  "identityId" uuid NOT NULL,
  "viaSpace" boolean NOT NULL,
  "spaceId" uuid,
  CONSTRAINT "family_self_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_self_identityId_fkey" FOREIGN KEY ("identityId") REFERENCES "face_identity" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_self_spaceId_fkey" FOREIGN KEY ("spaceId") REFERENCES "shared_space" ("id") ON UPDATE NO ACTION ON DELETE SET NULL,
  CONSTRAINT "family_self_pkey" PRIMARY KEY ("userId")
);`.execute(db);
  await sql`CREATE INDEX "family_self_identityId_idx" ON "family_self" ("identityId");`.execute(db);
  await sql`CREATE TABLE "family_tree_change" (
  "id" uuid NOT NULL DEFAULT uuid_generate_v4(),
  "treeId" uuid NOT NULL,
  "actorId" uuid NOT NULL,
  "revision" integer NOT NULL,
  "inverse" jsonb NOT NULL,
  "touched" jsonb NOT NULL,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "family_tree_change_treeId_fkey" FOREIGN KEY ("treeId") REFERENCES "family_tree" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_tree_change_actorId_fkey" FOREIGN KEY ("actorId") REFERENCES "user" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_tree_change_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "family_tree_change_treeId_idx" ON "family_tree_change" ("treeId");`.execute(db);
  await sql`CREATE TABLE "family_tree_change_photo" (
  "changeId" uuid NOT NULL,
  "memberId" uuid NOT NULL,
  "identityId" uuid NOT NULL,
  "linkedById" uuid,
  "viaSpace" boolean NOT NULL,
  "spaceId" uuid,
  CONSTRAINT "family_tree_change_photo_changeId_fkey" FOREIGN KEY ("changeId") REFERENCES "family_tree_change" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_tree_change_photo_identityId_fkey" FOREIGN KEY ("identityId") REFERENCES "face_identity" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_tree_change_photo_linkedById_fkey" FOREIGN KEY ("linkedById") REFERENCES "user" ("id") ON UPDATE NO ACTION ON DELETE SET NULL,
  CONSTRAINT "family_tree_change_photo_spaceId_fkey" FOREIGN KEY ("spaceId") REFERENCES "shared_space" ("id") ON UPDATE NO ACTION ON DELETE SET NULL,
  CONSTRAINT "family_tree_change_photo_pkey" PRIMARY KEY ("changeId", "memberId")
);`.execute(db);
  await sql`CREATE INDEX "family_tree_change_photo_identityId_idx" ON "family_tree_change_photo" ("identityId");`.execute(
    db,
  );
  await sql`CREATE TABLE "family_tree_space" (
  "treeId" uuid NOT NULL,
  "spaceId" uuid NOT NULL,
  "addedById" uuid,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "family_tree_space_treeId_fkey" FOREIGN KEY ("treeId") REFERENCES "family_tree" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_tree_space_spaceId_fkey" FOREIGN KEY ("spaceId") REFERENCES "shared_space" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_tree_space_addedById_fkey" FOREIGN KEY ("addedById") REFERENCES "user" ("id") ON UPDATE NO ACTION ON DELETE SET NULL,
  CONSTRAINT "family_tree_space_pkey" PRIMARY KEY ("treeId", "spaceId")
);`.execute(db);
  await sql`CREATE INDEX "family_tree_space_spaceId_idx" ON "family_tree_space" ("spaceId");`.execute(db);
  await sql`CREATE INDEX "family_tree_space_addedById_idx" ON "family_tree_space" ("addedById");`.execute(db);
  await sql`CREATE TABLE "family_tree_user" (
  "treeId" uuid NOT NULL,
  "userId" uuid NOT NULL,
  "role" character varying NOT NULL,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "family_tree_user_treeId_fkey" FOREIGN KEY ("treeId") REFERENCES "family_tree" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_tree_user_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_tree_user_pkey" PRIMARY KEY ("treeId", "userId")
);`.execute(db);
  await sql`CREATE INDEX "family_tree_user_userId_idx" ON "family_tree_user" ("userId");`.execute(db);
  await sql`CREATE TABLE "family_member_portrait" (
  "memberId" uuid NOT NULL,
  "data" bytea NOT NULL,
  "contentType" character varying NOT NULL,
  "checksum" character varying NOT NULL,
  "updatedAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "family_member_portrait_memberId_fkey" FOREIGN KEY ("memberId") REFERENCES "family_member" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_member_portrait_pkey" PRIMARY KEY ("memberId")
);`.execute(db);
  await sql`CREATE TABLE "family_member_sync" (
  "id" uuid NOT NULL DEFAULT uuid_generate_v4(),
  "memberAId" uuid NOT NULL,
  "memberBId" uuid NOT NULL,
  "linkedById" uuid NOT NULL,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "family_member_sync_memberAId_fkey" FOREIGN KEY ("memberAId") REFERENCES "family_member" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_member_sync_memberBId_fkey" FOREIGN KEY ("memberBId") REFERENCES "family_member" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_member_sync_linkedById_fkey" FOREIGN KEY ("linkedById") REFERENCES "user" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_member_sync_memberAId_memberBId_uq" UNIQUE ("memberAId", "memberBId"),
  CONSTRAINT "family_member_sync_order_chk" CHECK ("memberAId" < "memberBId"),
  CONSTRAINT "family_member_sync_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "family_member_sync_memberBId_idx" ON "family_member_sync" ("memberBId");`.execute(db);
  await sql`CREATE INDEX "family_member_sync_linkedById_idx" ON "family_member_sync" ("linkedById");`.execute(db);
  await sql`CREATE TABLE "family_parent" (
  "treeId" uuid NOT NULL,
  "childId" uuid NOT NULL,
  "parentId" uuid NOT NULL,
  "kind" character varying,
  "isMain" boolean NOT NULL,
  "sortOrder" integer NOT NULL DEFAULT 0,
  "version" integer NOT NULL DEFAULT 0,
  CONSTRAINT "family_parent_treeId_fkey" FOREIGN KEY ("treeId") REFERENCES "family_tree" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_parent_treeId_parentId_fkey" FOREIGN KEY ("treeId", "parentId") REFERENCES "family_member" ("treeId", "id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_parent_treeId_childId_fkey" FOREIGN KEY ("treeId", "childId") REFERENCES "family_member" ("treeId", "id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_parent_members_chk" CHECK ("childId" != "parentId"),
  CONSTRAINT "family_parent_pkey" PRIMARY KEY ("childId", "parentId")
);`.execute(db);
  await sql`CREATE INDEX "family_parent_treeId_parentId_idx" ON "family_parent" ("treeId", "parentId");`.execute(db);
  await sql`CREATE INDEX "family_parent_treeId_childId_idx" ON "family_parent" ("treeId", "childId");`.execute(db);
  await sql`CREATE TABLE "family_partnership" (
  "id" uuid NOT NULL DEFAULT uuid_generate_v4(),
  "treeId" uuid NOT NULL,
  "memberAId" uuid NOT NULL,
  "memberBId" uuid NOT NULL,
  "status" character varying NOT NULL DEFAULT 'partnered',
  "startDate" character varying,
  "endDate" character varying,
  "createdById" uuid,
  "version" integer NOT NULL DEFAULT 0,
  CONSTRAINT "family_partnership_treeId_fkey" FOREIGN KEY ("treeId") REFERENCES "family_tree" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_partnership_createdById_fkey" FOREIGN KEY ("createdById") REFERENCES "user" ("id") ON UPDATE NO ACTION ON DELETE SET NULL,
  CONSTRAINT "family_partnership_treeId_memberBId_fkey" FOREIGN KEY ("treeId", "memberBId") REFERENCES "family_member" ("treeId", "id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_partnership_treeId_memberAId_fkey" FOREIGN KEY ("treeId", "memberAId") REFERENCES "family_member" ("treeId", "id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_partnership_members_chk" CHECK ("memberAId" != "memberBId"),
  CONSTRAINT "family_partnership_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "family_partnership_treeId_memberBId_idx" ON "family_partnership" ("treeId", "memberBId");`.execute(
    db,
  );
  await sql`CREATE INDEX "family_partnership_treeId_memberAId_idx" ON "family_partnership" ("treeId", "memberAId");`.execute(
    db,
  );
  await sql`CREATE TABLE "family_tree_change_portrait" (
  "changeId" uuid NOT NULL,
  "memberId" uuid NOT NULL,
  "data" bytea NOT NULL,
  "contentType" character varying NOT NULL,
  "checksum" character varying NOT NULL,
  CONSTRAINT "family_tree_change_portrait_changeId_fkey" FOREIGN KEY ("changeId") REFERENCES "family_tree_change" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_tree_change_portrait_pkey" PRIMARY KEY ("changeId", "memberId")
);`.execute(db);
  await sql`CREATE TABLE "family_tree_opening" (
  "treeId" uuid NOT NULL,
  "memberId" uuid NOT NULL,
  CONSTRAINT "family_tree_opening_treeId_fkey" FOREIGN KEY ("treeId") REFERENCES "family_tree" ("id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_tree_opening_treeId_memberId_fkey" FOREIGN KEY ("treeId", "memberId") REFERENCES "family_member" ("treeId", "id") ON UPDATE NO ACTION ON DELETE CASCADE,
  CONSTRAINT "family_tree_opening_pkey" PRIMARY KEY ("treeId")
);`.execute(db);
  await sql`CREATE INDEX "family_tree_opening_treeId_memberId_idx" ON "family_tree_opening" ("treeId", "memberId");`.execute(
    db,
  );
  await sql`CREATE TABLE "family_used_id" (
  "id" uuid NOT NULL,
  "treeId" uuid NOT NULL,
  CONSTRAINT "family_used_id_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_family_tree_updatedAt', '{"type":"trigger","name":"family_tree_updatedAt","sql":"CREATE OR REPLACE TRIGGER \\"family_tree_updatedAt\\"\\n  BEFORE UPDATE ON \\"family_tree\\"\\n  FOR EACH ROW\\n  EXECUTE FUNCTION updated_at();"}'::jsonb);`.execute(
    db,
  );
}

// No earlier home to move trees back to: an older Gallery has no family trees. Downgrading past this release loses them.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TABLE "family_member_photo";`.execute(db);
  await sql`DROP TABLE "family_member_portrait";`.execute(db);
  await sql`DROP TABLE "family_member_sync";`.execute(db);
  await sql`DROP TABLE "family_parent";`.execute(db);
  await sql`DROP TABLE "family_partnership";`.execute(db);
  await sql`DROP TABLE "family_tree_opening";`.execute(db);
  await sql`DROP TABLE "family_member";`.execute(db);
  await sql`DROP TABLE "family_tree_change_photo";`.execute(db);
  await sql`DROP TABLE "family_tree_change_portrait";`.execute(db);
  await sql`DROP TABLE "family_tree_change";`.execute(db);
  await sql`DROP TABLE "family_tree_space";`.execute(db);
  await sql`DROP TABLE "family_tree_user";`.execute(db);
  await sql`DROP TABLE "family_tree";`.execute(db);
  await sql`DROP TABLE "family_self";`.execute(db);
  await sql`DROP TABLE "family_used_id";`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_family_tree_updatedAt';`.execute(db);
}
