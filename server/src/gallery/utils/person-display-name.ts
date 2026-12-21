import { sql } from 'kysely';
import { personType } from 'src/gallery/utils/person-sidecar.js';

/**
Read-time display name for a `person` row. A non-empty local `person.name` wins; otherwise the
name comes from the best named shared-space profile on the same face identity — the same
identity-wide resolution the People page applies across personal and shared-space profiles.

Read-only: names set in a shared space live on `shared_space_person` and are never copied back
onto `person.name`. Returns NULL when neither source has a name, so each caller keeps its own
existing unnamed fallback (NULL in scan/decline rows, '' in person metadata).

A shared-space profile only lends a name when it is visible, has at least one visible face (so a
ghost profile People would not list cannot name a cluster), and matches the person's type
(person vs pet). Among several named profiles the order mirrors People: lower(name), updatedAt
DESC, id.
*/
export const personDisplayName = (alias = 'person') => sql<string | null>`COALESCE(
  NULLIF(BTRIM(${sql.ref(`${alias}.name`)}), ''),
  (
    SELECT NULLIF(BTRIM("display_space_person"."name"), '')
    FROM "person_identity" AS "display_person_identity"
    INNER JOIN "shared_space_person" AS "display_space_person"
      ON "display_space_person"."identityId" = "display_person_identity"."identityId"
    WHERE "display_person_identity"."personGroupId" = ${sql.ref(`${alias}.personGroupId`)}
      AND "display_space_person"."isHidden" = false
      AND "display_space_person"."type" = ${personType(alias)}
      AND NULLIF(BTRIM("display_space_person"."name"), '') IS NOT NULL
      AND EXISTS (
        SELECT 1
        FROM "shared_space_person_face" AS "display_space_person_face"
        INNER JOIN "asset_face" AS "display_asset_face"
          ON "display_asset_face"."id" = "display_space_person_face"."assetFaceId"
        WHERE "display_space_person_face"."personId" = "display_space_person"."id"
          AND "display_asset_face"."deletedAt" IS NULL
          AND "display_asset_face"."isVisible" = true
      )
    ORDER BY lower(BTRIM("display_space_person"."name")), "display_space_person"."updatedAt" DESC, "display_space_person"."id"
    LIMIT 1
  )
)`;
