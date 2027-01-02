import { BadRequestException } from '@nestjs/common';
import { expressionBuilder, sql, type SqlBool } from 'kysely';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { trimmedPersonDisplayName } from 'src/gallery/utils/person-display-name.js';
import { spacePersonNotOnlyPrivate } from 'src/gallery/utils/person-private.js';
import { personIsPet } from 'src/gallery/utils/person-sidecar.js';
import { DB } from 'src/schema/index.js';
import { anyUuid, asUuid } from 'src/utils/database.js';

/**
Whose view decides, and which space, spaces or albums the query is about. Every surface's options already carry these;
an album comes as `albumId` or `albumIds`, and its spaces are looked up here, so no caller has to resolve them.
*/
export type UnidentifiedPeopleViewer = {
  authUserId?: string;
  spaceId?: string;
  timelineSpaceIds?: string[];
  albumId?: string;
  albumIds?: string[];
  privateViewer?: PrivateViewer;
};

const isBlank = (column: string) => sql<SqlBool>`NULLIF(${trimmedPersonDisplayName(column)}, '') IS NULL`;

/** An album is browsed through every space it is linked to, on the viewer's timeline or not (see `getAlbumSpaceIds`). */
function orLinksAnyAlbum(albumIds: string[]) {
  return albumIds.length > 0
    ? sql`OR EXISTS (
        SELECT FROM "shared_space_album" AS "browsed_album"
        WHERE "browsed_album"."spaceId" = "viewer_space"."spaceId"
          AND "browsed_album"."albumId" = ${anyUuid(albumIds)}
      )`
    : sql``;
}

/**
Whether the outer `asset` has at least one visible face `authUserId` has no name for
(specs/2026-12-26-unidentified-people-filter-design.md). Three kinds of face count:

1. On the viewer's own photo, a face of no person.
2. A face of one of the viewer's own people without a name.
3. On another member's photo, a face of a space person without a name, in a space the viewer is a member of.

A person has a name as soon as the viewer can see one: their own, their nickname for a space person, or the name a space
gives the same identity, unless every face of that space person is on a photo hidden from the viewer by private mode. People the viewer hid and pets never count, nor, on another member's photo, people hidden in the
space or by the photo's owner. A face of no person on another member's photo does not count, because only the owner is
shown it (#437), and neither does a photo that reaches the viewer only through a partner or a shared album, because the
viewer cannot name the people on it.

Uncorrelated on purpose: the faces are found from the few unnamed people through `asset_face`'s personGroupId indexes,
instead of looking at every face of every photo in scope. The two wrappers keep it one hash, built once and probed per
asset: the array because the planner may run a plain `IN (subquery)` again for every asset (see `spaceAssetIdIn`), and
`IS TRUE` because it may otherwise turn the check into a join that reads the whole array again for every asset. Either one
took over a minute for a filter panel list on 60,000 assets.
It only ever narrows the assets the surface already allows.
*/
export const hasUnidentifiedPeople = (viewer: UnidentifiedPeopleViewer) => {
  if (!viewer.authUserId) {
    return sql<SqlBool>`false`;
  }
  const eb = expressionBuilder<DB, 'shared_space_person'>();
  const viewerId = asUuid(viewer.authUserId);
  const scopeSpaceIds = viewer.spaceId ? [viewer.spaceId] : (viewer.timelineSpaceIds ?? []);
  const albumIds = viewer.spaceId ? [] : [...(viewer.albumIds ?? []), ...(viewer.albumId ? [viewer.albumId] : [])];

  // The spaces whose names the viewer sees: those on their timeline, as on the People page, and those being browsed.
  const viewerSpaceIds = sql`
    SELECT "viewer_space"."spaceId"
    FROM "shared_space_member" AS "viewer_space"
    WHERE "viewer_space"."userId" = ${viewerId}
      AND ("viewer_space"."showInTimeline" = true OR "viewer_space"."spaceId" = ${anyUuid(scopeSpaceIds)} ${orLinksAnyAlbum(albumIds)})`;

  const isNamedInSpace = (identityId: ReturnType<typeof sql>) => sql`EXISTS (
    SELECT FROM "shared_space_person" AS "named_space_person"
    LEFT JOIN "shared_space_person_alias" AS "named_alias"
      ON "named_alias"."personId" = "named_space_person"."id"
      AND "named_alias"."userId" = ${viewerId}
    WHERE "named_space_person"."identityId" = ${identityId}
      AND "named_space_person"."isHidden" = false
      AND NOT (${isBlank('named_space_person.name')} AND ${isBlank('named_alias.alias')})
      AND "named_space_person"."spaceId" IN (${viewerSpaceIds})
      AND ${spacePersonNotOnlyPrivate(eb, viewer.privateViewer, 'named_space_person.id')}
  )`;

  const ownUngroupedFaces = sql`
    SELECT "asset_face"."assetId"
    FROM "asset_face"
    WHERE "asset_face"."personGroupId" IS NULL
      AND "asset_face"."ownerId" = ${viewerId}
      AND "asset_face"."deletedAt" IS NULL
      AND "asset_face"."isVisible" IS TRUE
      AND NOT EXISTS (SELECT FROM "pet_search" WHERE "pet_search"."faceId" = "asset_face"."id")`;

  const ownUnnamedPeople = sql`
    SELECT "asset_face"."assetId"
    FROM "person"
    INNER JOIN "asset_face" ON "asset_face"."personGroupId" = "person"."personGroupId"
    WHERE "person"."ownerId" = ${viewerId}
      AND ${isBlank('person.name')}
      AND "person"."isHidden" = false
      AND NOT ${personIsPet()}
      AND NOT EXISTS (
        SELECT FROM "person_identity"
        WHERE "person_identity"."personGroupId" = "person"."personGroupId"
          AND ${isNamedInSpace(sql.ref('person_identity.identityId'))}
      )
      AND "asset_face"."deletedAt" IS NULL
      AND "asset_face"."isVisible" IS TRUE`;

  const unnamedSpacePeople = sql`
    SELECT "asset_face"."assetId"
    FROM "shared_space_person"
    INNER JOIN "shared_space_person_face" ON "shared_space_person_face"."personId" = "shared_space_person"."id"
    INNER JOIN "asset_face" ON "asset_face"."id" = "shared_space_person_face"."assetFaceId"
    WHERE "shared_space_person"."spaceId" IN (${viewerSpaceIds})
      ${viewer.spaceId ? sql`AND "shared_space_person"."spaceId" = ${asUuid(viewer.spaceId)}` : sql``}
      AND ${isBlank('shared_space_person.name')}
      AND "shared_space_person"."isHidden" = false
      AND "shared_space_person"."type" <> 'pet'
      AND NOT EXISTS (
        SELECT FROM "shared_space_person_alias"
        WHERE "shared_space_person_alias"."personId" = "shared_space_person"."id"
          AND "shared_space_person_alias"."userId" = ${viewerId}
          AND NOT ${isBlank('shared_space_person_alias.alias')}
      )
      AND NOT ${isNamedInSpace(sql.ref('shared_space_person.identityId'))}
      AND NOT EXISTS (
        SELECT FROM "person_identity"
        INNER JOIN "person" ON "person"."personGroupId" = "person_identity"."personGroupId"
        WHERE "person_identity"."ownerId" = ${viewerId}
          AND "person_identity"."identityId" = "shared_space_person"."identityId"
          AND ("person"."isHidden" = true OR NOT ${isBlank('person.name')})
      )
      AND "asset_face"."ownerId" <> ${viewerId}
      AND NOT EXISTS (
        SELECT FROM "person"
        WHERE "person"."personGroupId" = "asset_face"."personGroupId"
          AND "person"."isHidden" = true
      )
      AND "asset_face"."deletedAt" IS NULL
      AND "asset_face"."isVisible" IS TRUE`;

  return sql<SqlBool>`("asset"."id" IN (SELECT unnest(ARRAY(
    ${ownUngroupedFaces} UNION ALL ${ownUnnamedPeople} UNION ALL ${unnamedSpacePeople}
  )))) IS TRUE`;
};

/** A link's session carries the link owner's id, so the filter would tell a visitor whom the owner has not named. */
export const rejectSharedLinkUnidentifiedPeople = (auth: AuthDto, request: { hasUnidentifiedPeople?: boolean }) => {
  if (auth.sharedLink && request.hasUnidentifiedPeople) {
    throw new BadRequestException('Shared link sessions cannot filter by unidentified people');
  }
};
