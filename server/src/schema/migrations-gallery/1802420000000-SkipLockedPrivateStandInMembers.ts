import { Kysely, sql } from 'kysely';

// Private mode (specs/2026-12-27-private-mode-design.md, "Counts and covers"): the stand-in touches skip the stack
// members another transaction is writing, so writes to two photos of one stack at once no longer deadlock, and a
// deleted photo's stack is touched once, after the statement.
export async function up(db: Kysely<any>): Promise<void> {
  await sql`CREATE OR REPLACE FUNCTION asset_private_stand_in_touch()
  RETURNS TRIGGER
  LANGUAGE PLPGSQL
  AS $$
    DECLARE
      photo uuid := OLD."id";
      libraries uuid[] := ARRAY[OLD."libraryId"];
    BEGIN
      IF EXISTS (SELECT 1 FROM "asset_private") THEN
        IF TG_OP = 'UPDATE' THEN
          libraries := libraries || NEW."libraryId";
          WITH touched AS (
            UPDATE "stack" s SET "updatedAt" = clock_timestamp()
            WHERE s."id" IN (OLD."stackId", NEW."stackId")
              AND EXISTS (SELECT 1 FROM "asset" m INNER JOIN "asset_private" p ON p."assetId" = m."id" WHERE m."stackId" = s."id")
            RETURNING s."id"
          )
          UPDATE "asset" SET "updatedAt" = clock_timestamp()
          WHERE "id" IN (
            SELECT m."id" FROM "asset" m WHERE m."stackId" IN (SELECT "id" FROM touched) AND m."id" <> photo
            FOR NO KEY UPDATE SKIP LOCKED
          );
        END IF;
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
  await sql`UPDATE "migration_overrides" SET "value" = '{"type":"function","name":"asset_private_stand_in_touch","sql":"CREATE OR REPLACE FUNCTION asset_private_stand_in_touch()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    DECLARE\\n      photo uuid := OLD.\\"id\\";\\n      libraries uuid[] := ARRAY[OLD.\\"libraryId\\"];\\n    BEGIN\\n      IF EXISTS (SELECT 1 FROM \\"asset_private\\") THEN\\n        IF TG_OP = ''UPDATE'' THEN\\n          libraries := libraries || NEW.\\"libraryId\\";\\n          WITH touched AS (\\n            UPDATE \\"stack\\" s SET \\"updatedAt\\" = clock_timestamp()\\n            WHERE s.\\"id\\" IN (OLD.\\"stackId\\", NEW.\\"stackId\\")\\n              AND EXISTS (SELECT 1 FROM \\"asset\\" m INNER JOIN \\"asset_private\\" p ON p.\\"assetId\\" = m.\\"id\\" WHERE m.\\"stackId\\" = s.\\"id\\")\\n            RETURNING s.\\"id\\"\\n          )\\n          UPDATE \\"asset\\" SET \\"updatedAt\\" = clock_timestamp()\\n          WHERE \\"id\\" IN (\\n            SELECT m.\\"id\\" FROM \\"asset\\" m WHERE m.\\"stackId\\" IN (SELECT \\"id\\" FROM touched) AND m.\\"id\\" <> photo\\n            FOR NO KEY UPDATE SKIP LOCKED\\n          );\\n        END IF;\\n        UPDATE \\"album\\" SET \\"updatedAt\\" = clock_timestamp()\\n        WHERE \\"albumThumbnailAssetId\\" IN (SELECT \\"assetId\\" FROM \\"asset_private\\")\\n          AND \\"id\\" IN (SELECT \\"albumId\\" FROM \\"album_asset\\" WHERE \\"assetId\\" = photo);\\n        UPDATE \\"shared_space\\" SET \\"updatedAt\\" = clock_timestamp()\\n        WHERE \\"thumbnailAssetId\\" IN (SELECT \\"assetId\\" FROM \\"asset_private\\")\\n          AND \\"id\\" IN (\\n            SELECT \\"spaceId\\" FROM \\"shared_space_asset\\" WHERE \\"assetId\\" = photo\\n            UNION SELECT \\"spaceId\\" FROM \\"shared_space_library\\" WHERE \\"libraryId\\" = ANY(libraries)\\n            UNION SELECT l.\\"spaceId\\" FROM \\"shared_space_album\\" l\\n              INNER JOIN \\"album_asset\\" a ON a.\\"albumId\\" = l.\\"albumId\\" WHERE a.\\"assetId\\" = photo\\n            UNION SELECT \\"spaceId\\" FROM \\"album_space_asset\\" WHERE \\"assetId\\" = photo\\n          );\\n      END IF;\\n      IF TG_OP = ''DELETE'' THEN\\n        RETURN OLD;\\n      END IF;\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb WHERE "name" = 'function_asset_private_stand_in_touch';`.execute(
    db,
  );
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
        UPDATE "asset" SET "updatedAt" = clock_timestamp()
        WHERE "id" IN (
          SELECT m."id" FROM "asset" m WHERE m."stackId" IN (SELECT "id" FROM touched) FOR NO KEY UPDATE SKIP LOCKED
        );
      END IF;
      RETURN NULL;
    END
  $$;`.execute(db);
  await sql`UPDATE "migration_overrides" SET "value" = '{"type":"function","name":"asset_private_stand_in_deleted","sql":"CREATE OR REPLACE FUNCTION asset_private_stand_in_deleted()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      IF EXISTS (SELECT 1 FROM \\"asset_private\\") THEN\\n        WITH touched AS (\\n          UPDATE \\"stack\\" s SET \\"updatedAt\\" = clock_timestamp()\\n          WHERE s.\\"id\\" IN (SELECT \\"stackId\\" FROM OLD)\\n            AND EXISTS (SELECT 1 FROM \\"asset\\" m INNER JOIN \\"asset_private\\" p ON p.\\"assetId\\" = m.\\"id\\" WHERE m.\\"stackId\\" = s.\\"id\\")\\n          RETURNING s.\\"id\\"\\n        )\\n        UPDATE \\"asset\\" SET \\"updatedAt\\" = clock_timestamp()\\n        WHERE \\"id\\" IN (\\n          SELECT m.\\"id\\" FROM \\"asset\\" m WHERE m.\\"stackId\\" IN (SELECT \\"id\\" FROM touched) FOR NO KEY UPDATE SKIP LOCKED\\n        );\\n      END IF;\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb WHERE "name" = 'function_asset_private_stand_in_deleted';`.execute(
    db,
  );
}

// Nothing to move back: the bodies of 1802410000000-AddPrivateStandInTouch return.
export async function down(db: Kysely<any>): Promise<void> {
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
  await sql`UPDATE "migration_overrides" SET "value" = '{"type":"function","name":"asset_private_stand_in_touch","sql":"CREATE OR REPLACE FUNCTION asset_private_stand_in_touch()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    DECLARE\\n      photo uuid := OLD.\\"id\\";\\n      stacks uuid[] := ARRAY[OLD.\\"stackId\\"];\\n      libraries uuid[] := ARRAY[OLD.\\"libraryId\\"];\\n    BEGIN\\n      IF EXISTS (SELECT 1 FROM \\"asset_private\\") THEN\\n        IF TG_OP = ''UPDATE'' THEN\\n          stacks := stacks || NEW.\\"stackId\\";\\n          libraries := libraries || NEW.\\"libraryId\\";\\n        END IF;\\n        WITH touched AS (\\n          UPDATE \\"stack\\" s SET \\"updatedAt\\" = clock_timestamp()\\n          WHERE s.\\"id\\" = ANY(stacks)\\n            AND EXISTS (SELECT 1 FROM \\"asset\\" m INNER JOIN \\"asset_private\\" p ON p.\\"assetId\\" = m.\\"id\\" WHERE m.\\"stackId\\" = s.\\"id\\")\\n          RETURNING s.\\"id\\"\\n        )\\n        UPDATE \\"asset\\" SET \\"updatedAt\\" = clock_timestamp()\\n        WHERE TG_OP = ''UPDATE'' AND \\"stackId\\" IN (SELECT \\"id\\" FROM touched) AND \\"id\\" <> photo;\\n        UPDATE \\"album\\" SET \\"updatedAt\\" = clock_timestamp()\\n        WHERE \\"albumThumbnailAssetId\\" IN (SELECT \\"assetId\\" FROM \\"asset_private\\")\\n          AND \\"id\\" IN (SELECT \\"albumId\\" FROM \\"album_asset\\" WHERE \\"assetId\\" = photo);\\n        UPDATE \\"shared_space\\" SET \\"updatedAt\\" = clock_timestamp()\\n        WHERE \\"thumbnailAssetId\\" IN (SELECT \\"assetId\\" FROM \\"asset_private\\")\\n          AND \\"id\\" IN (\\n            SELECT \\"spaceId\\" FROM \\"shared_space_asset\\" WHERE \\"assetId\\" = photo\\n            UNION SELECT \\"spaceId\\" FROM \\"shared_space_library\\" WHERE \\"libraryId\\" = ANY(libraries)\\n            UNION SELECT l.\\"spaceId\\" FROM \\"shared_space_album\\" l\\n              INNER JOIN \\"album_asset\\" a ON a.\\"albumId\\" = l.\\"albumId\\" WHERE a.\\"assetId\\" = photo\\n            UNION SELECT \\"spaceId\\" FROM \\"album_space_asset\\" WHERE \\"assetId\\" = photo\\n          );\\n      END IF;\\n      IF TG_OP = ''DELETE'' THEN\\n        RETURN OLD;\\n      END IF;\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb WHERE "name" = 'function_asset_private_stand_in_touch';`.execute(
    db,
  );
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
  await sql`UPDATE "migration_overrides" SET "value" = '{"type":"function","name":"asset_private_stand_in_deleted","sql":"CREATE OR REPLACE FUNCTION asset_private_stand_in_deleted()\\n  RETURNS TRIGGER\\n  LANGUAGE PLPGSQL\\n  AS $$\\n    BEGIN\\n      IF EXISTS (SELECT 1 FROM \\"asset_private\\") THEN\\n        WITH touched AS (\\n          UPDATE \\"stack\\" s SET \\"updatedAt\\" = clock_timestamp()\\n          WHERE s.\\"id\\" IN (SELECT \\"stackId\\" FROM OLD)\\n            AND EXISTS (SELECT 1 FROM \\"asset\\" m INNER JOIN \\"asset_private\\" p ON p.\\"assetId\\" = m.\\"id\\" WHERE m.\\"stackId\\" = s.\\"id\\")\\n          RETURNING s.\\"id\\"\\n        )\\n        UPDATE \\"asset\\" SET \\"updatedAt\\" = clock_timestamp() WHERE \\"stackId\\" IN (SELECT \\"id\\" FROM touched);\\n      END IF;\\n      RETURN NULL;\\n    END\\n  $$;"}'::jsonb WHERE "name" = 'function_asset_private_stand_in_deleted';`.execute(
    db,
  );
}
