import { Kysely, Transaction, sql } from 'kysely';
import { DB } from 'src/schema/index.js';
import { retargetVerdictSpacePersonId } from 'src/utils/face-verdict-merge.js';

type Db = Kysely<DB> | Transaction<DB>;

/**
Whether recognition made one new person (`toIdentityId`) out of the faces of a person who no longer exists
(`fromIdentityId`), so the space people of the old one go on as the new one, with the name, aliases, cover, birth date
and hidden state editors gave them (#1683). A wrong name on somebody is worse than a missing one, so all of this holds:

- nobody has the old person any more, while the new one exists, is of the same type, and its owner neither named nor hid
  it;
- no editor touched a space person of the new one yet;
- every face of the old space people that has a person again is on the new one, and those are more than half of the faces
  still there. Faces that already left count too: matching moves them one photo at a time;
- no other space person lost a face to the new one, or the new one is several old people in one;
- the new one has no other photos in a space yet, or its owner got it after they last deleted a person. Otherwise
  recognition may have put the faces on a person who was there before, and the name would go on that person's photos.

Faces a human placed elsewhere are no sign of regrouping. The audit of departed faces is kept for a month.
*/
export const isRegroupedPerson = async (db: Db, fromIdentityId: string, toIdentityId: string): Promise<boolean> => {
  const { rows } = await sql<{ faces: boolean }>`
    WITH "old_person" AS (
      SELECT "id", "spaceId" FROM "shared_space_person" WHERE "identityId" = ${fromIdentityId}
    ), "new_person" AS (
      SELECT "id", "nameSource", "birthDateSource", "representativeFaceSource", "isHidden"
      FROM "shared_space_person" WHERE "identityId" = ${toIdentityId}
    ), "still_there" AS (
      SELECT "asset_face"."personGroupId", "face_identity_face"."identityId"
      FROM "old_person"
      INNER JOIN "shared_space_person_face" ON "shared_space_person_face"."personId" = "old_person"."id"
      INNER JOIN "asset_face" ON "asset_face"."id" = "shared_space_person_face"."assetFaceId"
      LEFT JOIN "face_identity_face" ON "face_identity_face"."assetFaceId" = "asset_face"."id"
      WHERE "asset_face"."deletedAt" IS NULL AND "asset_face"."isVisible"
    )
    SELECT (
      SELECT count(*) FILTER (WHERE "personGroupId" IS NOT NULL AND "identityId" = ${toIdentityId})
          > count(*) FILTER (WHERE "personGroupId" IS NULL OR "identityId" = ${fromIdentityId})
        AND count(*) FILTER (
          WHERE "personGroupId" IS NOT NULL AND "identityId" NOT IN (${fromIdentityId}, ${toIdentityId})
        ) = 0
      FROM "still_there"
    ) AS "faces"
    WHERE NOT EXISTS (
      SELECT FROM "person_identity"
      INNER JOIN "person" ON "person"."personGroupId" = "person_identity"."personGroupId"
      WHERE "person_identity"."identityId" = ${fromIdentityId}
    ) AND (
      SELECT count(*) > 0 AND bool_and(btrim("person"."name") = '' AND NOT "person"."isHidden")
      FROM "person_identity"
      INNER JOIN "person" ON "person"."personGroupId" = "person_identity"."personGroupId"
      WHERE "person_identity"."identityId" = ${toIdentityId}
    ) AND (
      SELECT count(DISTINCT "type") = 1 FROM "face_identity" WHERE "id" IN (${fromIdentityId}, ${toIdentityId})
    ) AND NOT EXISTS (
      SELECT FROM "new_person"
      WHERE 'manual' IN ("nameSource", "birthDateSource", "representativeFaceSource") OR "isHidden"
    )
  `.execute(db);
  if (!rows[0]?.faces) {
    return false;
  }

  const contradiction = await sql`
    SELECT FROM "shared_space_person_face_audit" AS "left"
    INNER JOIN "asset_face" ON "asset_face"."id" = "left"."assetFaceId"
    INNER JOIN "face_identity_face" ON "face_identity_face"."assetFaceId" = "asset_face"."id"
    WHERE "left"."personId" IN (SELECT "id" FROM "shared_space_person" WHERE "identityId" = ${fromIdentityId})
      AND "left"."spaceId" IN (SELECT "spaceId" FROM "shared_space_person" WHERE "identityId" = ${fromIdentityId})
      AND "asset_face"."personGroupId" IS NOT NULL
      AND "asset_face"."deletedAt" IS NULL
      AND "face_identity_face"."identityId" NOT IN (${fromIdentityId}, ${toIdentityId})
      AND "face_identity_face"."source" != 'manual'
    UNION ALL
    SELECT FROM "face_identity_face"
    INNER JOIN "shared_space_person_face" ON "shared_space_person_face"."assetFaceId" = "face_identity_face"."assetFaceId"
    INNER JOIN "shared_space_person" AS "other" ON "other"."id" = "shared_space_person_face"."personId"
    WHERE "face_identity_face"."identityId" = ${toIdentityId}
      AND "other"."identityId" IS DISTINCT FROM ${fromIdentityId}
      AND "other"."identityId" IS DISTINCT FROM ${toIdentityId}
    UNION ALL
    SELECT FROM "shared_space_person_face_audit" AS "left"
    INNER JOIN "face_identity_face" ON "face_identity_face"."assetFaceId" = "left"."assetFaceId"
    WHERE "face_identity_face"."identityId" = ${toIdentityId}
      AND "left"."deletedAt" >= (SELECT "createdAt" FROM "face_identity" WHERE "id" = ${toIdentityId})
      AND "left"."personId" NOT IN (
        SELECT "id" FROM "shared_space_person" WHERE "identityId" IN (${fromIdentityId}, ${toIdentityId})
      )
    UNION ALL
    SELECT FROM "shared_space_person" AS "new_person"
    INNER JOIN "shared_space_person_face" ON "shared_space_person_face"."personId" = "new_person"."id"
    WHERE "new_person"."identityId" = ${toIdentityId}
      AND NOT EXISTS (
        SELECT FROM "shared_space_person_face_audit" AS "left"
        INNER JOIN "shared_space_person" AS "old_person" ON "old_person"."id" = "left"."personId"
        WHERE "old_person"."identityId" = ${fromIdentityId}
          AND "left"."spaceId" = "old_person"."spaceId"
          AND "left"."assetFaceId" = "shared_space_person_face"."assetFaceId"
      )
      AND NOT EXISTS (
        SELECT FROM "person_identity"
        INNER JOIN "person" ON "person"."personGroupId" = "person_identity"."personGroupId"
        WHERE "person_identity"."identityId" = ${toIdentityId}
          AND "person"."createdAt" > (
            SELECT max("deletedAt") FROM "person_audit" WHERE "person_audit"."ownerId" = "person"."ownerId"
          )
      )
    LIMIT 1
  `.execute(db);
  return contradiction.rows.length === 0;
};

/** Folds the space people the new person already has into the old ones of the same space, which editors know. */
export const foldIntoRegroupedPeople = async (db: Db, fromIdentityId: string, toIdentityId: string): Promise<void> => {
  const pairs = await db
    .selectFrom('shared_space_person as old_person')
    .innerJoin('shared_space_person as new_person', 'new_person.spaceId', 'old_person.spaceId')
    .select(['old_person.id as oldId', 'new_person.id as newId'])
    .where('old_person.identityId', '=', fromIdentityId)
    .where('new_person.identityId', '=', toIdentityId)
    .execute();
  for (const { oldId, newId } of pairs) {
    await db
      .insertInto('shared_space_person_face')
      .columns(['personId', 'assetFaceId'])
      .expression((eb) =>
        eb
          .selectFrom('shared_space_person_face')
          .select([sql<string>`${oldId}::uuid`.as('personId'), 'assetFaceId'])
          .where('personId', '=', newId),
      )
      .onConflict((oc) => oc.doNothing())
      .execute();
    await db
      .insertInto('shared_space_person_alias')
      .columns(['personId', 'userId', 'alias'])
      .expression((eb) =>
        eb
          .selectFrom('shared_space_person_alias')
          .select([sql<string>`${oldId}::uuid`.as('personId'), 'userId', 'alias'])
          .where('personId', '=', newId),
      )
      .onConflict((oc) => oc.doNothing())
      .execute();
    await retargetVerdictSpacePersonId(db, newId, oldId);
    await db.deleteFrom('shared_space_person').where('id', '=', newId).execute();
  }
};
