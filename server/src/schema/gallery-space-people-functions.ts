import { registerFunction } from '@immich/sql-tools';

// --- gallery-fork: space people sync bookkeeping (specs/2026-12-04-space-people-sync-design.md) ---
//
// The space people streams page on updateId and read deletes from audit tables, like every other sync stream.
// Rows removed by a cascade from their space (or, for links and nicknames, from their person) are not audited: the
// app drops them with the space or the person. A key rewritten in place (a face moved to another person, an identity
// merge) audits the old key, so the app drops the old row before it upserts the new one.

/** Moves updateId on any write, for tables that keep no updatedAt. */
export const gallery_bump_update_id = registerFunction({
  name: 'gallery_bump_update_id',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      NEW."updateId" = immich_uuid_v7(clock_timestamp());
      RETURN NEW;
    END`,
});

export const shared_space_person_delete_audit = registerFunction({
  name: 'shared_space_person_delete_audit',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      INSERT INTO shared_space_person_audit ("spaceId", "personId")
      SELECT o."spaceId", o."id"
      FROM "old" o
      WHERE EXISTS (SELECT 1 FROM shared_space ss WHERE ss.id = o."spaceId");
      RETURN NULL;
    END`,
});

export const shared_space_person_face_delete_audit = registerFunction({
  name: 'shared_space_person_face_delete_audit',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      INSERT INTO shared_space_person_face_audit ("spaceId", "personId", "assetFaceId")
      SELECT p."spaceId", o."personId", o."assetFaceId"
      FROM "old" o
      INNER JOIN shared_space_person p ON p.id = o."personId";
      RETURN NULL;
    END`,
});

export const shared_space_person_face_update_audit = registerFunction({
  name: 'shared_space_person_face_update_audit',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      IF OLD."personId" IS DISTINCT FROM NEW."personId" OR OLD."assetFaceId" IS DISTINCT FROM NEW."assetFaceId" THEN
        INSERT INTO shared_space_person_face_audit ("spaceId", "personId", "assetFaceId")
        SELECT p."spaceId", OLD."personId", OLD."assetFaceId"
        FROM shared_space_person p
        WHERE p.id = OLD."personId";
      END IF;
      RETURN NULL;
    END`,
});

export const shared_space_person_alias_delete_audit = registerFunction({
  name: 'shared_space_person_alias_delete_audit',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      INSERT INTO shared_space_person_alias_audit ("userId", "personId")
      SELECT o."userId", o."personId"
      FROM "old" o
      WHERE EXISTS (SELECT 1 FROM shared_space_person p WHERE p.id = o."personId");
      RETURN NULL;
    END`,
});

export const face_identity_favorite_delete_audit = registerFunction({
  name: 'face_identity_favorite_delete_audit',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      INSERT INTO face_identity_favorite_audit ("userId", "identityId")
      SELECT "userId", "identityId" FROM "old";
      RETURN NULL;
    END`,
});

export const face_identity_favorite_update_audit = registerFunction({
  name: 'face_identity_favorite_update_audit',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      IF OLD."userId" IS DISTINCT FROM NEW."userId" OR OLD."identityId" IS DISTINCT FROM NEW."identityId" THEN
        INSERT INTO face_identity_favorite_audit ("userId", "identityId") VALUES (OLD."userId", OLD."identityId");
      END IF;
      RETURN NULL;
    END`,
});

export const person_identity_delete_audit = registerFunction({
  name: 'person_identity_delete_audit',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      INSERT INTO person_identity_audit ("ownerId", "personGroupId", "identityId")
      SELECT "ownerId", "personGroupId", "identityId" FROM "old";
      RETURN NULL;
    END`,
});

export const person_identity_update_audit = registerFunction({
  name: 'person_identity_update_audit',
  returnType: 'TRIGGER',
  language: 'PLPGSQL',
  body: `
    BEGIN
      IF OLD."ownerId" IS DISTINCT FROM NEW."ownerId"
        OR OLD."personGroupId" IS DISTINCT FROM NEW."personGroupId"
        OR OLD."identityId" IS DISTINCT FROM NEW."identityId" THEN
        INSERT INTO person_identity_audit ("ownerId", "personGroupId", "identityId")
        VALUES (OLD."ownerId", OLD."personGroupId", OLD."identityId");
      END IF;
      RETURN NULL;
    END`,
});
