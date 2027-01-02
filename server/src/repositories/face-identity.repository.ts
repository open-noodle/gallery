import { Injectable } from '@nestjs/common';
import { ExpressionBuilder, Insertable, Kysely, RawBuilder, Selectable, Transaction, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { PeopleResponseDto, PersonResponseDto, ScopedPersonProfileRefDto } from 'src/dtos/person.dto.js';
import { AssetVisibility, SharedSpaceRole, SourceType } from 'src/enum.js';
import type { PeopleListSortBy } from 'src/gallery/dtos/person.dto.js';
import type { PeopleFaceStatistics } from 'src/gallery/repositories/gallery-person.repository.js';
import type { PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { identityFavorite, moveIdentityFavorites } from 'src/gallery/utils/identity-favorite.js';
import { notPrivateSql, type PrivateViewerOption } from 'src/gallery/utils/person-private.js';
import {
  clearOrphanPersonIdentities,
  personIdentityId,
  personIsPet,
  personSpecies,
  personType,
  setPersonIdentity,
} from 'src/gallery/utils/person-sidecar.js';
import { repairSpacePersonCovers } from 'src/gallery/utils/space-person-cover.js';
import { foldIntoRegroupedPeople, isRegroupedPerson } from 'src/gallery/utils/space-person-succession.js';
import type { PersonStatistics } from 'src/repositories/person.repository.js';
import { DB } from 'src/schema/index.js';
import { FaceIdentityFaceSource, FaceIdentityFaceTable } from 'src/schema/tables/face-identity-face.table.js';
import { FaceIdentityTable } from 'src/schema/tables/face-identity.table.js';
import { anyUuid, petFacePredicate, retryOnDeadlock } from 'src/utils/database.js';
import { asDateString, asDateTimeString } from 'src/utils/date.js';
import { targetTokens } from 'src/utils/face-repair.js';
import { rekeyVerdictIdentity } from 'src/utils/face-verdict-merge.js';
import {
  accessibleTimelineAssetPredicate,
  spaceAssetPathBranches,
  spaceVisibilityGate,
  spaceVisibleAssetVisibilities,
} from 'src/utils/shared-space-album-scope.js';

// Rounds of ensurePersonIdentity and ensureSpacePersonIdentity; each one after the first follows a concurrent commit.
const ENSURE_IDENTITY_ATTEMPTS = 5;

// A pet profile is listed only when it is an individual, not a species bucket (whose faces carry no embedding).
// Pet recognition gives an individual pet_search rows (embedded_pet_identities); a human cluster the owner
// reclassified as a pet keeps its face_search rows, checked here per identity.
const humanEmbeddedIdentity = (identityId: RawBuilder<unknown>) => sql<boolean>`EXISTS (
  SELECT 1
  FROM face_identity_face AS embedded_face
  INNER JOIN face_search ON face_search."faceId" = embedded_face."assetFaceId"
  WHERE embedded_face."identityId" = ${identityId}
)`;

export type FaceIdentity = Selectable<FaceIdentityTable>;
export type FaceIdentityFace = Selectable<FaceIdentityFaceTable>;

export type LinkFaceInput = {
  assetFaceId: string;
  identityId: string;
  source: FaceIdentityFaceSource;
  confidence?: number | null;
};

export type LinkPersonFacesInput = {
  personId: string;
  identityId: string;
  source: FaceIdentityFaceSource;
  // Slice 4 / R1: when the incoming source is the human people-merge's literal 'manual', a preserve-manual
  // CASE would degenerate to `ELSE 'manual'` and fabricate placements on faces a human never touched. Set
  // this to omit `source` from the update entirely so each face's true prior source is left untouched.
  preserveSource?: boolean;
};

export type BackfillResult = {
  processed: number;
  nextCursor?: string;
  affectedSpaceAssets?: SharedSpaceFaceMatchBackfillTarget[];
};

export type SpacePersonBackfillResult = BackfillResult & {
  conflictCount: number;
};

export type FaceIdentityBackfillWork = {
  hasPersonalIdentityWork: boolean;
  hasSpacePersonIdentityWork: boolean;
  hasSharedSpaceProjectionWork: boolean;
};

export type SharedSpaceFaceMatchBackfillTarget = {
  spaceId: string;
  assetId: string;
};

export type PendingSharedSpaceFaceMatchBackfillTarget = SharedSpaceFaceMatchBackfillTarget & {
  updatedAt: Date;
  updateId: string;
};

export type MergeIdentitiesResult = {
  personalProfileConflictCount: number;
  spaceProfileConflictCount: number;
};

/**
A pair of `shared_space_person` rows in the SAME space that both hold one side of an identity
merge — one row on the target identity, one on a source identity. Merging would collide with the
`(spaceId, identityId)` unique partial index, so these pairs are collapsed (loser folded into the
survivor) before the identity merge runs.
*/
export type SpaceMergeConflictPair = {
  spaceId: string;
  sourceId: string;
  sourceName: string;
  sourceNameSource: string;
  sourceFaceCount: number;
  targetId: string;
  targetName: string;
  targetNameSource: string;
  targetFaceCount: number;
};

export type MergePropagationProfile = {
  kind: 'person' | 'space-person';
  id: string;
  ownerId?: string;
  spaceId?: string;
  identityId: string | null;
  type: string;
  name: string;
  faceCount: number;
};

export type MergePropagationProfileInput =
  { mode: 'profiles'; personIds: string[] } | { mode: 'identities'; identityIds: string[] };

// Automatic shared-space identity merges must never irreversibly fuse two clusters whose averaged
// embeddings are farther apart than this cosine distance. A single representative-face match (the basis
// of space dedup / reconciliation) is not enough evidence to merge two identities, so we re-check the
// whole-cluster centroids at the merge chokepoint. Manual merges bypass this — a human overrides.
// See specs/2026-05-30-hagen-face-cluster-corruption-diagnosis.md.
const MERGE_IDENTITY_MAX_CENTROID_DISTANCE = 0.5;
const MERGE_IDENTITY_CENTROID_SAMPLE_SIZE = 200;

// Defense-in-depth at the point where personal identity backfill rewrites asset_face.personId: never move
// a face onto a person whose existing cluster it does not resemble (face-to-centroid cosine distance
// beyond this bound). This contains corruption regardless of how the identity link became wrong — even a
// link already corrupt in the database. See specs/2026-05-30-hagen-face-cluster-corruption-diagnosis.md.
const REPAIR_FACE_MAX_PERSON_DISTANCE = 0.5;

type AccessiblePeopleOptions = PrivateViewerOption & {
  withHidden: boolean;
  page: number;
  size: number;
  minimumFaceCount?: number;
  /** People-page type filter: 'person' or 'pet'. Undefined returns both. */
  type?: string;
  /** Order applied before paging (#1417). Undefined keeps the name order. */
  sortBy?: PeopleListSortBy;
};

type AccessiblePeopleSearchOptions = PrivateViewerOption & {
  name: string;
  withHidden?: boolean;
  limit?: number;
  minimumFaceCount?: number;
};

type ProfileKind = 'person' | 'space-person';
type PersonalBackfillRow = {
  personGroupId: string;
  ownerId: string;
  identityId: string | null;
};
type PersonalBackfillIdentityGroup = {
  identityId: string;
};
type SpacePersonBackfillRow = {
  id: string;
  spaceId: string;
  identityId: string | null;
  representativeFaceId: string | null;
  representativeFaceSource: string;
  type: string;
};

type SpacePersonBackfillIdentityGroup = {
  identityId: string;
  type: string;
  faceCount: number | string | bigint;
  representativeFaceId: string;
};

const peopleAssetVisibilities = spaceVisibleAssetVisibilities;
const sharedSpaceFaceMatchBackfillTargetInsertChunkSize = 1000;

export type ScopedPersonTokenResolution = {
  identityIds: string[];
  legacyPersonIds: string[];
  legacySpacePersonIds: string[];
  hasInaccessibleToken: boolean;
};

export type DetachRefResolution =
  | {
      accessible: false;
      reason: 'not-found-or-no-access';
    }
  | {
      accessible: true;
      identityId: string;
      type: string;
      allBackingFacesRepairable: boolean;
    };

type RepairProfile = {
  type: ProfileKind;
  id: string;
  spaceId: string | null;
  identityId: string;
  identityType: string;
  representativeFaceId: string | null;
};

/**
An origin profile of a scoped merge, resolved with the merge RBAC: the actor's own `person`, or a
`shared_space_person` in a space where they are Owner/Editor. `identityId` may be null — a profile that
predates the identity model gets one minted by the planner rather than being refused.
*/
export type ScopedMergeOrigin = {
  kind: ProfileKind;
  id: string;
  ownerId?: string;
  spaceId?: string;
  identityId: string | null;
  type: string;
};

type AccessiblePeopleIdentityPageRow = {
  identityId: string;
  visibleAssetCount: string | number;
};

/**
What the page query actually returns before the repository tidies it. `identityId` is null only
on the placeholder row a `withTotals` query emits when the requested page is past the end — the
row that still carries the header figures. Kept private so no consumer has to think about it.
*/
type AccessiblePeoplePageRawRow = {
  identityId: string | null;
  visibleAssetCount: string | number;
  total?: string | number | null;
  hidden?: string | number | null;
};

/**
Reshape the page query's rows into the map {@link FaceIdentityRepository.hydrateAccessiblePeople}
takes, so hydrate does not recompute a count the page query already produced. `visibleAssetCount`
arrives as a string when postgres returns the bigint aggregate.
*/
const toAssetCounts = (rows: AccessiblePeopleIdentityPageRow[]): ReadonlyMap<string, number> =>
  new Map(rows.map((row) => [row.identityId, Number(row.visibleAssetCount)]));

/**
Whether a people search term can take the name-first path (specs/2026-12-01-people-name-search-performance-design.md).

It needs one character that every name matching `f_unaccent(name) ILIKE '%' || f_unaccent(term) || '%'` must
contain and that `BTRIM` cannot remove. Then every match is a named profile, so the page query's face-count gate
always passes and its count order term never applies. A term made only of spaces and the pattern characters `%`,
`_` and `\` (which can match a blank name) keeps the general path. So do the characters `unaccent` turns into a
pattern character (`∖ ﹨ ＼` into `\`, `﹪ ％` into `%`, `＿` into `_`) and the combining marks, which it deletes
(U+0300-U+0362 and some of U+20DD-U+20E4; every mark is kept off this path, which only ever costs speed).
*/
export const isNameFirstSearchTerm = (term: string | undefined): term is string =>
  /[^ %_\\\u{2216}\u{FE68}\u{FE6A}\u{FF05}\u{FF3C}\u{FF3F}\p{M}]/u.test(term ?? '');

/**
A typed person name matches regardless of diacritics, as upstream's `PersonRepository.getByName` does:
both sides go through `f_unaccent`, so `roz` finds `Róza` (specs/2026-12-16-people-filter-unaccent-design.md).
*/
const unaccentedNameMatches = (name: RawBuilder<unknown>, pattern: string) =>
  sql`f_unaccent(${name}) ILIKE f_unaccent(${pattern})`;

type AccessiblePeopleCountRow = {
  total: string | number | null;
  hidden: string | number | null;
};

type AccessiblePeopleStatisticsRow = AccessiblePeopleCountRow & {
  detectedFaceCount: string | number | null;
};

type HydratedAccessiblePersonRow = {
  profileType: 'user-person' | 'space-person';
  profileId: string;
  spaceId: string | null;
  name: string | null;
  birthDate: string | Date | null;
  thumbnailPath: string | null;
  isHidden: boolean;
  isFavorite: boolean | null;
  color: string | null;
  updatedAt: string | Date | null;
  type: string | null;
  species: string | null;
  numberOfAssets: string | number | null;
};

// Slice 4 (D4): keep a human placement (source='manual') intact while relabeling everything else to the
// incoming source. Mirrors the CASE realignFacesToPersonIdentity has used since Slice 1.
//
// Only use this where `incoming` is a genuinely non-'manual' value at the call site (an automatic merge's
// 'shared-space-evidence', a recognition-race 'owner-person', a backfill sweep's 'backfill'). Where the
// incoming source is ITSELF the literal 'manual' (the human people-merge path), this degenerates to
// `ELSE 'manual'` — identical to the bug it exists to prevent. That path must omit `source` from the write
// entirely instead (see linkPersonFaces's `preserveSource` and mergeIdentitiesAfterProfileResolution).
function preserveManualSource(incoming: FaceIdentityFaceSource) {
  return sql<FaceIdentityFaceSource>`CASE WHEN "face_identity_face"."source" = 'manual' THEN 'manual' ELSE ${incoming} END`;
}

@Injectable()
export class FaceIdentityRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  @GenerateSql({
    params: [
      {
        userId: DummyValue.UUID,
        tokens: [`person:${DummyValue.UUID}`, `space-person:${DummyValue.UUID}`],
        scope: { withSharedSpaces: true, spaceId: DummyValue.UUID, timelineSpaceIds: [DummyValue.UUID] },
      },
    ],
  })
  async resolveScopedPersonTokens(input: {
    userId: string;
    tokens: string[];
    scope: { withSharedSpaces?: boolean; spaceId?: string; timelineSpaceIds?: string[] };
  }): Promise<ScopedPersonTokenResolution> {
    const tokens = [...new Set(input.tokens.filter(Boolean))];
    const identityIds = new Set<string>();
    const legacyPersonIds = new Set<string>();
    const legacySpacePersonIds = new Set<string>();
    let hasInaccessibleToken = false;

    const ownPersonTokenIds = new Set<string>();
    const scopedSpacePersonIds = new Set<string>();
    const passThroughLegacyPersonIds = new Set<string>();

    for (const token of tokens) {
      if (token.startsWith('person:')) {
        ownPersonTokenIds.add(token.slice('person:'.length));
      } else if (token.startsWith('space-person:')) {
        scopedSpacePersonIds.add(token.slice('space-person:'.length));
      } else if (input.scope.withSharedSpaces) {
        ownPersonTokenIds.add(token);
      } else {
        passThroughLegacyPersonIds.add(token);
      }
    }

    for (const id of passThroughLegacyPersonIds) {
      legacyPersonIds.add(id);
    }

    if (ownPersonTokenIds.size > 0) {
      const rows = await this.db
        .selectFrom('person')
        .select(['personGroupId', personIdentityId().as('identityId')])
        .where('ownerId', '=', input.userId)
        .where('personGroupId', 'in', [...ownPersonTokenIds])
        .execute();
      const rowsById = new Map(rows.map((row) => [row.personGroupId, row]));

      for (const personId of ownPersonTokenIds) {
        const row = rowsById.get(personId);
        if (!row) {
          hasInaccessibleToken = true;
          continue;
        }
        if (row.identityId) {
          identityIds.add(row.identityId);
        } else {
          legacyPersonIds.add(personId);
        }
      }
    }

    if (scopedSpacePersonIds.size > 0) {
      const rows = await this.db
        .selectFrom('shared_space_person')
        .innerJoin('shared_space_member', (join) =>
          join
            .onRef('shared_space_member.spaceId', '=', 'shared_space_person.spaceId')
            .on('shared_space_member.userId', '=', input.userId),
        )
        .select([
          'shared_space_person.id',
          'shared_space_person.identityId',
          'shared_space_person.spaceId',
          'shared_space_member.showInTimeline',
        ])
        .where('shared_space_person.id', 'in', [...scopedSpacePersonIds])
        .where((eb) =>
          eb.exists(
            eb
              .selectFrom('shared_space_person_face')
              .innerJoin('asset_face as profile_face', 'profile_face.id', 'shared_space_person_face.assetFaceId')
              .whereRef('shared_space_person_face.personId', '=', 'shared_space_person.id')
              .where('profile_face.deletedAt', 'is', null)
              .where('profile_face.isVisible', '=', true),
          ),
        )
        .execute();
      const rowsById = new Map(rows.map((row) => [row.id, row]));
      const timelineSpaceIds = new Set(input.scope.timelineSpaceIds);

      for (const spacePersonId of scopedSpacePersonIds) {
        const row = rowsById.get(spacePersonId);
        const spaceMatchesScope =
          !!row &&
          (!input.scope.spaceId || row.spaceId === input.scope.spaceId) &&
          (!input.scope.withSharedSpaces ||
            (row.showInTimeline && timelineSpaceIds.size > 0 && timelineSpaceIds.has(row.spaceId)));

        if (!row || !spaceMatchesScope) {
          hasInaccessibleToken = true;
          continue;
        }

        if (row.identityId) {
          identityIds.add(row.identityId);
        } else {
          legacySpacePersonIds.add(spacePersonId);
        }
      }
    }

    return {
      identityIds: [...identityIds],
      legacyPersonIds: [...legacyPersonIds],
      legacySpacePersonIds: [...legacySpacePersonIds],
      hasInaccessibleToken,
    };
  }

  async getBackfillWork(): Promise<FaceIdentityBackfillWork> {
    const result = await sql<Pick<FaceIdentityBackfillWork, 'hasPersonalIdentityWork' | 'hasSpacePersonIdentityWork'>>`
      SELECT
        (
          EXISTS (
            SELECT 1
            FROM person
            WHERE ${personIdentityId()} IS NULL
          )
          OR EXISTS (
            SELECT 1
            FROM asset_face
            INNER JOIN asset ON asset.id = asset_face."assetId"
            LEFT JOIN face_identity_face ON face_identity_face."assetFaceId" = asset_face.id
            WHERE asset_face."personGroupId" IS NOT NULL
              AND asset_face."deletedAt" IS NULL
              AND asset_face."isVisible" = true
              AND asset."deletedAt" IS NULL
              AND face_identity_face."assetFaceId" IS NULL
          )
          OR EXISTS (
            SELECT 1
            FROM asset_face
            INNER JOIN asset ON asset.id = asset_face."assetId"
            INNER JOIN person ON person."personGroupId" = asset_face."personGroupId"
            INNER JOIN face_identity_face ON face_identity_face."assetFaceId" = asset_face.id
            WHERE asset_face."personGroupId" IS NOT NULL
              AND asset_face."deletedAt" IS NULL
              AND asset_face."isVisible" = true
              AND asset."deletedAt" IS NULL
              AND ${personIdentityId()} IS DISTINCT FROM face_identity_face."identityId"
          )
        ) AS "hasPersonalIdentityWork",
        EXISTS (
            SELECT 1
            FROM shared_space_person
            INNER JOIN shared_space ON shared_space.id = shared_space_person."spaceId"
            INNER JOIN shared_space_person_face
              ON shared_space_person_face."personId" = shared_space_person.id
            INNER JOIN asset_face
              ON asset_face.id = shared_space_person_face."assetFaceId"
            INNER JOIN asset ON asset.id = asset_face."assetId"
            INNER JOIN face_identity_face
              ON face_identity_face."assetFaceId" = asset_face.id
            WHERE shared_space."faceRecognitionEnabled" = true
              AND asset_face."deletedAt" IS NULL
              AND asset_face."isVisible" = true
              AND asset."deletedAt" IS NULL
              AND asset.visibility IN (${sql.join(peopleAssetVisibilities)})
              AND shared_space_person."identityId" IS DISTINCT FROM face_identity_face."identityId"
        ) AS "hasSpacePersonIdentityWork"
    `.execute(this.db);
    const projectionTargets = await this.getSharedSpaceFaceMatchBackfillTargets({ limit: 1 });

    return {
      hasPersonalIdentityWork: result.rows[0]?.hasPersonalIdentityWork ?? false,
      hasSpacePersonIdentityWork: result.rows[0]?.hasSpacePersonIdentityWork ?? false,
      hasSharedSpaceProjectionWork: projectionTargets.length > 0,
    };
  }

  async hasBackfillWork(): Promise<boolean> {
    const work = await this.getBackfillWork();
    const pendingTargets = await this.getPendingSharedSpaceFaceMatchBackfillTargets({ limit: 1 });
    return (
      work.hasPersonalIdentityWork ||
      work.hasSpacePersonIdentityWork ||
      work.hasSharedSpaceProjectionWork ||
      pendingTargets.length > 0
    );
  }

  async getSharedSpaceFaceMatchBackfillTargets(
    input: { limit?: number; assetFaceIds?: string[] } = {},
  ): Promise<SharedSpaceFaceMatchBackfillTarget[]> {
    if (input.assetFaceIds && input.assetFaceIds.length === 0) {
      return [];
    }

    const limit = input.limit === undefined ? sql`` : sql`LIMIT ${input.limit}`;
    const assetFaceIds = input.assetFaceIds ? [...new Set(input.assetFaceIds)] : undefined;
    const assetFaceFilter = assetFaceIds ? sql`AND asset_face.id = ${anyUuid(assetFaceIds)}` : sql``;
    const result = await sql<SharedSpaceFaceMatchBackfillTarget>`
      WITH face_spaces AS (
        SELECT
          shared_space_asset."spaceId",
          asset.id AS "assetId",
          asset_face.id AS "assetFaceId",
          face_identity_face."identityId",
          ${personType()} AS type
        FROM shared_space_asset
        INNER JOIN shared_space ON shared_space.id = shared_space_asset."spaceId"
        INNER JOIN asset ON asset.id = shared_space_asset."assetId"
        INNER JOIN asset_face ON asset_face."assetId" = asset.id
        INNER JOIN face_identity_face ON face_identity_face."assetFaceId" = asset_face.id
        LEFT JOIN person ON person."personGroupId" = asset_face."personGroupId"
        WHERE shared_space."faceRecognitionEnabled" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility IN (${sql.join(peopleAssetVisibilities)})
          AND asset_face."personGroupId" IS NOT NULL
          AND asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          ${assetFaceFilter}

        UNION

        SELECT
          shared_space_library."spaceId",
          asset.id AS "assetId",
          asset_face.id AS "assetFaceId",
          face_identity_face."identityId",
          ${personType()} AS type
        FROM shared_space_library
        INNER JOIN shared_space ON shared_space.id = shared_space_library."spaceId"
        INNER JOIN asset ON asset."libraryId" = shared_space_library."libraryId"
        INNER JOIN asset_face ON asset_face."assetId" = asset.id
        INNER JOIN face_identity_face ON face_identity_face."assetFaceId" = asset_face.id
        LEFT JOIN person ON person."personGroupId" = asset_face."personGroupId"
        WHERE shared_space."faceRecognitionEnabled" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility IN (${sql.join(peopleAssetVisibilities)})
          AND asset_face."personGroupId" IS NOT NULL
          AND asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          ${assetFaceFilter}

        UNION

        SELECT
          shared_space_album."spaceId",
          asset.id AS "assetId",
          asset_face.id AS "assetFaceId",
          face_identity_face."identityId",
          ${personType()} AS type
        FROM shared_space_album
        INNER JOIN shared_space ON shared_space.id = shared_space_album."spaceId"
        INNER JOIN album ON album.id = shared_space_album."albumId" AND album."deletedAt" IS NULL
        INNER JOIN album_asset ON album_asset."albumId" = shared_space_album."albumId"
        INNER JOIN asset ON asset.id = album_asset."assetId"
        INNER JOIN asset_face ON asset_face."assetId" = asset.id
        INNER JOIN face_identity_face ON face_identity_face."assetFaceId" = asset_face.id
        LEFT JOIN person ON person."personGroupId" = asset_face."personGroupId"
        WHERE shared_space."faceRecognitionEnabled" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility IN (${sql.join(peopleAssetVisibilities)})
          AND asset_face."personGroupId" IS NOT NULL
          AND asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          ${assetFaceFilter}

        UNION

        -- #752 P1-7: cross-owner contributions (spaceId-correlated, mirrors spaceContributedAssetExists)
        SELECT
          shared_space_album."spaceId",
          asset.id AS "assetId",
          asset_face.id AS "assetFaceId",
          face_identity_face."identityId",
          ${personType()} AS type
        FROM shared_space_album
        INNER JOIN shared_space ON shared_space.id = shared_space_album."spaceId"
        INNER JOIN album ON album.id = shared_space_album."albumId" AND album."deletedAt" IS NULL
        INNER JOIN album_space_asset ON album_space_asset."albumId" = shared_space_album."albumId"
          AND album_space_asset."spaceId" = shared_space_album."spaceId"
        INNER JOIN asset ON asset.id = album_space_asset."assetId"
        INNER JOIN asset_face ON asset_face."assetId" = asset.id
        INNER JOIN face_identity_face ON face_identity_face."assetFaceId" = asset_face.id
        LEFT JOIN person ON person."personGroupId" = asset_face."personGroupId"
        WHERE shared_space."faceRecognitionEnabled" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility IN (${sql.join(peopleAssetVisibilities)})
          AND asset_face."personGroupId" IS NOT NULL
          AND asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          ${assetFaceFilter}
      ),
      targets AS (
        SELECT DISTINCT "spaceId", "assetId"
        FROM face_spaces
        WHERE (
            SELECT COUNT(*)
            FROM shared_space_person_face
            INNER JOIN shared_space_person
              ON shared_space_person.id = shared_space_person_face."personId"
            WHERE shared_space_person_face."assetFaceId" = face_spaces."assetFaceId"
              AND shared_space_person."spaceId" = face_spaces."spaceId"
          ) != 1
          OR NOT EXISTS (
            SELECT 1
            FROM shared_space_person_face
            INNER JOIN shared_space_person
              ON shared_space_person.id = shared_space_person_face."personId"
            WHERE shared_space_person_face."assetFaceId" = face_spaces."assetFaceId"
              AND shared_space_person."spaceId" = face_spaces."spaceId"
              AND shared_space_person."identityId" IS NOT DISTINCT FROM face_spaces."identityId"
              AND shared_space_person.type = face_spaces.type
          )
      )
      SELECT "spaceId", "assetId"
      FROM targets
      ORDER BY "spaceId", "assetId"
      ${limit}
    `.execute(this.db);

    return result.rows;
  }

  private dedupeSharedSpaceFaceMatchBackfillTargets(
    targets: SharedSpaceFaceMatchBackfillTarget[],
  ): SharedSpaceFaceMatchBackfillTarget[] {
    return new Map(
      targets
        .toSorted((a, b) => a.spaceId.localeCompare(b.spaceId) || a.assetId.localeCompare(b.assetId))
        .map((target) => [`${target.spaceId}:${target.assetId}`, target]),
    )
      .values()
      .toArray();
  }

  private async getSharedSpaceFaceMatchTargetsForAssetFaces(
    assetFaceIds: string[],
  ): Promise<SharedSpaceFaceMatchBackfillTarget[]> {
    if (assetFaceIds.length === 0) {
      return [];
    }

    const uniqueAssetFaceIds = [...new Set(assetFaceIds)];
    const result = await sql<SharedSpaceFaceMatchBackfillTarget>`
      WITH face_spaces AS (
        SELECT
          shared_space_asset."spaceId",
          asset.id AS "assetId"
        FROM shared_space_asset
        INNER JOIN shared_space ON shared_space.id = shared_space_asset."spaceId"
        INNER JOIN asset ON asset.id = shared_space_asset."assetId"
        INNER JOIN asset_face ON asset_face."assetId" = asset.id
        WHERE shared_space."faceRecognitionEnabled" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility IN (${sql.join(peopleAssetVisibilities)})
          AND asset_face.id = ${anyUuid(uniqueAssetFaceIds)}
          AND asset_face."personGroupId" IS NOT NULL
          AND asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          AND NOT EXISTS (
            SELECT 1
            FROM shared_space_person_face
            INNER JOIN shared_space_person
              ON shared_space_person.id = shared_space_person_face."personId"
            WHERE shared_space_person_face."assetFaceId" = asset_face.id
              AND shared_space_person."spaceId" = shared_space_asset."spaceId"
          )

        UNION

        SELECT
          shared_space_library."spaceId",
          asset.id AS "assetId"
        FROM shared_space_library
        INNER JOIN shared_space ON shared_space.id = shared_space_library."spaceId"
        INNER JOIN asset ON asset."libraryId" = shared_space_library."libraryId"
        INNER JOIN asset_face ON asset_face."assetId" = asset.id
        WHERE shared_space."faceRecognitionEnabled" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility IN (${sql.join(peopleAssetVisibilities)})
          AND asset_face.id = ${anyUuid(uniqueAssetFaceIds)}
          AND asset_face."personGroupId" IS NOT NULL
          AND asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          AND NOT EXISTS (
            SELECT 1
            FROM shared_space_person_face
            INNER JOIN shared_space_person
              ON shared_space_person.id = shared_space_person_face."personId"
            WHERE shared_space_person_face."assetFaceId" = asset_face.id
              AND shared_space_person."spaceId" = shared_space_library."spaceId"
          )

        UNION

        SELECT
          shared_space_album."spaceId",
          asset.id AS "assetId"
        FROM shared_space_album
        INNER JOIN shared_space ON shared_space.id = shared_space_album."spaceId"
        INNER JOIN album ON album.id = shared_space_album."albumId" AND album."deletedAt" IS NULL
        INNER JOIN album_asset ON album_asset."albumId" = shared_space_album."albumId"
        INNER JOIN asset ON asset.id = album_asset."assetId"
        INNER JOIN asset_face ON asset_face."assetId" = asset.id
        WHERE shared_space."faceRecognitionEnabled" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility IN (${sql.join(peopleAssetVisibilities)})
          AND asset_face.id = ${anyUuid(uniqueAssetFaceIds)}
          AND asset_face."personGroupId" IS NOT NULL
          AND asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          AND NOT EXISTS (
            SELECT 1
            FROM shared_space_person_face
            INNER JOIN shared_space_person
              ON shared_space_person.id = shared_space_person_face."personId"
            WHERE shared_space_person_face."assetFaceId" = asset_face.id
              AND shared_space_person."spaceId" = shared_space_album."spaceId"
          )

        UNION

        -- #752 P1-7: cross-owner contributions (spaceId-correlated, mirrors spaceContributedAssetExists)
        SELECT
          shared_space_album."spaceId",
          asset.id AS "assetId"
        FROM shared_space_album
        INNER JOIN shared_space ON shared_space.id = shared_space_album."spaceId"
        INNER JOIN album ON album.id = shared_space_album."albumId" AND album."deletedAt" IS NULL
        INNER JOIN album_space_asset ON album_space_asset."albumId" = shared_space_album."albumId"
          AND album_space_asset."spaceId" = shared_space_album."spaceId"
        INNER JOIN asset ON asset.id = album_space_asset."assetId"
        INNER JOIN asset_face ON asset_face."assetId" = asset.id
        WHERE shared_space."faceRecognitionEnabled" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility IN (${sql.join(peopleAssetVisibilities)})
          AND asset_face.id = ${anyUuid(uniqueAssetFaceIds)}
          AND asset_face."personGroupId" IS NOT NULL
          AND asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          AND NOT EXISTS (
            SELECT 1
            FROM shared_space_person_face
            INNER JOIN shared_space_person
              ON shared_space_person.id = shared_space_person_face."personId"
            WHERE shared_space_person_face."assetFaceId" = asset_face.id
              AND shared_space_person."spaceId" = shared_space_album."spaceId"
          )
      )
      SELECT DISTINCT "spaceId", "assetId"
      FROM face_spaces
      ORDER BY "spaceId", "assetId"
    `.execute(this.db);

    return result.rows;
  }

  private async addPendingSharedSpaceFaceMatchBackfillTargets(
    targets: SharedSpaceFaceMatchBackfillTarget[],
  ): Promise<SharedSpaceFaceMatchBackfillTarget[]> {
    const uniqueTargets = this.dedupeSharedSpaceFaceMatchBackfillTargets(targets);
    if (uniqueTargets.length === 0) {
      return [];
    }

    for (let index = 0; index < uniqueTargets.length; index += sharedSpaceFaceMatchBackfillTargetInsertChunkSize) {
      const chunk = uniqueTargets.slice(index, index + sharedSpaceFaceMatchBackfillTargetInsertChunkSize);
      await this.db
        .insertInto('shared_space_face_match_backfill_target')
        .values(chunk)
        .onConflict((oc) => oc.columns(['spaceId', 'assetId']).doUpdateSet({ updatedAt: sql`now()` }))
        .execute();
    }

    return uniqueTargets;
  }

  private async addPendingSharedSpaceFaceMatchBackfillTargetsForAssetFaces(
    assetFaceIds: string[],
  ): Promise<SharedSpaceFaceMatchBackfillTarget[]> {
    return this.addPendingSharedSpaceFaceMatchBackfillTargets(
      await this.getSharedSpaceFaceMatchTargetsForAssetFaces(assetFaceIds),
    );
  }

  async getPendingSharedSpaceFaceMatchBackfillTargets(
    input: { limit?: number } = {},
  ): Promise<PendingSharedSpaceFaceMatchBackfillTarget[]> {
    return this.db
      .selectFrom('shared_space_face_match_backfill_target')
      .select(['spaceId', 'assetId', 'updatedAt', 'updateId'])
      .orderBy('spaceId')
      .orderBy('assetId')
      .$if(input.limit !== undefined, (qb) => qb.limit(input.limit!))
      .$castTo<PendingSharedSpaceFaceMatchBackfillTarget>()
      .execute();
  }

  async deletePendingSharedSpaceFaceMatchBackfillTargets(
    targets: PendingSharedSpaceFaceMatchBackfillTarget[],
  ): Promise<void> {
    if (targets.length === 0) {
      return;
    }

    for (let index = 0; index < targets.length; index += 1000) {
      const chunk = targets.slice(index, index + 1000);
      await sql`
        DELETE FROM "shared_space_face_match_backfill_target"
        WHERE ("spaceId", "assetId", "updateId") IN (${sql.join(
          chunk.map((target) => sql`(${target.spaceId}, ${target.assetId}, ${target.updateId})`),
        )})
      `.execute(this.db);
    }
  }

  @GenerateSql({
    params: [
      DummyValue.UUID,
      {
        name: DummyValue.STRING,
        withHidden: true,
        limit: 50,
      },
    ],
  })
  async searchAccessiblePeople(userId: string, options: AccessiblePeopleSearchOptions): Promise<PersonResponseDto[]> {
    const rows = await this.getAccessiblePeopleIdentityPage({
      userId,
      withHidden: options.withHidden ?? false,
      limit: options.limit ?? 50,
      offset: 0,
      searchName: options.name,
      minimumFaceCount: options.minimumFaceCount ?? 1,
      privateViewer: options.privateViewer,
    });

    return this.hydrateAccessiblePeople({
      userId,
      identityIds: rows.map((row) => row.identityId),
      withHidden: options.withHidden ?? false,
      assetCounts: toAssetCounts(rows),
      privateViewer: options.privateViewer,
    });
  }

  @GenerateSql({ params: [DummyValue.UUID, { limit: 100 }] })
  async getAccessiblePersonFilterSuggestions(
    userId: string,
    options: { limit?: number; minimumFaceCount?: number } & PrivateViewerOption = {},
  ): Promise<{ people: Array<{ id: string; name: string }>; hasUnnamedPeople: boolean }> {
    const people = await this.searchAccessiblePeople(userId, {
      name: '',
      withHidden: false,
      limit: options.limit ?? 100,
      minimumFaceCount: options.minimumFaceCount,
      privateViewer: options.privateViewer,
    });

    return {
      people: people
        .filter((person) => person.name !== '')
        .map((person) => ({ id: person.filterId ?? `person:${person.id}`, name: person.name ?? '' })),
      hasUnnamedPeople: people.some((person) => person.name === ''),
    };
  }

  /**
  Does this viewer belong to any space whose assets appear on their timeline surfaces?
  
  When they do not, every space arm of {@link accessibleTimelineAssetPredicate} is dead and the
  People-page aggregates can run a far cheaper predicate. This is a single indexed lookup, and
  it is resolved per request rather than cached so that joining or leaving a space takes effect
  on the next page load.
  */
  private async hasTimelineSpaces(userId: string): Promise<boolean> {
    const row = await this.db
      .selectFrom('shared_space_member')
      .select('shared_space_member.spaceId')
      .where('shared_space_member.userId', '=', userId)
      .where('shared_space_member.showInTimeline', '=', true)
      .limit(1)
      .executeTakeFirst();
    return row !== undefined;
  }

  async getAccessiblePeople(userId: string, options: AccessiblePeopleOptions): Promise<PeopleResponseDto> {
    const page = Math.max(1, options.page);
    const size = Math.max(1, options.size);
    const minimumFaceCount = options.minimumFaceCount ?? 1;
    // Resolved once and shared by the queries below, so the endpoint pays one indexed lookup
    // rather than one per query.
    const hasTimelineSpaces = await this.hasTimelineSpaces(userId);
    const { rows, total, hidden } = await this.getAccessiblePeoplePageWithTotals({
      userId,
      withHidden: options.withHidden,
      limit: size + 1,
      offset: (page - 1) * size,
      minimumFaceCount,
      hasTimelineSpaces,
      type: options.type,
      sortBy: options.sortBy,
      privateViewer: options.privateViewer,
    });

    const pageRows = rows.slice(0, size);
    const people = await this.hydrateAccessiblePeople({
      userId,
      identityIds: pageRows.map((row) => row.identityId),
      withHidden: options.withHidden,
      assetCounts: toAssetCounts(pageRows),
      hasTimelineSpaces,
      privateViewer: options.privateViewer,
    });

    return {
      total,
      hidden,
      hasNextPage: rows.length > size,
      people,
    };
  }

  @GenerateSql({ params: [DummyValue.UUID, { minimumFaceCount: 3 }] })
  async getAccessiblePeopleStatistics(
    userId: string,
    options: { minimumFaceCount?: number } & PrivateViewerOption,
  ): Promise<{ total: number; hidden: number; detectedFaceCount: number }> {
    const minimumFaceCount = options.minimumFaceCount ?? 1;
    const hasTimelineSpaces = await this.hasTimelineSpaces(userId);
    const result = await sql<AccessiblePeopleStatisticsRow>`
      WITH timeline_spaces AS (
        SELECT "spaceId"
        FROM shared_space_member
        WHERE "userId" = ${userId}
          AND "showInTimeline" = true
      ),
      accessible_detected_faces AS (
        SELECT
          asset_face.id AS "assetFaceId",
          asset_face."assetId"
        FROM asset_face
        INNER JOIN asset ON asset.id = asset_face."assetId"
        WHERE asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility IN (${sql.join(peopleAssetVisibilities)})
          AND (
            ${accessibleTimelineAssetPredicate({ userId, hasTimelineSpaces, wholeScope: true })}
          )
          AND ${notPrivateSql(options.privateViewer)}
      ),
      accessible_faces AS (
        SELECT
          face_identity_face."identityId",
          accessible_detected_faces."assetId"
        FROM accessible_detected_faces
        INNER JOIN face_identity_face ON face_identity_face."assetFaceId" = accessible_detected_faces."assetFaceId"
      ),
      identity_counts AS (
        SELECT
          accessible_faces."identityId",
          COUNT(DISTINCT accessible_faces."assetId") AS "visibleAssetCount"
        FROM accessible_faces
        GROUP BY accessible_faces."identityId"
      ),
      accessible_profiles AS (
        SELECT ${personIdentityId()} AS "identityId", person."isHidden", person.name, ${personType()} AS type
        FROM person
        WHERE person."ownerId" = ${userId}
          AND ${personIdentityId()} IS NOT NULL
          AND EXISTS (SELECT 1 FROM accessible_faces WHERE accessible_faces."identityId" = ${personIdentityId()})
        UNION ALL
        SELECT
          shared_space_person."identityId",
          shared_space_person."isHidden",
          COALESCE(NULLIF(shared_space_person_alias.alias, ''), shared_space_person.name, '') AS name,
          shared_space_person.type
        FROM shared_space_person
        INNER JOIN timeline_spaces ON timeline_spaces."spaceId" = shared_space_person."spaceId"
        LEFT JOIN shared_space_person_alias
          ON shared_space_person_alias."personId" = shared_space_person.id
          AND shared_space_person_alias."userId" = ${userId}
        WHERE shared_space_person."identityId" IS NOT NULL
          AND EXISTS (
            SELECT 1
            FROM shared_space_person_face
            INNER JOIN asset_face AS profile_face
              ON profile_face.id = shared_space_person_face."assetFaceId"
            INNER JOIN asset ON asset.id = profile_face."assetId"
            WHERE shared_space_person_face."personId" = shared_space_person.id
              AND profile_face."deletedAt" IS NULL
              AND profile_face."isVisible" = true
              AND ${notPrivateSql(options.privateViewer)}
          )
          AND EXISTS (
            SELECT 1 FROM accessible_faces WHERE accessible_faces."identityId" = shared_space_person."identityId"
          )
      ),
      identity_visibility AS (
        SELECT
          "identityId",
          bool_or("isHidden" = false) AS "hasVisibleProfile",
          bool_or(NULLIF(name, '') IS NOT NULL) AS "hasNamedProfile",
          bool_or(type = 'pet') AS "hasPetProfile"
        FROM accessible_profiles
        GROUP BY "identityId"
      ),
      eligible_identities AS (
        SELECT
          identity_visibility."identityId",
          identity_visibility."hasVisibleProfile"
        FROM identity_visibility
        INNER JOIN identity_counts ON identity_counts."identityId" = identity_visibility."identityId"
        WHERE identity_visibility."hasNamedProfile" = true
          OR identity_counts."visibleAssetCount" >= ${minimumFaceCount}
      )
      SELECT
        (SELECT COUNT(*) FROM eligible_identities) AS total,
        (SELECT COUNT(*) FROM eligible_identities WHERE "hasVisibleProfile" = false) AS hidden,
        (SELECT COUNT(DISTINCT "assetFaceId") FROM accessible_detected_faces) AS "detectedFaceCount"
    `.execute(this.db);

    const row = result.rows[0];
    return {
      total: Number(row?.total ?? 0),
      hidden: Number(row?.hidden ?? 0),
      detectedFaceCount: Number(row?.detectedFaceCount ?? 0),
    };
  }

  @GenerateSql({ params: [DummyValue.UUID, { minimumFaceCount: 3 }] })
  async getAccessiblePeopleFaceStatistics(
    userId: string,
    options: { minimumFaceCount?: number } & PrivateViewerOption,
  ): Promise<PeopleFaceStatistics> {
    const minimumFaceCount = options.minimumFaceCount ?? 1;
    const hasTimelineSpaces = await this.hasTimelineSpaces(userId);
    const result = await sql<PeopleFaceStatistics>`
      WITH timeline_spaces AS (
        SELECT "spaceId"
        FROM shared_space_member
        WHERE "userId" = ${userId}
          AND "showInTimeline" = true
      ),
      accessible_detected_faces AS (
        SELECT
          asset_face.id AS "assetFaceId",
          asset_face."assetId"
        FROM asset_face
        INNER JOIN asset ON asset.id = asset_face."assetId"
        WHERE asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility IN (${sql.join(peopleAssetVisibilities)})
          AND (
            ${accessibleTimelineAssetPredicate({ userId, hasTimelineSpaces, wholeScope: true })}
          )
          AND ${notPrivateSql(options.privateViewer)}
      ),
      accessible_faces AS (
        SELECT DISTINCT
          face_identity_face."identityId",
          accessible_detected_faces."assetFaceId",
          accessible_detected_faces."assetId"
        FROM accessible_detected_faces
        INNER JOIN face_identity_face ON face_identity_face."assetFaceId" = accessible_detected_faces."assetFaceId"
      ),
      identity_counts AS (
        SELECT
          accessible_faces."identityId",
          COUNT(DISTINCT accessible_faces."assetId") AS "visibleAssetCount"
        FROM accessible_faces
        GROUP BY accessible_faces."identityId"
      ),
      accessible_profiles AS (
        SELECT ${personIdentityId()} AS "identityId", person."isHidden", person.name, ${personType()} AS type
        FROM person
        WHERE person."ownerId" = ${userId}
          AND ${personIdentityId()} IS NOT NULL
          AND EXISTS (SELECT 1 FROM accessible_faces WHERE accessible_faces."identityId" = ${personIdentityId()})
        UNION ALL
        SELECT
          shared_space_person."identityId",
          shared_space_person."isHidden",
          COALESCE(NULLIF(shared_space_person_alias.alias, ''), shared_space_person.name, '') AS name,
          shared_space_person.type
        FROM shared_space_person
        INNER JOIN timeline_spaces ON timeline_spaces."spaceId" = shared_space_person."spaceId"
        LEFT JOIN shared_space_person_alias
          ON shared_space_person_alias."personId" = shared_space_person.id
          AND shared_space_person_alias."userId" = ${userId}
        WHERE shared_space_person."identityId" IS NOT NULL
          AND EXISTS (
            SELECT 1
            FROM shared_space_person_face
            INNER JOIN asset_face AS profile_face
              ON profile_face.id = shared_space_person_face."assetFaceId"
            INNER JOIN asset ON asset.id = profile_face."assetId"
            WHERE shared_space_person_face."personId" = shared_space_person.id
              AND profile_face."deletedAt" IS NULL
              AND profile_face."isVisible" = true
              AND ${notPrivateSql(options.privateViewer)}
          )
          AND EXISTS (
            SELECT 1 FROM accessible_faces WHERE accessible_faces."identityId" = shared_space_person."identityId"
          )
      ),
      identity_visibility AS (
        SELECT
          "identityId",
          bool_or("isHidden" = false) AS "hasVisibleProfile",
          bool_or("isHidden" = true) AS "hasHiddenProfile",
          bool_or(NULLIF(BTRIM(name), '') IS NOT NULL) AS "hasNamedProfile",
          bool_or(type = 'pet') AS "hasPetProfile",
          bool_or("isHidden" = false AND NULLIF(BTRIM(name), '') IS NOT NULL) AS "hasNamedVisibleProfile"
        FROM accessible_profiles
        GROUP BY "identityId"
      ),
      eligible_identities AS (
        SELECT
          identity_visibility."identityId",
          identity_visibility."hasVisibleProfile",
          identity_visibility."hasHiddenProfile",
          identity_visibility."hasNamedVisibleProfile"
        FROM identity_visibility
        INNER JOIN identity_counts ON identity_counts."identityId" = identity_visibility."identityId"
        WHERE identity_visibility."hasNamedProfile" = true
          OR identity_counts."visibleAssetCount" >= ${minimumFaceCount}
      ),
      face_classification AS (
        SELECT
          accessible_detected_faces."assetFaceId",
          bool_or(COALESCE(eligible_identities."hasVisibleProfile", false)) AS "isAssignedVisible",
          bool_or(COALESCE(eligible_identities."hasHiddenProfile", false)) AS "isAssignedHidden"
        FROM accessible_detected_faces
        LEFT JOIN accessible_faces ON accessible_faces."assetFaceId" = accessible_detected_faces."assetFaceId"
        LEFT JOIN eligible_identities ON eligible_identities."identityId" = accessible_faces."identityId"
        GROUP BY accessible_detected_faces."assetFaceId"
      )
      SELECT
        COUNT(DISTINCT "assetFaceId")::int AS "detectedFaceCount",
        COUNT(DISTINCT "assetFaceId") FILTER (WHERE "isAssignedVisible" = true)::int AS "assignedVisibleFaceCount",
        (SELECT COUNT(*)::int FROM eligible_identities WHERE "hasNamedVisibleProfile" = true) AS "namedVisiblePersonCount",
        COUNT(DISTINCT "assetFaceId") FILTER (
          WHERE "isAssignedVisible" = false AND "isAssignedHidden" = true
        )::int AS "assignedHiddenFaceCount",
        COUNT(DISTINCT "assetFaceId") FILTER (
          WHERE "isAssignedVisible" = false AND "isAssignedHidden" = false
        )::int AS "unassignedFaceCount"
      FROM face_classification
    `.execute(this.db);

    const row = result.rows[0];
    return {
      detectedFaceCount: row?.detectedFaceCount ?? 0,
      assignedVisibleFaceCount: row?.assignedVisibleFaceCount ?? 0,
      namedVisiblePersonCount: row?.namedVisiblePersonCount ?? 0,
      assignedHiddenFaceCount: row?.assignedHiddenFaceCount ?? 0,
      unassignedFaceCount: row?.unassignedFaceCount ?? 0,
    };
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async getAccessiblePersonStatistics(
    userId: string,
    identityId: string,
    { privateViewer }: PrivateViewerOption = {},
  ): Promise<PersonStatistics> {
    const hasTimelineSpaces = await this.hasTimelineSpaces(userId);
    const result = await sql<PersonStatistics>`
      WITH timeline_spaces AS (
        SELECT "spaceId"
        FROM shared_space_member
        WHERE "userId" = ${userId}
          AND "showInTimeline" = true
      ),
      selected_faces AS (
        SELECT DISTINCT
          asset_face.id AS "faceId",
          asset_face."assetId"
        FROM face_identity_face
        INNER JOIN asset_face ON asset_face.id = face_identity_face."assetFaceId"
        INNER JOIN asset ON asset.id = asset_face."assetId"
        WHERE face_identity_face."identityId" = ${identityId}
          AND asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility = ${AssetVisibility.Timeline}
          AND (
            ${accessibleTimelineAssetPredicate({ userId, hasTimelineSpaces })}
          )
          AND ${notPrivateSql(privateViewer)}
      )
      SELECT
        COUNT(DISTINCT "assetId")::int AS assets,
        COUNT(DISTINCT "faceId")::int AS faces
      FROM selected_faces
    `.execute(this.db);

    const row = result.rows[0];
    return {
      assets: row?.assets ?? 0,
      faces: row?.faces ?? 0,
    };
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async getAccessibleProfileIdentityId(userId: string, profileId: string): Promise<string | undefined> {
    const result = await sql<{ identityId: string }>`
      SELECT shared_space_person."identityId"
      FROM shared_space_person
      INNER JOIN shared_space_member
        ON shared_space_member."spaceId" = shared_space_person."spaceId"
        AND shared_space_member."userId" = ${userId}
        AND shared_space_member."showInTimeline" = true
      WHERE shared_space_person.id = ${profileId}
        AND shared_space_person."identityId" IS NOT NULL
        AND shared_space_person."isHidden" = false
        AND EXISTS (
          SELECT 1
          FROM shared_space_person_face
          INNER JOIN asset_face AS profile_face
            ON profile_face.id = shared_space_person_face."assetFaceId"
          WHERE shared_space_person_face."personId" = shared_space_person.id
            AND profile_face."deletedAt" IS NULL
            AND profile_face."isVisible" = true
        )
      LIMIT 1
    `.execute(this.db);

    return result.rows[0]?.identityId ?? undefined;
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async getAccessiblePersonByProfileId(
    userId: string,
    profileId: string,
    { privateViewer }: PrivateViewerOption = {},
  ): Promise<PersonResponseDto | undefined> {
    const result = await sql<{ identityId: string }>`
      SELECT shared_space_person."identityId"
      FROM shared_space_person
      INNER JOIN shared_space_member
        ON shared_space_member."spaceId" = shared_space_person."spaceId"
        AND shared_space_member."userId" = ${userId}
        AND shared_space_member."showInTimeline" = true
      WHERE shared_space_person.id = ${profileId}
        AND shared_space_person."identityId" IS NOT NULL
        AND shared_space_person."isHidden" = false
        AND EXISTS (
          SELECT 1
          FROM shared_space_person_face
          INNER JOIN asset_face AS profile_face
            ON profile_face.id = shared_space_person_face."assetFaceId"
          INNER JOIN asset ON asset.id = profile_face."assetId"
          WHERE shared_space_person_face."personId" = shared_space_person.id
            AND profile_face."deletedAt" IS NULL
            AND profile_face."isVisible" = true
            AND ${notPrivateSql(privateViewer)}
        )
      LIMIT 1
    `.execute(this.db);

    const identityId = result.rows[0]?.identityId;
    if (!identityId) {
      return;
    }

    const people = await this.hydrateAccessiblePeople({
      userId,
      identityIds: [identityId],
      withHidden: false,
      privateViewer,
    });
    return people[0];
  }

  /**
  Resolve the identity-wide person view for a viewer who already holds a person row for that
  identity (typically the library owner accessing their own person). Mirrors the read-time
  name/birthday resolution used by {@link getAccessiblePersonByProfileId}, so an owner viewing a
  single person sees a birthday set on a sibling shared-space profile of the same identity rather
  than the raw (often empty) `person.birthDate`. Not decorated with `@GenerateSql`: it issues the
  exact `hydrateAccessiblePeople` query already documented under that method.
  */
  async getResolvedPersonByIdentityId(
    userId: string,
    identityId: string,
    { privateViewer }: PrivateViewerOption = {},
  ): Promise<PersonResponseDto | undefined> {
    const people = await this.hydrateAccessiblePeople({
      userId,
      identityIds: [identityId],
      withHidden: false,
      privateViewer,
    });
    return people[0];
  }

  async resolveDetachRef(actorUserId: string, profileRef: ScopedPersonProfileRefDto): Promise<DetachRefResolution> {
    const profile = await this.resolveRepairProfile(actorUserId, profileRef);
    if (!profile) {
      return { accessible: false, reason: 'not-found-or-no-access' };
    }

    return {
      accessible: true,
      identityId: profile.identityId,
      type: profile.identityType,
      allBackingFacesRepairable: await this.areProfileBackingFacesRepairable(actorUserId, profileRef),
    };
  }

  /**
  Gives the target the earliest manual-link stamp among the target and the people merged into it (#1317), so a
  person linked by hand keeps that link after a personal merge deletes it. Run before the sources are removed.
  */
  @GenerateSql({ params: [{ targetPersonId: DummyValue.UUID, sourcePersonIds: [DummyValue.UUID] }] })
  async carryManualLinks(
    { targetPersonId, sourcePersonIds }: { targetPersonId: string; sourcePersonIds: string[] },
    db: Kysely<DB> = this.db,
  ): Promise<void> {
    if (sourcePersonIds.length === 0) {
      return;
    }
    await db
      .updateTable('person_identity')
      // least() skips nulls, so an unstamped target takes the earliest source stamp and a stamped one keeps its own.
      .set({
        manualLinkAt: sql`least(${sql.ref('person_identity.manualLinkAt')}, (${db
          .selectFrom('person_identity as source')
          .select((eb) => eb.fn.min('source.manualLinkAt').as('stamp'))
          .where('source.personGroupId', 'in', sourcePersonIds)}))`,
      })
      .where('person_identity.personGroupId', '=', targetPersonId)
      .execute();
  }

  /** Stamps the personal people a human linked to another scope by hand (#1317); the cross-owner repair keeps them. */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async markManualLinks(personGroupIds: string[], db: Kysely<DB> = this.db): Promise<void> {
    if (personGroupIds.length === 0) {
      return;
    }
    await db
      .updateTable('person_identity')
      .set({ manualLinkAt: sql`now()` })
      .where('personGroupId', 'in', personGroupIds)
      .execute();
  }

  /**
  Personal people the cross-owner repair detaches (#1317, spec 5b), ordered by personGroupId. A person is a
  candidate when all three hold:
    - its identity is shared: another owner's person or any space person sits on it;
    - it is not backed: its owner has no live face of the person, or bound to the identity, on a live Timeline or
      Archive asset that a space holding a space person on the identity can see (direct, linked library, linked
      album or album contribution). Membership is not required, because linked libraries and albums reach assets of
      people who never joined. The person's own faces count without their per-face identity row, which the identity
      backfill may not have written yet: the nightly sweep queues the repair without waiting for it;
    - no human linked it there by hand (`manualLinkAt` is null).
  */
  @GenerateSql({ params: [{ afterPersonGroupId: DummyValue.UUID, limit: 100 }] })
  getCrossOwnerRepairCandidates({ afterPersonGroupId, limit }: { afterPersonGroupId?: string; limit: number }) {
    return this.crossOwnerRepairCandidates()
      .select(['person_identity.personGroupId', 'person_identity.ownerId', 'person_identity.identityId'])
      .$if(!!afterPersonGroupId, (qb) => qb.where('person_identity.personGroupId', '>', afterPersonGroupId!))
      .orderBy('person_identity.personGroupId')
      .limit(limit)
      .execute();
  }

  /**
  Detaches one candidate of `getCrossOwnerRepairCandidates`, unless it stopped being one since the page was listed
  (#1317). It takes the merge engine's lock and re-checks the rule in the same transaction, so a manual link
  committed after the listing is kept. Returns whether the person was detached.
  */
  @GenerateSql({ params: [DummyValue.UUID] })
  async detachCrossOwnerCandidate(personGroupId: string): Promise<boolean> {
    return this.db.transaction().execute(async (trx) => {
      // The lock IdentityMergePropagationService.lockMergePropagation takes before any merge writes.
      await sql`select pg_advisory_xact_lock(hashtext('identity-merge-propagation'))`.execute(trx);
      const candidate = await this.crossOwnerRepairCandidates(trx)
        .select('person_identity.personGroupId')
        .where('person_identity.personGroupId', '=', personGroupId)
        .executeTakeFirst();
      if (!candidate) {
        return false;
      }
      await this.detachScopedProfileIn(trx, { type: 'person', id: personGroupId });
      return true;
    });
  }

  @GenerateSql()
  async hasCrossOwnerRepairWork(): Promise<boolean> {
    const row = await this.crossOwnerRepairCandidates()
      .select('person_identity.personGroupId')
      .limit(1)
      .executeTakeFirst();
    return !!row;
  }

  private crossOwnerRepairCandidates(db: Kysely<DB> = this.db) {
    /** The owner's own live faces on photos of a space that shows the person's identity. */
    const sharedFaces = (eb: ExpressionBuilder<DB, 'person_identity'>) =>
      eb
        .selectFrom('asset_face')
        .innerJoin('asset', 'asset.id', 'asset_face.assetId')
        .innerJoin('shared_space_person', 'shared_space_person.identityId', 'person_identity.identityId')
        .select(sql.lit(1).as('one'))
        .whereRef('asset.ownerId', '=', 'person_identity.ownerId')
        .where('asset_face.deletedAt', 'is', null)
        .where('asset.deletedAt', 'is', null)
        .where((eb) => spaceVisibilityGate(eb))
        .where((eb) =>
          eb.or(
            spaceAssetPathBranches(eb, {
              correlateAssetId: 'asset.id',
              correlateLibraryId: 'asset.libraryId',
              scope: { spaceIdRef: 'shared_space_person.spaceId' },
              albumTimelineGate: 'none',
            }),
          ),
        );
    return (
      db
        .selectFrom('person_identity')
        .where('person_identity.manualLinkAt', 'is', null)
        .where((eb) =>
          eb.or([
            eb.exists(
              eb
                .selectFrom('person_identity as other')
                .select(sql.lit(1).as('one'))
                .whereRef('other.identityId', '=', 'person_identity.identityId')
                .whereRef('other.ownerId', '!=', 'person_identity.ownerId'),
            ),
            eb.exists(
              eb
                .selectFrom('shared_space_person')
                .select(sql.lit(1).as('one'))
                .whereRef('shared_space_person.identityId', '=', 'person_identity.identityId'),
            ),
          ]),
        )
        // One condition per way a face belongs to the person: as a single OR neither can use its index, and each person
        // read every face of the library.
        .where((eb) =>
          eb.not(eb.exists(sharedFaces(eb).whereRef('asset_face.personGroupId', '=', 'person_identity.personGroupId'))),
        )
        .where((eb) =>
          eb.not(
            eb.exists(
              sharedFaces(eb)
                .innerJoin('face_identity_face', 'face_identity_face.assetFaceId', 'asset_face.id')
                .whereRef('face_identity_face.identityId', '=', 'person_identity.identityId'),
            ),
          ),
        )
    );
  }

  async detachScopedProfile(profileRef: ScopedPersonProfileRefDto): Promise<string> {
    return this.db.transaction().execute((trx) => this.detachScopedProfileIn(trx, profileRef));
  }

  private async detachScopedProfileIn(trx: Kysely<DB>, profileRef: ScopedPersonProfileRefDto): Promise<string> {
    const profile = await this.getProfileForDetach(profileRef, trx);
    const identity = await trx
      .insertInto('face_identity')
      .values({
        type: profile.identityType,
        representativeFaceId: profile.representativeFaceId,
      } satisfies Insertable<FaceIdentityTable>)
      .returningAll()
      .executeTakeFirstOrThrow();

    await (profileRef.type === 'person'
      ? setPersonIdentity(trx, profileRef.id, identity.id)
      : trx
          .updateTable('shared_space_person')
          .set({ identityId: identity.id })
          .where('id', '=', profileRef.id)
          .where('spaceId', '=', profileRef.spaceId!)
          .execute());
    if (profileRef.type === 'person') {
      // A detached person is no longer linked by hand to anything (#1317).
      await trx
        .updateTable('person_identity')
        .set({ manualLinkAt: null })
        .where('personGroupId', '=', profileRef.id)
        .execute();
    }

    const faceIds = await this.getScopedProfileFaceIds(profileRef, trx);
    if (faceIds.length > 0) {
      // Re-key the faces onto the fresh identity and touch NOTHING else. `source` is deliberately absent:
      // separating a profile is a statement about grouping ("this profile is not the same human as the ones
      // it was grouped with"), not a per-face attestation, and `source='manual'` means precisely the latter
      // — both engines read it, owner-agnostically, as "a human confirmed this face" and exclude it from the
      // cleanup console and from suggestions forever (see isSettledForOwner in utils/face-repair.ts and the
      // manual-link anti-join in face-person-verdict.repository.ts). Stamping it here buried every ML
      // mistake in exactly the contaminated cluster a user separates BECAUSE it is contaminated, with no UI
      // to undo it — the same over-claim the R1 people-merge decision reversed. The identityId rewrite is
      // what makes the separation stick; the source label plays no part in it.
      await trx
        .updateTable('face_identity_face')
        .set({ identityId: identity.id })
        .where('assetFaceId', 'in', faceIds)
        .execute();

      if (profile.representativeFaceId && faceIds.includes(profile.representativeFaceId)) {
        const replacement = await trx
          .selectFrom('face_identity_face')
          .select('assetFaceId')
          .where('identityId', '=', profile.identityId)
          .orderBy('updatedAt', 'desc')
          .executeTakeFirst();

        await trx
          .updateTable('face_identity')
          .set({ representativeFaceId: replacement?.assetFaceId ?? null })
          .where('id', '=', profile.identityId)
          .execute();
      }
    }

    return identity.id;
  }

  private isRepairRole(role: string | null | undefined): boolean {
    return role === SharedSpaceRole.Owner || role === SharedSpaceRole.Editor;
  }

  /**
  Resolve the origin profiles a scoped merge names, applying the merge RBAC to each: a `person` ref must
  be the actor's own, a `space-person` ref must sit in a space where the actor is Owner/Editor. Returns
  null if any ref fails to resolve, so the caller refuses the whole merge rather than silently dropping a
  source. Unlike the profiles the planner later fans out to, these are the ones the actor explicitly named
  — the fan-out is deliberately not RBAC-filtered (see IdentityMergePropagationService).
  */
  async resolveScopedMergeOrigins(
    actorUserId: string,
    refs: ScopedPersonProfileRefDto[],
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<ScopedMergeOrigin[] | null> {
    const origins: ScopedMergeOrigin[] = [];

    for (const ref of refs) {
      if (ref.type === 'person') {
        const row = await db
          .selectFrom('person')
          .select([
            'person.personGroupId',
            'person.ownerId',
            personIdentityId().as('identityId'),
            personType().as('type'),
          ])
          .where('person.personGroupId', '=', ref.id)
          .where('person.ownerId', '=', actorUserId)
          .executeTakeFirst();

        if (!row) {
          return null;
        }

        origins.push({
          kind: 'person',
          id: row.personGroupId,
          ownerId: row.ownerId,
          identityId: row.identityId,
          type: row.type,
        });
        continue;
      }

      if (!ref.spaceId) {
        return null;
      }

      const row = await db
        .selectFrom('shared_space_person')
        .innerJoin('shared_space_member', (join) =>
          join
            .onRef('shared_space_member.spaceId', '=', 'shared_space_person.spaceId')
            .on('shared_space_member.userId', '=', actorUserId),
        )
        .select([
          'shared_space_person.id',
          'shared_space_person.spaceId',
          'shared_space_person.identityId',
          'shared_space_person.type',
          'shared_space_member.role',
        ])
        .where('shared_space_person.id', '=', ref.id)
        .where('shared_space_person.spaceId', '=', ref.spaceId)
        .executeTakeFirst();

      if (!row || !this.isRepairRole(row.role)) {
        return null;
      }

      origins.push({
        kind: 'space-person',
        id: row.id,
        spaceId: row.spaceId,
        identityId: row.identityId,
        type: row.type,
      });
    }

    return origins;
  }

  private async resolveRepairProfile(
    actorUserId: string,
    ref: ScopedPersonProfileRefDto,
  ): Promise<RepairProfile | null> {
    if (ref.type === 'person') {
      const row = await this.db
        .selectFrom('person')
        .innerJoin('person_identity', 'person_identity.personGroupId', 'person.personGroupId')
        .innerJoin('face_identity', 'face_identity.id', 'person_identity.identityId')
        .select([
          'person.personGroupId',
          'person_identity.identityId',
          'person.faceAssetId as representativeFaceId',
          'face_identity.type as identityType',
        ])
        .where('person.personGroupId', '=', ref.id)
        .where('person.ownerId', '=', actorUserId)
        .executeTakeFirst();

      return row?.identityId
        ? {
            type: 'person',
            id: row.personGroupId,
            spaceId: null,
            identityId: row.identityId,
            identityType: row.identityType,
            representativeFaceId: row.representativeFaceId,
          }
        : null;
    }

    if (!ref.spaceId) {
      return null;
    }

    const row = await this.db
      .selectFrom('shared_space_person')
      .innerJoin('face_identity', 'face_identity.id', 'shared_space_person.identityId')
      .innerJoin('shared_space_member', (join) =>
        join
          .onRef('shared_space_member.spaceId', '=', 'shared_space_person.spaceId')
          .on('shared_space_member.userId', '=', actorUserId),
      )
      .select([
        'shared_space_person.id',
        'shared_space_person.spaceId',
        'shared_space_person.identityId',
        'shared_space_person.representativeFaceId',
        'shared_space_member.role',
        'face_identity.type as identityType',
      ])
      .where('shared_space_person.id', '=', ref.id)
      .where('shared_space_person.spaceId', '=', ref.spaceId)
      .executeTakeFirst();

    return row?.identityId && this.isRepairRole(row.role)
      ? {
          type: 'space-person',
          id: row.id,
          spaceId: row.spaceId,
          identityId: row.identityId,
          identityType: row.identityType,
          representativeFaceId: row.representativeFaceId,
        }
      : null;
  }

  private async getProfileForDetach(
    profileRef: ScopedPersonProfileRefDto,
    db: Kysely<DB> = this.db,
  ): Promise<RepairProfile> {
    if (profileRef.type === 'person') {
      const row = await db
        .selectFrom('person')
        .innerJoin('person_identity', 'person_identity.personGroupId', 'person.personGroupId')
        .innerJoin('face_identity', 'face_identity.id', 'person_identity.identityId')
        .select([
          'person.personGroupId',
          'person_identity.identityId',
          'person.faceAssetId as representativeFaceId',
          'face_identity.type as identityType',
        ])
        .where('person.personGroupId', '=', profileRef.id)
        .executeTakeFirstOrThrow();

      return {
        type: 'person',
        id: row.personGroupId,
        spaceId: null,
        identityId: row.identityId!,
        identityType: row.identityType,
        representativeFaceId: row.representativeFaceId,
      };
    }

    const row = await db
      .selectFrom('shared_space_person')
      .innerJoin('face_identity', 'face_identity.id', 'shared_space_person.identityId')
      .select([
        'shared_space_person.id',
        'shared_space_person.spaceId',
        'shared_space_person.identityId',
        'shared_space_person.representativeFaceId',
        'face_identity.type as identityType',
      ])
      .where('shared_space_person.id', '=', profileRef.id)
      .where('shared_space_person.spaceId', '=', profileRef.spaceId!)
      .executeTakeFirstOrThrow();

    return {
      type: 'space-person',
      id: row.id,
      spaceId: row.spaceId,
      identityId: row.identityId!,
      identityType: row.identityType,
      representativeFaceId: row.representativeFaceId,
    };
  }

  private async getScopedProfileFaceIds(profileRef: ScopedPersonProfileRefDto, db: Kysely<DB> = this.db) {
    if (profileRef.type === 'person') {
      const rows = await db.selectFrom('asset_face').select('id').where('personGroupId', '=', profileRef.id).execute();
      return rows.map((row) => row.id);
    }

    const rows = await db
      .selectFrom('shared_space_person_face')
      .select('assetFaceId')
      .where('personId', '=', profileRef.id)
      .execute();
    return rows.map((row) => row.assetFaceId);
  }

  private async areProfileBackingFacesRepairable(
    actorUserId: string,
    profileRef: ScopedPersonProfileRefDto,
  ): Promise<boolean> {
    const faceIds = await this.getScopedProfileFaceIds(profileRef);
    if (faceIds.length === 0) {
      return true;
    }

    const inaccessiblePersonal = await this.db
      .selectFrom('asset_face')
      .innerJoin('person', 'person.personGroupId', 'asset_face.personGroupId')
      .select('asset_face.id')
      .where('asset_face.id', 'in', faceIds)
      .$if(profileRef.type === 'person', (qb) => qb.where('person.personGroupId', '!=', profileRef.id))
      .where('person.ownerId', '!=', actorUserId)
      .limit(1)
      .executeTakeFirst();
    if (inaccessiblePersonal) {
      return false;
    }

    const spaceRows = await this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .leftJoin('shared_space_member', (join) =>
        join
          .onRef('shared_space_member.spaceId', '=', 'shared_space_person.spaceId')
          .on('shared_space_member.userId', '=', actorUserId),
      )
      .select(['shared_space_person.id', 'shared_space_member.role'])
      .where('shared_space_person_face.assetFaceId', 'in', faceIds)
      .$if(profileRef.type === 'space-person', (qb) => qb.where('shared_space_person.id', '!=', profileRef.id))
      .execute();

    return spaceRows.every((row) => this.isRepairRole(row.role));
  }

  @GenerateSql({
    // Documented with the shared-space arms present: that is the superset worth reviewing. A
    // viewer with no timeline-enabled space runs the collapsed predicate instead — see
    // `accessibleTimelineAssetPredicate`.
    params: [
      { userId: DummyValue.UUID, withHidden: true, limit: 51, offset: 0, minimumFaceCount: 3, hasTimelineSpaces: true },
    ],
  })
  async getAccessiblePeopleIdentityPage(input: {
    userId: string;
    withHidden: boolean;
    limit: number;
    offset: number;
    minimumFaceCount: number;
    searchName?: string;
    hasTimelineSpaces?: boolean;
    privateViewer?: PrivateViewer;
  }): Promise<AccessiblePeopleIdentityPageRow[]> {
    if (isNameFirstSearchTerm(input.searchName)) {
      return this.queryAccessiblePeopleByName({ ...input, searchName: input.searchName });
    }

    const rows = await this.queryAccessiblePeoplePage({ ...input, withTotals: false });
    return rows.filter((row): row is AccessiblePeopleIdentityPageRow => row.identityId !== null);
  }

  /**
  The page plus the library-wide header figures, from one query. See {@link withTotals} on
  {@link queryAccessiblePeoplePage} for why the totals are not simply the page's own numbers.
  */
  @GenerateSql({
    params: [
      { userId: DummyValue.UUID, withHidden: true, limit: 51, offset: 0, minimumFaceCount: 3, hasTimelineSpaces: true },
    ],
  })
  async getAccessiblePeoplePageWithTotals(input: {
    userId: string;
    withHidden: boolean;
    type?: string;
    limit: number;
    offset: number;
    minimumFaceCount: number;
    searchName?: string;
    hasTimelineSpaces?: boolean;
    sortBy?: PeopleListSortBy;
    privateViewer?: PrivateViewer;
  }): Promise<{ rows: AccessiblePeopleIdentityPageRow[]; total: number; hidden: number }> {
    const raw = await this.queryAccessiblePeoplePage({ ...input, withTotals: true });
    return {
      // The header figures ride on every row, including the placeholder row returned when the
      // requested page is past the end — so read them before discarding it.
      total: Number(raw[0]?.total ?? 0),
      hidden: Number(raw[0]?.hidden ?? 0),
      rows: raw.filter((row): row is AccessiblePeopleIdentityPageRow => row.identityId !== null),
    };
  }

  private async queryAccessiblePeoplePage(input: {
    userId: string;
    withHidden: boolean;
    /** People-page type filter: 'person' or 'pet'. Undefined/empty returns both. */
    type?: string;
    limit: number;
    offset: number;
    minimumFaceCount: number;
    searchName?: string;
    /** Resolved by the caller when it runs several of these queries, to avoid repeating the lookup. */
    hasTimelineSpaces?: boolean;
    /**
    Order applied before LIMIT/OFFSET (#1417). `photoCount` puts the visible asset count ahead of the name within
    each tier; it is already computed for every candidate (`identity_counts`, needed by the face-count gate), so
    the choice costs only the sort key. Undefined or `name` keeps the alphabetical order.
    */
    sortBy?: PeopleListSortBy;
    /**
    Also derive the library-wide total/hidden header figures from the CTEs this query already
    builds, instead of a third query that rebuilt them from scratch. Every
    returned row carries them; a page past the end returns a single row whose `identityId` is
    null and which carries only the totals.
    */
    withTotals?: boolean;
    privateViewer?: PrivateViewer;
  }): Promise<AccessiblePeoplePageRawRow[]> {
    const searchName = input.searchName ?? '';
    const typeFilter = input.type ?? '';
    const hasTimelineSpaces = input.hasTimelineSpaces ?? (await this.hasTimelineSpaces(input.userId));

    // Fix C — the People header's total/hidden used to come from a third query that rebuilt
    // `accessible_faces` and `accessible_profiles` from scratch. They are derived here instead,
    // off the CTEs this query has already materialised.
    //
    // They are deliberately NOT the page's own figures: totals are library-wide and ignore
    // `withHidden` (so they read off `accessible_profiles`, not `eligible_profiles`), and their
    // "is this identity named" test omits the BTRIM the listing applies. Both asymmetries predate
    // this change and are pinned by characterisation tests; reproducing them exactly is the point.
    //
    // The page is joined onto the totals rather than the other way round, so an empty page (a
    // request past the last page) still returns the header numbers instead of collapsing to no rows.
    const totalsCtes = input.withTotals
      ? sql`,
      all_identity_counts AS (
        SELECT
          accessible_faces."identityId",
          COUNT(DISTINCT accessible_faces."assetId") AS "visibleAssetCount"
        FROM accessible_faces
        GROUP BY accessible_faces."identityId"
      ),
      identity_visibility AS (
        SELECT
          "identityId",
          bool_or("isHidden" = false) AS "hasVisibleProfile",
          bool_or(NULLIF(name, '') IS NOT NULL) AS "hasNamedProfile",
          bool_or(type = 'pet') AS "hasPetProfile"
        FROM accessible_profiles
        GROUP BY "identityId"
      ),
      totals AS (
        SELECT
          COUNT(*) AS total,
          COUNT(*) FILTER (WHERE "hasVisibleProfile" = false) AS hidden
        FROM identity_visibility
        INNER JOIN all_identity_counts ON all_identity_counts."identityId" = identity_visibility."identityId"
        WHERE identity_visibility."hasNamedProfile" = true
          OR (${typeFilter} = 'pet' AND identity_visibility."hasPetProfile")
          OR all_identity_counts."visibleAssetCount" >= ${input.minimumFaceCount}
      )`
      : sql``;
    const totalsColumns = input.withTotals ? sql`, totals.total, totals.hidden` : sql``;
    const totalsFrom = input.withTotals ? sql`FROM totals LEFT JOIN page_rows ON true` : sql`FROM page_rows`;

    // Favorites first and unnamed people last, in either order; unnamed people always go by count, then id.
    const namedKey = sql`lower(NULLIF(BTRIM(best_profiles.name), '')) ASC NULLS LAST`;
    const countKey = sql`identity_counts."visibleAssetCount" DESC`;
    const unnamedCountKey = sql`CASE
                WHEN NULLIF(BTRIM(best_profiles.name), '') IS NULL THEN identity_counts."visibleAssetCount"
              END DESC NULLS LAST`;
    const pageOrder = sql`
              COALESCE(identity_favorites."isFavorite", false) DESC,
              NULLIF(BTRIM(best_profiles.name), '') IS NULL,
              ${input.sortBy === 'photoCount' ? sql`${countKey}, ${namedKey}` : sql`${namedKey}, ${unnamedCountKey}`},
              identity_counts."identityId"`;

    const result = await sql<AccessiblePeoplePageRawRow>`
      WITH timeline_spaces AS (
        SELECT "spaceId"
        FROM shared_space_member
        WHERE "userId" = ${input.userId}
          AND "showInTimeline" = true
      ),
      accessible_faces AS (
        SELECT
          face_identity_face."identityId",
          asset_face."assetId"
        FROM face_identity_face
        INNER JOIN asset_face ON asset_face.id = face_identity_face."assetFaceId"
        INNER JOIN asset ON asset.id = asset_face."assetId"
        WHERE asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility = ${AssetVisibility.Timeline}
          AND (
            ${accessibleTimelineAssetPredicate({ userId: input.userId, hasTimelineSpaces, wholeScope: true })}
          )
          AND ${notPrivateSql(input.privateViewer)}
      ),
      embedded_pet_identities AS (
        SELECT DISTINCT face_identity_face."identityId"
        FROM face_identity_face
        INNER JOIN pet_search ON pet_search."faceId" = face_identity_face."assetFaceId"
      ),
      accessible_profiles AS (
        SELECT
          ${personIdentityId()} AS "identityId",
          person.name,
          person."isHidden",
          person."isFavorite",
          person."updatedAt",
          person."personGroupId" AS "profileId",
          ${personType()} AS type,
          0 AS "profileRank"
        FROM person
        WHERE person."ownerId" = ${input.userId}
          AND ${personIdentityId()} IS NOT NULL
          AND EXISTS (
            SELECT 1 FROM accessible_faces WHERE accessible_faces."identityId" = ${personIdentityId()}
          )
          AND (${typeFilter} = '' OR ${personType()} = ${typeFilter})
          AND (
            NOT ${personIsPet()}
            OR ${personIdentityId()} IN (SELECT "identityId" FROM embedded_pet_identities)
            OR ${humanEmbeddedIdentity(personIdentityId())}
          )
        UNION ALL
        SELECT
          shared_space_person."identityId",
          COALESCE(NULLIF(shared_space_person_alias.alias, ''), shared_space_person.name, '') AS name,
          shared_space_person."isHidden",
          ${identityFavorite(input.userId, sql.ref<string | null>('shared_space_person.identityId'))} AS "isFavorite",
          shared_space_person."updatedAt",
          shared_space_person.id AS "profileId",
          shared_space_person.type,
          CASE WHEN NULLIF(shared_space_person_alias.alias, '') IS NULL THEN 2 ELSE 1 END AS "profileRank"
        FROM shared_space_person
        INNER JOIN timeline_spaces ON timeline_spaces."spaceId" = shared_space_person."spaceId"
        LEFT JOIN shared_space_person_alias
          ON shared_space_person_alias."personId" = shared_space_person.id
          AND shared_space_person_alias."userId" = ${input.userId}
        WHERE shared_space_person."identityId" IS NOT NULL
          AND EXISTS (
            SELECT 1
            FROM shared_space_person_face
            INNER JOIN asset_face AS profile_face
              ON profile_face.id = shared_space_person_face."assetFaceId"
            INNER JOIN asset ON asset.id = profile_face."assetId"
            WHERE shared_space_person_face."personId" = shared_space_person.id
              AND profile_face."deletedAt" IS NULL
              AND profile_face."isVisible" = true
              AND ${notPrivateSql(input.privateViewer)}
          )
          AND EXISTS (
            SELECT 1 FROM accessible_faces WHERE accessible_faces."identityId" = shared_space_person."identityId"
          )
          AND (${typeFilter} = '' OR shared_space_person.type = ${typeFilter})
          AND (
            shared_space_person.type <> 'pet'
            OR shared_space_person."identityId" IN (SELECT "identityId" FROM embedded_pet_identities)
            OR ${humanEmbeddedIdentity(sql.ref('shared_space_person.identityId'))}
          )
      ),
      eligible_profiles AS (
        SELECT *
        FROM accessible_profiles
        WHERE (${input.withHidden}::boolean OR "isHidden" = false)
          AND (${searchName} = '' OR ${unaccentedNameMatches(sql.ref('name'), `%${searchName}%`)})
      ),
      -- Pets are exempt from the minimumFaceCount gate below: pet clustering already applied its
      -- own petRecognition.minFaces, and re-applying a human-tuned threshold hides exactly the
      -- single-photo pets that setting exists to surface.
      identity_types AS (
        SELECT "identityId", bool_or(type = 'pet') AS "isPet"
        FROM eligible_profiles
        GROUP BY "identityId"
      ),
      identity_counts AS (
        SELECT
          accessible_faces."identityId",
          COUNT(DISTINCT accessible_faces."assetId") AS "visibleAssetCount"
        FROM accessible_faces
        WHERE EXISTS (
          SELECT 1 FROM eligible_profiles WHERE eligible_profiles."identityId" = accessible_faces."identityId"
        )
        GROUP BY accessible_faces."identityId"
      ),
      best_profiles AS (
        SELECT DISTINCT ON ("identityId")
          "identityId",
          name
        FROM eligible_profiles
        ORDER BY
          "identityId",
          NULLIF(BTRIM(name), '') IS NULL,
          "profileRank",
          lower(NULLIF(BTRIM(name), '')),
          "updatedAt" DESC,
          "profileId"
      ),
      identity_favorites AS (
        SELECT
          "identityId",
          bool_or(COALESCE("isFavorite", false)) AS "isFavorite"
        FROM eligible_profiles
        GROUP BY "identityId"
      ),
      page_rows AS (
        SELECT
          identity_counts."identityId",
          identity_counts."visibleAssetCount",
          ROW_NUMBER() OVER (ORDER BY ${pageOrder}) AS ord
        FROM identity_counts
        INNER JOIN best_profiles ON best_profiles."identityId" = identity_counts."identityId"
        INNER JOIN identity_favorites ON identity_favorites."identityId" = identity_counts."identityId"
        INNER JOIN identity_types ON identity_types."identityId" = identity_counts."identityId"
        WHERE NULLIF(BTRIM(best_profiles.name), '') IS NOT NULL
          OR (${typeFilter} = 'pet' AND identity_types."isPet")
          OR identity_counts."visibleAssetCount" >= ${input.minimumFaceCount}
        ORDER BY ${pageOrder}
        LIMIT ${input.limit}
        OFFSET ${input.offset}
      )${totalsCtes}
      SELECT
        page_rows."identityId",
        page_rows."visibleAssetCount"${totalsColumns}
      ${totalsFrom}
      ORDER BY page_rows.ord
    `.execute(this.db);

    return result.rows;
  }

  /**
  The people search page for a term {@link isNameFirstSearchTerm} accepts, name first (#1234). Same rows and order
  as {@link queryAccessiblePeoplePage} with that term; see specs/2026-12-01-people-name-search-performance-design.md.

  The general query materialises every accessible face of the library (`accessible_faces`) before the name filter
  applies, so a search costs as much as listing everyone. Here the two profile branches keep their expressions but
  filter by hidden state and name first; each candidate identity is then checked with one EXISTS over the same face
  conditions, which stops at its first accessible face; and the visible assets are counted only for the page.

  What the general query computes and this one drops, because a name-first term makes it constant: the face-count
  gate (every best name is non-blank), the count term of the order (it applies to unnamed identities only), and the
  type filter (the search sends none).
  */
  private async queryAccessiblePeopleByName(input: {
    userId: string;
    withHidden: boolean;
    limit: number;
    offset: number;
    searchName: string;
    hasTimelineSpaces?: boolean;
    privateViewer?: PrivateViewer;
  }): Promise<AccessiblePeopleIdentityPageRow[]> {
    const hasTimelineSpaces = input.hasTimelineSpaces ?? (await this.hasTimelineSpaces(input.userId));
    const namePattern = `%${input.searchName}%`;
    // The conditions of `accessible_faces` in queryAccessiblePeoplePage, for one identity.
    const accessibleFacesOf = (identityId: RawBuilder<unknown>) => sql`
        FROM face_identity_face
        INNER JOIN asset_face ON asset_face.id = face_identity_face."assetFaceId"
        INNER JOIN asset ON asset.id = asset_face."assetId"
        WHERE face_identity_face."identityId" = ${identityId}
          AND asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility = ${AssetVisibility.Timeline}
          AND (
            ${accessibleTimelineAssetPredicate({ userId: input.userId, hasTimelineSpaces })}
          )
          AND ${notPrivateSql(input.privateViewer)}`;

    // `ordered_identities` sorts before the EXISTS test and OFFSET 0 keeps the planner from pushing that test below
    // the sort, so the LIMIT stops the EXISTS probes once the page is full instead of probing every candidate.
    const result = await sql<AccessiblePeopleIdentityPageRow>`
      WITH timeline_spaces AS (
        SELECT "spaceId"
        FROM shared_space_member
        WHERE "userId" = ${input.userId}
          AND "showInTimeline" = true
      ),
      embedded_pet_identities AS (
        SELECT DISTINCT face_identity_face."identityId"
        FROM face_identity_face
        INNER JOIN pet_search ON pet_search."faceId" = face_identity_face."assetFaceId"
      ),
      candidate_profiles AS (
        SELECT
          ${personIdentityId()} AS "identityId",
          person.name,
          person."isFavorite",
          person."updatedAt",
          person."personGroupId" AS "profileId",
          0 AS "profileRank"
        FROM person
        WHERE person."ownerId" = ${input.userId}
          AND ${personIdentityId()} IS NOT NULL
          AND (${input.withHidden}::boolean OR person."isHidden" = false)
          AND ${unaccentedNameMatches(sql.ref('person.name'), namePattern)}
          AND (
            NOT ${personIsPet()}
            OR ${personIdentityId()} IN (SELECT "identityId" FROM embedded_pet_identities)
            OR ${humanEmbeddedIdentity(personIdentityId())}
          )
        UNION ALL
        SELECT
          shared_space_person."identityId",
          COALESCE(NULLIF(shared_space_person_alias.alias, ''), shared_space_person.name, '') AS name,
          ${identityFavorite(input.userId, sql.ref<string | null>('shared_space_person.identityId'))} AS "isFavorite",
          shared_space_person."updatedAt",
          shared_space_person.id AS "profileId",
          CASE WHEN NULLIF(shared_space_person_alias.alias, '') IS NULL THEN 2 ELSE 1 END AS "profileRank"
        FROM shared_space_person
        INNER JOIN timeline_spaces ON timeline_spaces."spaceId" = shared_space_person."spaceId"
        LEFT JOIN shared_space_person_alias
          ON shared_space_person_alias."personId" = shared_space_person.id
          AND shared_space_person_alias."userId" = ${input.userId}
        WHERE shared_space_person."identityId" IS NOT NULL
          AND (${input.withHidden}::boolean OR shared_space_person."isHidden" = false)
          AND ${unaccentedNameMatches(
            sql`COALESCE(NULLIF(shared_space_person_alias.alias, ''), shared_space_person.name, '')`,
            namePattern,
          )}
          AND EXISTS (
            SELECT 1
            FROM shared_space_person_face
            INNER JOIN asset_face AS profile_face
              ON profile_face.id = shared_space_person_face."assetFaceId"
            INNER JOIN asset ON asset.id = profile_face."assetId"
            WHERE shared_space_person_face."personId" = shared_space_person.id
              AND profile_face."deletedAt" IS NULL
              AND profile_face."isVisible" = true
              AND ${notPrivateSql(input.privateViewer)}
          )
          AND (
            shared_space_person.type <> 'pet'
            OR shared_space_person."identityId" IN (SELECT "identityId" FROM embedded_pet_identities)
            OR ${humanEmbeddedIdentity(sql.ref('shared_space_person.identityId'))}
          )
      ),
      best_profiles AS (
        SELECT DISTINCT ON ("identityId")
          "identityId",
          name
        FROM candidate_profiles
        ORDER BY
          "identityId",
          NULLIF(BTRIM(name), '') IS NULL,
          "profileRank",
          lower(NULLIF(BTRIM(name), '')),
          "updatedAt" DESC,
          "profileId"
      ),
      identity_favorites AS (
        SELECT
          "identityId",
          bool_or(COALESCE("isFavorite", false)) AS "isFavorite"
        FROM candidate_profiles
        GROUP BY "identityId"
      ),
      ordered_identities AS (
        SELECT
          best_profiles."identityId",
          COALESCE(identity_favorites."isFavorite", false) AS "isFavorite",
          lower(NULLIF(BTRIM(best_profiles.name), '')) AS "sortName"
        FROM best_profiles
        INNER JOIN identity_favorites ON identity_favorites."identityId" = best_profiles."identityId"
        ORDER BY "isFavorite" DESC, "sortName" ASC NULLS LAST, "identityId"
        OFFSET 0
      ),
      page_rows AS (
        SELECT ordered_identities.*
        FROM ordered_identities
        WHERE EXISTS (
          SELECT 1 ${accessibleFacesOf(sql.ref('ordered_identities.identityId'))}
        )
        ORDER BY "isFavorite" DESC, "sortName" ASC NULLS LAST, "identityId"
        LIMIT ${input.limit}
        OFFSET ${input.offset}
      )
      SELECT
        page_rows."identityId",
        (
          SELECT COUNT(DISTINCT asset_face."assetId") ${accessibleFacesOf(sql.ref('page_rows.identityId'))}
        ) AS "visibleAssetCount"
      FROM page_rows
      ORDER BY page_rows."isFavorite" DESC, page_rows."sortName" ASC NULLS LAST, page_rows."identityId"
    `.execute(this.db);

    return result.rows;
  }

  @GenerateSql({
    // As above: documents the shared-space form, which is also the uncounted path (the counted
    // path emits no accessibility predicate at all).
    params: [{ userId: DummyValue.UUID, identityIds: [DummyValue.UUID], withHidden: true, hasTimelineSpaces: true }],
  })
  async hydrateAccessiblePeople(input: {
    userId: string;
    identityIds: string[];
    withHidden: boolean;
    /**
    Per-identity `COUNT(DISTINCT assetId)` the caller has already computed, keyed by identity id.
    
    `getAccessiblePeopleIdentityPage` produces exactly this number (its `visibleAssetCount`) for
    every identity it returns, so the two callers that page first — {@link getAccessiblePeople}
    and {@link searchAccessiblePeople} — can hand it over instead of making this query rebuild
    the `accessible_faces` CTE to recompute the identical value. On a large library that
    recomputation dominated `GET /api/people`.
    
    Supplying it must not change the result. Two invariants make that hold, and both are pinned
    by tests: the counts are the same aggregate over the same CTE definition, and an identity
    only reaches this method because the page query already established it is accessible — which
    is what the dropped `EXISTS (accessible_faces)` guard was re-checking. Identities absent from
    the map (or counted zero, which the page query never emits) are dropped, matching the
    uncounted path where they fall out of `ranked_profiles`.
    */
    assetCounts?: ReadonlyMap<string, number>;
    /** Resolved by the caller when it runs several of these queries, to avoid repeating the lookup. */
    hasTimelineSpaces?: boolean;
    privateViewer?: PrivateViewer;
  }): Promise<PersonResponseDto[]> {
    const countedIdentities = input.assetCounts
      ? input.identityIds
          .map((identityId) => [identityId, input.assetCounts?.get(identityId)] as const)
          .filter((entry): entry is readonly [string, number] => typeof entry[1] === 'number' && entry[1] > 0)
      : undefined;

    const requestedIds = countedIdentities ? countedIdentities.map(([identityId]) => identityId) : input.identityIds;
    if (requestedIds.length === 0) {
      return [];
    }

    const identityIds = sql`array[${sql.join(requestedIds)}]::uuid[]`;

    // Only the uncounted path emits an accessibility predicate, so skip the lookup entirely on the
    // hot path rather than paying a round-trip for a value that is never interpolated.
    const hasTimelineSpaces =
      !countedIdentities && (input.hasTimelineSpaces ?? (await this.hasTimelineSpaces(input.userId)));

    // With counts supplied, carry them alongside the ids through a parallel unnest so the whole
    // accessible_faces/asset_counts pair can be dropped from the query.
    const requestedIdentities = countedIdentities
      ? sql`
        SELECT *
        FROM unnest(
          ${identityIds},
          array[${sql.join(countedIdentities.map(([, numberOfAssets]) => numberOfAssets))}]::bigint[]
        ) WITH ORDINALITY AS requested("identityId", "numberOfAssets", ord)
      `
      : sql`
        SELECT *
        FROM unnest(${identityIds}) WITH ORDINALITY AS requested("identityId", ord)
      `;

    const accessibleFacesCte = countedIdentities
      ? sql``
      : sql`accessible_faces AS (
        SELECT
          face_identity_face."identityId",
          asset_face."assetId"
        FROM face_identity_face
        INNER JOIN requested_identities ON requested_identities."identityId" = face_identity_face."identityId"
        INNER JOIN asset_face ON asset_face.id = face_identity_face."assetFaceId"
        INNER JOIN asset ON asset.id = asset_face."assetId"
        WHERE asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
          AND asset."deletedAt" IS NULL
          AND asset."isOffline" = false
          AND asset.visibility = ${AssetVisibility.Timeline}
          AND (
            ${accessibleTimelineAssetPredicate({ userId: input.userId, hasTimelineSpaces })}
          )
          AND ${notPrivateSql(input.privateViewer)}
      ),
      asset_counts AS (
        SELECT
          "identityId",
          COUNT(DISTINCT "assetId") AS "numberOfAssets"
        FROM accessible_faces
        GROUP BY "identityId"
      ),`;

    // Accessibility was already established by the page query for every identity we were handed,
    // so the counted path drops the re-check that the accessible_faces CTE existed to answer.
    const accessibilityFilter = countedIdentities
      ? sql``
      : sql`WHERE EXISTS (SELECT 1 FROM accessible_faces WHERE accessible_faces."identityId" = profiles."identityId")`;
    const numberOfAssetsColumn = countedIdentities
      ? sql`requested_identities."numberOfAssets"`
      : sql`asset_counts."numberOfAssets"`;
    const assetCountsJoin = countedIdentities
      ? sql``
      : sql`LEFT JOIN asset_counts ON asset_counts."identityId" = requested_identities."identityId"`;

    const result = await sql<HydratedAccessiblePersonRow>`
      WITH requested_identities AS (${requestedIdentities}),
      timeline_spaces AS (
        SELECT "spaceId"
        FROM shared_space_member
        WHERE "userId" = ${input.userId}
          AND "showInTimeline" = true
      ),
      ${accessibleFacesCte}
      profiles AS (
        SELECT
          'user-person'::text AS "profileType",
          person."personGroupId" AS "profileId",
          NULL::uuid AS "spaceId",
          ${personIdentityId()} AS "identityId",
          person.name,
          person."birthDate",
          CASE WHEN person."birthDate" IS NOT NULL THEN 'manual' ELSE 'none' END AS "birthDateSource",
          person."updatedAt" AS "birthDateSourceUpdatedAt",
          person."thumbnailPath",
          person."isHidden",
          person."isFavorite",
          person.color,
          person."updatedAt",
          ${personType()} AS type,
          ${personSpecies()} AS species,
          0 AS "profileRank"
        FROM person
        INNER JOIN person_identity ON person_identity."personGroupId" = person."personGroupId"
        INNER JOIN requested_identities ON requested_identities."identityId" = person_identity."identityId"
        WHERE person."ownerId" = ${input.userId}
          AND (${input.withHidden}::boolean OR person."isHidden" = false)
        UNION ALL
        SELECT
          'space-person'::text AS "profileType",
          shared_space_person.id AS "profileId",
          shared_space_person."spaceId",
          shared_space_person."identityId",
          COALESCE(NULLIF(shared_space_person_alias.alias, ''), shared_space_person.name, '') AS name,
          shared_space_person."birthDate",
          shared_space_person."birthDateSource",
          shared_space_person."birthDateSourceUpdatedAt",
          ''::text AS "thumbnailPath",
          shared_space_person."isHidden",
          ${identityFavorite(input.userId, sql.ref<string | null>('shared_space_person.identityId'))} AS "isFavorite",
          NULL::text AS color,
          shared_space_person."updatedAt",
          shared_space_person.type,
          NULL::text AS species,
          CASE WHEN NULLIF(shared_space_person_alias.alias, '') IS NULL THEN 2 ELSE 1 END AS "profileRank"
        FROM shared_space_person
        INNER JOIN requested_identities ON requested_identities."identityId" = shared_space_person."identityId"
        INNER JOIN timeline_spaces ON timeline_spaces."spaceId" = shared_space_person."spaceId"
        LEFT JOIN shared_space_person_alias
          ON shared_space_person_alias."personId" = shared_space_person.id
          AND shared_space_person_alias."userId" = ${input.userId}
        WHERE (${input.withHidden}::boolean OR shared_space_person."isHidden" = false)
          AND EXISTS (
            SELECT 1
            FROM shared_space_person_face
            INNER JOIN asset_face AS profile_face
              ON profile_face.id = shared_space_person_face."assetFaceId"
            INNER JOIN asset ON asset.id = profile_face."assetId"
            WHERE shared_space_person_face."personId" = shared_space_person.id
              AND profile_face."deletedAt" IS NULL
              AND profile_face."isVisible" = true
              AND ${notPrivateSql(input.privateViewer)}
          )
      ),
      ranked_profiles AS (
        SELECT
          profiles.*,
          row_number() OVER (
            PARTITION BY profiles."identityId"
            ORDER BY
              NULLIF(profiles.name, '') IS NULL,
              profiles."profileRank",
              lower(profiles.name),
              profiles."updatedAt" DESC,
              profiles."profileId"
          ) AS display_rn,
          row_number() OVER (
            PARTITION BY profiles."identityId"
            ORDER BY
              CASE
                WHEN profiles."profileType" = 'user-person' THEN 0
                ELSE profiles."profileRank"
              END,
              NULLIF(profiles.name, '') IS NULL,
              lower(profiles.name),
              profiles."updatedAt" DESC,
              profiles."profileId"
          ) AS primary_rn,
          row_number() OVER (
            PARTITION BY profiles."identityId"
            ORDER BY
              profiles."birthDate" IS NULL,
              CASE WHEN profiles."profileType" = 'user-person' THEN 0 ELSE 1 END,
              CASE profiles."birthDateSource"
                WHEN 'manual' THEN 0
                WHEN 'inherited' THEN 1
                ELSE 2
              END,
              profiles."birthDateSourceUpdatedAt" DESC NULLS LAST,
              profiles."updatedAt" DESC,
              profiles."profileId"
          ) AS birthdate_rn
        FROM profiles
        ${accessibilityFilter}
      )
      SELECT
        primary_profiles."profileType",
        primary_profiles."profileId",
        primary_profiles."spaceId",
        COALESCE(NULLIF(display_profiles.name, ''), primary_profiles.name, '') AS name,
        COALESCE(birthdate_profiles."birthDate", primary_profiles."birthDate") AS "birthDate",
        primary_profiles."thumbnailPath",
        primary_profiles."isHidden",
        primary_profiles."isFavorite",
        primary_profiles.color,
        primary_profiles."updatedAt",
        primary_profiles.type,
        primary_profiles.species,
        ${numberOfAssetsColumn} AS "numberOfAssets"
      FROM requested_identities
      INNER JOIN ranked_profiles AS primary_profiles
        ON primary_profiles."identityId" = requested_identities."identityId"
        AND primary_profiles.primary_rn = 1
      INNER JOIN ranked_profiles AS display_profiles
        ON display_profiles."identityId" = requested_identities."identityId"
        AND display_profiles.display_rn = 1
      INNER JOIN ranked_profiles AS birthdate_profiles
        ON birthdate_profiles."identityId" = requested_identities."identityId"
        AND birthdate_profiles.birthdate_rn = 1
      ${assetCountsJoin}
      ORDER BY requested_identities.ord
    `.execute(this.db);

    return result.rows.map((row) => this.mapAccessiblePerson(row));
  }

  private mapAccessiblePerson(row: HydratedAccessiblePersonRow): PersonResponseDto {
    const primaryProfile =
      row.profileType === 'space-person'
        ? { type: row.profileType, id: row.profileId, spaceId: row.spaceId ?? undefined }
        : { type: row.profileType, id: row.profileId };

    return {
      id: row.profileId,
      name: row.name ?? '',
      birthDate: asDateString(row.birthDate),
      thumbnailPath: row.profileType === 'user-person' ? (row.thumbnailPath ?? '') : '',
      isHidden: row.isHidden,
      isFavorite: row.isFavorite ?? undefined,
      color: row.color ?? undefined,
      updatedAt: asDateTimeString(row.updatedAt) ?? undefined,
      primaryProfile,
      filterId: `${row.profileType === 'space-person' ? 'space-person' : 'person'}:${row.profileId}`,
      numberOfAssets: Number(row.numberOfAssets ?? 0),
      type: row.type ?? 'person',
      species: row.species,
      // Gallery: person sharing is dormant (specs/2026-10-01-upstream-person-sharing-dormant-design.md).
      otherPeople: [],
      sharedBy: [],
      sharedWith: [],
    };
  }

  /**
  The rule every writer and merge follows, so that a merge and another save on the same people wait for each
  other instead of crossing (#1691):

  - A merge locks its identity rows first, in id order, before it writes anything (`lockIdentitiesForMerge`).
  - A writer holds FOR KEY SHARE on the identity it was given until it commits. It is taken here, and the
    foreign key of any row that points at an identity takes the same lock. So an identity
    is never deleted under a link that is being written, and a writer that waited for a merge gets the
    surviving identity from the re-read below.
  - A profile's link is only created while it is still empty. It is never overwritten here.

  Pass a transaction and write in it: the lock ends with the transaction. Ask for the identity before
  touching faces or profiles, as a merge does.
  */
  @GenerateSql({ params: [DummyValue.UUID] })
  async ensurePersonIdentity(personId: string, db: Kysely<DB> | Transaction<DB> = this.db): Promise<FaceIdentity> {
    const ensure = async (runner: Kysely<DB> | Transaction<DB>) => {
      // Each further round means a merge or another ensure committed on this person since the last one.
      for (let attempt = 0; attempt < ENSURE_IDENTITY_ATTEMPTS; attempt++) {
        const person = await runner
          .selectFrom('person')
          .select([
            'personGroupId',
            'ownerId',
            personIdentityId().as('identityId'),
            personType().as('type'),
            'faceAssetId',
          ])
          .where('personGroupId', '=', personId)
          .executeTakeFirstOrThrow();

        if (person.identityId) {
          // Not by person.identityId: a merge committed since that read re-pointed the person and deleted the identity (#1550).
          const identity = await runner
            .selectFrom('person_identity')
            .innerJoin('face_identity', 'face_identity.id', 'person_identity.identityId')
            .selectAll('face_identity')
            .where('person_identity.personGroupId', '=', person.personGroupId)
            .forKeyShare('face_identity')
            .executeTakeFirst();
          if (identity) {
            return identity;
          }
          // the lock waited for a merge that deleted the identity: read the person's new link
          continue;
        }

        const identity = await runner
          .insertInto('face_identity')
          .values({
            type: person.type,
            representativeFaceId: person.faceAssetId,
          } satisfies Insertable<FaceIdentityTable>)
          .returningAll()
          .executeTakeFirstOrThrow();

        // Only into an empty link. This waits for a merge or another ensure that is linking the person right now,
        // and then leaves that link alone: overwriting it undid the merge.
        const linked = await runner
          .insertInto('person_identity')
          .values({ personGroupId: person.personGroupId, ownerId: person.ownerId, identityId: identity.id })
          .onConflict((oc) => oc.column('personGroupId').doNothing())
          .returning('personGroupId')
          .executeTakeFirst();
        if (linked) {
          return identity;
        }
        await runner.deleteFrom('face_identity').where('id', '=', identity.id).execute();
      }
      throw new Error(`Person ${personId} kept changing identity, try again`);
    };

    return db.isTransaction ? ensure(db) : db.transaction().execute(ensure);
  }

  async getMergePropagationProfiles(
    input: MergePropagationProfileInput,
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<MergePropagationProfile[]> {
    const { personIds, identityIds } = this.parseMergePropagationProfileInput(input);
    const profiles: MergePropagationProfile[] = [];

    if (personIds.length > 0 || identityIds.length > 0) {
      let query = db
        .selectFrom('person')
        .leftJoin('person_identity', 'person_identity.personGroupId', 'person.personGroupId')
        .select(({ selectFrom }) => [
          'person.personGroupId',
          'person.ownerId',
          'person_identity.identityId',
          personType().as('type'),
          'person.name',
          selectFrom('asset_face')
            .select(sql<number>`count(*)::int`.as('faceCount'))
            .whereRef('asset_face.personGroupId', '=', 'person.personGroupId')
            .as('faceCount'),
        ]);

      query =
        personIds.length > 0
          ? query.where('person.personGroupId', 'in', personIds)
          : query.where('person_identity.identityId', 'in', identityIds);

      const people = await query.execute();
      profiles.push(
        ...people.map((person) => ({
          kind: 'person' as const,
          id: person.personGroupId,
          ownerId: person.ownerId,
          identityId: person.identityId,
          type: person.type,
          name: person.name,
          faceCount: person.faceCount ?? 0,
        })),
      );
    }

    if (identityIds.length > 0 && personIds.length === 0) {
      const spacePeople = await db
        .selectFrom('shared_space_person')
        .select([
          'shared_space_person.id',
          'shared_space_person.spaceId',
          'shared_space_person.identityId',
          'shared_space_person.type',
          'shared_space_person.name',
          'shared_space_person.faceCount',
        ])
        .where('shared_space_person.identityId', 'in', identityIds)
        .execute();

      profiles.push(
        ...spacePeople.map((person) => ({
          kind: 'space-person' as const,
          id: person.id,
          spaceId: person.spaceId,
          identityId: person.identityId,
          type: person.type,
          name: person.name,
          faceCount: person.faceCount ?? 0,
        })),
      );
    }

    return profiles;
  }

  private parseMergePropagationProfileInput(input: MergePropagationProfileInput): {
    personIds: string[];
    identityIds: string[];
  } {
    switch (input.mode) {
      case 'profiles': {
        if (Object.hasOwn(input, 'identityIds')) {
          throw new Error('Cannot lookup merge propagation profiles by profile ids and identity ids in the same call');
        }

        return { personIds: [...new Set(input.personIds)].filter(Boolean), identityIds: [] };
      }

      case 'identities': {
        if (Object.hasOwn(input, 'personIds')) {
          throw new Error('Cannot lookup merge propagation profiles by profile ids and identity ids in the same call');
        }

        return { personIds: [], identityIds: [...new Set(input.identityIds)].filter(Boolean) };
      }

      default: {
        throw new Error('Invalid merge propagation profile lookup mode');
      }
    }
  }

  /**
  The space person's identity, minting one if it has none.
  
  `adoptIdentityId`: when the space person has no identity yet, take this existing one instead of
  minting a new one. The caller passes it when the space person is the same human as an existing
  owner person (§6.3.1), so the owner layer reuses that person rather than gaining a duplicate.
  Skipped when another space person in the same space already holds the identity, because
  `(spaceId, identityId)` is unique; the person then gets a fresh identity as before.
  */
  @GenerateSql({ params: [DummyValue.UUID] })
  async ensureSpacePersonIdentity(
    spacePersonId: string,
    db: Kysely<DB> | Transaction<DB> = this.db,
    { adoptIdentityId }: { adoptIdentityId?: string | null } = {},
  ): Promise<FaceIdentity> {
    // The locking and write rule is on ensurePersonIdentity.
    const ensure = async (runner: Kysely<DB> | Transaction<DB>) => {
      for (let attempt = 0; attempt < ENSURE_IDENTITY_ATTEMPTS; attempt++) {
        const person = await runner
          .selectFrom('shared_space_person')
          .select(['id', 'spaceId', 'identityId', 'type', 'representativeFaceId'])
          .where('id', '=', spacePersonId)
          .executeTakeFirstOrThrow();

        if (person.identityId) {
          // Not by person.identityId: a merge committed since that read re-pointed the person and deleted the identity.
          const identity = await runner
            .selectFrom('shared_space_person')
            .innerJoin('face_identity', 'face_identity.id', 'shared_space_person.identityId')
            .selectAll('face_identity')
            .where('shared_space_person.id', '=', person.id)
            .forKeyShare('face_identity')
            .executeTakeFirst();
          if (identity) {
            return identity;
          }
          continue;
        }

        // A guarded update that finds the link taken still leaves its row lock on the Space person. Holding that
        // while waiting for an identity is the reverse of a merge's order, so a round that loses is rolled back.
        await sql`SAVEPOINT ensure_space_person_identity`.execute(runner);

        // The caller read adoptIdentityId earlier. Locked first, so a merge either waits for this link and takes
        // the person along, or has already deleted the identity and nothing is adopted.
        const adoptable = adoptIdentityId
          ? await runner
              .selectFrom('face_identity')
              .selectAll()
              .where('id', '=', adoptIdentityId)
              .forKeyShare()
              .executeTakeFirst()
          : undefined;
        if (adoptable) {
          const adopted = await runner
            .updateTable('shared_space_person')
            .set({ identityId: adoptable.id })
            .where('id', '=', person.id)
            .where('identityId', 'is', null)
            .where((eb) =>
              eb.not(
                eb.exists(
                  eb
                    .selectFrom('shared_space_person as holder')
                    .select('holder.id')
                    .where('holder.spaceId', '=', person.spaceId)
                    .where('holder.identityId', '=', adoptable.id),
                ),
              ),
            )
            .executeTakeFirst();
          if (Number(adopted.numUpdatedRows) > 0) {
            return adoptable;
          }
        }

        const identity = await runner
          .insertInto('face_identity')
          .values({
            type: person.type,
            representativeFaceId: person.representativeFaceId,
          } satisfies Insertable<FaceIdentityTable>)
          .returningAll()
          .executeTakeFirstOrThrow();

        // Only while the link is still empty: this waits for a merge that is linking the person right now.
        const linked = await runner
          .updateTable('shared_space_person')
          .set({ identityId: identity.id })
          .where('id', '=', person.id)
          .where('identityId', 'is', null)
          .executeTakeFirst();
        if (Number(linked.numUpdatedRows) > 0) {
          return identity;
        }
        await sql`ROLLBACK TO SAVEPOINT ensure_space_person_identity`.execute(runner);
      }
      throw new Error(`Space person ${spacePersonId} kept changing identity, try again`);
    };

    return db.isTransaction ? ensure(db) : db.transaction().execute(ensure);
  }

  @GenerateSql({
    params: [{ assetFaceId: DummyValue.UUID, identityId: DummyValue.UUID, source: 'owner-person' }],
  })
  async linkFace(input: LinkFaceInput): Promise<FaceIdentityFace> {
    return this.replaceFaceIdentity(input);
  }

  // Spec §6.2 (Slice 4): does this face already carry an identity? `createSpacePerson` needs this
  // BEFORE deciding whether a plain `createPerson` is safe, or whether it must route through
  // `createOrGetPersonForIdentity` instead — a face left over from an earlier attach/detach cycle
  // (or ML backfill) may already resolve to an identity that a space person here already holds,
  // and a plain insert would violate `shared_space_person_spaceId_identityId_key` (F-33).
  // `assetFaceId` is `face_identity_face`'s primary key, so at most one row can match.
  @GenerateSql({ params: [DummyValue.UUID] })
  async getIdentityIdForFace(
    assetFaceId: string,
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<string | undefined> {
    const row = await db
      .selectFrom('face_identity_face')
      .select('identityId')
      .where('assetFaceId', '=', assetFaceId)
      .executeTakeFirst();
    return row?.identityId;
  }

  // The positive verdict read, scoped to a bounded set of faces. `source='manual'` is the durable record
  // that a human placed a face on a person — written by every human reassignment, keyed by identity so it
  // survives merges, and replaced (never accumulated) by the next human reassignment. Both face engines
  // exclude these faces from their queues.
  // H6: face-assignment.service.ts calls this for every flagged face in a scan. minFaces is admin-settable, so
  // a full-library scan can pass every flagged face in the instance — chunked at 1000, matching every
  // sibling bulk face path in this file (replaceFaceIdentities, demoteManualFaceLinks): one id is one bind
  // parameter, so an unchunked IN-list breaks at Postgres's 65 535-parameter ceiling.
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async getManualLinkedFaceIds(assetFaceIds: string[]): Promise<Set<string>> {
    const linked = new Set<string>();
    if (assetFaceIds.length === 0) {
      return linked;
    }
    for (let index = 0; index < assetFaceIds.length; index += 1000) {
      const rows = await this.db
        .selectFrom('face_identity_face')
        .select('assetFaceId')
        .where('assetFaceId', 'in', assetFaceIds.slice(index, index + 1000))
        .where('source', '=', 'manual')
        .execute();
      for (const row of rows) {
        linked.add(row.assetFaceId);
      }
    }
    return linked;
  }

  // personId -> the verdict tokens that person answers to. A negative verdict recorded against the person's
  // IDENTITY has to match a suspicion aimed at the person itself, which is what the identity token provides;
  // the person token remains so verdicts written before the person had an identity keep matching.
  //
  // H6: chunked at 1000 for the same reason as getManualLinkedFaceIds above — face-assignment.service.ts calls
  // this for every suspected owner in a scan, and minFaces is admin-settable.
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async getPersonVerdictTokens(personIds: string[]): Promise<Map<string, string[]>> {
    const map = new Map<string, string[]>();
    if (personIds.length === 0) {
      return map;
    }
    for (let index = 0; index < personIds.length; index += 1000) {
      const rows = await this.db
        .selectFrom('person')
        .select(['personGroupId', personIdentityId().as('identityId')])
        .where('personGroupId', 'in', personIds.slice(index, index + 1000))
        .execute();
      for (const row of rows) {
        map.set(row.personGroupId, targetTokens({ personGroupId: row.personGroupId, identityId: row.identityId }));
      }
    }
    return map;
  }

  // Un-confirm: downgrade a human placement back to a machine one so future scans may flag the face again.
  // The identity link itself is untouched — only the claim that a human put the face there.
  //
  // F20: chunked at 1000, matching the idiom every other bulk face path in this file uses
  // (replaceFaceIdentities). The unconfirm DTO's assetFaceIds is capped at MAX_RESOLVE_FACES (25 000), so
  // an unchunked IN-list here was reachable in principle even under that cap, and any direct (non-HTTP)
  // caller is not bounded by the DTO at all — one id is one bind parameter.
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async demoteManualFaceLinks(assetFaceIds: string[]): Promise<number> {
    if (assetFaceIds.length === 0) {
      return 0;
    }
    let demoted = 0;
    for (let index = 0; index < assetFaceIds.length; index += 1000) {
      const chunk = assetFaceIds.slice(index, index + 1000);
      const rows = await this.db
        .updateTable('face_identity_face')
        .set({ source: 'ml' })
        .where('assetFaceId', 'in', chunk)
        .where('source', '=', 'manual')
        .returning('assetFaceId')
        .execute();
      demoted += rows.length;
    }
    return demoted;
  }

  // F22: this method previously had no SQL doc coverage of its own — its @GenerateSql decorator had been
  // left stranded on getManualLinkedFaceIds (a stacked-decorator leftover from when that method's
  // signature line was inserted between linkFace and this one), overwriting that method's own array-shaped
  // decorator in the committed doc (GenerateSql is SetMetadata: overwrite, not merge; decorators apply
  // bottom-up, so the closer one wins first and the farther one overwrites it last).
  @GenerateSql({
    params: [{ assetFaceId: DummyValue.UUID, identityId: DummyValue.UUID, source: 'manual' }],
  })
  async replaceFaceIdentity(
    input: LinkFaceInput,
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<FaceIdentityFace> {
    return db
      .insertInto('face_identity_face')
      .values({
        assetFaceId: input.assetFaceId,
        identityId: input.identityId,
        source: input.source,
        confidence: input.confidence ?? null,
      })
      .onConflict((oc) =>
        oc.column('assetFaceId').doUpdateSet({
          identityId: input.identityId,
          // D4b: a recognition-race replace (source='owner-person') must not downgrade an existing manual
          // placement. `linkFace` delegates here too, so this also protects that caller.
          source: preserveManualSource(input.source),
          confidence: input.confidence ?? null,
        }),
      )
      .returningAll()
      .executeTakeFirstOrThrow();
  }

  /**
  Returns the asset-face ids actually written. With `requirePersonId` set, only faces still assigned to
  that person are written (H5): the caller's eligibility read happens outside the transaction, so a
  concurrent reassign would otherwise leave the face on one person while this re-points its identity to
  another — the torn state `reattributeFaces` and `detachFaces` both guard against at write time, and
  which a later FaceIdentityBackfill resolves in the wrong direction.
  */
  async replaceFaceIdentities(
    input: {
      assetFaceIds: string[];
      identityId: string;
      source: FaceIdentityFaceSource;
      confidence?: number | null;
      requirePersonId?: string;
    },
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<string[]> {
    if (input.assetFaceIds.length === 0) {
      return [];
    }
    // F13: de-duplicate before chunking, mirroring markRejectedMany's guard. A client repeating an id
    // (e.g. a duplicate in the cleanup console's `lock` bucket) would otherwise land twice in the same
    // chunk's INSERT, and Postgres refuses an ON CONFLICT DO UPDATE that touches the same row twice in
    // one statement ("cannot affect row a second time", 21000).
    const assetFaceIds = [...new Set(input.assetFaceIds)];
    const written: string[] = [];
    for (let index = 0; index < assetFaceIds.length; index += 1000) {
      let chunk = assetFaceIds.slice(index, index + 1000);
      if (input.requirePersonId) {
        // Re-check inside the caller's transaction, exactly as reattributeFaces/detachFaces do. Scoped per
        // chunk so the guard runs against the same snapshot as the write it protects.
        const stillOnPerson = await db
          .selectFrom('asset_face')
          .select('id')
          .where('id', 'in', chunk)
          .where('personGroupId', '=', input.requirePersonId)
          .execute();
        chunk = stillOnPerson.map((row) => row.id);
        if (chunk.length === 0) {
          continue;
        }
      }
      await db
        .insertInto('face_identity_face')
        .values(
          chunk.map((assetFaceId) => ({
            assetFaceId,
            identityId: input.identityId,
            source: input.source,
            confidence: input.confidence ?? null,
          })),
        )
        .onConflict((oc) =>
          oc.column('assetFaceId').doUpdateSet({
            identityId: input.identityId,
            source: input.source,
            confidence: input.confidence ?? null,
          }),
        )
        .execute();
      written.push(...chunk);
    }
    return written;
  }

  @GenerateSql({ params: [{ personId: DummyValue.UUID, identityId: DummyValue.UUID, source: 'manual' }] })
  async linkPersonFaces(input: LinkPersonFacesInput, db: Kysely<DB> | Transaction<DB> = this.db): Promise<void> {
    await db
      .insertInto('face_identity_face')
      .columns(['assetFaceId', 'identityId', 'source', 'confidence'])
      .expression((eb) =>
        eb
          .selectFrom('asset_face')
          .innerJoin('asset', 'asset.id', 'asset_face.assetId')
          .leftJoin('face_identity_face', 'face_identity_face.assetFaceId', 'asset_face.id')
          .select((eb) => [
            'asset_face.id as assetFaceId',
            eb.val(input.identityId).as('identityId'),
            eb.val(input.source).as('source'),
            eb.val(null).as('confidence'),
          ])
          .where('asset_face.personGroupId', '=', input.personId)
          .where('asset_face.deletedAt', 'is', null)
          .where('asset_face.isVisible', '=', true)
          .where('asset.deletedAt', 'is', null)
          .where((eb) =>
            eb.or([
              eb('face_identity_face.identityId', 'is', null),
              eb('face_identity_face.identityId', '!=', input.identityId),
            ]),
          ),
      )
      .onConflict((oc) =>
        oc.column('assetFaceId').doUpdateSet(
          input.preserveSource
            ? // D4d/R1: the human people-merge caller — omit `source` entirely so Postgres leaves each
              // face's true prior source untouched (a CASE here would degenerate to `ELSE 'manual'`, see
              // preserveManualSource's doc comment).
              { identityId: input.identityId, confidence: null }
            : // D4c: the backfill caller — preserve an existing manual placement, relabel everything else.
              { identityId: input.identityId, source: preserveManualSource(input.source), confidence: null },
        ),
      )
      .execute();
  }

  @GenerateSql({ params: [{ identityId: DummyValue.UUID, assetFaceId: DummyValue.UUID }] })
  async updateRepresentativeFace(input: { identityId: string; assetFaceId: string }): Promise<void> {
    await this.db
      .updateTable('face_identity')
      .set({ representativeFaceId: input.assetFaceId })
      .where('id', '=', input.identityId)
      .execute();

    await this.replaceFaceIdentity({
      identityId: input.identityId,
      assetFaceId: input.assetFaceId,
      source: 'manual',
    });
  }

  @GenerateSql({ params: [[DummyValue.UUID]] })
  async unlinkFaces(assetFaceIds: string[]): Promise<void> {
    if (assetFaceIds.length === 0) {
      return;
    }
    await this.db.deleteFrom('face_identity_face').where('assetFaceId', 'in', assetFaceIds).execute();
  }

  // Removes the face's link only while it still points at `identityId`. Returns whether a row went.
  @GenerateSql({ params: [{ assetFaceId: DummyValue.UUID, identityId: DummyValue.UUID }] })
  async unlinkFaceFromIdentity(
    input: { assetFaceId: string; identityId: string },
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<boolean> {
    const result = await db
      .deleteFrom('face_identity_face')
      .where('assetFaceId', '=', input.assetFaceId)
      .where('identityId', '=', input.identityId)
      .executeTakeFirst();
    return Number(result.numDeletedRows) > 0;
  }

  @GenerateSql({ params: [SourceType.MachineLearning] })
  async unlinkFacesBySourceType(sourceType: SourceType, options: { excludePetFaces?: boolean } = {}): Promise<void> {
    await this.db
      .deleteFrom('face_identity_face')
      .where(
        'assetFaceId',
        'in',
        this.db
          .selectFrom('asset_face')
          .select('id')
          .where('sourceType', '=', sourceType)
          // Human resets must not unlink pet identities: pet faces share this sourceType (F1).
          .$if(!!options.excludePetFaces, (qb) => qb.where((eb) => eb.not(petFacePredicate(eb)))),
      )
      .execute();
  }

  async deleteUnreferencedIdentities(): Promise<void> {
    // Lock first, check after: a DELETE that waits for a link being written does not look again, and the cascade
    // would then remove that link. An identity somebody is linking right now is skipped.
    await this.db.transaction().execute(async (trx) => {
      const unlinked = await trx
        .selectFrom('face_identity')
        .select('id')
        .where(({ not, exists, selectFrom, ref }) =>
          not(
            exists(
              selectFrom('face_identity_face')
                .select(sql`1`.as('one'))
                .whereRef('face_identity_face.identityId', '=', ref('face_identity.id')),
            ),
          ),
        )
        .forUpdate()
        .skipLocked()
        .execute();
      if (unlinked.length === 0) {
        return;
      }
      await this.deleteUnreferencedIn(
        trx,
        unlinked.map(({ id }) => id),
      );
    });
  }

  private async deleteUnreferencedIn(trx: Transaction<DB>, identityIds: string[]): Promise<void> {
    await trx
      .deleteFrom('face_identity')
      .where('id', '=', anyUuid(identityIds))
      .where(({ not, exists, selectFrom, ref }) =>
        not(
          exists(
            selectFrom('person_identity')
              .innerJoin('person', 'person.personGroupId', 'person_identity.personGroupId')
              .select(sql`1`.as('one'))
              .whereRef('person_identity.identityId', '=', ref('face_identity.id')),
          ),
        ),
      )
      .where(({ not, exists, selectFrom, ref }) =>
        not(
          exists(
            selectFrom('shared_space_person')
              .select(sql`1`.as('one'))
              .whereRef('shared_space_person.identityId', '=', ref('face_identity.id')),
          ),
        ),
      )
      .where(({ not, exists, selectFrom, ref }) =>
        not(
          exists(
            selectFrom('face_identity_face')
              .select(sql`1`.as('one'))
              .whereRef('face_identity_face.identityId', '=', ref('face_identity.id')),
          ),
        ),
      )
      .execute();
  }

  async backfillPersonalIdentities(input: { cursor?: string; limit: number }): Promise<BackfillResult> {
    const people = await this.db
      .selectFrom('person')
      .select(['personGroupId', 'ownerId', personIdentityId().as('identityId')])
      .$if(!!input.cursor, (qb) => qb.where('personGroupId', '>', input.cursor!))
      .orderBy('personGroupId')
      .limit(input.limit + 1)
      .execute();

    const page = people.slice(0, input.limit);
    const affectedSpaceAssets: SharedSpaceFaceMatchBackfillTarget[] = [];
    for (const person of page) {
      const faces = await this.db
        .selectFrom('asset_face')
        .innerJoin('asset', 'asset.id', 'asset_face.assetId')
        .leftJoin('face_identity_face', 'face_identity_face.assetFaceId', 'asset_face.id')
        .select('asset_face.id')
        .where('asset_face.personGroupId', '=', person.personGroupId)
        .where('asset_face.deletedAt', 'is', null)
        .where('asset_face.isVisible', '=', true)
        .where('asset.deletedAt', 'is', null)
        .where('face_identity_face.assetFaceId', 'is', null)
        .execute();

      const personAssetFaceIds = faces.map((face) => face.id);
      affectedSpaceAssets.push(
        ...(await this.addPendingSharedSpaceFaceMatchBackfillTargetsForAssetFaces(personAssetFaceIds)),
      );

      // one transaction, so the identity is not merged away between the read and the links
      const identity = await this.db.transaction().execute(async (trx) => {
        const identity = await this.ensurePersonIdentity(person.personGroupId, trx);
        // in chunks, not one statement per face: the identity stays locked until the last link is written
        for (let index = 0; index < faces.length; index += 1000) {
          await trx
            .insertInto('face_identity_face')
            .values(
              faces.slice(index, index + 1000).map((face) => ({
                assetFaceId: face.id,
                identityId: identity.id,
                source: 'backfill' as const,
                confidence: null,
              })),
            )
            .onConflict((oc) =>
              oc.column('assetFaceId').doUpdateSet({
                identityId: identity.id,
                source: preserveManualSource('backfill'),
                confidence: null,
              }),
            )
            .execute();
        }
        return identity;
      });

      const currentPerson = { ...person, identityId: identity.id };
      affectedSpaceAssets.push(
        ...(await this.repairPersonalIdentityAssignments(currentPerson)),
        ...(await this.repairRemainingPersonalIdentityFaceLinks(currentPerson)),
      );
    }

    return {
      processed: page.length,
      nextCursor: people.length > input.limit ? page.at(-1)?.personGroupId : undefined,
      affectedSpaceAssets: this.dedupeSharedSpaceFaceMatchBackfillTargets(affectedSpaceAssets),
    };
  }

  private async repairPersonalIdentityAssignments(
    person: PersonalBackfillRow,
  ): Promise<SharedSpaceFaceMatchBackfillTarget[]> {
    const groups = await this.getPersonalBackfillIdentityGroups(person);
    const affectedAssetFaceIds = new Set<string>();

    for (const group of groups) {
      const targetPerson = await this.getPersonByIdentity(person.ownerId, group.identityId, person.personGroupId);
      if (!targetPerson) {
        // No person of this owner references the linked identity, so there is nowhere to move the
        // faces. Trust the person they are already on and realign the link — otherwise
        // person.identityId stays DISTINCT FROM face_identity_face.identityId, getBackfillWork()
        // reports work forever, and handleFaceIdentityBackfill re-queues in a loop.
        const strandedAssetFaceIds = await this.getPersonalBackfillAssetFaceIdsForIdentity(
          person.personGroupId,
          group.identityId,
        );
        await this.realignFacesToPersonIdentity(person.personGroupId, strandedAssetFaceIds);
        continue;
      }

      const candidateAssetFaceIds = await this.getPersonalBackfillAssetFaceIdsForIdentity(
        person.personGroupId,
        group.identityId,
      );
      if (candidateAssetFaceIds.length === 0) {
        continue;
      }

      // Only move faces that actually resemble the target person — a corrupt identity link must not be
      // allowed to reassign a face onto someone it looks nothing like.
      const assetFaceIds = await this.filterFacesResemblingPerson(targetPerson.personGroupId, candidateAssetFaceIds);

      // Faces we refuse to move keep their current person; realign their identity link to that person so
      // the mismatch is genuinely resolved. Otherwise person.identityId stays DISTINCT FROM the face's
      // identity, getBackfillWork() reports work forever, and handleFaceIdentityBackfill re-queues in a loop.
      const resembling = new Set(assetFaceIds);
      const blockedAssetFaceIds = candidateAssetFaceIds.filter((id) => !resembling.has(id));
      await this.realignFacesToPersonIdentity(person.personGroupId, blockedAssetFaceIds);

      if (assetFaceIds.length === 0) {
        continue;
      }

      await this.db
        .updateTable('asset_face')
        .set({ personGroupId: targetPerson.personGroupId })
        .where('personGroupId', '=', person.personGroupId)
        .where('id', 'in', assetFaceIds)
        .execute();

      for (const assetFaceId of assetFaceIds) {
        affectedAssetFaceIds.add(assetFaceId);
      }
    }

    return this.addPendingSharedSpaceFaceMatchBackfillTargetsForAssetFaces([...affectedAssetFaceIds]);
  }

  private async repairRemainingPersonalIdentityFaceLinks(
    person: PersonalBackfillRow,
  ): Promise<SharedSpaceFaceMatchBackfillTarget[]> {
    if (!person.identityId) {
      return [];
    }

    const assetFaceIds = await this.getPersonalBackfillAssetFaceIdsForMismatch(person.personGroupId, person.identityId);
    if (assetFaceIds.length === 0) {
      return [];
    }

    const affectedSpaceAssets = await this.addPendingSharedSpaceFaceMatchBackfillTargetsForAssetFaces(assetFaceIds);
    await this.linkPersonFaces({ personId: person.personGroupId, identityId: person.identityId, source: 'backfill' });
    return affectedSpaceAssets;
  }

  private getPersonalBackfillIdentityGroups(person: PersonalBackfillRow): Promise<PersonalBackfillIdentityGroup[]> {
    return this.db
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .innerJoin('face_identity_face', 'face_identity_face.assetFaceId', 'asset_face.id')
      .select('face_identity_face.identityId')
      .where('asset_face.personGroupId', '=', person.personGroupId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .$if(!!person.identityId, (qb) => qb.where('face_identity_face.identityId', '!=', person.identityId!))
      .groupBy('face_identity_face.identityId')
      .$castTo<PersonalBackfillIdentityGroup>()
      .execute();
  }

  private async getPersonalBackfillAssetFaceIdsForIdentity(personId: string, identityId: string): Promise<string[]> {
    const rows = await this.db
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .innerJoin('face_identity_face', 'face_identity_face.assetFaceId', 'asset_face.id')
      .select('asset_face.id')
      .where('asset_face.personGroupId', '=', personId)
      .where('face_identity_face.identityId', '=', identityId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .execute();

    return rows.map((row) => row.id);
  }

  // Engine-agnostic cluster centroid. Averages each embedding dimension via array decomposition
  // (unnest -> per-dimension avg -> recompose into a vector) instead of avg(vector), which the
  // pgvecto.rs `vector` type does not implement (Hagen's production engine; VectorChord does, which
  // is why the vchord-based test harness never surfaced it). `faces` is a sub-select exposing
  // "group_key" and "embedding" columns; this returns one ("group_key", centroid) row per non-empty
  // group. A group with no embedded faces yields no row — callers treat "cannot assess" as consistent.
  // The centroid is a `vector` on every engine. face_search.embedding is a halfvec on pgvector since immich-33836,
  // and pgvector has no operator between the two, so a comparison with the column reads it as `::real[]::vector`.
  private faceSetCentroidsByGroup(faces: RawBuilder<unknown>): RawBuilder<unknown> {
    return sql`
      SELECT grouped."group_key" AS "group_key",
             array_agg(grouped.v ORDER BY grouped.idx)::real[]::vector AS centroid
      FROM (
        SELECT sampled."group_key" AS "group_key", dims.idx AS idx, avg(dims.val) AS v
        FROM (${faces}) AS sampled,
             LATERAL unnest(sampled.embedding::real[]) WITH ORDINALITY AS dims(val, idx)
        GROUP BY sampled."group_key", dims.idx
      ) AS grouped
      GROUP BY grouped."group_key"
    `;
  }

  // Returns the subset of candidate faces whose embedding is within REPAIR_FACE_MAX_PERSON_DISTANCE of the
  // target person's existing cluster centroid. Faces with no embedding, or a target with no embedded faces,
  // are kept (cannot assess => do not block legitimate consolidation).
  private async filterFacesResemblingPerson(targetPersonId: string, assetFaceIds: string[]): Promise<string[]> {
    if (assetFaceIds.length === 0) {
      return [];
    }

    const targetFaces = sql`
      SELECT 'target' AS "group_key", target_search.embedding AS embedding
      FROM (
        SELECT asset_face.id
        FROM asset_face
        WHERE asset_face."personGroupId" = ${targetPersonId}
          AND asset_face."deletedAt" IS NULL
          AND asset_face."isVisible" = true
        LIMIT ${sql.lit(MERGE_IDENTITY_CENTROID_SAMPLE_SIZE)}
      ) AS target_face
      INNER JOIN face_search AS target_search ON target_search."faceId" = target_face.id
    `;

    const result = await sql<{ id: string }>`
      WITH target_centroid AS (${this.faceSetCentroidsByGroup(targetFaces)})
      SELECT candidate.id AS id
      FROM asset_face AS candidate
      LEFT JOIN face_search AS candidate_search ON candidate_search."faceId" = candidate.id
      LEFT JOIN target_centroid ON true
      WHERE candidate.id IN (${sql.join(assetFaceIds)})
        AND (
          candidate_search.embedding IS NULL
          OR target_centroid.centroid IS NULL
          OR (target_centroid.centroid <=> candidate_search.embedding::real[]::vector) <= ${sql.lit(REPAIR_FACE_MAX_PERSON_DISTANCE)}
        )
    `.execute(this.db);

    return result.rows.map((row) => row.id);
  }

  // Repoints the given faces' identity link to their current person's identity. Used when the repair
  // guard refuses to move embedding-inconsistent faces: trust the (embedding-consistent) person they are
  // already on over the corrupt identity link, resolving the mismatch instead of leaving perpetual work.
  private async realignFacesToPersonIdentity(personId: string, assetFaceIds: string[]): Promise<void> {
    if (assetFaceIds.length === 0) {
      return;
    }
    await this.db.transaction().execute(async (trx) => {
      const identity = await this.ensurePersonIdentity(personId, trx);
      await trx
        .updateTable('face_identity_face')
        .set({
          identityId: identity.id,
          // Realigning WHICH human a face is linked to is this method's job; erasing the fact that a HUMAN
          // placed it is not. `source='manual'` is the durable record that a person confirmed a face — it is
          // what both the Face Cleanup scan and the face-suggestion scan use to exclude a face from ever being
          // re-proposed. A blanket `source: 'backfill'` here silently downgraded that record whenever a link
          // drifted from its person's identity (most commonly right after a people merge), re-exposing
          // human-confirmed faces to both queues. Preserve 'manual'; realign everything else as before.
          source: preserveManualSource('backfill'),
        })
        .where('assetFaceId', 'in', assetFaceIds)
        .execute();
    });
  }

  private async getPersonalBackfillAssetFaceIdsForMismatch(personId: string, identityId: string): Promise<string[]> {
    const rows = await this.db
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .innerJoin('face_identity_face', 'face_identity_face.assetFaceId', 'asset_face.id')
      .select('asset_face.id')
      .where('asset_face.personGroupId', '=', personId)
      .where('face_identity_face.identityId', '!=', identityId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .execute();

    return rows.map((row) => row.id);
  }

  private getPersonByIdentity(ownerId: string, identityId: string, excludePersonId?: string) {
    return this.db
      .selectFrom('person')
      .innerJoin('person_identity', 'person_identity.personGroupId', 'person.personGroupId')
      .select(['person.personGroupId'])
      .where('person.ownerId', '=', ownerId)
      .where('person_identity.identityId', '=', identityId)
      .$if(!!excludePersonId, (qb) => qb.where('person.personGroupId', '!=', excludePersonId!))
      .executeTakeFirst();
  }

  async backfillSpacePersonIdentities(input: { cursor?: string; limit: number }): Promise<SpacePersonBackfillResult> {
    const people = await this.db
      .selectFrom('shared_space_person')
      .select(['id', 'spaceId', 'identityId', 'representativeFaceId', 'representativeFaceSource', 'type'])
      .$if(!!input.cursor, (qb) => qb.where('id', '>', input.cursor!))
      .orderBy('id')
      .limit(input.limit + 1)
      .execute();

    const page = people.slice(0, input.limit);
    const affectedSpaceAssets: SharedSpaceFaceMatchBackfillTarget[] = [];
    for (const person of page) {
      affectedSpaceAssets.push(...(await this.repairSpacePersonIdentityAssignments(person)));
    }

    return {
      processed: page.length,
      conflictCount: 0,
      ...(people.length > input.limit && { nextCursor: page.at(-1)?.id }),
      affectedSpaceAssets: this.dedupeSharedSpaceFaceMatchBackfillTargets(affectedSpaceAssets),
    };
  }

  private async repairSpacePersonIdentityAssignments(
    person: SpacePersonBackfillRow,
  ): Promise<SharedSpaceFaceMatchBackfillTarget[]> {
    const groups = await this.getSpacePersonBackfillIdentityGroups(person.id);
    if (groups.length === 0) {
      return [];
    }

    let currentIdentityId = person.identityId;
    const affectedPersonIds = new Set<string>([person.id]);
    const affectedSpaceAssets: SharedSpaceFaceMatchBackfillTarget[] = [];

    for (const group of groups) {
      const groupAssetFaceIds = await this.getSpacePersonBackfillAssetFaceIdsForIdentity(person.id, group.identityId);

      let targetPersonId: string | undefined;
      let didMutateSpacePerson = false;

      if (currentIdentityId === group.identityId) {
        targetPersonId = person.id;
      } else {
        if (currentIdentityId && (await this.carryOverRegroupedPerson(currentIdentityId, group.identityId))) {
          // This space person now has the identity of its faces.
          currentIdentityId = group.identityId;
        }
        const existingPerson = await this.getSpacePersonByIdentity(person.spaceId, group.identityId, person.id);
        if (currentIdentityId === group.identityId) {
          targetPersonId = person.id;
        } else if (existingPerson) {
          targetPersonId = existingPerson.id;
        } else if (currentIdentityId) {
          // Race-safe: a concurrent backfill/face-match pass may create this identity's space person
          // between the getSpacePersonByIdentity lookup above and here. ON CONFLICT DO NOTHING lets
          // the loser reuse the winner's row instead of crashing on the (spaceId, identityId) unique
          // index.
          const inserted = await this.db
            .insertInto('shared_space_person')
            .values({
              spaceId: person.spaceId,
              identityId: group.identityId,
              representativeFaceId: group.representativeFaceId,
              type: group.type,
            })
            .onConflict((oc) => oc.columns(['spaceId', 'identityId']).where('identityId', 'is not', null).doNothing())
            .returning(['id'])
            .executeTakeFirst();
          const createdPerson =
            inserted ??
            (await this.db
              .selectFrom('shared_space_person')
              .select(['id'])
              .where('spaceId', '=', person.spaceId)
              .where('identityId', '=', group.identityId)
              .executeTakeFirstOrThrow());
          targetPersonId = createdPerson.id;
        } else {
          const update: { identityId: string; type: string; representativeFaceId?: string } = {
            identityId: group.identityId,
            type: group.type,
          };
          if (person.representativeFaceSource !== 'manual' || !person.representativeFaceId) {
            update.representativeFaceId = group.representativeFaceId;
          }
          await this.db.updateTable('shared_space_person').set(update).where('id', '=', person.id).execute();
          currentIdentityId = group.identityId;
          targetPersonId = person.id;
        }
        didMutateSpacePerson = true;
      }

      affectedPersonIds.add(targetPersonId);
      if (targetPersonId !== person.id) {
        await this.moveSpacePersonFacesForIdentity({
          fromPersonId: person.id,
          toPersonId: targetPersonId,
          identityId: group.identityId,
        });
      }
      if (didMutateSpacePerson) {
        affectedSpaceAssets.push(
          ...(await this.addPendingSharedSpaceFaceMatchBackfillTargetsForAssetFaces(groupAssetFaceIds)),
        );
      }
    }

    await this.recountSpacePersons([...affectedPersonIds]);
    await this.deleteOrphanedSpacePersons([...affectedPersonIds]);

    return this.dedupeSharedSpaceFaceMatchBackfillTargets(affectedSpaceAssets);
  }

  private getSpacePersonBackfillIdentityGroups(personId: string): Promise<SpacePersonBackfillIdentityGroup[]> {
    return (
      this.db
        .selectFrom('shared_space_person_face')
        .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
        .innerJoin('face_identity_face', 'face_identity_face.assetFaceId', 'asset_face.id')
        .innerJoin('asset', 'asset.id', 'asset_face.assetId')
        .innerJoin('face_identity', 'face_identity.id', 'face_identity_face.identityId')
        .select(['face_identity_face.identityId', 'face_identity.type'])
        .select(() => [
          sql<number>`count(*)::int`.as('faceCount'),
          sql<string>`min(asset_face.id::text)::uuid`.as('representativeFaceId'),
        ])
        .where('shared_space_person_face.personId', '=', personId)
        .where('asset_face.deletedAt', 'is', null)
        .where('asset_face.isVisible', '=', true)
        // #1317: a trashed or Locked photo is not in the space, so it must not rebuild a space person the repair undid.
        .where('asset.deletedAt', 'is', null)
        .where('asset.visibility', 'in', peopleAssetVisibilities)
        .groupBy(['face_identity_face.identityId', 'face_identity.type'])
        .orderBy(sql`count(*)`, 'desc')
        .$castTo<SpacePersonBackfillIdentityGroup>()
        .execute()
    );
  }

  private async getSpacePersonBackfillAssetFaceIdsForIdentity(personId: string, identityId: string): Promise<string[]> {
    const rows = await this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('face_identity_face', 'face_identity_face.assetFaceId', 'asset_face.id')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .select('asset_face.id')
      .where('shared_space_person_face.personId', '=', personId)
      .where('face_identity_face.identityId', '=', identityId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where('asset.visibility', 'in', peopleAssetVisibilities)
      .execute();

    return rows.map((row) => row.id);
  }

  private getSpacePersonByIdentity(spaceId: string, identityId: string, excludePersonId?: string) {
    return this.db
      .selectFrom('shared_space_person')
      .select(['id'])
      .where('spaceId', '=', spaceId)
      .where('identityId', '=', identityId)
      .$if(!!excludePersonId, (qb) => qb.where('id', '!=', excludePersonId!))
      .executeTakeFirst();
  }

  private async moveSpacePersonFacesForIdentity(input: {
    fromPersonId: string;
    toPersonId: string;
    identityId: string;
  }): Promise<void> {
    // The UPDATE below sets personId, so its FK check takes FOR KEY SHARE on BOTH the source and
    // target person rows. Claiming only the target left the source locked in an arbitrary order,
    // so claim both in id order (#864).
    const parentIds = [...new Set([input.fromPersonId, input.toPersonId])].toSorted();

    await retryOnDeadlock(() =>
      this.db.transaction().execute(async (trx) => {
        // Orphan cleanup runs concurrently with the backfill during a library unmap and can delete
        // the target person between the caller resolving it and this move. Claiming it here stops it
        // disappearing mid-move; if it is already gone we skip, because reassigning faces onto a
        // missing person violates shared_space_person_face_personId_fkey and kills the job.
        const claimed = await trx
          .selectFrom('shared_space_person')
          .select('id')
          .where('id', 'in', parentIds)
          .orderBy('id')
          .forUpdate()
          .execute();

        const targetStillExists = claimed.some(({ id }) => id === input.toPersonId);
        if (!targetStillExists) {
          return;
        }

        const identityFaceIds = trx
          .selectFrom('shared_space_person_face')
          .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
          .innerJoin('face_identity_face', 'face_identity_face.assetFaceId', 'asset_face.id')
          .select('shared_space_person_face.assetFaceId')
          .where('shared_space_person_face.personId', '=', input.fromPersonId)
          .where('face_identity_face.identityId', '=', input.identityId)
          .where('asset_face.deletedAt', 'is', null)
          .where('asset_face.isVisible', '=', true);

        await trx
          .deleteFrom('shared_space_person_face')
          .where('personId', '=', input.fromPersonId)
          .where('assetFaceId', 'in', identityFaceIds)
          .where(
            'assetFaceId',
            'in',
            trx.selectFrom('shared_space_person_face').select('assetFaceId').where('personId', '=', input.toPersonId),
          )
          .execute();

        await trx
          .updateTable('shared_space_person_face')
          .set({ personId: input.toPersonId })
          .where('personId', '=', input.fromPersonId)
          .where('assetFaceId', 'in', identityFaceIds)
          .execute();
      }),
    );
  }

  private spacePersonFaceCount(eb: ExpressionBuilder<DB, 'shared_space_person'>) {
    return eb
      .selectFrom('shared_space_person_face')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', 'is', true)
      .where('asset.deletedAt', 'is', null)
      .where('asset.visibility', '=', sql.lit(AssetVisibility.Timeline))
      .select((eb2) => eb2.fn.countAll().$castTo<number>().as('count'))
      .whereRef('shared_space_person_face.personId', '=', 'shared_space_person.id');
  }

  private spacePersonAssetCount(eb: ExpressionBuilder<DB, 'shared_space_person'>) {
    return eb
      .selectFrom('shared_space_person_face')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', 'is', true)
      .where('asset.deletedAt', 'is', null)
      .where('asset.visibility', '=', sql.lit(AssetVisibility.Timeline))
      .select((eb2) =>
        eb2.fn
          .count(eb2.fn('distinct', ['asset_face.assetId']))
          .$castTo<number>()
          .as('count'),
      )
      .whereRef('shared_space_person_face.personId', '=', 'shared_space_person.id');
  }

  private async recountSpacePersons(personIds: string[]): Promise<void> {
    if (personIds.length === 0) {
      return;
    }

    // This is the identity backfill's own copy of the space-person recount, and it runs while a
    // library unmap is deleting assets. It needs the same protection as
    // SharedSpaceRepository.recountPersons (#864): claim the rows in a canonical order so two
    // recounts cannot cycle, and re-drive when the representativeFaceId ON DELETE SET NULL
    // cascade — whose lock order we do not control — makes this transaction the victim.
    await retryOnDeadlock(() =>
      this.db.transaction().execute(async (trx) => {
        await trx
          .selectFrom('shared_space_person')
          .select('id')
          .where('id', 'in', [...new Set(personIds)].toSorted())
          .orderBy('id')
          .forUpdate()
          .execute();

        await trx
          .updateTable('shared_space_person')
          .set((eb) => ({
            faceCount: this.spacePersonFaceCount(eb),
            assetCount: this.spacePersonAssetCount(eb),
          }))
          .where('id', 'in', personIds)
          // Recount runs for every person an identity backfill pass scans. Skip rows whose counts are
          // already correct — an unconditional UPDATE fires the updatedAt trigger for the whole table
          // once per pass, generating constant write load and updatedAt churn for sync watchers.
          .where((eb) =>
            eb.or([
              eb('shared_space_person.faceCount', 'is distinct from', this.spacePersonFaceCount(eb)),
              eb('shared_space_person.assetCount', 'is distinct from', this.spacePersonAssetCount(eb)),
            ]),
          )
          .execute();

        await repairSpacePersonCovers(trx, personIds);
      }),
    );
  }

  private async deleteOrphanedSpacePersons(personIds: string[]): Promise<void> {
    if (personIds.length === 0) {
      return;
    }

    // Same reasoning as recountSpacePersons: this DELETE takes locks on shared_space_person in
    // scan order while concurrent recounts take them in id order, so claim first and re-drive if
    // Postgres kills us (#864).
    await retryOnDeadlock(() =>
      this.db.transaction().execute(async (trx) => {
        await trx
          .selectFrom('shared_space_person')
          .select('id')
          .where('id', 'in', [...new Set(personIds)].toSorted())
          .orderBy('id')
          .forUpdate()
          .execute();

        await trx
          .deleteFrom('shared_space_person')
          .where('id', 'in', personIds)
          .where((eb) =>
            eb.not(
              eb.exists(
                eb
                  .selectFrom('shared_space_person_face')
                  .whereRef('shared_space_person_face.personId', '=', 'shared_space_person.id'),
              ),
            ),
          )
          .execute();
      }),
    );
  }

  /**
  The first statements of every merge, before any write (the rule is on ensurePersonIdentity). In id order, so
  two merges of the same identities queue instead of deadlocking. FOR UPDATE on the identities that go away:
  it waits for every link being written to them and stops new ones, so "unreferenced" is still true at the
  delete. FOR NO KEY UPDATE on the target, which stays: links to it need not wait. Returns the ids that
  still exist; a merge that committed while this waited may have deleted some.
  */
  async lockIdentitiesForMerge(
    input: { targetIdentityId?: string; sourceIdentityIds: string[] },
    db: Kysely<DB> | Transaction<DB>,
  ): Promise<string[]> {
    const ids = input.targetIdentityId ? [input.targetIdentityId, ...input.sourceIdentityIds] : input.sourceIdentityIds;
    const locked: string[] = [];
    for (const id of [...new Set(ids)].toSorted()) {
      const row = await db
        .selectFrom('face_identity')
        .select('id')
        .where('id', '=', id)
        .$call((qb) => (id === input.targetIdentityId ? qb.forNoKeyUpdate() : qb.forUpdate()))
        .executeTakeFirst();
      if (row) {
        locked.push(row.id);
      }
    }
    return locked;
  }

  /**
  A merge by hand locks the profiles it was given while it plans. Every other writer locks an identity first
  and its profile after, so the identities those profiles point at are locked here, before the profiles.
  */
  async lockProfileIdentitiesForMerge(
    input: { personIds?: string[]; spacePersonIds?: string[] },
    db: Kysely<DB> | Transaction<DB>,
  ): Promise<void> {
    const people = input.personIds?.length
      ? await db
          .selectFrom('person_identity')
          .select('identityId')
          .where('personGroupId', 'in', input.personIds)
          .execute()
      : [];
    const spacePeople = input.spacePersonIds?.length
      ? await db
          .selectFrom('shared_space_person')
          .select('identityId')
          .where('id', 'in', input.spacePersonIds)
          .where('identityId', 'is not', null)
          .execute()
      : [];
    const sourceIdentityIds = [...people, ...spacePeople].map(({ identityId }) => identityId as string);
    await this.lockIdentitiesForMerge({ sourceIdentityIds }, db);
  }

  async mergeIdentities(input: {
    targetIdentityId: string;
    sourceIdentityIds: string[];
    source: FaceIdentityFaceSource;
  }): Promise<MergeIdentitiesResult> {
    const sourceIdentityIds = [...new Set(input.sourceIdentityIds)].filter((id) => id !== input.targetIdentityId);
    if (sourceIdentityIds.length === 0) {
      return { personalProfileConflictCount: 0, spaceProfileConflictCount: 0 };
    }

    return this.db.transaction().execute(async (trx) => {
      await this.lockIdentitiesForMerge({ targetIdentityId: input.targetIdentityId, sourceIdentityIds }, trx);
      const identities = await trx
        .selectFrom('face_identity')
        .select(['id', 'type'])
        .where('id', 'in', [input.targetIdentityId, ...sourceIdentityIds])
        .execute();
      const targetIdentity = identities.find((identity) => identity.id === input.targetIdentityId);
      if (!targetIdentity) {
        throw new Error('Target face identity not found');
      }
      const incompatible = identities.some(
        (identity) => identity.id !== input.targetIdentityId && identity.type !== targetIdentity.type,
      );
      if (incompatible) {
        throw new Error('Cannot merge face identities with different types');
      }

      const { personalProfileConflictCount, spaceProfileConflictCount } = await this.countMergeConflicts(trx, {
        targetIdentityId: input.targetIdentityId,
        sourceIdentityIds,
      });
      if (personalProfileConflictCount > 0 || spaceProfileConflictCount > 0) {
        return {
          personalProfileConflictCount,
          spaceProfileConflictCount,
        };
      }

      // Embedding-consistency guard: refuse automatic merges that would fuse embedding-distinct
      // clusters (the face-cluster corruption root cause). Manual merges are trusted and skip this.
      let mergeableSourceIdentityIds = sourceIdentityIds;
      if (input.source === 'shared-space-evidence') {
        const inconsistent = new Set(
          await this.getEmbeddingInconsistentSourceIdentityIds(trx, input.targetIdentityId, sourceIdentityIds),
        );
        mergeableSourceIdentityIds = sourceIdentityIds.filter((identityId) => !inconsistent.has(identityId));
        if (mergeableSourceIdentityIds.length === 0) {
          return {
            personalProfileConflictCount,
            spaceProfileConflictCount,
          };
        }
      }

      // D4a: an automatic merge's incoming source (e.g. 'shared-space-evidence') must not downgrade a
      // manual placement that rode along with the merged-away identity.
      await trx
        .updateTable('face_identity_face')
        .set({ identityId: input.targetIdentityId, source: preserveManualSource(input.source) })
        .where('identityId', 'in', mergeableSourceIdentityIds)
        .execute();

      await clearOrphanPersonIdentities(trx, [...mergeableSourceIdentityIds, input.targetIdentityId]);
      await trx
        .updateTable('person_identity')
        .set({ identityId: input.targetIdentityId })
        .where('identityId', 'in', mergeableSourceIdentityIds)
        .where(({ not, exists, selectFrom, ref }) =>
          not(
            exists(
              selectFrom('person_identity as target_identity')
                .select(sql`1`.as('one'))
                .where('target_identity.identityId', '=', input.targetIdentityId)
                .whereRef('target_identity.ownerId', '=', ref('person_identity.ownerId')),
            ),
          ),
        )
        .execute();

      await trx
        .updateTable('shared_space_person')
        .set({ identityId: input.targetIdentityId })
        .where('identityId', 'in', mergeableSourceIdentityIds)
        .where(({ not, exists, selectFrom, ref }) =>
          not(
            exists(
              selectFrom('shared_space_person as target_person')
                .select(sql`1`.as('one'))
                .where('target_person.identityId', '=', input.targetIdentityId)
                .whereRef('target_person.spaceId', '=', ref('shared_space_person.spaceId')),
            ),
          ),
        )
        .execute();

      // D1: move any verdict rows off the merged-away identities onto the survivor before those
      // identities are deleted (identityId FK is SET NULL, but we re-key so identity-first reads keep working).
      await rekeyVerdictIdentity(trx, mergeableSourceIdentityIds, input.targetIdentityId);
      await moveIdentityFavorites(trx, mergeableSourceIdentityIds, input.targetIdentityId);

      const deletable = await trx
        .selectFrom('face_identity')
        // clearOrphanPersonIdentities above leaves only live people's links to these identities
        .leftJoin('person_identity', 'person_identity.identityId', 'face_identity.id')
        .leftJoin('person', 'person.personGroupId', 'person_identity.personGroupId')
        .leftJoin('shared_space_person', 'shared_space_person.identityId', 'face_identity.id')
        .leftJoin('face_identity_face', 'face_identity_face.identityId', 'face_identity.id')
        .select('face_identity.id')
        .where('face_identity.id', 'in', mergeableSourceIdentityIds)
        .where('person.personGroupId', 'is', null)
        .where('shared_space_person.id', 'is', null)
        .where('face_identity_face.assetFaceId', 'is', null)
        .execute();

      const deletableIds = deletable.map((identity) => identity.id);
      if (deletableIds.length > 0) {
        await trx.deleteFrom('face_identity').where('id', 'in', deletableIds).execute();
      }

      return {
        personalProfileConflictCount,
        spaceProfileConflictCount,
      };
    });
  }

  /**
  Gives the space people of a person who no longer exists the identity recognition put their faces on, when that is
  certainly the same person ({@link isRegroupedPerson}). The space people stay the rows they are, so whatever editors
  gave them stays too. Returns whether it did.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async carryOverRegroupedPerson(fromIdentityId: string, toIdentityId: string): Promise<boolean> {
    const carriedOver = await retryOnDeadlock(() =>
      this.db.transaction().execute(async (trx) => {
        if (!(await isRegroupedPerson(trx, fromIdentityId, toIdentityId))) {
          return [];
        }
        // The merge engine's lock (IdentityMergePropagationService.lockMergePropagation): a merge by hand decides first.
        await sql`select pg_advisory_xact_lock(hashtext('identity-merge-propagation'))`.execute(trx);
        // Like every merge, before any write (the rule is on ensurePersonIdentity).
        await this.lockIdentitiesForMerge({ targetIdentityId: toIdentityId, sourceIdentityIds: [fromIdentityId] }, trx);
        if (!(await isRegroupedPerson(trx, fromIdentityId, toIdentityId))) {
          return [];
        }
        await foldIntoRegroupedPeople(trx, fromIdentityId, toIdentityId);
        await this.mergeIdentitiesAfterProfileResolution(
          { targetIdentityId: toIdentityId, sourceIdentityIds: [fromIdentityId], source: 'shared-space-evidence' },
          trx,
        );
        return trx.selectFrom('shared_space_person').select('id').where('identityId', '=', toIdentityId).execute();
      }),
    );
    await this.recountSpacePersons(carriedOver.map(({ id }) => id));
    return carriedOver.length > 0;
  }

  async mergeIdentitiesAfterProfileResolution(
    input: {
      targetIdentityId: string;
      sourceIdentityIds: string[];
      source: 'manual' | 'shared-space-evidence';
    },
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<void> {
    const sourceIdentityIds = [...new Set(input.sourceIdentityIds)].filter((id) => id !== input.targetIdentityId);
    if (sourceIdentityIds.length === 0) {
      return;
    }

    const identities = await db
      .selectFrom('face_identity')
      .select(['id', 'type'])
      .where('id', 'in', [input.targetIdentityId, ...sourceIdentityIds])
      .execute();
    const targetIdentity = identities.find((identity) => identity.id === input.targetIdentityId);
    if (!targetIdentity) {
      throw new Error('Target face identity not found');
    }
    const incompatible = identities.some(
      (identity) => identity.id !== input.targetIdentityId && identity.type !== targetIdentity.type,
    );
    if (incompatible && input.source !== 'manual') {
      throw new Error('Cannot merge face identities with different types');
    }

    const { personalProfileConflictCount, spaceProfileConflictCount } = await this.countMergeConflicts(db, {
      targetIdentityId: input.targetIdentityId,
      sourceIdentityIds,
    });
    if (personalProfileConflictCount > 0 || spaceProfileConflictCount > 0) {
      throw new Error('Cannot merge face identities with unresolved profile conflicts');
    }

    // D4d/R1 (signed off): re-point identity but PRESERVE each face's prior source. `source` is
    // intentionally OMITTED from this write, not written via a preserve-manual CASE — the human
    // people-merge caller's incoming source is always the literal 'manual', so `CASE ... ELSE
    // input.source` would degenerate to `ELSE 'manual'`, fabricating placements on faces a human never
    // touched (identical to the bug this fixes). Omitting the key leaves each row's existing source column
    // untouched. `input.source` is still used above for the cross-type merge gate.
    await db
      .updateTable('face_identity_face')
      .set({ identityId: input.targetIdentityId })
      .where('identityId', 'in', sourceIdentityIds)
      .execute();

    await clearOrphanPersonIdentities(db, [...sourceIdentityIds, input.targetIdentityId]);
    await db
      .updateTable('person_identity')
      .set({ identityId: input.targetIdentityId })
      .where('identityId', 'in', sourceIdentityIds)
      .execute();

    await db
      .updateTable('shared_space_person')
      .set({ identityId: input.targetIdentityId })
      .where('identityId', 'in', sourceIdentityIds)
      .execute();

    // Manual merges may mix types; the target's type wins (§4.3). Every profile now on the surviving identity must
    // carry that type, so a re-pointed pet profile does not keep type='pet' while pointing at a person identity —
    // a mismatch the automatic dedup/matching queries (which filter on type) would misread (#733 review). The
    // type-inequality guard keeps this a no-op for the common same-type merge.
    // A person's type is its person_pet row.
    const retyped =
      targetIdentity.type === 'pet'
        ? await db
            .insertInto('person_pet')
            .columns(['personGroupId'])
            .expression((eb) =>
              eb
                .selectFrom('person_identity')
                .innerJoin('person', 'person.personGroupId', 'person_identity.personGroupId')
                .select('person_identity.personGroupId')
                .where('person_identity.identityId', '=', input.targetIdentityId),
            )
            .onConflict((oc) => oc.doNothing())
            .returning('personGroupId')
            .execute()
        : await db
            .deleteFrom('person_pet')
            .where('personGroupId', 'in', (eb) =>
              eb.selectFrom('person_identity').select('personGroupId').where('identityId', '=', input.targetIdentityId),
            )
            .returning('personGroupId')
            .execute();
    if (retyped.length > 0) {
      // touch the retyped people so sync re-delivers them, as the in-place person.type update did
      await db
        .updateTable('person')
        .set((eb) => ({ name: eb.ref('person.name') }))
        .where(
          'personGroupId',
          'in',
          retyped.map(({ personGroupId }) => personGroupId),
        )
        .execute();
    }
    await db
      .updateTable('shared_space_person')
      .set({ type: targetIdentity.type })
      .where('identityId', '=', input.targetIdentityId)
      .where('type', '!=', targetIdentity.type)
      .execute();

    // D1: same re-key as mergeIdentities, on the production person-merge path.
    await rekeyVerdictIdentity(db, sourceIdentityIds, input.targetIdentityId);
    await moveIdentityFavorites(db, sourceIdentityIds, input.targetIdentityId);

    const deletable = await db
      .selectFrom('face_identity')
      // clearOrphanPersonIdentities above leaves only live people's links to these identities
      .leftJoin('person_identity', 'person_identity.identityId', 'face_identity.id')
      .leftJoin('person', 'person.personGroupId', 'person_identity.personGroupId')
      .leftJoin('shared_space_person', 'shared_space_person.identityId', 'face_identity.id')
      .leftJoin('face_identity_face', 'face_identity_face.identityId', 'face_identity.id')
      .select('face_identity.id')
      .where('face_identity.id', 'in', sourceIdentityIds)
      .where('person.personGroupId', 'is', null)
      .where('shared_space_person.id', 'is', null)
      .where('face_identity_face.assetFaceId', 'is', null)
      .execute();

    const deletableIds = deletable.map((identity) => identity.id);
    if (deletableIds.length > 0) {
      await db.deleteFrom('face_identity').where('id', 'in', deletableIds).execute();
    }
  }

  // Returns the source identities whose bounded-sample embedding centroid is farther from the target
  // centroid than MERGE_IDENTITY_MAX_CENTROID_DISTANCE. Identities with no embedded faces never surface
  // here and are treated as consistent (we cannot assess them, so we do not block the merge).
  private async getEmbeddingInconsistentSourceIdentityIds(
    trx: Kysely<DB> | Transaction<DB>,
    targetIdentityId: string,
    sourceIdentityIds: string[],
  ): Promise<string[]> {
    if (sourceIdentityIds.length === 0) {
      return [];
    }

    const targetFaces = sql`
      SELECT 'target' AS "group_key", target_search.embedding AS embedding
      FROM (
        SELECT face_identity_face."assetFaceId"
        FROM face_identity_face
        WHERE face_identity_face."identityId" = ${targetIdentityId}
        LIMIT ${sql.lit(MERGE_IDENTITY_CENTROID_SAMPLE_SIZE)}
      ) AS target_face
      INNER JOIN face_search AS target_search ON target_search."faceId" = target_face."assetFaceId"
    `;

    const sourceFaces = sql`
      SELECT sampled."identityId" AS "group_key", source_search.embedding AS embedding
      FROM (
        SELECT
          face_identity_face."identityId",
          face_identity_face."assetFaceId",
          row_number() OVER (
            PARTITION BY face_identity_face."identityId"
            ORDER BY face_identity_face."assetFaceId"
          ) AS rn
        FROM face_identity_face
        WHERE face_identity_face."identityId" IN (${sql.join(sourceIdentityIds)})
      ) AS sampled
      INNER JOIN face_search AS source_search ON source_search."faceId" = sampled."assetFaceId"
      WHERE sampled.rn <= ${sql.lit(MERGE_IDENTITY_CENTROID_SAMPLE_SIZE)}
    `;

    const result = await sql<{ identityId: string }>`
      WITH target_centroid AS (${this.faceSetCentroidsByGroup(targetFaces)}),
      source_centroid AS (${this.faceSetCentroidsByGroup(sourceFaces)})
      SELECT source_centroid."group_key" AS "identityId"
      FROM source_centroid
      CROSS JOIN target_centroid
      WHERE target_centroid.centroid IS NOT NULL
        AND (target_centroid.centroid <=> source_centroid.centroid) > ${sql.lit(MERGE_IDENTITY_MAX_CENTROID_DISTANCE)}
    `.execute(trx);

    return result.rows.map((row) => row.identityId);
  }

  private async countMergeConflicts(
    db: Kysely<DB> | Transaction<DB>,
    input: {
      targetIdentityId: string;
      sourceIdentityIds: string[];
    },
  ): Promise<MergeIdentitiesResult> {
    const sourceIdentityIds = [...new Set(input.sourceIdentityIds)].filter((id) => id !== input.targetIdentityId);
    if (sourceIdentityIds.length === 0) {
      return { personalProfileConflictCount: 0, spaceProfileConflictCount: 0 };
    }

    const [personalConflicts, spaceConflicts] = await Promise.all([
      db
        .selectFrom('person_identity as source_identity')
        .innerJoin('person as source_person', 'source_person.personGroupId', 'source_identity.personGroupId')
        .innerJoin('person_identity as target_identity', (join) =>
          join
            .onRef('target_identity.ownerId', '=', 'source_identity.ownerId')
            .on('target_identity.identityId', '=', input.targetIdentityId),
        )
        .innerJoin('person as target_person', 'target_person.personGroupId', 'target_identity.personGroupId')
        .select('source_person.personGroupId')
        .where('source_identity.identityId', 'in', sourceIdentityIds)
        .execute(),
      db
        .selectFrom('shared_space_person as source_person')
        .innerJoin('shared_space_person as target_person', (join) =>
          join
            .onRef('target_person.spaceId', '=', 'source_person.spaceId')
            .on('target_person.identityId', '=', input.targetIdentityId),
        )
        .select('source_person.id')
        .where('source_person.identityId', 'in', sourceIdentityIds)
        .execute(),
    ]);

    return {
      personalProfileConflictCount: personalConflicts.length,
      spaceProfileConflictCount: spaceConflicts.length,
    };
  }

  async getMergeConflicts(input: {
    targetIdentityId: string;
    sourceIdentityIds: string[];
  }): Promise<MergeIdentitiesResult> {
    return this.countMergeConflicts(this.db, input);
  }

  /**
  Whether an automatic merge is ruled out for another reason than a profile conflict: the identities differ in type, a
  hidden person or space person is on one of them, the person of one was deleted (its space person waits for recognition
  to group those faces again, and a look-alike must not take its typed name), or their faces do not look alike as a whole.
  */
  @GenerateSql({ params: [{ targetIdentityId: DummyValue.UUID, sourceIdentityIds: [DummyValue.UUID] }] })
  async isAutomaticMergeRefused(input: { targetIdentityId: string; sourceIdentityIds: string[] }): Promise<boolean> {
    const identityIds = [input.targetIdentityId, ...input.sourceIdentityIds];
    const refused = await this.db
      .selectFrom('face_identity')
      .select('face_identity.id')
      .where('face_identity.id', 'in', identityIds)
      .where((eb) =>
        eb.or([
          eb(
            'face_identity.type',
            '!=',
            eb
              .selectFrom('face_identity as target')
              .select('target.type')
              .where('target.id', '=', input.targetIdentityId),
          ),
          eb.exists(
            eb
              .selectFrom('person_identity')
              .innerJoin('person', 'person.personGroupId', 'person_identity.personGroupId')
              .whereRef('person_identity.identityId', '=', 'face_identity.id')
              .where('person.isHidden', '=', true),
          ),
          eb.exists(
            eb
              .selectFrom('shared_space_person')
              .whereRef('shared_space_person.identityId', '=', 'face_identity.id')
              .where('shared_space_person.isHidden', '=', true),
          ),
          // Nobody has the person, but somebody had: faces only editors placed are all linked by hand.
          eb.and([
            eb.not(
              eb.exists(
                eb
                  .selectFrom('person_identity')
                  .innerJoin('person', 'person.personGroupId', 'person_identity.personGroupId')
                  .whereRef('person_identity.identityId', '=', 'face_identity.id'),
              ),
            ),
            eb.exists(
              eb
                .selectFrom('shared_space_person')
                .innerJoin('shared_space_person_face', 'shared_space_person_face.personId', 'shared_space_person.id')
                .innerJoin(
                  'face_identity_face',
                  'face_identity_face.assetFaceId',
                  'shared_space_person_face.assetFaceId',
                )
                .whereRef('shared_space_person.identityId', '=', 'face_identity.id')
                .where('face_identity_face.source', '!=', 'manual'),
            ),
          ]),
        ]),
      )
      .limit(1)
      .executeTakeFirst();
    if (refused) {
      return true;
    }
    const inconsistent = await this.getEmbeddingInconsistentSourceIdentityIds(
      this.db,
      input.targetIdentityId,
      input.sourceIdentityIds,
    );
    return inconsistent.length > 0;
  }

  /**
  Returns the same-space `shared_space_person` conflict pairs that block this identity merge:
  for every space holding both a target-identity row and a source-identity row, the two rows with
  the fields needed to choose a collapse survivor (id, name, nameSource, faceCount). Spans all
  spaces because {@link mergeIdentities} checks conflicts globally — collapsing only the current
  space would still leave the merge blocked by another space's pair.
  */
  async getSpaceMergeConflictPairs(input: {
    targetIdentityId: string;
    sourceIdentityIds: string[];
  }): Promise<SpaceMergeConflictPair[]> {
    const sourceIdentityIds = [...new Set(input.sourceIdentityIds)].filter((id) => id !== input.targetIdentityId);
    if (sourceIdentityIds.length === 0) {
      return [];
    }

    return this.db
      .selectFrom('shared_space_person as source_person')
      .innerJoin('shared_space_person as target_person', (join) =>
        join
          .onRef('target_person.spaceId', '=', 'source_person.spaceId')
          .on('target_person.identityId', '=', input.targetIdentityId),
      )
      .where('source_person.identityId', 'in', sourceIdentityIds)
      .select([
        'source_person.spaceId as spaceId',
        'source_person.id as sourceId',
        'source_person.name as sourceName',
        'source_person.nameSource as sourceNameSource',
        'source_person.faceCount as sourceFaceCount',
        'target_person.id as targetId',
        'target_person.name as targetName',
        'target_person.nameSource as targetNameSource',
        'target_person.faceCount as targetFaceCount',
      ])
      .execute();
  }
}
