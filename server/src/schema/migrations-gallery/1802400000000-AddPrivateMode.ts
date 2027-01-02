import { Kysely, sql } from 'kysely';

// Private mode (specs/2026-12-27-private-mode-design.md): the private flag and its unmark tombstones, the per-session
// unlock, the per-user setting, and the trigger that locks private mode on a PIN change.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE OR REPLACE FUNCTION asset_private_delete_audit()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      INSERT INTO asset_private_audit ("assetId", "ownerId")
      SELECT o."assetId", a."ownerId" FROM "old" o INNER JOIN "asset" a ON a."id" = o."assetId";
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE FUNCTION user_pin_code_private_lock()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      DELETE FROM session_private_unlock
      WHERE "sessionId" IN (SELECT "id" FROM "session" WHERE "userId" = NEW."id");
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "user_pin_code_private_lock"
  AFTER UPDATE ON "user"
  FOR EACH ROW
  WHEN (OLD."pinCode" IS DISTINCT FROM NEW."pinCode")
  EXECUTE FUNCTION user_pin_code_private_lock();`.execute(db);
  await sql`CREATE TABLE "asset_private_audit" (
  "id" uuid NOT NULL DEFAULT immich_uuid_v7(),
  "assetId" uuid NOT NULL,
  "ownerId" uuid NOT NULL,
  "deletedAt" timestamp with time zone NOT NULL DEFAULT clock_timestamp(),
  CONSTRAINT "asset_private_audit_pkey" PRIMARY KEY ("id")
);`.execute(db);
  await sql`CREATE INDEX "asset_private_audit_ownerId_id_idx" ON "asset_private_audit" ("ownerId", "id");`.execute(db);
  await sql`CREATE INDEX "asset_private_audit_assetId_idx" ON "asset_private_audit" ("assetId");`.execute(db);
  await sql`CREATE INDEX "asset_private_audit_deletedAt_idx" ON "asset_private_audit" ("deletedAt");`.execute(db);
  await sql`CREATE TABLE "asset_private" (
  "assetId" uuid NOT NULL,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  "createId" uuid NOT NULL DEFAULT immich_uuid_v7(),
  CONSTRAINT "asset_private_assetId_fkey" FOREIGN KEY ("assetId") REFERENCES "asset" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "asset_private_pkey" PRIMARY KEY ("assetId")
);`.execute(db);
  await sql`CREATE INDEX "asset_private_createId_idx" ON "asset_private" ("createId");`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "asset_private_delete_audit"
  AFTER DELETE ON "asset_private"
  REFERENCING OLD TABLE AS "old"
  FOR EACH STATEMENT
  WHEN (pg_trigger_depth() = 0)
  EXECUTE FUNCTION asset_private_delete_audit();`.execute(db);
  await sql`CREATE TABLE "session_private_unlock" (
  "sessionId" uuid NOT NULL,
  "expiresAt" timestamp with time zone,
  "createdAt" timestamp with time zone NOT NULL DEFAULT now(),
  CONSTRAINT "session_private_unlock_sessionId_fkey" FOREIGN KEY ("sessionId") REFERENCES "session" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "session_private_unlock_pkey" PRIMARY KEY ("sessionId")
);`.execute(db);
  await sql`CREATE TABLE "user_private_mode" (
  "userId" uuid NOT NULL,
  "enabled" boolean NOT NULL DEFAULT false,
  "unlockMinutes" integer DEFAULT 15,
  CONSTRAINT "user_private_mode_userId_fkey" FOREIGN KEY ("userId") REFERENCES "user" ("id") ON UPDATE CASCADE ON DELETE CASCADE,
  CONSTRAINT "user_private_mode_pkey" PRIMARY KEY ("userId")
);`.execute(db);
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_asset_private_delete_audit', '{"type":"function","name":"asset_private_delete_audit","sql":"CREATE OR REPLACE FUNCTION asset_private_delete_audit()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      INSERT INTO asset_private_audit (\\"assetId\\", \\"ownerId\\")\\n      SELECT o.\\"assetId\\", a.\\"ownerId\\" FROM \\"old\\" o INNER JOIN \\"asset\\" a ON a.\\"id\\" = o.\\"assetId\\";\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_user_pin_code_private_lock', '{"type":"function","name":"user_pin_code_private_lock","sql":"CREATE OR REPLACE FUNCTION user_pin_code_private_lock()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      DELETE FROM session_private_unlock\\n      WHERE \\"sessionId\\" IN (SELECT \\"id\\" FROM \\"session\\" WHERE \\"userId\\" = NEW.\\"id\\");\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_user_pin_code_private_lock', '{"type":"trigger","name":"user_pin_code_private_lock","sql":"CREATE OR REPLACE TRIGGER \\"user_pin_code_private_lock\\"\\n  AFTER UPDATE ON \\"user\\"\\n  FOR EACH ROW\\n  WHEN (OLD.\\"pinCode\\" IS DISTINCT FROM NEW.\\"pinCode\\")\\n  EXECUTE FUNCTION user_pin_code_private_lock();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_asset_private_delete_audit', '{"type":"trigger","name":"asset_private_delete_audit","sql":"CREATE OR REPLACE TRIGGER \\"asset_private_delete_audit\\"\\n  AFTER DELETE ON \\"asset_private\\"\\n  REFERENCING OLD TABLE AS \\"old\\"\\n  FOR EACH STATEMENT\\n  WHEN (pg_trigger_depth() = 0)\\n  EXECUTE FUNCTION asset_private_delete_audit();"}'::jsonb);`.execute(
    db,
  );
  await sql`CREATE OR REPLACE FUNCTION asset_live_photo_private()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      INSERT INTO asset_private ("assetId")
      SELECT NEW."livePhotoVideoId"
      WHERE EXISTS (SELECT 1 FROM asset_private p WHERE p."assetId" = NEW."id")
      ON CONFLICT DO NOTHING;
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "asset_live_photo_private"
  AFTER UPDATE ON "asset"
  FOR EACH ROW
  WHEN (NEW."livePhotoVideoId" IS NOT NULL AND OLD."livePhotoVideoId" IS DISTINCT FROM NEW."livePhotoVideoId")
  EXECUTE FUNCTION asset_live_photo_private();`.execute(db);
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_asset_live_photo_private', '{"type":"function","name":"asset_live_photo_private","sql":"CREATE OR REPLACE FUNCTION asset_live_photo_private()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      INSERT INTO asset_private (\\"assetId\\")\\n      SELECT NEW.\\"livePhotoVideoId\\"\\n      WHERE EXISTS (SELECT 1 FROM asset_private p WHERE p.\\"assetId\\" = NEW.\\"id\\")\\n      ON CONFLICT DO NOTHING;\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_asset_live_photo_private', '{"type":"trigger","name":"asset_live_photo_private","sql":"CREATE OR REPLACE TRIGGER \\"asset_live_photo_private\\"\\n  AFTER UPDATE ON \\"asset\\"\\n  FOR EACH ROW\\n  WHEN (NEW.\\"livePhotoVideoId\\" IS NOT NULL AND OLD.\\"livePhotoVideoId\\" IS DISTINCT FROM NEW.\\"livePhotoVideoId\\")\\n  EXECUTE FUNCTION asset_live_photo_private();"}'::jsonb);`.execute(
    db,
  );
}

// An older Gallery has nowhere to put "private": dropping the flag would show the photos to everyone they are shared
// with. So this refuses while any photo is private, and the error names the two ways out. With none left, the
// setting and the unlocks mean nothing to an older Gallery and go with their tables.
export async function down(db: Kysely<any>): Promise<void> {
  const { rows } = await sql<{ flags: number; photos: number }>`SELECT count(*)::int AS "flags",
    (count(*) FILTER (WHERE a."visibility" <> 'hidden'))::int AS "photos"
    FROM "asset_private" p INNER JOIN "asset" a ON a."id" = p."assetId"`.execute(db);
  if (rows[0].flags > 0) {
    throw new Error(
      `${rows[0].photos} photos are private, and an older Gallery would show them to everyone they are shared with. ` +
        'Run "immich-admin private-photos --to-locked" to move them to their owners\' Locked Folders, or ' +
        '"immich-admin private-photos --make-ordinary" to make them ordinary photos, then revert again ' +
        '(docs/docs/install/upgrading.md, "Rolling back to an earlier release").',
    );
  }
  await sql`DROP TRIGGER "asset_private_delete_audit" ON "asset_private";`.execute(db);
  await sql`DROP FUNCTION asset_private_delete_audit;`.execute(db);
  await sql`DROP TRIGGER "user_pin_code_private_lock" ON "user";`.execute(db);
  await sql`DROP FUNCTION user_pin_code_private_lock;`.execute(db);
  await sql`DROP TRIGGER "asset_live_photo_private" ON "asset";`.execute(db);
  await sql`DROP FUNCTION asset_live_photo_private;`.execute(db);
  await sql`DROP TABLE "asset_private_audit";`.execute(db);
  await sql`DROP TABLE "asset_private";`.execute(db);
  await sql`DROP TABLE "session_private_unlock";`.execute(db);
  await sql`DROP TABLE "user_private_mode";`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_asset_private_delete_audit';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_user_pin_code_private_lock';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_user_pin_code_private_lock';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_asset_private_delete_audit';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_asset_live_photo_private';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_asset_live_photo_private';`.execute(db);
}
