import { Kysely, sql } from 'kysely';

// Space people sync (specs/2026-12-04-space-people-sync-design.md): updateId columns, delete and key-change audit
// tables and their triggers, so the native apps can sync space people, their face links, and each member's nicknames
// and favorites. Fork tables only; no upstream table changes.
//
// ADD COLUMN ... DEFAULT immich_uuid_v7() rewrites shared_space_person_face, which can take a while on a large
// instance. down() removes everything up() added; it is all derived sync bookkeeping, so nothing moves back.

export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE OR REPLACE FUNCTION gallery_bump_update_id()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      NEW."updateId" = immich_uuid_v7(clock_timestamp());
      RETURN NEW;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE FUNCTION shared_space_person_delete_audit()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      INSERT INTO shared_space_person_audit ("spaceId", "personId")
      SELECT o."spaceId", o."id"
      FROM "old" o
      WHERE EXISTS (SELECT 1 FROM shared_space ss WHERE ss.id = o."spaceId");
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE FUNCTION shared_space_person_face_delete_audit()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      INSERT INTO shared_space_person_face_audit ("spaceId", "personId", "assetFaceId")
      SELECT p."spaceId", o."personId", o."assetFaceId"
      FROM "old" o
      INNER JOIN shared_space_person p ON p.id = o."personId";
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE FUNCTION shared_space_person_face_update_audit()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      IF OLD."personId" IS DISTINCT FROM NEW."personId" OR OLD."assetFaceId" IS DISTINCT FROM NEW."assetFaceId" THEN
        INSERT INTO shared_space_person_face_audit ("spaceId", "personId", "assetFaceId")
        SELECT p."spaceId", OLD."personId", OLD."assetFaceId"
        FROM shared_space_person p
        WHERE p.id = OLD."personId";
      END IF;
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE FUNCTION shared_space_person_alias_delete_audit()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      INSERT INTO shared_space_person_alias_audit ("userId", "personId")
      SELECT o."userId", o."personId"
      FROM "old" o
      WHERE EXISTS (SELECT 1 FROM shared_space_person p WHERE p.id = o."personId");
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE FUNCTION face_identity_favorite_delete_audit()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      INSERT INTO face_identity_favorite_audit ("userId", "identityId")
      SELECT "userId", "identityId" FROM "old";
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE FUNCTION face_identity_favorite_update_audit()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      IF OLD."userId" IS DISTINCT FROM NEW."userId" OR OLD."identityId" IS DISTINCT FROM NEW."identityId" THEN
        INSERT INTO face_identity_favorite_audit ("userId", "identityId") VALUES (OLD."userId", OLD."identityId");
      END IF;
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE FUNCTION person_identity_delete_audit()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      INSERT INTO person_identity_audit ("ownerId", "personGroupId", "identityId")
      SELECT "ownerId", "personGroupId", "identityId" FROM "old";
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE FUNCTION person_identity_update_audit()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      IF OLD."ownerId" IS DISTINCT FROM NEW."ownerId"
        OR OLD."personGroupId" IS DISTINCT FROM NEW."personGroupId"
        OR OLD."identityId" IS DISTINCT FROM NEW."identityId" THEN
        INSERT INTO person_identity_audit ("ownerId", "personGroupId", "identityId")
        VALUES (OLD."ownerId", OLD."personGroupId", OLD."identityId");
      END IF;
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`ALTER TABLE "face_identity_favorite" ADD "updateId" uuid NOT NULL DEFAULT immich_uuid_v7();`.execute(db);
  await sql`CREATE INDEX "face_identity_favorite_updateId_idx" ON "face_identity_favorite" ("updateId");`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "face_identity_favorite_update_audit"
  AFTER UPDATE ON "face_identity_favorite"
  FOR EACH ROW
  EXECUTE FUNCTION face_identity_favorite_update_audit();`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "face_identity_favorite_delete_audit"
  AFTER DELETE ON "face_identity_favorite"
  REFERENCING OLD TABLE AS "old"
  FOR EACH STATEMENT
  EXECUTE FUNCTION face_identity_favorite_delete_audit();`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "face_identity_favorite_bump_update_id"
  BEFORE UPDATE ON "face_identity_favorite"
  FOR EACH ROW
  EXECUTE FUNCTION gallery_bump_update_id();`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "shared_space_person_delete_audit"
  AFTER DELETE ON "shared_space_person"
  REFERENCING OLD TABLE AS "old"
  FOR EACH STATEMENT
  EXECUTE FUNCTION shared_space_person_delete_audit();`.execute(db);
  await sql`ALTER TABLE "person_identity" ADD "updateId" uuid NOT NULL DEFAULT immich_uuid_v7();`.execute(db);
  await sql`CREATE INDEX "person_identity_updateId_idx" ON "person_identity" ("updateId");`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "person_identity_update_audit"
  AFTER UPDATE ON "person_identity"
  FOR EACH ROW
  EXECUTE FUNCTION person_identity_update_audit();`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "person_identity_delete_audit"
  AFTER DELETE ON "person_identity"
  REFERENCING OLD TABLE AS "old"
  FOR EACH STATEMENT
  EXECUTE FUNCTION person_identity_delete_audit();`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "person_identity_bump_update_id"
  BEFORE UPDATE ON "person_identity"
  FOR EACH ROW
  EXECUTE FUNCTION gallery_bump_update_id();`.execute(db);
  await sql`ALTER TABLE "shared_space_person_alias" ADD "updateId" uuid NOT NULL DEFAULT immich_uuid_v7();`.execute(db);
  await sql`CREATE INDEX "shared_space_person_alias_updateId_idx" ON "shared_space_person_alias" ("updateId");`.execute(
    db,
  );
  await sql`CREATE OR REPLACE TRIGGER "shared_space_person_alias_delete_audit"
  AFTER DELETE ON "shared_space_person_alias"
  REFERENCING OLD TABLE AS "old"
  FOR EACH STATEMENT
  EXECUTE FUNCTION shared_space_person_alias_delete_audit();`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "shared_space_person_alias_bump_update_id"
  BEFORE UPDATE ON "shared_space_person_alias"
  FOR EACH ROW
  EXECUTE FUNCTION gallery_bump_update_id();`.execute(db);
  await sql`ALTER TABLE "shared_space_person_face" ADD "updateId" uuid NOT NULL DEFAULT immich_uuid_v7();`.execute(db);
  await sql`CREATE INDEX "shared_space_person_face_updateId_idx" ON "shared_space_person_face" ("updateId");`.execute(
    db,
  );
  await sql`CREATE OR REPLACE TRIGGER "shared_space_person_face_update_audit"
  AFTER UPDATE ON "shared_space_person_face"
  FOR EACH ROW
  EXECUTE FUNCTION shared_space_person_face_update_audit();`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "shared_space_person_face_delete_audit"
  AFTER DELETE ON "shared_space_person_face"
  REFERENCING OLD TABLE AS "old"
  FOR EACH STATEMENT
  EXECUTE FUNCTION shared_space_person_face_delete_audit();`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "shared_space_person_face_bump_update_id"
  BEFORE UPDATE ON "shared_space_person_face"
  FOR EACH ROW
  EXECUTE FUNCTION gallery_bump_update_id();`.execute(db);
  await sql`CREATE TABLE "face_identity_favorite_audit" (
  "id" uuid NOT NULL DEFAULT immich_uuid_v7(),
  "userId" uuid NOT NULL,
  "identityId" uuid NOT NULL,
  "deletedAt" timestamp with time zone NOT NULL DEFAULT clock_timestamp(),
  CONSTRAINT "face_identity_favorite_audit_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "face_identity_favorite_audit_userId_id_idx" ON "face_identity_favorite_audit" ("userId", "id");`.execute(
    db,
  );
  await sql`CREATE INDEX "face_identity_favorite_audit_deletedAt_idx" ON "face_identity_favorite_audit" ("deletedAt");`.execute(
    db,
  );
  await sql`CREATE TABLE "person_identity_audit" (
  "id" uuid NOT NULL DEFAULT immich_uuid_v7(),
  "ownerId" uuid NOT NULL,
  "personGroupId" uuid NOT NULL,
  "identityId" uuid NOT NULL,
  "deletedAt" timestamp with time zone NOT NULL DEFAULT clock_timestamp(),
  CONSTRAINT "person_identity_audit_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "person_identity_audit_ownerId_id_idx" ON "person_identity_audit" ("ownerId", "id");`.execute(
    db,
  );
  await sql`CREATE INDEX "person_identity_audit_deletedAt_idx" ON "person_identity_audit" ("deletedAt");`.execute(db);
  await sql`CREATE TABLE "shared_space_person_alias_audit" (
  "id" uuid NOT NULL DEFAULT immich_uuid_v7(),
  "userId" uuid NOT NULL,
  "personId" uuid NOT NULL,
  "deletedAt" timestamp with time zone NOT NULL DEFAULT clock_timestamp(),
  CONSTRAINT "shared_space_person_alias_audit_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "shared_space_person_alias_audit_userId_id_idx" ON "shared_space_person_alias_audit" ("userId", "id");`.execute(
    db,
  );
  await sql`CREATE INDEX "shared_space_person_alias_audit_deletedAt_idx" ON "shared_space_person_alias_audit" ("deletedAt");`.execute(
    db,
  );
  await sql`CREATE TABLE "shared_space_person_audit" (
  "id" uuid NOT NULL DEFAULT immich_uuid_v7(),
  "spaceId" uuid NOT NULL,
  "personId" uuid NOT NULL,
  "deletedAt" timestamp with time zone NOT NULL DEFAULT clock_timestamp(),
  CONSTRAINT "shared_space_person_audit_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "shared_space_person_audit_spaceId_id_idx" ON "shared_space_person_audit" ("spaceId", "id");`.execute(
    db,
  );
  await sql`CREATE INDEX "shared_space_person_audit_deletedAt_idx" ON "shared_space_person_audit" ("deletedAt");`.execute(
    db,
  );
  await sql`CREATE TABLE "shared_space_person_face_audit" (
  "id" uuid NOT NULL DEFAULT immich_uuid_v7(),
  "spaceId" uuid NOT NULL,
  "personId" uuid NOT NULL,
  "assetFaceId" uuid NOT NULL,
  "deletedAt" timestamp with time zone NOT NULL DEFAULT clock_timestamp(),
  CONSTRAINT "shared_space_person_face_audit_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "shared_space_person_face_audit_spaceId_id_idx" ON "shared_space_person_face_audit" ("spaceId", "id");`.execute(
    db,
  );
  await sql`CREATE INDEX "shared_space_person_face_audit_deletedAt_idx" ON "shared_space_person_face_audit" ("deletedAt");`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_gallery_bump_update_id', '{"type":"function","name":"gallery_bump_update_id","sql":"CREATE OR REPLACE FUNCTION gallery_bump_update_id()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      NEW.\\"updateId\\" = immich_uuid_v7(clock_timestamp());\\n      RETURN NEW;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_shared_space_person_delete_audit', '{"type":"function","name":"shared_space_person_delete_audit","sql":"CREATE OR REPLACE FUNCTION shared_space_person_delete_audit()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      INSERT INTO shared_space_person_audit (\\"spaceId\\", \\"personId\\")\\n      SELECT o.\\"spaceId\\", o.\\"id\\"\\n      FROM \\"old\\" o\\n      WHERE EXISTS (SELECT 1 FROM shared_space ss WHERE ss.id = o.\\"spaceId\\");\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_shared_space_person_face_delete_audit', '{"type":"function","name":"shared_space_person_face_delete_audit","sql":"CREATE OR REPLACE FUNCTION shared_space_person_face_delete_audit()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      INSERT INTO shared_space_person_face_audit (\\"spaceId\\", \\"personId\\", \\"assetFaceId\\")\\n      SELECT p.\\"spaceId\\", o.\\"personId\\", o.\\"assetFaceId\\"\\n      FROM \\"old\\" o\\n      INNER JOIN shared_space_person p ON p.id = o.\\"personId\\";\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_shared_space_person_face_update_audit', '{"type":"function","name":"shared_space_person_face_update_audit","sql":"CREATE OR REPLACE FUNCTION shared_space_person_face_update_audit()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      IF OLD.\\"personId\\" IS DISTINCT FROM NEW.\\"personId\\" OR OLD.\\"assetFaceId\\" IS DISTINCT FROM NEW.\\"assetFaceId\\" THEN\\n        INSERT INTO shared_space_person_face_audit (\\"spaceId\\", \\"personId\\", \\"assetFaceId\\")\\n        SELECT p.\\"spaceId\\", OLD.\\"personId\\", OLD.\\"assetFaceId\\"\\n        FROM shared_space_person p\\n        WHERE p.id = OLD.\\"personId\\";\\n      END IF;\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_shared_space_person_alias_delete_audit', '{"type":"function","name":"shared_space_person_alias_delete_audit","sql":"CREATE OR REPLACE FUNCTION shared_space_person_alias_delete_audit()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      INSERT INTO shared_space_person_alias_audit (\\"userId\\", \\"personId\\")\\n      SELECT o.\\"userId\\", o.\\"personId\\"\\n      FROM \\"old\\" o\\n      WHERE EXISTS (SELECT 1 FROM shared_space_person p WHERE p.id = o.\\"personId\\");\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_face_identity_favorite_delete_audit', '{"type":"function","name":"face_identity_favorite_delete_audit","sql":"CREATE OR REPLACE FUNCTION face_identity_favorite_delete_audit()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      INSERT INTO face_identity_favorite_audit (\\"userId\\", \\"identityId\\")\\n      SELECT \\"userId\\", \\"identityId\\" FROM \\"old\\";\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_face_identity_favorite_update_audit', '{"type":"function","name":"face_identity_favorite_update_audit","sql":"CREATE OR REPLACE FUNCTION face_identity_favorite_update_audit()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      IF OLD.\\"userId\\" IS DISTINCT FROM NEW.\\"userId\\" OR OLD.\\"identityId\\" IS DISTINCT FROM NEW.\\"identityId\\" THEN\\n        INSERT INTO face_identity_favorite_audit (\\"userId\\", \\"identityId\\") VALUES (OLD.\\"userId\\", OLD.\\"identityId\\");\\n      END IF;\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_person_identity_delete_audit', '{"type":"function","name":"person_identity_delete_audit","sql":"CREATE OR REPLACE FUNCTION person_identity_delete_audit()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      INSERT INTO person_identity_audit (\\"ownerId\\", \\"personGroupId\\", \\"identityId\\")\\n      SELECT \\"ownerId\\", \\"personGroupId\\", \\"identityId\\" FROM \\"old\\";\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_person_identity_update_audit', '{"type":"function","name":"person_identity_update_audit","sql":"CREATE OR REPLACE FUNCTION person_identity_update_audit()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      IF OLD.\\"ownerId\\" IS DISTINCT FROM NEW.\\"ownerId\\"\\n        OR OLD.\\"personGroupId\\" IS DISTINCT FROM NEW.\\"personGroupId\\"\\n        OR OLD.\\"identityId\\" IS DISTINCT FROM NEW.\\"identityId\\" THEN\\n        INSERT INTO person_identity_audit (\\"ownerId\\", \\"personGroupId\\", \\"identityId\\")\\n        VALUES (OLD.\\"ownerId\\", OLD.\\"personGroupId\\", OLD.\\"identityId\\");\\n      END IF;\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_face_identity_favorite_update_audit', '{"type":"trigger","name":"face_identity_favorite_update_audit","sql":"CREATE OR REPLACE TRIGGER \\"face_identity_favorite_update_audit\\"\\n  AFTER UPDATE ON \\"face_identity_favorite\\"\\n  FOR EACH ROW\\n  EXECUTE FUNCTION face_identity_favorite_update_audit();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_face_identity_favorite_delete_audit', '{"type":"trigger","name":"face_identity_favorite_delete_audit","sql":"CREATE OR REPLACE TRIGGER \\"face_identity_favorite_delete_audit\\"\\n  AFTER DELETE ON \\"face_identity_favorite\\"\\n  REFERENCING OLD TABLE AS \\"old\\"\\n  FOR EACH STATEMENT\\n  EXECUTE FUNCTION face_identity_favorite_delete_audit();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_face_identity_favorite_bump_update_id', '{"type":"trigger","name":"face_identity_favorite_bump_update_id","sql":"CREATE OR REPLACE TRIGGER \\"face_identity_favorite_bump_update_id\\"\\n  BEFORE UPDATE ON \\"face_identity_favorite\\"\\n  FOR EACH ROW\\n  EXECUTE FUNCTION gallery_bump_update_id();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_shared_space_person_delete_audit', '{"type":"trigger","name":"shared_space_person_delete_audit","sql":"CREATE OR REPLACE TRIGGER \\"shared_space_person_delete_audit\\"\\n  AFTER DELETE ON \\"shared_space_person\\"\\n  REFERENCING OLD TABLE AS \\"old\\"\\n  FOR EACH STATEMENT\\n  EXECUTE FUNCTION shared_space_person_delete_audit();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_person_identity_update_audit', '{"type":"trigger","name":"person_identity_update_audit","sql":"CREATE OR REPLACE TRIGGER \\"person_identity_update_audit\\"\\n  AFTER UPDATE ON \\"person_identity\\"\\n  FOR EACH ROW\\n  EXECUTE FUNCTION person_identity_update_audit();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_person_identity_delete_audit', '{"type":"trigger","name":"person_identity_delete_audit","sql":"CREATE OR REPLACE TRIGGER \\"person_identity_delete_audit\\"\\n  AFTER DELETE ON \\"person_identity\\"\\n  REFERENCING OLD TABLE AS \\"old\\"\\n  FOR EACH STATEMENT\\n  EXECUTE FUNCTION person_identity_delete_audit();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_person_identity_bump_update_id', '{"type":"trigger","name":"person_identity_bump_update_id","sql":"CREATE OR REPLACE TRIGGER \\"person_identity_bump_update_id\\"\\n  BEFORE UPDATE ON \\"person_identity\\"\\n  FOR EACH ROW\\n  EXECUTE FUNCTION gallery_bump_update_id();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_shared_space_person_alias_delete_audit', '{"type":"trigger","name":"shared_space_person_alias_delete_audit","sql":"CREATE OR REPLACE TRIGGER \\"shared_space_person_alias_delete_audit\\"\\n  AFTER DELETE ON \\"shared_space_person_alias\\"\\n  REFERENCING OLD TABLE AS \\"old\\"\\n  FOR EACH STATEMENT\\n  EXECUTE FUNCTION shared_space_person_alias_delete_audit();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_shared_space_person_alias_bump_update_id', '{"type":"trigger","name":"shared_space_person_alias_bump_update_id","sql":"CREATE OR REPLACE TRIGGER \\"shared_space_person_alias_bump_update_id\\"\\n  BEFORE UPDATE ON \\"shared_space_person_alias\\"\\n  FOR EACH ROW\\n  EXECUTE FUNCTION gallery_bump_update_id();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_shared_space_person_face_update_audit', '{"type":"trigger","name":"shared_space_person_face_update_audit","sql":"CREATE OR REPLACE TRIGGER \\"shared_space_person_face_update_audit\\"\\n  AFTER UPDATE ON \\"shared_space_person_face\\"\\n  FOR EACH ROW\\n  EXECUTE FUNCTION shared_space_person_face_update_audit();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_shared_space_person_face_delete_audit', '{"type":"trigger","name":"shared_space_person_face_delete_audit","sql":"CREATE OR REPLACE TRIGGER \\"shared_space_person_face_delete_audit\\"\\n  AFTER DELETE ON \\"shared_space_person_face\\"\\n  REFERENCING OLD TABLE AS \\"old\\"\\n  FOR EACH STATEMENT\\n  EXECUTE FUNCTION shared_space_person_face_delete_audit();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_shared_space_person_face_bump_update_id', '{"type":"trigger","name":"shared_space_person_face_bump_update_id","sql":"CREATE OR REPLACE TRIGGER \\"shared_space_person_face_bump_update_id\\"\\n  BEFORE UPDATE ON \\"shared_space_person_face\\"\\n  FOR EACH ROW\\n  EXECUTE FUNCTION gallery_bump_update_id();"}'::jsonb);`.execute(
    db,
  );
}

export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TRIGGER "shared_space_person_face_bump_update_id" ON "shared_space_person_face";`.execute(db);
  await sql`DROP TRIGGER "shared_space_person_alias_bump_update_id" ON "shared_space_person_alias";`.execute(db);
  await sql`DROP TRIGGER "face_identity_favorite_bump_update_id" ON "face_identity_favorite";`.execute(db);
  await sql`DROP TRIGGER "person_identity_bump_update_id" ON "person_identity";`.execute(db);
  await sql`DROP FUNCTION gallery_bump_update_id;`.execute(db);
  await sql`DROP TRIGGER "shared_space_person_delete_audit" ON "shared_space_person";`.execute(db);
  await sql`DROP FUNCTION shared_space_person_delete_audit;`.execute(db);
  await sql`DROP TRIGGER "shared_space_person_face_delete_audit" ON "shared_space_person_face";`.execute(db);
  await sql`DROP FUNCTION shared_space_person_face_delete_audit;`.execute(db);
  await sql`DROP TRIGGER "shared_space_person_face_update_audit" ON "shared_space_person_face";`.execute(db);
  await sql`DROP FUNCTION shared_space_person_face_update_audit;`.execute(db);
  await sql`DROP TRIGGER "shared_space_person_alias_delete_audit" ON "shared_space_person_alias";`.execute(db);
  await sql`DROP FUNCTION shared_space_person_alias_delete_audit;`.execute(db);
  await sql`DROP TRIGGER "face_identity_favorite_delete_audit" ON "face_identity_favorite";`.execute(db);
  await sql`DROP FUNCTION face_identity_favorite_delete_audit;`.execute(db);
  await sql`DROP TRIGGER "face_identity_favorite_update_audit" ON "face_identity_favorite";`.execute(db);
  await sql`DROP FUNCTION face_identity_favorite_update_audit;`.execute(db);
  await sql`DROP TRIGGER "person_identity_delete_audit" ON "person_identity";`.execute(db);
  await sql`DROP FUNCTION person_identity_delete_audit;`.execute(db);
  await sql`DROP TRIGGER "person_identity_update_audit" ON "person_identity";`.execute(db);
  await sql`DROP FUNCTION person_identity_update_audit;`.execute(db);
  await sql`DROP INDEX "shared_space_person_face_updateId_idx";`.execute(db);
  await sql`ALTER TABLE "shared_space_person_face" DROP COLUMN "updateId";`.execute(db);
  await sql`DROP INDEX "shared_space_person_alias_updateId_idx";`.execute(db);
  await sql`ALTER TABLE "shared_space_person_alias" DROP COLUMN "updateId";`.execute(db);
  await sql`DROP INDEX "face_identity_favorite_updateId_idx";`.execute(db);
  await sql`ALTER TABLE "face_identity_favorite" DROP COLUMN "updateId";`.execute(db);
  await sql`DROP INDEX "person_identity_updateId_idx";`.execute(db);
  await sql`ALTER TABLE "person_identity" DROP COLUMN "updateId";`.execute(db);
  await sql`DROP TABLE "face_identity_favorite_audit";`.execute(db);
  await sql`DROP TABLE "person_identity_audit";`.execute(db);
  await sql`DROP TABLE "shared_space_person_alias_audit";`.execute(db);
  await sql`DROP TABLE "shared_space_person_audit";`.execute(db);
  await sql`DROP TABLE "shared_space_person_face_audit";`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_gallery_bump_update_id';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_shared_space_person_delete_audit';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_shared_space_person_face_delete_audit';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_shared_space_person_face_update_audit';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_shared_space_person_alias_delete_audit';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_face_identity_favorite_delete_audit';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_face_identity_favorite_update_audit';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_person_identity_delete_audit';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_person_identity_update_audit';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_face_identity_favorite_update_audit';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_face_identity_favorite_delete_audit';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_face_identity_favorite_bump_update_id';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_shared_space_person_delete_audit';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_person_identity_update_audit';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_person_identity_delete_audit';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_person_identity_bump_update_id';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_shared_space_person_alias_delete_audit';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_shared_space_person_alias_bump_update_id';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_shared_space_person_face_update_audit';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_shared_space_person_face_delete_audit';`.execute(
    db,
  );
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_shared_space_person_face_bump_update_id';`.execute(
    db,
  );
}
