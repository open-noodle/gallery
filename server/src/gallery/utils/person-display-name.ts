import { sql } from 'kysely';
import { personType } from 'src/gallery/utils/person-sidecar.js';

/**
Read-time display name for a `person` row, used by the admin Face cleanup surfaces. A non-empty
trimmed local `person.name` wins; otherwise the name comes from the best named shared-space
profile on the same face identity.

This is an **admin identity-wide** rule, not the viewer-scoped People page:
- it reads every shared-space profile linked to the person's identity, regardless of whether the
  person's owner is a member of that space or has `showInTimeline` enabled;
- it ignores `shared_space_person_alias` (viewer aliases);
- it checks the profile's own `isHidden`, `type` (person vs pet), and that the profile has at least
  one non-deleted, visible `asset_face` row through `shared_space_person_face`. It does not
  additionally consult the backing asset's deleted/offline/timeline state.

Among several named profiles the ordering is deterministic: lower(trimmed name), `updatedAt` DESC,
`id`. `nameSource` (manual vs inherited/auto) is not prioritized.

Read-only: names set in a shared space live on `shared_space_person` and are never copied back
onto `person.name`. Returns NULL when neither source has a name, so each caller keeps its own
existing unnamed fallback (NULL in scan/decline rows, '' in person metadata and the picker).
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
