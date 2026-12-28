import { Kysely, sql } from 'kysely';

// Private mode (specs/2026-12-27-private-mode-design.md, "Counts and covers"): the stacks, albums and Spaces a photo
// may stand in for are sent to phones again when the photo changes in a way that changes the stand-in, or is deleted.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE OR REPLACE FUNCTION asset_private_stand_in_touch()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    DECLARE
      photo uuid := OLD."id";
      stacks uuid[] := ARRAY[OLD."stackId"];
      libraries uuid[] := ARRAY[OLD."libraryId"];
    BEGIN
      IF EXISTS (SELECT 1 FROM "asset_private") THEN
        IF TG_OP = 'UPDATE' THEN
          stacks := stacks || NEW."stackId";
          libraries := libraries || NEW."libraryId";
        END IF;
        WITH touched AS (
          UPDATE "stack" s SET "updatedAt" = clock_timestamp()
          WHERE s."id" = ANY(stacks)
            AND EXISTS (SELECT 1 FROM "asset" m INNER JOIN "asset_private" p ON p."assetId" = m."id" WHERE m."stackId" = s."id")
          RETURNING s."id"
        )
        UPDATE "asset" SET "updatedAt" = clock_timestamp()
        WHERE TG_OP = 'UPDATE' AND "stackId" IN (SELECT "id" FROM touched) AND "id" <> photo;
        UPDATE "album" SET "updatedAt" = clock_timestamp()
        WHERE "albumThumbnailAssetId" IN (SELECT "assetId" FROM "asset_private")
          AND "id" IN (SELECT "albumId" FROM "album_asset" WHERE "assetId" = photo);
        UPDATE "shared_space" SET "updatedAt" = clock_timestamp()
        WHERE "thumbnailAssetId" IN (SELECT "assetId" FROM "asset_private")
          AND "id" IN (
            SELECT "spaceId" FROM "shared_space_asset" WHERE "assetId" = photo
            UNION SELECT "spaceId" FROM "shared_space_library" WHERE "libraryId" = ANY(libraries)
            UNION SELECT l."spaceId" FROM "shared_space_album" l
              INNER JOIN "album_asset" a ON a."albumId" = l."albumId" WHERE a."assetId" = photo
            UNION SELECT "spaceId" FROM "album_space_asset" WHERE "assetId" = photo
          );
      END IF;
      IF TG_OP = 'DELETE' THEN
        RETURN OLD;
      END IF;
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "asset_private_stand_in_update"
  AFTER UPDATE ON "asset"
  FOR EACH ROW
  WHEN (pg_trigger_depth() = 0 AND ((OLD."deletedAt", OLD."status", OLD."visibility", OLD."fileCreatedAt", OLD."stackId", OLD."libraryId", OLD."isOffline") IS DISTINCT FROM (NEW."deletedAt", NEW."status", NEW."visibility", NEW."fileCreatedAt", NEW."stackId", NEW."libraryId", NEW."isOffline") OR (OLD."thumbhash" IS NULL) <> (NEW."thumbhash" IS NULL)))
  EXECUTE FUNCTION asset_private_stand_in_touch();`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "asset_private_stand_in_delete"
  BEFORE DELETE ON "asset"
  FOR EACH ROW
  WHEN (pg_trigger_depth() = 0)
  EXECUTE FUNCTION asset_private_stand_in_touch();`.execute(db);
  await sql`CREATE OR REPLACE FUNCTION asset_private_stand_in_deleted()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    BEGIN
      IF EXISTS (SELECT 1 FROM "asset_private") THEN
        WITH touched AS (
          UPDATE "stack" s SET "updatedAt" = clock_timestamp()
          WHERE s."id" IN (SELECT "stackId" FROM OLD)
            AND EXISTS (SELECT 1 FROM "asset" m INNER JOIN "asset_private" p ON p."assetId" = m."id" WHERE m."stackId" = s."id")
          RETURNING s."id"
        )
        UPDATE "asset" SET "updatedAt" = clock_timestamp() WHERE "stackId" IN (SELECT "id" FROM touched);
      END IF;
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`CREATE OR REPLACE TRIGGER "asset_private_stand_in_deleted"
  AFTER DELETE ON "asset"
  REFERENCING OLD TABLE AS "old"
  FOR EACH STATEMENT
  WHEN (pg_trigger_depth() = 0)
  EXECUTE FUNCTION asset_private_stand_in_deleted();`.execute(db);
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_asset_private_stand_in_touch', '{"type":"function","name":"asset_private_stand_in_touch","sql":"CREATE OR REPLACE FUNCTION asset_private_stand_in_touch()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    DECLARE\\n      photo uuid := OLD.\\"id\\";\\n      stacks uuid[] := ARRAY[OLD.\\"stackId\\"];\\n      libraries uuid[] := ARRAY[OLD.\\"libraryId\\"];\\n    BEGIN\\n      IF EXISTS (SELECT 1 FROM \\"asset_private\\") THEN\\n        IF TG_OP = ''UPDATE'' THEN\\n          stacks := stacks || NEW.\\"stackId\\";\\n          libraries := libraries || NEW.\\"libraryId\\";\\n        END IF;\\n        WITH touched AS (\\n          UPDATE \\"stack\\" s SET \\"updatedAt\\" = clock_timestamp()\\n          WHERE s.\\"id\\" = ANY(stacks)\\n            AND EXISTS (SELECT 1 FROM \\"asset\\" m INNER JOIN \\"asset_private\\" p ON p.\\"assetId\\" = m.\\"id\\" WHERE m.\\"stackId\\" = s.\\"id\\")\\n          RETURNING s.\\"id\\"\\n        )\\n        UPDATE \\"asset\\" SET \\"updatedAt\\" = clock_timestamp()\\n        WHERE TG_OP = ''UPDATE'' AND \\"stackId\\" IN (SELECT \\"id\\" FROM touched) AND \\"id\\" <> photo;\\n        UPDATE \\"album\\" SET \\"updatedAt\\" = clock_timestamp()\\n        WHERE \\"albumThumbnailAssetId\\" IN (SELECT \\"assetId\\" FROM \\"asset_private\\")\\n          AND \\"id\\" IN (SELECT \\"albumId\\" FROM \\"album_asset\\" WHERE \\"assetId\\" = photo);\\n        UPDATE \\"shared_space\\" SET \\"updatedAt\\" = clock_timestamp()\\n        WHERE \\"thumbnailAssetId\\" IN (SELECT \\"assetId\\" FROM \\"asset_private\\")\\n          AND \\"id\\" IN (\\n            SELECT \\"spaceId\\" FROM \\"shared_space_asset\\" WHERE \\"assetId\\" = photo\\n            UNION SELECT \\"spaceId\\" FROM \\"shared_space_library\\" WHERE \\"libraryId\\" = ANY(libraries)\\n            UNION SELECT l.\\"spaceId\\" FROM \\"shared_space_album\\" l\\n              INNER JOIN \\"album_asset\\" a ON a.\\"albumId\\" = l.\\"albumId\\" WHERE a.\\"assetId\\" = photo\\n            UNION SELECT \\"spaceId\\" FROM \\"album_space_asset\\" WHERE \\"assetId\\" = photo\\n          );\\n      END IF;\\n      IF TG_OP = ''DELETE'' THEN\\n        RETURN OLD;\\n      END IF;\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_asset_private_stand_in_update', '{"type":"trigger","name":"asset_private_stand_in_update","sql":"CREATE OR REPLACE TRIGGER \\"asset_private_stand_in_update\\"\\n  AFTER UPDATE ON \\"asset\\"\\n  FOR EACH ROW\\n  WHEN (pg_trigger_depth() = 0 AND ((OLD.\\"deletedAt\\", OLD.\\"status\\", OLD.\\"visibility\\", OLD.\\"fileCreatedAt\\", OLD.\\"stackId\\", OLD.\\"libraryId\\", OLD.\\"isOffline\\") IS DISTINCT FROM (NEW.\\"deletedAt\\", NEW.\\"status\\", NEW.\\"visibility\\", NEW.\\"fileCreatedAt\\", NEW.\\"stackId\\", NEW.\\"libraryId\\", NEW.\\"isOffline\\") OR (OLD.\\"thumbhash\\" IS NULL) <> (NEW.\\"thumbhash\\" IS NULL)))\\n  EXECUTE FUNCTION asset_private_stand_in_touch();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_asset_private_stand_in_delete', '{"type":"trigger","name":"asset_private_stand_in_delete","sql":"CREATE OR REPLACE TRIGGER \\"asset_private_stand_in_delete\\"\\n  BEFORE DELETE ON \\"asset\\"\\n  FOR EACH ROW\\n  WHEN (pg_trigger_depth() = 0)\\n  EXECUTE FUNCTION asset_private_stand_in_touch();"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('function_asset_private_stand_in_deleted', '{"type":"function","name":"asset_private_stand_in_deleted","sql":"CREATE OR REPLACE FUNCTION asset_private_stand_in_deleted()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      IF EXISTS (SELECT 1 FROM \\"asset_private\\") THEN\\n        WITH touched AS (\\n          UPDATE \\"stack\\" s SET \\"updatedAt\\" = clock_timestamp()\\n          WHERE s.\\"id\\" IN (SELECT \\"stackId\\" FROM OLD)\\n            AND EXISTS (SELECT 1 FROM \\"asset\\" m INNER JOIN \\"asset_private\\" p ON p.\\"assetId\\" = m.\\"id\\" WHERE m.\\"stackId\\" = s.\\"id\\")\\n          RETURNING s.\\"id\\"\\n        )\\n        UPDATE \\"asset\\" SET \\"updatedAt\\" = clock_timestamp() WHERE \\"stackId\\" IN (SELECT \\"id\\" FROM touched);\\n      END IF;\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb);`.execute(
    db,
  );
  await sql`INSERT INTO "migration_overrides" ("name", "value") VALUES ('trigger_asset_private_stand_in_deleted', '{"type":"trigger","name":"asset_private_stand_in_deleted","sql":"CREATE OR REPLACE TRIGGER \\"asset_private_stand_in_deleted\\"\\n  AFTER DELETE ON \\"asset\\"\\n  REFERENCING OLD TABLE AS \\"old\\"\\n  FOR EACH STATEMENT\\n  WHEN (pg_trigger_depth() = 0)\\n  EXECUTE FUNCTION asset_private_stand_in_deleted();"}'::jsonb);`.execute(
    db,
  );
}

// Nothing to move back: the triggers only touch rows so phones sync them again.
export async function down(db: Kysely<any>): Promise<void> {
  await sql`DROP TRIGGER "asset_private_stand_in_update" ON "asset";`.execute(db);
  await sql`DROP TRIGGER "asset_private_stand_in_delete" ON "asset";`.execute(db);
  await sql`DROP TRIGGER "asset_private_stand_in_deleted" ON "asset";`.execute(db);
  await sql`DROP FUNCTION asset_private_stand_in_touch;`.execute(db);
  await sql`DROP FUNCTION asset_private_stand_in_deleted;`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_asset_private_stand_in_touch';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_asset_private_stand_in_update';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_asset_private_stand_in_delete';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'function_asset_private_stand_in_deleted';`.execute(db);
  await sql`DELETE FROM "migration_overrides" WHERE "name" = 'trigger_asset_private_stand_in_deleted';`.execute(db);
}
