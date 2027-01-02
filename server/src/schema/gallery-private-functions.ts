import { registerFunction } from '@immich/sql-tools';

// --- gallery-fork: private mode (specs/2026-12-27-private-mode-design.md) ---

// An unmark leaves a tombstone for the owner's private-flag stream. Joined to asset for the owner; an asset deleted
// outright is already gone, and AssetDeleteV1 covers it. Aliased: in PL/pgSQL a bare "old" also names the trigger's
// OLD record, so "old"."assetId" is ambiguous.
export const asset_private_delete_audit = registerFunction({
  name: 'asset_private_delete_audit',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      INSERT INTO asset_private_audit ("assetId", "ownerId")
      SELECT o."assetId", a."ownerId" FROM "old" o INNER JOIN "asset" a ON a."id" = o."assetId";
      RETURN NULL;
    END`,
});

// A Live Photo is one photo: when the metadata job (or a client) links a video half to a still that is already private,
// the video half becomes private too, so no stream sends it to anyone else. Unlinking leaves it private; the owner
// unmarks it like any other photo.
export const asset_live_photo_private = registerFunction({
  name: 'asset_live_photo_private',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      INSERT INTO asset_private ("assetId")
      SELECT NEW."livePhotoVideoId"
      WHERE EXISTS (SELECT 1 FROM asset_private p WHERE p."assetId" = NEW."id")
      ON CONFLICT DO NOTHING;
      RETURN NULL;
    END`,
});

// A new or removed PIN locks private mode on every session of the user, as resetPinCode locks every Locked Folder
// session.
export const user_pin_code_private_lock = registerFunction({
  name: 'user_pin_code_private_lock',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      DELETE FROM session_private_unlock
      WHERE "sessionId" IN (SELECT "id" FROM "session" WHERE "userId" = NEW."id");
      RETURN NULL;
    END`,
});

// Stand-ins on phones follow the photos they are chosen from (specs/2026-12-27-private-mode-design.md, "Counts and
// covers"). A stack holding a private photo shows a stand-in primary, an album or Space whose stored cover is private a
// stand-in cover, each chosen when read from the members' trash state, visibility, date and so on. Phones re-read a row
// only when its updateId moves, so when one of those changes on a photo, or the photo is deleted, the rows it may stand
// in for are touched: the stack and its other members (the stack may fold or unfold), the albums and Spaces holding it,
// directly, through a linked library or through a Space album (the paths PrivateModeRepository.touchCoveredBy follows
// when photos are marked or unmarked). Nothing is done on a server with no private photo, nor for stacks, albums and
// Spaces with nothing private chosen in them: those are Immich's own. On delete (before it, while the links are still
// there) only albums and Spaces are touched: a statement deleting several photos would otherwise delete rows its own
// trigger had changed, which Postgres refuses; asset_private_stand_in_deleted touches the stacks after the statement.
// Members another transaction is writing are skipped: its write moves their updateId anyway, and waiting for it would
// deadlock with its own trigger, which waits for the stack this one has touched.
export const asset_private_stand_in_touch = registerFunction({
  name: 'asset_private_stand_in_touch',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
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
    END`,
});

// After a delete statement, the stacks that lost photos and still hold a private one, and their remaining photos: the
// stand-in may have been deleted, or the stack folded to one photo (Immich keeps a stack while it has two photos).
// Photos another transaction is writing are skipped, as in asset_private_stand_in_touch.
export const asset_private_stand_in_deleted = registerFunction({
  name: 'asset_private_stand_in_deleted',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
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
    END`,
});
