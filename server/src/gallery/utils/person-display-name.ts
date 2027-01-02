import { sql } from 'kysely';
import { AssetVisibility } from 'src/enum.js';
import { notPrivateSql } from 'src/gallery/utils/person-private.js';
import { personType } from 'src/gallery/utils/person-sidecar.js';
import { accessibleTimelineAssetPredicate } from 'src/utils/shared-space-album-scope.js';

/**
The whitespace characters trimmed from a display name on both sides. Kept to the same ASCII set in
SQL (`BTRIM(..., E' \t\n\r\f\v')`) and JS ({@link trimPersonDisplayName}) so the scan, metadata,
picker, declines and verdict reads agree on what counts as an empty name.
*/
const TRIM_CHARS = sql.raw("E' \\t\\n\\r\\f\\v'");
const JS_TRIM_PATTERN = /^[ \t\n\r\f\v]+|[ \t\n\r\f\v]+$/g;

/** JS twin of the SQL `BTRIM(name, E' \t\n\r\f\v')` used by {@link personDisplayName}. */
export const trimPersonDisplayName = (value: string | null | undefined) =>
  (value ?? '').replaceAll(JS_TRIM_PATTERN, '');

/** SQL twin of {@link trimPersonDisplayName}, shared by the resolver and the picker's name CTEs. */
export const trimmedPersonDisplayName = (column: string) => sql`BTRIM(${sql.ref(column)}, ${TRIM_CHARS})`;

/**
Read-time display name for a `person` row on the admin Face cleanup surfaces. A non-empty local
`person.name` wins; otherwise the name comes from the best named shared-space profile on the same
face identity that `viewerId` (the admin making the request, or the scan's requester) can see.

Visibility follows the existing global People-page rules and the membership/profile/face shape
`GalleryPersonRepository.getSpaceMetadataForViewer` reads, not an identity-wide admin bypass:
- `viewerId` must be a member of the profile's space with `shared_space_member.showInTimeline = true`;
- the profile must not be hidden (`shared_space_person.isHidden = false`);
- the profile's type must match the person's type (`person` vs `pet`, from the `person_pet` sidecar);
- the profile must have a non-deleted, visible `asset_face` row through `shared_space_person_face`
  on an accessible Timeline asset for `viewerId` under the People-page
  `accessibleTimelineAssetPredicate` (the viewer's own asset, or a Timeline asset reached through
  a timeline-enabled shared space's direct, linked-library or linked-album path); trashed and
  offline assets are excluded, and so are private ones, for everyone: the console reads no Locked Folder photo
  and no private one either (specs/2026-12-27-private-mode-design.md).

Viewer aliases (`shared_space_person_alias`) are not used: this resolves the space profile's own
name, so it is not a claim of exact People-page name parity. Among several visible named profiles
the ordering is deterministic: `lower(trimmed name)`, `updatedAt` DESC, `id`. `nameSource` (manual
vs inherited/auto) is not prioritized.

Read-only: names set in a shared space live on `shared_space_person` and are never copied back
onto `person.name`. Returns NULL when neither source has a name, so each caller keeps its own
existing unnamed fallback (NULL in scan/decline rows, '' in person metadata and the picker).
*/
export const personDisplayName = (alias = 'person', viewerId: string) => sql<string | null>`COALESCE(
  NULLIF(${trimmedPersonDisplayName(`${alias}.name`)}, ''),
  (
    SELECT NULLIF(${trimmedPersonDisplayName('display_space_person.name')}, '')
    FROM "person_identity" AS "display_person_identity"
    INNER JOIN "shared_space_person" AS "display_space_person"
      ON "display_space_person"."identityId" = "display_person_identity"."identityId"
    INNER JOIN "shared_space_member" AS "display_space_member"
      ON "display_space_member"."spaceId" = "display_space_person"."spaceId"
      AND "display_space_member"."userId" = ${viewerId}
      AND "display_space_member"."showInTimeline" = true
    WHERE "display_person_identity"."personGroupId" = ${sql.ref(`${alias}.personGroupId`)}
      AND "display_space_person"."isHidden" = false
      AND "display_space_person"."type" = ${personType(alias)}
      AND NULLIF(${trimmedPersonDisplayName('display_space_person.name')}, '') IS NOT NULL
      AND EXISTS (
        WITH "timeline_spaces" AS (
          SELECT "spaceId"
          FROM "shared_space_member"
          WHERE "userId" = ${viewerId}
            AND "showInTimeline" = true
        )
        SELECT 1
        FROM "shared_space_person_face" AS "display_space_person_face"
        INNER JOIN "asset_face" AS "display_profile_face"
          ON "display_profile_face"."id" = "display_space_person_face"."assetFaceId"
        INNER JOIN "asset"
          ON "asset"."id" = "display_profile_face"."assetId"
        WHERE "display_space_person_face"."personId" = "display_space_person"."id"
          AND "display_profile_face"."deletedAt" IS NULL
          AND "display_profile_face"."isVisible" = true
          AND "asset"."deletedAt" IS NULL
          AND "asset"."isOffline" = false
          AND "asset"."visibility" = ${AssetVisibility.Timeline}
          AND (${accessibleTimelineAssetPredicate({ userId: viewerId, hasTimelineSpaces: true })})
          AND ${notPrivateSql(undefined)}
      )
    ORDER BY lower(${trimmedPersonDisplayName('display_space_person.name')}), "display_space_person"."updatedAt" DESC, "display_space_person"."id"
    LIMIT 1
  )
)`;
