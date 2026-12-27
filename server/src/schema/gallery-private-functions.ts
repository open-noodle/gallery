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
