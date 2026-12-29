import { Injectable } from '@nestjs/common';
import {
  ExpressionBuilder,
  Insertable,
  Kysely,
  NotNull,
  RawBuilder,
  Transaction,
  expressionBuilder,
  sql,
  type Updateable,
} from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import {
  Chunked,
  ChunkedArray,
  ChunkedSet,
  DATABASE_PARAMETER_CHUNK_SIZE,
  DummyValue,
  GenerateSql,
} from 'src/decorators.js';
import {
  AlbumUserRole,
  AssetType,
  AssetVisibility,
  SharedSpaceActivityType,
  SharedSpaceRole,
  SourceType,
  VectorIndex,
} from 'src/enum.js';
import type { PeopleFaceStatistics } from 'src/gallery/repositories/gallery-person.repository.js';
import { notPrivateFor, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { identityFavorite } from 'src/gallery/utils/identity-favorite.js';
import {
  hiddenSpacePersonCounts,
  notPrivateSql,
  spacePersonNotOnlyPrivate,
  viewerAssetCount,
} from 'src/gallery/utils/person-private.js';
import { personIdentityId, personIsPet, personSpecies, personType } from 'src/gallery/utils/person-sidecar.js';
import { notPrivateWhere } from 'src/gallery/utils/private-where.js';
import { getWrongSpacePersonCovers, repairSpacePersonCovers } from 'src/gallery/utils/space-person-cover.js';
import { probes } from 'src/repositories/database.repository.js';
import type { AssetSearchBuilderOptions } from 'src/repositories/search.repository.js';
import { DB } from 'src/schema/index.js';
import { SharedSpaceAlbumTable } from 'src/schema/tables/shared-space-album.table.js';
import { SharedSpaceAssetTable } from 'src/schema/tables/shared-space-asset.table.js';
import { SharedSpaceLibraryTable } from 'src/schema/tables/shared-space-library.table.js';
import { SharedSpaceMemberTable } from 'src/schema/tables/shared-space-member.table.js';
import { SharedSpacePersonAliasTable } from 'src/schema/tables/shared-space-person-alias.table.js';
import { SharedSpacePersonFaceTable } from 'src/schema/tables/shared-space-person-face.table.js';
import { SharedSpacePersonTable } from 'src/schema/tables/shared-space-person.table.js';
import { SharedSpaceTable } from 'src/schema/tables/shared-space.table.js';
import {
  AssetFilter,
  assetFilterConditions,
  assetFilterKeys,
  isNarrowed,
  readsWholeScope,
  withAssetFilter,
} from 'src/utils/asset-filter.js';
import { anyUuid, asUuid, retryOnDeadlock, searchAssetBuilderLegacy } from 'src/utils/database.js';
import { reviewableAssetVisibility } from 'src/utils/face-review.js';
import { retargetVerdictSpacePersonId } from 'src/utils/face-verdict-merge.js';
import { without } from 'src/utils/filter-suggestions.js';
import {
  albumMembership,
  linkedAlbumAssetExists,
  sharedWithViewer,
  spaceAlbumAssetExists,
  spaceAssetIdSource,
  spaceAssetPathBranches,
  spaceContributedAssetExists,
  spaceVisibilityGate,
  spaceVisibleAssetVisibilities,
  type SpacePathBranchOptions,
} from 'src/utils/shared-space-album-scope.js';

export const visibleSpaceAssetVisibilities = spaceVisibleAssetVisibilities;

/** Looks up each person's own faces; `id NOT IN (every person's faces)` read the whole table per call. */
const hasNoFaces = (eb: ExpressionBuilder<DB, 'shared_space_person'>) =>
  eb.not(
    eb.exists(
      eb
        .selectFrom('shared_space_person_face')
        .whereRef('shared_space_person_face.personId', '=', 'shared_space_person.id'),
    ),
  );

// #1041 slice 2 — the per-request "what have I hidden from MY timeline" resolution. Nothing reads
// this yet (wired in a later slice); see specs/2026-08-31-space-hide-from-timeline-design.md §6.2.
export interface TimelineHiddenScope {
  hiddenSpaceIds: string[];
  hiddenAlbumIds: string[];
  hiddenAlbumSpacePairs: Array<{ albumId: string; spaceId: string }>;
  hiddenLibraryIds: string[];
}

// Internal marker thrown inside deleteAlbumFolderPromotingChildren's transaction to force a
// normal Kysely rollback (rather than trying to return a value from an already-aborted Postgres
// transaction) when a promote would collide with an existing folder name at the destination.
// `folderName` is null for the raced-23505 backstop path, which has no name to report.
/**
[reason] distinguishes the two structurally different ways a promote collides, because they need
different advice:
- `sibling` — the child's name is already taken by another folder under the DESTINATION parent.
- `parent` — the child is named like the folder being deleted, which is still alive when the
  promote UPDATE runs (it is dropped a few statements later). Spec F-04 permits that name pair,
  so this is reachable, and telling the user to look at the destination sends them somewhere
  nothing is wrong.
- `unknown` — the raced 23505 backstop, which has no name and no idea which of the two it was.
*/
class AlbumFolderPromotionConflictError extends Error {
  constructor(
    readonly folderName: string | null,
    readonly reason: 'sibling' | 'parent' | 'unknown',
  ) {
    super('shared_space_album_folder promote conflict');
  }
}

/**
Hard stop for the folder-tree recursive CTEs.

The service refuses to CREATE a cycle (moveAlbumFolderChecked re-checks the ancestor chain
under a per-space advisory lock), but nothing stops one already being in the data: a restored
backup, a manual `UPDATE`, or a defect in a future code path. A `WITH RECURSIVE` walk over a
cyclic adjacency list never terminates — it does not error, it spins, holding a connection
until something kills it. Every one of these walks is on the request path, so that is an
availability bug, not a data bug.

Bounding the walk turns it into a refusal instead. It is deliberately ABOVE the service's
depth cap (SHARED_SPACE_ALBUM_FOLDER_MAX_DEPTH), so a legitimate chain is always returned
whole and the bound can never make a folder look shallower than it is — which would let a
create through that should have been refused. Anything that does hit the bound is either
cyclic or already deeper than the cap, and both correctly end in a 400.

`shared-space-album-folder.repository.spec.ts` pins the ordering against the service's cap.
*/
export const ALBUM_FOLDER_TRAVERSAL_LIMIT = 32;

/**
How deep a folder chain may nest, root counting as 1.

Lives here rather than in the service because the WRITER has to be the one that enforces it.
The service's pre-check runs outside the per-space advisory lock, so two concurrent moves can
each pass it against a tree that is still shallow and then compose past the cap once both
commit — the same reason the cycle check is re-run under the lock in moveAlbumFolderChecked.
The service still pre-checks, because that is what produces the specific 400 message; this is
the backstop that makes the cap an actual invariant rather than an advisory one.

Re-exported from shared-space.service.ts, which is where callers have always imported it from.
*/
export const SHARED_SPACE_ALBUM_FOLDER_MAX_DEPTH = 10;

type SpacePersonStatistics = {
  assets: number;
  faces: number;
};

export type LinkedSpacePerson = {
  id: string;
  isHidden: boolean;
  name?: string | null;
  birthDate?: string | null;
  updatedAt?: Date | string;
  type?: string;
};

export type SpacePersonPersonalThumbnail = {
  personId: string;
  thumbnailPath: string;
};

export type MetadataInheritanceCandidate = {
  personId: string;
  sourceProfileType?: 'user-person' | 'space-person';
  sourceProfileId?: string;
  userId: string;
  role: string;
  name: string;
  birthDate: Date | string | null;
  type: string;
  species: string | null;
  updatedAt: Date | string;
  supportingFaceCount: number;
  isAssetAdder: boolean;
};

export type SpacePersonIdentityEvidence = {
  identityId: string;
  type: string;
  supportingFaceCount: number;
};

type SpacePersonMatch = {
  personId: string;
  name: string;
  distance: number;
  identityId?: string | null;
  type?: string;
};

export type SpacePersonWithEmbedding = {
  id: string;
  name: string;
  type: string;
  identityId?: string | null;
  isHidden: boolean;
  faceCount: number;
  representativeFaceId: string | null;
  representativeFaceSource?: string | null;
  nameSource?: string;
  nameSourceProfileType?: string | null;
  nameSourceProfileId?: string | null;
  nameSourceUpdatedAt?: Date | null;
  nameSetById?: string | null;
  embedding: string;
};

type AssetFaceForMatching = {
  id: string;
  assetId: string;
  personId: string | null;
  identityId?: string | null;
  type?: string | null;
  embedding: string | null;
};

type PetFaceForMatching = {
  id: string;
  assetId: string;
  personId: string | null;
  identityId?: string | null;
  type?: string;
};

export type SpaceFaceAssignment = {
  personId: string;
  identityId: string | null;
  type: string;
};

// Slice 3 (spec §6.1): one row per live, visible face on an asset, joined to the space person
// holding it in THIS space (if any) — never the owner's `person.name`. `isEditorDrawn` (Slice 9,
// spec §6.6) is derived from the face having an `asset_face_creator` row here, not left as the raw column
// — nothing above the repository needs to know WHO drew a box, only whether it is deletable.
export type SpaceAssetFace = {
  id: string;
  boundingBoxX1: number;
  boundingBoxY1: number;
  boundingBoxX2: number;
  boundingBoxY2: number;
  imageWidth: number;
  imageHeight: number;
  spacePersonId: string | null;
  spacePersonName: string | null;
  isEditorDrawn: boolean;
};

/** True while the author of a space person's value is a member of the space and shares person names there. */
const authorSharesHere = (spaceId: string, authorId: RawBuilder<unknown>) => sql<boolean>`EXISTS (
  SELECT 1 FROM shared_space_member AS author
  WHERE author."spaceId" = ${spaceId}
    AND author."userId" = ${authorId}
    AND author."sharePersonMetadata" = true
)`;

/**
The bodies of the `SharedSpaceRepository.emit*AssetVisibilityPurge` below (documented there) on any handle, so a
caller writes them in its own transaction (`PrivateModeRepository.markPrivate`).
*/
export async function purgeSpaceAssetEdges(db: Kysely<DB>, assetIds: string[]) {
  await db
    .insertInto('shared_space_asset_audit')
    .columns(['spaceId', 'assetId'])
    .expression(
      db
        .selectFrom('shared_space_asset')
        .select(['shared_space_asset.spaceId', 'shared_space_asset.assetId'])
        .where('shared_space_asset.assetId', 'in', assetIds),
    )
    .execute();
}

export async function purgeSpaceAlbumAssetEdges(db: Kysely<DB>, assetIds: string[]) {
  await db
    .insertInto('shared_space_album_asset_audit')
    .columns(['albumId', 'assetId'])
    .expression(
      db
        .selectFrom('album_asset')
        .select(['album_asset.albumId', 'album_asset.assetId'])
        .where('album_asset.assetId', 'in', assetIds)
        .where('album_asset.albumId', 'in', (eb) =>
          eb.selectFrom('shared_space_album').select('shared_space_album.albumId'),
        ),
    )
    .execute();

  // #764: contributions live in album_space_asset (not album_asset); tombstone the contributed
  // (albumId, assetId) pairs too so SharedSpaceAlbumToAssetSync.getDeletes drops a now-Hidden
  // contribution on member devices. Unlike the album_asset arm above there is NO space-link filter
  // here — album_space_asset has no FK to shared_space_album, so we cannot (and need not) restrict to
  // linked albums at write time. The safety is applied at READ time: getDeletes scopes these
  // tombstones by accessibleSpaceAlbums, so only a member who can see the album ever receives the delete.
  await db
    .insertInto('album_space_asset_audit')
    .columns(['albumId', 'assetId'])
    .expression(
      db
        .selectFrom('album_space_asset')
        .select(['album_space_asset.albumId', 'album_space_asset.assetId'])
        .where('album_space_asset.assetId', 'in', assetIds),
    )
    .execute();
}

export async function purgeSpaceLibraryAssetEdges(db: Kysely<DB>, assetIds: string[]) {
  await db
    .insertInto('shared_space_library_asset_audit')
    .columns(['libraryId', 'assetId'])
    .expression(
      db
        .selectFrom('asset')
        .select(['asset.libraryId as libraryId', 'asset.id as assetId'])
        .where('asset.id', 'in', assetIds)
        .where('asset.libraryId', 'is not', null)
        .where('asset.libraryId', 'in', (eb) =>
          eb.selectFrom('shared_space_library').select('shared_space_library.libraryId'),
        ),
    )
    .$narrowType<{ libraryId: string }>()
    .execute();
}

@Injectable()
export class SharedSpaceRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  @GenerateSql({ params: [DummyValue.UUID] })
  getById(id: string) {
    return this.db.selectFrom('shared_space').selectAll().where('id', '=', id).executeTakeFirst();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getAllByUserId(userId: string) {
    return this.db
      .selectFrom('shared_space')
      .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space.id')
      .where('shared_space_member.userId', '=', userId)
      .selectAll('shared_space')
      .execute();
  }

  create(values: Insertable<SharedSpaceTable>) {
    return this.db.insertInto('shared_space').values(values).returningAll().executeTakeFirstOrThrow();
  }

  @GenerateSql({ params: [DummyValue.UUID, { name: 'Updated Space' }] })
  update(id: string, values: Updateable<SharedSpaceTable>) {
    return this.db
      .updateTable('shared_space')
      .set(values)
      .where('id', '=', id)
      .returningAll()
      .executeTakeFirstOrThrow();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async remove(id: string) {
    await this.db.deleteFrom('shared_space').where('id', '=', id).execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getMembers(spaceId: string) {
    return this.db
      .selectFrom('shared_space_member')
      .innerJoin('user', (join) =>
        join.onRef('user.id', '=', 'shared_space_member.userId').on('user.deletedAt', 'is', null),
      )
      .where('shared_space_member.spaceId', '=', spaceId)
      .select([
        'shared_space_member.spaceId',
        'shared_space_member.userId',
        'shared_space_member.role',
        'shared_space_member.joinedAt',
        'shared_space_member.showInTimeline',
        'shared_space_member.sharePersonMetadata',
        'shared_space_member.shareFavorites',
        'shared_space_member.lastViewedAt',
        'user.name',
        'user.email',
        'user.profileImagePath',
        'user.profileChangedAt',
        'user.avatarColor',
      ])
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  getMember(spaceId: string, userId: string) {
    return this.db
      .selectFrom('shared_space_member')
      .innerJoin('user', (join) =>
        join.onRef('user.id', '=', 'shared_space_member.userId').on('user.deletedAt', 'is', null),
      )
      .where('shared_space_member.spaceId', '=', spaceId)
      .where('shared_space_member.userId', '=', userId)
      .select([
        'shared_space_member.spaceId',
        'shared_space_member.userId',
        'shared_space_member.role',
        'shared_space_member.joinedAt',
        'shared_space_member.showInTimeline',
        'shared_space_member.sharePersonMetadata',
        'shared_space_member.shareFavorites',
        'shared_space_member.lastViewedAt',
        'user.name',
        'user.email',
        'user.profileImagePath',
        'user.profileChangedAt',
        'user.avatarColor',
      ])
      .executeTakeFirst();
  }

  /**
  The actor's role in each of the given spaces, for spaces where they are a member (non-members are absent
  from the map). Used by the merge propagation planner to decide whether a fan-out space collapse is one the
  actor is allowed to perform. Accepts a transaction so the check reads consistently inside a merge.
  */
  async getActorSpaceRoles(
    userId: string,
    spaceIds: string[],
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<Map<string, string>> {
    if (spaceIds.length === 0) {
      return new Map();
    }

    const rows = await db
      .selectFrom('shared_space_member')
      .where('shared_space_member.userId', '=', userId)
      .where('shared_space_member.spaceId', 'in', spaceIds)
      .select(['shared_space_member.spaceId', 'shared_space_member.role'])
      .execute();

    return new Map(rows.map((row) => [row.spaceId, row.role]));
  }

  /** Somebody who left with **Share person names** off comes back with it off (#917). */
  addMember(values: Omit<Insertable<SharedSpaceMemberTable>, 'sharePersonMetadata'>) {
    return this.db
      .with('withheld', (db) =>
        db
          .deleteFrom('shared_space_withheld_names')
          .where('spaceId', '=', values.spaceId)
          .where('userId', '=', values.userId)
          .returning('userId'),
      )
      .insertInto('shared_space_member')
      .values((eb) => ({
        ...values,
        sharePersonMetadata: eb.not(eb.exists(eb.selectFrom('withheld').select('withheld.userId'))).$castTo<boolean>(),
      }))
      .returningAll()
      .executeTakeFirstOrThrow();
  }

  // #1041 slice 12: optional trx param, mirroring removeMember below — lets
  // previewInRolledBackTransaction write the hypothetical member-timeline flip inside its own
  // rolled-back transaction.
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, { role: 'editor' }] })
  updateMember(
    spaceId: string,
    userId: string,
    values: Updateable<SharedSpaceMemberTable>,
    db: Kysely<DB> | Transaction<DB> = this.db,
  ) {
    return db
      .updateTable('shared_space_member')
      .set(values)
      .where('spaceId', '=', spaceId)
      .where('userId', '=', userId)
      .returningAll()
      .executeTakeFirstOrThrow();
  }

  // L7: accepts an optional trx so removeMember (service) can thread it through one
  // transaction shared with removeOwnedAlbumLinksAddedBy. Mirrors recountPersons's db param.
  // The member's photos can stay in the space, so their **Share person names** being off outlives the membership (#917).
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async removeMember(spaceId: string, userId: string, db: Kysely<DB> | Transaction<DB> = this.db) {
    await db
      .with('removed', (db) =>
        db
          .deleteFrom('shared_space_member')
          .where('spaceId', '=', spaceId)
          .where('userId', '=', userId)
          .returning(['spaceId', 'userId', 'sharePersonMetadata']),
      )
      .insertInto('shared_space_withheld_names')
      .columns(['spaceId', 'userId'])
      .expression((eb) =>
        eb
          .selectFrom('removed')
          .select(['removed.spaceId', 'removed.userId'])
          .where('removed.sharePersonMetadata', '=', false),
      )
      .onConflict((oc) => oc.doNothing())
      .execute();
  }

  /**
  Cross-owner contribution eligibility (#764). For each of `assetIds`, returns the space it may be
  contributed to `albumId` through — i.e. a space `S` such that: the album is linked to `S`, the
  caller is an Owner/Editor of `S`, and the asset is space-visible to the caller via `S` (direct
  pool ∪ linked library ∪ another linked album) under the visibility gate (no Hidden/Locked). Only
  NON-owned assets are eligible (the caller's own photos take the ordinary `album_asset` path), and not
  a photo private mode hides from the caller. One row per eligible asset (the tether space); assets with
  no eligible space are simply absent.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, [DummyValue.UUID]] })
  @ChunkedArray({ paramIndex: 2 })
  async getContributableAssetSpaces(
    userId: string,
    albumId: string,
    assetIds: string[],
    privateViewer?: PrivateViewer,
  ): Promise<{ assetId: string; spaceId: string }[]> {
    if (assetIds.length === 0) {
      return [];
    }

    return this.contributableAssetsQuery(userId, [albumId], assetIds, privateViewer)
      .select(['asset.id as assetId', 'link.spaceId as spaceId'])
      .distinctOn('asset.id')
      .orderBy('asset.id')
      .execute();
  }

  /**
  Batched form of {@link getContributableAssetSpaces} for the add-to-album picker: per album in
  `albumIds`, how many of `assetIds` may be contributed to it. Albums with none are absent. Chunked
  on `assetIds`, so a caller must sum `count` per album across rows.
  */
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID], [DummyValue.UUID]] })
  @ChunkedArray({ paramIndex: 2 })
  async getContributableAssetCounts(
    userId: string,
    albumIds: string[],
    assetIds: string[],
    privateViewer?: PrivateViewer,
  ): Promise<{ albumId: string; count: number }[]> {
    if (albumIds.length === 0 || assetIds.length === 0) {
      return [];
    }

    return this.contributableAssetsQuery(userId, albumIds, assetIds, privateViewer)
      .select((eb) => ['link.albumId as albumId', eb.fn.count<number>('asset.id').distinct().as('count')])
      .groupBy('link.albumId')
      .execute();
  }

  private contributableAssetsQuery(
    userId: string,
    albumIds: string[],
    assetIds: string[],
    privateViewer: PrivateViewer | undefined,
  ) {
    return this.db
      .selectFrom('shared_space_album as link')
      .innerJoin('shared_space_member as m', (join) =>
        join
          .onRef('m.spaceId', '=', 'link.spaceId')
          .on('m.userId', '=', userId)
          .on('m.role', 'in', [SharedSpaceRole.Owner, SharedSpaceRole.Editor]),
      )
      .innerJoin(
        'asset',
        (join) =>
          join
            .on('asset.id', 'in', assetIds)
            .on('asset.deletedAt', 'is', null)
            .on('asset.ownerId', '!=', userId) // owned assets take the ordinary album_asset path
            .on('asset.visibility', 'in', spaceVisibleAssetVisibilities), // gate out Hidden/Locked
      )
      .where('link.albumId', 'in', albumIds)
      .where(notPrivateWhere(privateViewer))
      .where((eb) =>
        eb.or([
          // Directly shared into the space's pool.
          eb.exists(
            eb
              .selectFrom('shared_space_asset as sd')
              .select(sql`1`.as('x'))
              .whereRef('sd.spaceId', '=', 'link.spaceId')
              .whereRef('sd.assetId', '=', 'asset.id'),
          ),
          // In a library linked to the space.
          eb.exists(
            eb
              .selectFrom('shared_space_library as sl')
              .select(sql`1`.as('x'))
              .whereRef('sl.spaceId', '=', 'link.spaceId')
              .whereRef('sl.libraryId', '=', 'asset.libraryId')
              .where('asset.isOffline', '=', false),
          ),
          // Already in another (non-deleted) album linked to the space.
          eb.exists(
            eb
              .selectFrom('shared_space_album as sa2')
              .innerJoin('album_asset as aa2', 'aa2.albumId', 'sa2.albumId')
              .innerJoin('album as al2', (j2) => j2.onRef('al2.id', '=', 'sa2.albumId').on('al2.deletedAt', 'is', null))
              .select(sql`1`.as('x'))
              .whereRef('sa2.spaceId', '=', 'link.spaceId')
              .whereRef('aa2.assetId', '=', 'asset.id'),
          ),
        ]),
      );
  }

  // #752 P0-2: spaces that CURRENTLY link `albumId` and have `userId` as a live member — the
  // member-gate for contributed content on album read surfaces (time buckets, covers, metadata).
  // Live-link + live-membership by construction; A1 (album not soft-deleted) enforced here so a
  // trashed album's retained contributions resolve to no spaces. NOT preference-filtered — unlike
  // getSpaceIdsForTimeline, a member who hid the space from their home timeline still sees the
  // album's contributions on the album page itself.
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async getMemberSpaceIdsLinkingAlbum(
    albumId: string,
    userId: string,
    // #1018: when set, only spaces where the user still holds one of these roles are returned.
    // Shared-link reads pass Owner/Editor so a demoted creator resolves none; the authenticated
    // browse path passes nothing and keeps its any-role membership semantics.
    options: { roles?: SharedSpaceRole[] } = {},
  ): Promise<string[]> {
    const rows = await this.db
      .selectFrom('shared_space_album')
      .innerJoin('album', (join) =>
        join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
      )
      .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_album.spaceId')
      .where('shared_space_album.albumId', '=', albumId)
      .where('shared_space_member.userId', '=', userId)
      .$if(!!options.roles?.length, (qb) => qb.where('shared_space_member.role', 'in', options.roles!))
      .select('shared_space_album.spaceId')
      .execute();
    return rows.map((row) => row.spaceId);
  }

  // See the getTimelineHiddenScope comment above re: the optional trx handle.
  @GenerateSql({ params: [DummyValue.UUID] })
  getSpaceIdsForTimeline(userId: string, db: Kysely<DB> | Transaction<DB> = this.db) {
    return db
      .selectFrom('shared_space_member')
      .where('userId', '=', userId)
      .where('showInTimeline', '=', true)
      .select('spaceId')
      .execute();
  }

  /**
  #763: every space the caller belongs to, WITHOUT the `showInTimeline` filter its sibling
  applies. `showInTimeline` is a preference about the personal HOME TIMELINE, not a revocation of
  access — the member still sees the space, and #1041 already exempts Favorites (with Archive and
  Trash) from the personal-timeline hide because those are curation/recovery surfaces where
  subtracting an asset strands it with no way back to it in the UI.
  
  Favoriting is that same kind of explicit, per-asset act, so a favorite must stay reachable on
  /favorites even when the space it lives in is hidden from the home timeline. Reported against
  pr-819-rc.2: the heart said "Added to favorites" and the page then never listed it.
  
  Widening the scope is safe here ONLY because every caller pairs it with `isFavorite: true`,
  which narrows to the caller's OWN `asset_favorite` rows — it can never surface another member's
  content. Do not reuse it for an unfiltered browse.
  */
  @GenerateSql({ params: [DummyValue.UUID] })
  getAllMemberSpaceIds(userId: string, db: Kysely<DB> | Transaction<DB> = this.db) {
    return db.selectFrom('shared_space_member').where('userId', '=', userId).select('spaceId').execute();
  }

  // #1041: own-row-only by construction — always a specific (spaceId, albumId, userId), never a
  // bulk/admin write. onConflict doNothing makes hiding an already-hidden album a no-op, not an error.
  async hideAlbumForUser(
    spaceId: string,
    albumId: string,
    userId: string,
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<void> {
    await db
      .insertInto('shared_space_album_hidden')
      .values({ spaceId: asUuid(spaceId), albumId: asUuid(albumId), userId: asUuid(userId) })
      .onConflict((oc) => oc.doNothing())
      .execute();
  }

  // Unhiding is a row DELETE — shared_space_album_hidden_delete_audit (schema/gallery-functions.ts) records
  // it so mobile's Drift sync learns about the unhide (§5.1). A no-op delete (nothing was hidden) is
  // not an error.
  async unhideAlbumForUser(spaceId: string, albumId: string, userId: string): Promise<void> {
    await this.db
      .deleteFrom('shared_space_album_hidden')
      .where('spaceId', '=', asUuid(spaceId))
      .where('albumId', '=', asUuid(albumId))
      .where('userId', '=', asUuid(userId))
      .execute();
  }

  // #1041 slice 11 — the album list needs to tell the caller which of THEIR own albums they have
  // hidden from their own timeline, so the web/mobile album kebab can render the correct verb
  // ("Hide" vs "Show") and badge. Deliberately just this one user's rows for this one space — never
  // another member's, and never mixed with the space-level hide (that's a different switch, §2).
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async getHiddenAlbumIdsForUser(spaceId: string, userId: string): Promise<string[]> {
    const rows = await this.db
      .selectFrom('shared_space_album_hidden')
      .select('albumId')
      .where('spaceId', '=', asUuid(spaceId))
      .where('userId', '=', asUuid(userId))
      .execute();
    return rows.map((row) => row.albumId);
  }

  // #1041 §6.2 — resolves, for `userId`, everything that should disappear from THEIR OWN personal
  // timeline. Deliberately NOT wired to any query yet (that is a later slice) — see the
  // TimelineHiddenScope doc comment above.
  //
  // Rule 5 (load-bearing): this method never reads shared_space_album.showInTimeline. That shared,
  // editor-settable flag governs only the space's own Photos tab (updateAlbumLink /
  // setAlbumShowInTimeline) — it must never subtract anything from a personal timeline again, which
  // is the whole point of this redesign (§2).
  // #1041 slice 12: accepts an optional transaction handle so the preview endpoints can re-resolve
  // the scope INSIDE a rolled-back transaction that has just performed the hypothetical hide — the
  // trx sees its own uncommitted write, so this returns exactly what the scope would be after the
  // real toggle, with nothing actually persisted. Every other caller omits it and gets the original
  // this.db-bound behavior, unchanged.
  @GenerateSql({ params: [DummyValue.UUID] })
  async getTimelineHiddenScope(
    userId: string,
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<TimelineHiddenScope> {
    // Rule 1: every set below derives from MY OWN shared_space_member rows. A space I've never
    // joined can never contribute, no matter what shared_space_album_hidden rows exist for it.
    const memberRows = await db
      .selectFrom('shared_space_member')
      .select(['spaceId', 'showInTimeline'])
      .where('userId', '=', asUuid(userId))
      .execute();

    if (memberRows.length === 0) {
      return { hiddenSpaceIds: [], hiddenAlbumIds: [], hiddenAlbumSpacePairs: [], hiddenLibraryIds: [] };
    }

    const memberSpaceIds = memberRows.map((row) => row.spaceId);
    const hiddenSpaceIds = memberRows.filter((row) => !row.showInTimeline).map((row) => row.spaceId);
    const visibleSpaceIds = memberRows.filter((row) => row.showInTimeline).map((row) => row.spaceId);

    const hiddenLibraryIds =
      hiddenSpaceIds.length === 0
        ? []
        : await db
            .selectFrom('shared_space_library')
            .select('libraryId')
            .where('spaceId', 'in', hiddenSpaceIds)
            .execute()
            .then((rows) => rows.map((row) => row.libraryId));

    // Candidate hidden (albumId, spaceId) pairs: albums linked to a space I hid (rule 2b) UNIONed
    // with albums I personally hid, regardless of that space's own visibility (rule 2a). Both legs
    // require album.deletedAt IS NULL (rule 3a / A1 invariant) — a trashed album must not keep
    // hiding. Restricted to memberSpaceIds so an album linked to a space I'm not even a member of
    // (rule 1) can never appear here, however it got a shared_space_album_hidden row.
    const candidateRows = await db
      .selectFrom('shared_space_album')
      .innerJoin('album', (join) =>
        join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
      )
      .leftJoin('shared_space_album_hidden', (join) =>
        join
          .onRef('shared_space_album_hidden.spaceId', '=', 'shared_space_album.spaceId')
          .onRef('shared_space_album_hidden.albumId', '=', 'shared_space_album.albumId')
          .on('shared_space_album_hidden.userId', '=', asUuid(userId)),
      )
      .where('shared_space_album.spaceId', 'in', memberSpaceIds)
      .where((eb) =>
        eb.or([
          eb('shared_space_album_hidden.userId', 'is not', null),
          ...(hiddenSpaceIds.length > 0 ? [eb('shared_space_album.spaceId', 'in', hiddenSpaceIds)] : []),
        ]),
      )
      .select(['shared_space_album.albumId as albumId', 'shared_space_album.spaceId as spaceId'])
      .execute();

    // Cancelling pairs (the MINUS, rule 2c): albums linked to a space I show, with NO
    // shared_space_album_hidden row of mine for that exact (space, album) pair — "a visible path
    // wins". Also requires album.deletedAt IS NULL (rule 3b / A1 invariant): a trashed album must
    // never re-admit a hide.
    const cancelRows =
      visibleSpaceIds.length === 0
        ? []
        : await db
            .selectFrom('shared_space_album')
            .innerJoin('album', (join) =>
              join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
            )
            .leftJoin('shared_space_album_hidden', (join) =>
              join
                .onRef('shared_space_album_hidden.spaceId', '=', 'shared_space_album.spaceId')
                .onRef('shared_space_album_hidden.albumId', '=', 'shared_space_album.albumId')
                .on('shared_space_album_hidden.userId', '=', asUuid(userId)),
            )
            .where('shared_space_album.spaceId', 'in', visibleSpaceIds)
            .where('shared_space_album_hidden.userId', 'is', null)
            .select('shared_space_album.albumId as albumId')
            .execute();

    // The album-level set difference happens here, in TypeScript, not SQL — the candidate/cancel
    // sets are tiny per request, and this is the difference between a working query and the 1600%
    // regression measured for the CTE + correlated NOT EXISTS form (§6.5).
    const cancelledAlbumIds = new Set(cancelRows.map((row) => row.albumId));
    const hiddenPairs = candidateRows.filter((row) => !cancelledAlbumIds.has(row.albumId));
    const hiddenAlbumIds = [...new Set(hiddenPairs.map((row) => row.albumId))];
    const hiddenAlbumSpacePairs = hiddenPairs.map((row) => ({ albumId: row.albumId, spaceId: row.spaceId }));

    return { hiddenSpaceIds, hiddenAlbumIds, hiddenAlbumSpacePairs, hiddenLibraryIds };
  }

  // #1041 slice 12 (§8.1) — runs `mutate` (the hypothetical hide, written for real) then `read`
  // (measuring its effect) inside a transaction that is ALWAYS rolled back, so the preview
  // endpoints get an exact answer — the real write + read code paths, nothing simulated — with
  // nothing ever persisted. Postgres transactions see their own uncommitted writes, so `read`
  // (which re-resolves getTimelineHiddenScope/getSpaceIdsForTimeline against the SAME trx handle)
  // observes the hide as if it had already happened.
  async previewInRolledBackTransaction<T>(
    mutate: (trx: Transaction<DB>) => Promise<void>,
    read: (trx: Transaction<DB>) => Promise<T>,
  ): Promise<T> {
    const rollbackSentinel = Symbol('previewInRolledBackTransaction rollback');
    let result: T | undefined;
    try {
      await this.db.transaction().execute(async (trx) => {
        await mutate(trx);
        result = await read(trx);
        throw rollbackSentinel;
      });
    } catch (error) {
      if (error !== rollbackSentinel) {
        throw error;
      }
    }
    return result as T;
  }

  @GenerateSql({ params: [] })
  async getSpaceIdsWithFaceRecognitionEnabled(): Promise<string[]> {
    const rows = await this.db
      .selectFrom('shared_space')
      .select('id')
      .where('faceRecognitionEnabled', '=', true)
      .execute();
    return rows.map((r) => r.id);
  }

  /**
  The assets on the space's timeline (direct pool, linked library, on-timeline linked album,
  cross-owner contribution), joined from the space's own rows so the cost follows the space's size,
  not the server's (#1298). The id set is materialized: inlined, the planner turned it back into a
  walk over every asset on the server, for the top 4 a backward `fileCreatedAt` index scan probing
  the set per row (5.7 s on a 66k-asset space). A private photo is counted for its unlocked owner only.
  */
  private selectSpaceTimelineAssets(spaceId: string, privateViewer?: PrivateViewer) {
    return this.db
      .with(
        (wb) => wb('space_asset_id').materialized(),
        () =>
          spaceAssetIdSource(expressionBuilder<DB, keyof DB>(), {
            scope: { spaceId },
            albumTimelineGate: 'space-tab',
          }),
      )
      .selectFrom('space_asset_id')
      .innerJoin('asset', 'asset.id', 'space_asset_id.assetId')
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
      .where(notPrivateWhere(privateViewer));
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async getAssetCount(spaceId: string, privateViewer?: PrivateViewer): Promise<number> {
    const result = await this.selectSpaceTimelineAssets(spaceId, privateViewer)
      .select((eb) => eb.fn.countAll().as('count'))
      .executeTakeFirstOrThrow();
    return Number(result.count);
  }

  /**
  The space's asset count and its newest `limit` (at least 1) images with a thumbhash, the cover
  mosaic, in one pass over the space's assets. Both are the viewer's: they include their own private photos while
  they are unlocked (private mode), and the mosaic is where a hidden cover's stand-in comes from (newest, then id, as
  the phones' stand-in). The count is a window over every row, so the sort cannot stop early and fall back into the
  index walk above; cover images sort first, so the rows after them are dropped here.
  */
  @GenerateSql({ params: [DummyValue.UUID, 4] })
  async getAssetSummary(
    spaceId: string,
    limit = 4,
    privateViewer?: PrivateViewer,
  ): Promise<{ count: number; recentAssets: { id: string; thumbhash: Buffer | null }[] }> {
    const rows = await this.selectSpaceTimelineAssets(spaceId, privateViewer)
      .select((eb) => [
        'asset.id',
        'asset.thumbhash',
        eb.and([eb('asset.type', '=', AssetType.Image), eb('asset.thumbhash', 'is not', null)]).as('isCover'),
        eb.fn.countAll().over().as('count'),
      ])
      .orderBy('isCover', 'desc')
      .orderBy('asset.fileCreatedAt', 'desc')
      .orderBy('asset.id')
      .limit(Math.max(limit, 1))
      .execute();
    return {
      count: Number(rows[0]?.count ?? 0),
      recentAssets: rows.filter((row) => row.isCover).map(({ id, thumbhash }) => ({ id, thumbhash })),
    };
  }

  async bulkAddUserAssets(spaceId: string, userId: string): Promise<number> {
    const result = await this.db
      .insertInto('shared_space_asset')
      .columns(['spaceId', 'assetId', 'addedById'])
      .expression(
        this.db
          .selectFrom('asset')
          .select([sql.lit(spaceId).as('spaceId'), 'asset.id as assetId', sql.lit(userId).as('addedById')])
          .where('asset.ownerId', '=', userId)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
          // Private mode: a job, with no session to be unlocked; like the Locked Folder, private photos stay out.
          .where(notPrivateWhere(undefined)),
      )
      .onConflict((oc) => oc.doNothing())
      .executeTakeFirst();
    return Number(result?.numInsertedOrUpdatedRows ?? 0);
  }

  @ChunkedArray({ chunkSize: DATABASE_PARAMETER_CHUNK_SIZE / 5 })
  addAssets(values: Insertable<SharedSpaceAssetTable>[]) {
    if (values.length === 0) {
      return Promise.resolve([]);
    }

    return this.db
      .insertInto('shared_space_asset')
      .values(values)
      .onConflict((oc) => oc.doNothing())
      .returningAll()
      .execute();
  }

  /**
  Returns the set of space IDs that contain ANY of the given asset IDs
  via direct membership (`shared_space_asset`) AND in which the user has
  Owner or Editor role.
  
  Library-linked content (`shared_space_library`) is deliberately excluded
  — only direct per-asset membership counts. See dedup-space-sync design
  doc for rationale.
  
  Returns `Set<string>` (not `Map<assetId, spaceIds[]>` as
  `albumRepository.getByAssetIds` does) because the dedup sync caller
  applies every matched space to every keeper, so the per-asset grouping
  is unused.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 1 })
  async getEditableByAssetIds(userId: string, assetIds: Set<string>): Promise<Set<string>> {
    if (assetIds.size === 0) {
      return new Set();
    }

    const rows = await this.db
      .selectFrom('shared_space_asset')
      .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_asset.spaceId')
      .select('shared_space_asset.spaceId')
      .where('shared_space_asset.assetId', 'in', [...assetIds])
      .where('shared_space_member.userId', '=', userId)
      .where('shared_space_member.role', 'in', [SharedSpaceRole.Owner, SharedSpaceRole.Editor])
      .distinct()
      .execute();

    return new Set(rows.map((row) => row.spaceId));
  }

  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  async removeAssets(spaceId: string, assetIds: string[]): Promise<string[]> {
    if (assetIds.length === 0) {
      return [];
    }
    const rows = await this.db
      .deleteFrom('shared_space_asset')
      .where('spaceId', '=', spaceId)
      .where('assetId', 'in', assetIds)
      .returning('assetId')
      .execute();
    return rows.map((r) => r.assetId);
  }

  /**
  The spaces of `userId` that show each of `assetIds`, by any path (added to the space, in a linked album, in a
  linked library), whether or not the space or album is hidden from the user's timeline: the thumbnail space
  badge. One row per (asset, space). Hidden, locked and trashed assets are in no space, as everywhere else.
  */
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  @ChunkedArray({ paramIndex: 1 })
  async getMemberSpaceIdsByAssetIds(
    userId: string,
    assetIds: string[],
  ): Promise<{ assetId: string; spaceId: string }[]> {
    if (assetIds.length === 0) {
      return [];
    }
    return this.db
      .selectFrom('asset')
      .innerJoin('shared_space_member', (join) => join.on('shared_space_member.userId', '=', asUuid(userId)))
      .select(['asset.id as assetId', 'shared_space_member.spaceId'])
      .where('asset.id', '=', anyUuid(assetIds))
      .where((eb) =>
        sharedWithViewer(eb, { scope: { spaceIdRef: 'shared_space_member.spaceId' }, albumTimelineGate: 'none' }),
      )
      .orderBy('asset.id')
      .orderBy('shared_space_member.spaceId')
      .execute();
  }

  // The subset of assetIds that are DIRECT members of the space (shared_space_asset rows). Used by
  // removeAssets to bound stack-atomic expansion to direct selections, so an album-projected asset
  // can never drag a directly-added stack sibling out of the space (S5).
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  async getDirectAssetIds(spaceId: string, assetIds: string[]): Promise<string[]> {
    if (assetIds.length === 0) {
      return [];
    }
    const rows = await this.db
      .selectFrom('shared_space_asset')
      .select('assetId')
      .where('spaceId', '=', spaceId)
      .where('assetId', 'in', assetIds)
      .execute();
    return rows.map((r) => r.assetId);
  }

  /**
  The linked albums (id + name) in this space that project any of the given assets into the space —
  via the global `album_asset` arm OR the cross-owner `album_space_asset` contribution arm. Used to
  explain why "Remove from space" is a no-op on an album-projected asset: it is present via a linked
  album, not as a direct space member, so the user must remove it from that album instead.
  */
  async getLinkedAlbumsContainingAssets(
    spaceId: string,
    assetIds: string[],
  ): Promise<{ albumId: string; albumName: string }[]> {
    if (assetIds.length === 0) {
      return [];
    }
    return this.db
      .selectFrom('shared_space_album')
      .innerJoin('album', 'album.id', 'shared_space_album.albumId')
      .where('shared_space_album.spaceId', '=', spaceId)
      .where('album.deletedAt', 'is', null)
      .where((eb) =>
        eb.exists(
          eb
            .selectFrom(albumMembership(eb, 'album.id', { spaceId }).as('album_members'))
            .select('album_members.assetId')
            .where('album_members.assetId', 'in', assetIds),
        ),
      )
      .select(['album.id as albumId', 'album.albumName as albumName'])
      .distinct()
      .orderBy('album.albumName', 'asc')
      .execute();
  }

  /**
  Current names for the given album ids (live albums only). Used to resolve the CURRENT album name
  for link/unlink activities, so an album created-then-renamed isn't stuck showing the empty or stale
  name captured at link time.
  */
  async getAlbumNamesByIds(albumIds: string[]): Promise<{ id: string; albumName: string }[]> {
    if (albumIds.length === 0) {
      return [];
    }
    return this.db
      .selectFrom('album')
      .select(['album.id as id', 'album.albumName as albumName'])
      .where('album.id', 'in', albumIds)
      .where('album.deletedAt', 'is', null)
      .execute();
  }

  /**
  Slice 4.B DIRECT-path purge: when the owner flips one of these assets OUT of
  the space-shareable visibility set (Timeline/Archive) to Hidden or Locked,
  the `shared_space_asset` join row is NOT deleted, so the delete-audit trigger
  never fires and already-synced member devices keep the bytes. Emit a
  `shared_space_asset_audit` tombstone for every join row referencing the given
  assets so `SharedSpaceToAssetSync.getDeletes` purges those devices.
  
  `shared_space_asset_audit` is space-only (NOT shared with normal album sync),
  so writing to it here does not bleed into non-space behavior. `id` and
  `deletedAt` are DB-generated (immich_uuid_v7 / clock_timestamp), giving every
  tombstone a fresh id > any prior checkpoint.
  */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async emitDirectAssetVisibilityPurge(assetIds: string[]) {
    if (assetIds.length === 0) {
      return;
    }

    await purgeSpaceAssetEdges(this.db, assetIds);
  }

  /**
  Slice 4.B DIRECT-path restore: when the owner flips one of these assets back
  INTO the space-shareable set (Timeline/Archive), the join row already exists
  but its `updateId` is unchanged, so `SharedSpaceToAssetSync.getUpserts` (gated
  by `updateId` > checkpoint) won't re-add it to devices that purged it. Touch
  the referencing rows so the `updated_at` BEFORE-UPDATE trigger bumps
  `updateId = immich_uuid_v7(clock_timestamp())` and getUpserts re-emits.
  
  Over-emitting a restore for an already-visible asset is harmless (the device
  simply re-upserts a join row it already has).
  */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async emitDirectAssetVisibilityRestore(assetIds: string[]) {
    if (assetIds.length === 0) {
      return;
    }

    await this.db
      .updateTable('shared_space_asset')
      .set({ updatedAt: sql`clock_timestamp()` })
      .where('assetId', 'in', assetIds)
      .execute();
  }

  // D1 (#752 P0-1): synthetic unlink tombstones. Contributions are RETAINED across unlink
  // (re-link reversibility, pinned by album-space-asset-permissions.service.spec) — but a device
  // that synced the edge must still purge it, and the ONLY tombstone producer is the AFTER-DELETE
  // trigger, which never fires for retained rows. Insert audit rows directly: an audit row means
  // "revoke this edge on devices", NOT "the row was deleted". getDeletes scopes delivery by
  // accessibleSpaceAlbums; members without album access get nothing, extra deliveries are
  // idempotent client deletes.
  private async tombstoneContributionsForUnlink(
    db: Kysely<DB> | Transaction<DB>,
    spaceId: string,
    albumIds: string[],
  ): Promise<void> {
    if (albumIds.length === 0) {
      return;
    }
    await db
      .insertInto('album_space_asset_audit')
      .columns(['albumId', 'assetId'])
      .expression(
        db
          .selectFrom('album_space_asset')
          .select(['album_space_asset.albumId', 'album_space_asset.assetId'])
          .where('album_space_asset.spaceId', '=', spaceId)
          .where('album_space_asset.albumId', 'in', albumIds),
      )
      .execute();
  }

  /**
  Slice 1 ALBUM-path purge: when the owner flips an album-linked asset to
  Hidden, the album_asset join row is retained (unlike Locked), so no
  album_asset_audit trigger fires. Emit one shared_space_album_asset_audit
  tombstone per (albumId, assetId) where the album is space-linked, so
  SharedSpaceAlbumToAssetSync.getDeletes delivers the delete to members.
  Only space-linked albums are targeted — normal album members are unaffected.
  */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async emitAlbumAssetVisibilityPurge(assetIds: string[]) {
    if (assetIds.length === 0) {
      return;
    }

    await purgeSpaceAlbumAssetEdges(this.db, assetIds);
  }

  /**
  Slice 1 ALBUM-path restore: when the owner flips a Hidden album-linked
  asset back to Timeline/Archive, the album_asset row was retained. Touch
  the rows so the updated_at BEFORE-UPDATE trigger bumps album_asset.updateId
  and SharedSpaceAlbumToAssetSync.getUpserts re-emits the membership to devices
  that purged it. Only space-linked albums are targeted. Re-emitting to normal
  album members is idempotent.
  
  Note: after Locked, album_asset rows were deleted by removeAssetsFromAll, so
  this method finds nothing to bump and the asset does not return to the album —
  matching Immich Locked semantics (see A8).
  */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async emitAlbumAssetVisibilityRestore(assetIds: string[]) {
    if (assetIds.length === 0) {
      return;
    }

    await this.db
      .updateTable('album_asset')
      .set({ updatedAt: sql`clock_timestamp()` })
      .where('assetId', 'in', assetIds)
      .where('albumId', 'in', (eb) => eb.selectFrom('shared_space_album').select('shared_space_album.albumId'))
      .execute();

    // #764: bump contributed rows too so getUpserts re-emits an un-hidden contribution to devices
    // that purged it. The album_space_asset_updatedAt BEFORE-UPDATE trigger regenerates updateId.
    // Unlike the album_asset arm above this has no space-link filter (a harmless over-bump — getUpserts
    // re-gates by grant + visibility, and now also per-space via contributionVisibleToMember).
    await this.db
      .updateTable('album_space_asset')
      .set({ updatedAt: sql`clock_timestamp()` })
      .where('assetId', 'in', assetIds)
      .execute();
  }

  /**
  Slice 2 LIBRARY-path purge: when the owner flips a library-linked space asset
  to Hidden or Locked, write a tombstone per (libraryId, assetId) in
  shared_space_library_asset_audit for each asset that belongs to a space-linked
  library. LibraryAssetSync.getDeletes unions this table (owner-gated) so member
  devices drop the asset. The owner is never purged — the union arm filters
  asset.ownerId != userId. The ASSET ROW's restore is automatic (the visibility
  UPDATE bumps asset.updateId; LibraryAssetSync.getUpserts re-emits the
  now-visible asset) — but its EXIF is NOT (see emitLibraryAssetVisibilityRestore
  below). Only space-linked libraries are targeted — the library owner's own
  sync stream and any non-space library member are unaffected.
  */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async emitLibraryAssetVisibilityPurge(assetIds: string[]) {
    if (assetIds.length === 0) {
      return;
    }

    await purgeSpaceLibraryAssetEdges(this.db, assetIds);
  }

  /**
  L4 LIBRARY-path EXIF restore: when the owner flips a library-linked space
  asset back to Timeline/Archive, the asset ROW re-upserts automatically (its
  own updateId is bumped by the visibility UPDATE), but asset_exif.updateId is
  untouched by a visibility flip. LibraryAssetExifSync.getUpserts is gated on
  `asset_exif.updateId > ack`, so without this, a member who already
  synced-then-purged the asset would see the asset row reappear with EXIF
  missing forever. Touch asset_exif.updatedAt (mirrors
  emitDirectAssetVisibilityRestore / emitAlbumAssetVisibilityRestore) for every
  restored asset that belongs to a space-linked library so the updated_at
  BEFORE-UPDATE trigger bumps updateId and getUpserts re-emits.
  
  Over-emitting for an already-visible asset is harmless (the device simply
  re-upserts an exif row it already has).
  */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async emitLibraryAssetVisibilityRestore(assetIds: string[]) {
    if (assetIds.length === 0) {
      return;
    }

    await this.db
      .updateTable('asset_exif')
      .set({ updatedAt: sql`clock_timestamp()` })
      .where('assetId', 'in', assetIds)
      .where('assetId', 'in', (eb) =>
        eb
          .selectFrom('asset')
          .select('asset.id')
          .where('asset.libraryId', 'is not', null)
          .where('asset.libraryId', 'in', (eb2) =>
            eb2.selectFrom('shared_space_library').select('shared_space_library.libraryId'),
          ),
      )
      .execute();
  }

  // ==========================================
  // Shared Space Library Link CRUD
  // ==========================================

  addLibrary(values: Insertable<SharedSpaceLibraryTable>) {
    return this.db
      .insertInto('shared_space_library')
      .values(values)
      .onConflict((oc) => oc.doNothing())
      .returningAll()
      .executeTakeFirst();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  removeLibrary(spaceId: string, libraryId: string) {
    return this.db
      .deleteFrom('shared_space_library')
      .where('spaceId', '=', spaceId)
      .where('libraryId', '=', libraryId)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getLinkedLibraries(spaceId: string) {
    return this.db.selectFrom('shared_space_library').selectAll().where('spaceId', '=', spaceId).execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getSpacesLinkedToLibrary(libraryId: string) {
    return this.db
      .selectFrom('shared_space_library')
      .innerJoin('shared_space', 'shared_space.id', 'shared_space_library.spaceId')
      .selectAll('shared_space_library')
      .select('shared_space.faceRecognitionEnabled')
      .where('shared_space_library.libraryId', '=', libraryId)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  hasLibraryLink(spaceId: string, libraryId: string) {
    return this.db
      .selectFrom('shared_space_library')
      .where('spaceId', '=', spaceId)
      .where('libraryId', '=', libraryId)
      .select('spaceId')
      .executeTakeFirst()
      .then((row) => !!row);
  }

  // ==========================================
  // Shared Space Album Link CRUD
  // ==========================================

  addAlbum(values: Insertable<SharedSpaceAlbumTable>) {
    return this.db.transaction().execute(async (trx) => {
      const inserted = await trx
        .insertInto('shared_space_album')
        .values(values)
        .onConflict((oc) => oc.doNothing())
        .returningAll()
        .executeTakeFirst();
      if (inserted) {
        // D1 (#752 P0-1): re-link re-delivery — touch retained contributions so the
        // album_space_asset_updatedAt trigger bumps updateId and getUpserts re-emits them to
        // devices that purged on the unlink tombstone. No-op on a first-time link.
        await trx
          .updateTable('album_space_asset')
          .set({ updatedAt: sql`clock_timestamp()` })
          .where('spaceId', '=', values.spaceId)
          .where('albumId', '=', values.albumId)
          .execute();
      }
      return inserted;
    });
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async removeAlbum(spaceId: string, albumId: string): Promise<void> {
    await this.db.transaction().execute(async (trx) => {
      await this.tombstoneContributionsForUnlink(trx, spaceId, [albumId]);
      await trx
        .deleteFrom('shared_space_album')
        .where('spaceId', '=', spaceId)
        .where('albumId', '=', albumId)
        .execute();
    });
  }

  // albums-6: on member removal/leave, unlink the shared_space_album rows the
  // departing user ADDED and OWNS (album_user role='owner'). Remaining members lose
  // access to the ex-member's album (its future assets too). Rows the member added
  // for albums they do NOT own are left untouched. Deleting the rows fires
  // shared_space_album_delete_audit (link tombstone + gated grant revocation for
  // remaining members). Returns the album ids actually unlinked.
  // M9: deliberately does NOT filter `album.deletedAt IS NULL` — a link to the
  // departing member's own TRASHED album must also be removed on departure. The
  // soft-delete trigger already tombstoned that album's grants but leaves the
  // shared_space_album link row in place; without this, a later restore re-creates
  // grants for S's current members, re-sharing an album the owner had already left
  // the space with. Deleting a trashed album's link is safe either way — grants are
  // already revoked and the delete-audit tombstone is idempotent.
  // L7: accepts an optional trx so removeMember (service) can thread it through one
  // transaction shared with the membership-row delete — atomic member removal.
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async removeOwnedAlbumLinksAddedBy(
    spaceId: string,
    userId: string,
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<string[]> {
    const deleted = await db
      .deleteFrom('shared_space_album')
      .where('shared_space_album.spaceId', '=', spaceId)
      .where('shared_space_album.addedById', '=', userId)
      .where('shared_space_album.albumId', 'in', (eb) =>
        eb
          .selectFrom('album_user')
          .select('album_user.albumId')
          .where('album_user.userId', '=', userId)
          .where('album_user.role', '=', AlbumUserRole.Owner),
      )
      .returning('shared_space_album.albumId')
      .execute();

    // D1 (#752 P0-1): member-departure link removal has the identical revocation gap as unlinkAlbum.
    await this.tombstoneContributionsForUnlink(
      db,
      spaceId,
      deleted.map((row) => row.albumId),
    );

    return deleted.map((row) => row.albumId);
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async getLinkedAlbumCount(spaceId: string): Promise<number> {
    const result = await this.db
      .selectFrom('shared_space_album')
      .innerJoin('album', 'album.id', 'shared_space_album.albumId')
      .where('shared_space_album.spaceId', '=', spaceId)
      .where('album.deletedAt', 'is', null)
      .select((eb) => eb.fn.countAll().$castTo<number>().as('count'))
      .executeTakeFirst();
    return result?.count ?? 0;
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getLinkedAlbums(spaceId: string, privateViewer?: PrivateViewer) {
    return (
      this.db
        .selectFrom('shared_space_album')
        .innerJoin('album', 'album.id', 'shared_space_album.albumId')
        .selectAll('album')
        .select([
          'shared_space_album.addedById',
          'shared_space_album.showInTimeline',
          'shared_space_album.folderId',
          'shared_space_album.createdAt as linkedAt',
        ])
        .select((eb) =>
          eb
            .selectFrom('album_user')
            .whereRef('album_user.albumId', '=', 'album.id')
            .where('album_user.role', '=', AlbumUserRole.Owner)
            .select('album_user.userId')
            .limit(1)
            .as('ownerId'),
        )
        // L17: the raw `album.albumThumbnailAssetId` (already selected via `selectAll('album')`
        // above) can point at an asset that isn't space-visible (Hidden/Locked, or since
        // soft-deleted) — a member's gated thumbnail request for it 403s and the web renders a
        // broken cover tile. This later `albumThumbnailAssetId` alias appears after `album.*` in
        // the column list, so it wins on the duplicate name: COALESCE (1) the current thumbnail
        // only if it's still a live, space-visible asset, else (2) the newest space-visible asset
        // still in the album, else (3) null (web renders NoCover). Private mode: for the viewer, so the unlocked owner
        // sees a private cover they chose, and anyone else the newest photo they can see.
        .select((eb) =>
          eb.fn
            .coalesce(
              eb
                .selectFrom('asset')
                .select('asset.id')
                .whereRef('asset.id', '=', 'album.albumThumbnailAssetId')
                .where('asset.deletedAt', 'is', null)
                .where((eb2) => spaceVisibilityGate(eb2))
                .where(notPrivateWhere(privateViewer)),
              eb
                .selectFrom('album_asset')
                .innerJoin('asset', 'asset.id', 'album_asset.assetId')
                .select('asset.id')
                .whereRef('album_asset.albumId', '=', 'album.id')
                .where('asset.deletedAt', 'is', null)
                .where((eb2) => spaceVisibilityGate(eb2))
                .where(notPrivateWhere(privateViewer))
                .orderBy('asset.fileCreatedAt', 'desc')
                .orderBy('asset.id', 'asc')
                .limit(1),
            )
            .as('albumThumbnailAssetId'),
        )
        .where('shared_space_album.spaceId', '=', spaceId)
        .where('album.deletedAt', 'is', null)
        .orderBy('album.createdAt', 'desc')
        .orderBy('album.id', 'asc')
        .execute()
    );
  }

  // correctness-4 support: album ids currently linked to a space (captured before a
  // member removal / space deletion so the reconcile job can target them post-commit).
  @GenerateSql({ params: [DummyValue.UUID] })
  async getLinkedAlbumIds(spaceId: string): Promise<string[]> {
    const rows = await this.db
      .selectFrom('shared_space_album')
      .select('albumId')
      .where('spaceId', '=', spaceId)
      .execute();
    return rows.map((row) => row.albumId);
  }

  // correctness-4 / M7: bidirectional sweep of the grants of the given albums — self-heals
  // missing grants AND tombstones stranded ones. Runs POST-COMMIT (its own statement/txn), so
  // the READ COMMITTED snapshot race in both the create-side and delete-side triggers is
  // resolved — it sees fully committed state.
  //
  // Step 1 (M7 — grant-side self-heal): the create-side triggers (shared_space_album_after_insert_user
  // / shared_space_member_after_insert_album) each fan out from ONE just-inserted row using a
  // statement-time snapshot, so a member-join and an album-link landing in two overlapping
  // transactions can each miss the other's row and neither ever grants the (member, album) pair
  // (see the (doc) test in shared-space-album-create-triggers.spec.ts). This INSERT re-derives
  // every (userId, albumId) pair that currently has a live path (member of the album's space,
  // album not soft-deleted) and is missing its grant row. ON CONFLICT DO NOTHING makes it a
  // no-op for pairs that already have a grant.
  //
  // Step 2 (tombstone sweep, pre-existing): inserting into shared_space_album_user_audit fires
  // shared_space_album_user_delete_after_audit (deletes the grant) + SharedSpaceAlbumSync.getDeletes
  // (device tombstone). The nil sentinel excludes no real space → "does the user have ANY live
  // path?"; a grant with a live path is skipped (no over-revocation), an already-revoked grant
  // has no row to sweep. Returns the number of grants tombstoned (Step 1 never over-counts here:
  // a pair Step 1 just inserted, by construction, HAS a live path, so Step 2 always skips it).
  @GenerateSql({ params: [[DummyValue.UUID]] })
  async reconcileAlbumGrants(albumIds: string[]): Promise<number> {
    if (albumIds.length === 0) {
      return 0;
    }

    await this.db
      .insertInto('shared_space_album_user')
      .columns(['userId', 'albumId'])
      .expression((eb) =>
        eb
          .selectFrom('shared_space_album')
          .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_album.spaceId')
          .innerJoin('album', 'album.id', 'shared_space_album.albumId')
          .select(['shared_space_member.userId', 'shared_space_album.albumId'])
          .where('shared_space_album.albumId', 'in', albumIds)
          .where('album.deletedAt', 'is', null),
      )
      .onConflict((oc) => oc.doNothing())
      .execute();

    const inserted = await this.db
      .insertInto('shared_space_album_user_audit')
      .columns(['albumId', 'userId'])
      .expression((eb) =>
        eb
          .selectFrom('shared_space_album_user')
          .select(['shared_space_album_user.albumId', 'shared_space_album_user.userId'])
          .where('shared_space_album_user.albumId', 'in', albumIds)
          .where(
            sql<boolean>`NOT user_has_album_path("shared_space_album_user"."albumId", "shared_space_album_user"."userId", '00000000-0000-0000-0000-000000000000'::uuid)`,
          ),
      )
      .returning('albumId')
      .execute();
    return inserted.length;
  }

  // L8: every album id with at least one live grant row — the nightly sweep's target set for
  // reconcileAlbumGrants, making the self-heal/tombstone mechanism path-independent (a backstop
  // for M6 durability, L7 residue, and cascade-deletion strands that never enqueued a reconcile).
  @GenerateSql({ params: [] })
  async getAllGrantedAlbumIds(): Promise<string[]> {
    const rows = await this.db.selectFrom('shared_space_album_user').select('albumId').distinct().execute();
    return rows.map((row) => row.albumId);
  }

  async getFaceRecognitionEnabledSpaceIds(): Promise<string[]> {
    const rows = await this.db
      .selectFrom('shared_space')
      .select('id')
      .where('faceRecognitionEnabled', '=', true)
      .execute();
    return rows.map((row) => row.id);
  }

  // Album sync fan-out: used by the AlbumAssetsAdd/Remove handlers to find every space
  // a linked album feeds, with its face-recognition flag. Mirrors getSpacesLinkedToLibrary.
  @GenerateSql({ params: [DummyValue.UUID] })
  getSpacesLinkedToAlbum(albumId: string) {
    return this.db
      .selectFrom('shared_space_album')
      .innerJoin('shared_space', 'shared_space.id', 'shared_space_album.spaceId')
      .selectAll('shared_space_album')
      .select('shared_space.faceRecognitionEnabled')
      .where('shared_space_album.albumId', '=', albumId)
      .execute();
  }

  // rbac-6: the album owner's view of every space this album is linked into, so they can
  // review + revoke links. Intentionally NOT decorated with @GenerateSql — decorating it would
  // require a `make sql` regen against a scratch migrated DB, which is out of scope for this slice.
  getAlbumSpaceLinks(albumId: string) {
    return this.db
      .selectFrom('shared_space_album')
      .innerJoin('shared_space', 'shared_space.id', 'shared_space_album.spaceId')
      .select([
        'shared_space_album.spaceId as spaceId',
        'shared_space.name as spaceName',
        'shared_space_album.addedById as linkedById',
        'shared_space_album.showInTimeline as showInTimeline',
      ])
      .where('shared_space_album.albumId', '=', albumId)
      .orderBy('shared_space.name', 'asc')
      .orderBy('shared_space_album.spaceId', 'asc')
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  hasAlbumLink(spaceId: string, albumId: string) {
    return this.db
      .selectFrom('shared_space_album')
      .where('spaceId', '=', spaceId)
      .where('albumId', '=', albumId)
      .select('spaceId')
      .executeTakeFirst()
      .then((row) => !!row);
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, true] })
  setAlbumShowInTimeline(spaceId: string, albumId: string, showInTimeline: boolean) {
    return this.db
      .updateTable('shared_space_album')
      .set({ showInTimeline })
      .where('spaceId', '=', spaceId)
      .where('albumId', '=', albumId)
      .execute();
  }

  // ==========================================
  // Shared Space Album Folder CRUD
  // ==========================================

  // Counts and inserts under the SAME per-space advisory lock the move and delete paths take, so
  // the per-space folder cap is actually a cap. Checking the count in the service and inserting
  // afterwards was a TOCTOU: under READ COMMITTED, N concurrent creates at 499 all read 499 and
  // all insert. Folding the count into an `INSERT ... SELECT ... WHERE (SELECT count(*)) < cap`
  // would NOT have fixed it either — each statement still evaluates that subquery against its own
  // snapshot. Only serialising the read-then-write closes it.
  //
  // The cap is what makes the whole-space folder fetch the web client does on page load safe
  // rather than merely likely, so it is worth holding to. Creates are rare and bounded (500 per
  // space, ever), so the lock costs nothing.
  //
  // Everything below uses `trx` — a `this.db` query inside a transaction callback deadlocks.
  @GenerateSql({
    params: [{ spaceId: DummyValue.UUID, parentId: null, name: 'Trips', createdById: DummyValue.UUID }, 500],
  })
  createAlbumFolder(
    dto: { spaceId: string; parentId: string | null; name: string; createdById: string | null },
    maxPerSpace: number,
  ) {
    return this.db.transaction().execute(async (trx) => {
      await sql`SELECT pg_advisory_xact_lock(hashtext('shared-space-album-folder-move'), hashtext(${dto.spaceId}))`.execute(
        trx,
      );

      const { count } = await trx
        .selectFrom('shared_space_album_folder')
        .select((eb) => eb.fn.countAll<string>().as('count'))
        .where('spaceId', '=', dto.spaceId)
        .executeTakeFirstOrThrow();

      if (Number(count) >= maxPerSpace) {
        return { outcome: 'cap' as const };
      }

      const folder = await trx
        .insertInto('shared_space_album_folder')
        .values(dto)
        .returningAll()
        .executeTakeFirstOrThrow();

      return { outcome: 'ok' as const, folder };
    });
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  getAlbumFolderById(spaceId: string, folderId: string) {
    return this.db
      .selectFrom('shared_space_album_folder')
      .selectAll()
      .where('spaceId', '=', spaceId)
      .where('id', '=', folderId)
      .executeTakeFirst();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getAlbumFoldersBySpace(spaceId: string) {
    return this.db
      .selectFrom('shared_space_album_folder')
      .selectAll()
      .where('spaceId', '=', spaceId)
      .orderBy('name', 'asc')
      .execute();
  }

  // Self first, then each parent up to the root. The service uses `.length` as the folder's
  // depth (root = 1) and reverses the array for the breadcrumb.
  @GenerateSql({ params: [DummyValue.UUID] })
  getAlbumFolderAncestors(folderId: string) {
    return (
      this.db
        .withRecursive('ancestors', (qb) =>
          qb
            .selectFrom('shared_space_album_folder')
            .select(['id', 'parentId', 'name', sql<number>`0`.as('hops')])
            .where('id', '=', folderId)
            .unionAll(
              qb
                .selectFrom('shared_space_album_folder as f')
                .innerJoin('ancestors as a', 'a.parentId', 'f.id')
                .select(['f.id', 'f.parentId', 'f.name', sql<number>`a.hops + 1`.as('hops')])
                // Cycle stop — see ALBUM_FOLDER_TRAVERSAL_LIMIT. Without it a cyclic parent chain
                // spins this CTE forever instead of returning.
                .where(sql<boolean>`a.hops < ${ALBUM_FOLDER_TRAVERSAL_LIMIT}`),
            ),
        )
        .selectFrom('ancestors')
        // `hops` is internal bookkeeping; the caller's shape is unchanged.
        .select(['id', 'parentId', 'name'])
        .execute()
    );
  }

  // Self at depth 0, descendants at increasing depth. max(depth) is the subtree's height,
  // which the move guard adds to the target's depth.
  @GenerateSql({ params: [DummyValue.UUID] })
  getAlbumFolderSubtree(folderId: string) {
    return this.db
      .withRecursive('subtree', (qb) =>
        qb
          .selectFrom('shared_space_album_folder')
          .select(['id', sql<number>`0`.as('depth')])
          .where('id', '=', folderId)
          .unionAll(
            qb
              .selectFrom('shared_space_album_folder as f')
              .innerJoin('subtree as s', 's.id', 'f.parentId')
              .select(['f.id', sql<number>`s.depth + 1`.as('depth')])
              // Cycle stop — see ALBUM_FOLDER_TRAVERSAL_LIMIT. `depth` doubles as the hop
              // counter here, so a cyclic subtree reports an over-cap height and the move is
              // refused rather than the query spinning.
              .where(sql<boolean>`s.depth < ${ALBUM_FOLDER_TRAVERSAL_LIMIT}`),
          ),
      )
      .selectFrom('subtree')
      .selectAll()
      .execute();
  }

  // excludeId keeps a rename-to-itself (N-03) and a move-to-current-parent (M-09) from
  // colliding with the row being modified.
  @GenerateSql({ params: [DummyValue.UUID, null, 'Trips', null] })
  async hasSiblingAlbumFolderName(
    spaceId: string,
    parentId: string | null,
    name: string,
    excludeId: string | null,
  ): Promise<boolean> {
    let query = this.db
      .selectFrom('shared_space_album_folder')
      .select('id')
      .where('spaceId', '=', spaceId)
      .where(sql<boolean>`LOWER(BTRIM("name")) = LOWER(BTRIM(${name}))`);

    query = parentId === null ? query.where('parentId', 'is', null) : query.where('parentId', '=', parentId);

    if (excludeId) {
      query = query.where('id', '!=', excludeId);
    }

    const row = await query.executeTakeFirst();
    return !!row;
  }

  // dto is deliberately `{ name: string }` only — NOT `parentId` too. A parentId write through
  // this method would bypass the advisory-lock + cycle machinery in moveAlbumFolderChecked, which
  // is the only path allowed to reparent a folder. The service only ever calls this for a
  // rename-only update; moves always go through moveAlbumFolderChecked.
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, { name: 'Travel' }] })
  async updateAlbumFolder(spaceId: string, folderId: string, dto: { name: string }): Promise<boolean> {
    const result = await this.db
      .updateTable('shared_space_album_folder')
      .set(dto)
      .where('spaceId', '=', spaceId)
      .where('id', '=', folderId)
      .executeTakeFirst();
    return Number(result.numUpdatedRows) > 0;
  }

  // Promote-then-delete, in ONE transaction. Direct child folders and direct album links move
  // to the deleted folder's parent; grandchildren keep their parents. Because children are
  // cleared first, the CASCADE self-FK never fires here — it only ever runs on space deletion.
  //
  // Both partial unique indexes (§3.3 of the design) are non-deferrable, so promoting a child
  // straight into a destination that already has a same-named folder raises 23505 immediately —
  // spec F-04 explicitly allows the same name under different parents, so this is a reachable,
  // documented collision, not an edge case. Two guards catch it:
  //   1. A pre-check, run after taking the row and before the promote UPDATE, comparing each
  //      direct child's trimmed/lower-cased name against the DESTINATION parent's other existing
  //      children (excluding the folder being deleted itself, which is about to disappear and so
  //      cannot collide with anything). This is the primary path, and the only one that can name
  //      the colliding folder for the caller.
  //   2. A narrow catch on the promote UPDATE's own 23505, as a backstop for the race where a
  //      second editor creates the colliding name between the pre-check and the write. Only this
  //      one statement's unique-violation is caught here — nothing else in the transaction is
  //      blanket-caught, and the caught error is rethrown as a typed marker so Kysely still sees
  //      the callback reject and rolls the transaction back the normal way, rather than us trying
  //      to return a value from inside an already-aborted Postgres transaction.
  //
  // Everything inside the callback uses `trx`. Running a `this.db` query inside a Kysely
  // transaction callback deadlocks (issue #595).
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  deleteAlbumFolderPromotingChildren(
    spaceId: string,
    folderId: string,
  ): Promise<
    | { outcome: 'ok' }
    | { outcome: 'notfound' }
    | { outcome: 'conflict'; name: string; reason: 'sibling' | 'parent' | 'unknown' }
  > {
    return this.db
      .transaction()
      .execute(async (trx) => {
        // The SAME per-space advisory lock moveAlbumFolderChecked takes, for the same reason
        // and in the same namespace: a delete and a move are both structural rewrites of the
        // tree, and interleaving them corrupts it. Without this, moving X into F while F is
        // being deleted races the promote — the move's foreign-key check blocks on the row lock
        // below, then fails with 23503 once the delete commits (a 500 before the service learned
        // to map it), and in the window where it does NOT block, F's self-referencing CASCADE
        // would delete X and its whole subtree instead of promoting it. Taking the lock first
        // makes delete and move mutually exclusive per space, so neither can observe the other
        // mid-flight. Folder writes are rare; serialising them per space costs nothing.
        await sql`SELECT pg_advisory_xact_lock(hashtext('shared-space-album-folder-move'), hashtext(${spaceId}))`.execute(
          trx,
        );

        const folder = await trx
          .selectFrom('shared_space_album_folder')
          .select(['id', 'parentId', 'name'])
          .where('spaceId', '=', spaceId)
          .where('id', '=', folderId)
          .forUpdate()
          .executeTakeFirst();

        if (!folder) {
          return { outcome: 'notfound' as const };
        }

        const children = await trx
          .selectFrom('shared_space_album_folder')
          .select(['name'])
          .where('parentId', '=', folderId)
          .execute();

        if (children.length > 0) {
          let destinationSiblings = trx
            .selectFrom('shared_space_album_folder')
            .select(['name'])
            .where('spaceId', '=', spaceId)
            .where('id', '!=', folderId);
          destinationSiblings =
            folder.parentId === null
              ? destinationSiblings.where('parentId', 'is', null)
              : destinationSiblings.where('parentId', '=', folder.parentId);
          const siblings = await destinationSiblings.execute();

          const siblingNames = new Set(siblings.map((sibling) => sibling.name.trim().toLowerCase()));
          const colliding = children.find((child) => siblingNames.has(child.name.trim().toLowerCase()));
          if (colliding) {
            throw new AlbumFolderPromotionConflictError(colliding.name, 'sibling');
          }

          // The destination-sibling query above excludes this folder (`id != folderId`), because it
          // is about to disappear. But it does not disappear until the DELETE several statements
          // below — it is still present, and still holding its index entry, when the promote UPDATE
          // runs. So a child named like its own parent violates the unique index even though no
          // destination sibling collides. Catching it here is what lets the error say which folder
          // to rename; left to the 23505 backstop it arrives nameless.
          const parentName = folder.name.trim().toLowerCase();
          const collidingWithParent = children.find((child) => child.name.trim().toLowerCase() === parentName);
          if (collidingWithParent) {
            throw new AlbumFolderPromotionConflictError(collidingWithParent.name, 'parent');
          }
        }

        try {
          await trx
            .updateTable('shared_space_album_folder')
            .set({ parentId: folder.parentId })
            .where('parentId', '=', folderId)
            .execute();
        } catch (error: unknown) {
          if ((error as { code?: string })?.code === '23505') {
            throw new AlbumFolderPromotionConflictError(null, 'unknown');
          }
          throw error;
        }

        await trx
          .updateTable('shared_space_album')
          .set({ folderId: folder.parentId })
          .where('folderId', '=', folderId)
          .execute();

        await trx.deleteFrom('shared_space_album_folder').where('id', '=', folderId).execute();

        return { outcome: 'ok' as const };
      })
      .catch((error: unknown) => {
        if (error instanceof AlbumFolderPromotionConflictError) {
          // A raced backstop hit (guard 2) has no name to report — the pre-check (guard 1) is the
          // only path that knows which child collided, and which of the two collisions it was.
          return { outcome: 'conflict' as const, name: error.folderName ?? '', reason: error.reason };
        }
        throw error;
      });
  }

  // Serialised per space by a transaction-scoped advisory lock, shared with
  // deleteAlbumFolderPromotingChildren so no move can interleave with a promote. A row lock on
  // the moved folder alone is NOT enough: in the mutual race (move X into Y while moving Y into
  // X) the two transactions touch disjoint rows, both ancestor checks pass, and the result is a
  // detached cycle. Folder moves are rare, so serialising them per space costs nothing.
  //
  // Two-argument hashtext form: the single-arg pg_advisory_xact_lock(hashtext(id)) shares one
  // cluster-wide keyspace with DatabaseRepository.withLock's pg_advisory_lock(DatabaseLock.X) and
  // with identity-merge-propagation.service.ts's own lock. Namespacing with a constant first key
  // keeps this lock's ids out of collision range with either of those.
  //
  // This depends on READ COMMITTED (Postgres's default, unchanged here): under REPEATABLE READ
  // the transaction's snapshot is taken before the lock blocks, so the ancestor re-read below
  // would still see pre-lock data and both concurrent moves could pass the cycle check.
  //
  // Everything below uses `trx` — a `this.db` query inside a transaction callback deadlocks (#595).
  //
  // The verdict is authoritative for CYCLES and for the DEPTH CAP. Both are re-checked here,
  // under the lock, because both are check-then-write races the service's optimistic pre-check
  // cannot close: two moves that each pass their own pre-check against a still-shallow tree
  // serialise on this lock and compose past the cap (destination depth 2 + a subtree whose height
  // grew because the other move landed first). Returning `{ depth }` rather than a bare string
  // lets the service report the depth it actually would have been, not the one it guessed.
  //
  // Destination name-uniqueness is still optimistic: a raced collision raises 23505 and the
  // service maps it to the same 400 the pre-check produces, so the invariant holds via the index
  // itself. Depth has no index to fall back on, which is why it needs the explicit re-check.
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, DummyValue.UUID, 'Trips'] })
  moveAlbumFolderChecked(
    spaceId: string,
    folderId: string,
    newParentId: string | null,
    name?: string,
  ): Promise<'ok' | 'cycle' | 'notfound' | { depth: number }> {
    return this.db.transaction().execute(async (trx) => {
      await sql`SELECT pg_advisory_xact_lock(hashtext('shared-space-album-folder-move'), hashtext(${spaceId}))`.execute(
        trx,
      );

      const folder = await trx
        .selectFrom('shared_space_album_folder')
        .select(['id'])
        .where('spaceId', '=', spaceId)
        .where('id', '=', folderId)
        .executeTakeFirst();

      if (!folder) {
        return 'notfound' as const;
      }

      if (newParentId !== null) {
        const target = await trx
          .selectFrom('shared_space_album_folder')
          .select(['id'])
          .where('spaceId', '=', spaceId)
          .where('id', '=', newParentId)
          .executeTakeFirst();

        if (!target) {
          return 'notfound' as const;
        }

        // Re-read the target's ancestor chain under the lock, so a concurrently-committed move
        // is visible here even though it was not when the service ran its optimistic check.
        const ancestors = await trx
          .withRecursive('ancestors', (qb) =>
            qb
              .selectFrom('shared_space_album_folder')
              .select(['id', 'parentId', sql<number>`0`.as('hops')])
              .where('id', '=', newParentId)
              .unionAll(
                qb
                  .selectFrom('shared_space_album_folder as f')
                  .innerJoin('ancestors as a', 'a.parentId', 'f.id')
                  .select(['f.id', 'f.parentId', sql<number>`a.hops + 1`.as('hops')])
                  // Cycle stop — see ALBUM_FOLDER_TRAVERSAL_LIMIT. This walk is the cycle CHECK
                  // itself, so it is the one that must never be the thing that hangs: a cycle
                  // that predates this transaction would otherwise spin here, holding the
                  // per-space lock the whole time and blocking every other move in the space.
                  .where(sql<boolean>`a.hops < ${ALBUM_FOLDER_TRAVERSAL_LIMIT}`),
              ),
          )
          .selectFrom('ancestors')
          .select('id')
          .execute();

        if (ancestors.some((a) => a.id === folderId)) {
          return 'cycle' as const;
        }

        // Same formula the service pre-checks with (destination depth + 1 + moved subtree height),
        // but computed from rows read under the lock, so a concurrently-committed move is included.
        // `ancestors` is self-first-then-parents, so its length IS the destination's depth with
        // root = 1.
        const subtree = await trx
          .withRecursive('subtree', (qb) =>
            qb
              .selectFrom('shared_space_album_folder')
              .select(['id', sql<number>`0`.as('depth')])
              .where('id', '=', folderId)
              .unionAll(
                qb
                  .selectFrom('shared_space_album_folder as f')
                  .innerJoin('subtree as s', 's.id', 'f.parentId')
                  .select(['f.id', sql<number>`s.depth + 1`.as('depth')])
                  // Cycle stop — see ALBUM_FOLDER_TRAVERSAL_LIMIT. A cyclic subtree reports an
                  // over-cap height and the move is refused, rather than spinning while holding
                  // the per-space lock.
                  .where(sql<boolean>`s.depth < ${ALBUM_FOLDER_TRAVERSAL_LIMIT}`),
              ),
          )
          .selectFrom('subtree')
          .select('depth')
          .execute();

        const height = Math.max(0, ...subtree.map((node) => node.depth));
        const resultingDepth = ancestors.length + 1 + height;
        if (resultingDepth > SHARED_SPACE_ALBUM_FOLDER_MAX_DEPTH) {
          return { depth: resultingDepth };
        }
      }

      // The rename (when given) lands in the SAME statement as the reparent, so the row is never
      // briefly visible under its old name at the new parent — the transient state that would
      // trip the destination's uniqueness index even though the caller's pre-check, run against
      // the intended END state, passed.
      await trx
        .updateTable('shared_space_album_folder')
        .set({ parentId: newParentId, ...(name !== undefined && { name }) })
        .where('id', '=', folderId)
        .execute();

      return 'ok' as const;
    });
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, DummyValue.UUID] })
  async setAlbumLinkFolder(spaceId: string, albumId: string, folderId: string | null): Promise<boolean> {
    const result = await this.db
      .updateTable('shared_space_album')
      .set({ folderId })
      .where('spaceId', '=', spaceId)
      .where('albumId', '=', albumId)
      .executeTakeFirst();
    return Number(result.numUpdatedRows) > 0;
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async getAlbumAssetCount(albumId: string): Promise<number> {
    const row = await this.db
      .selectFrom('album_asset')
      .innerJoin('asset', 'asset.id', 'album_asset.assetId')
      .select((eb) => eb.fn.countAll<number>().as('count'))
      .where('album_asset.albumId', '=', albumId)
      .where('asset.deletedAt', 'is', null)
      .executeTakeFirst();
    return row?.count ?? 0;
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async getLastAssetAddedAt(spaceId: string): Promise<Date | undefined> {
    const result = await this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
          .select('shared_space_asset.addedAt as ts')
          .where('shared_space_asset.spaceId', '=', spaceId)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
          .where(notPrivateWhere(undefined))
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
              .select('asset.createdAt as ts')
              .where('shared_space_library.spaceId', '=', spaceId)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
              .where(notPrivateWhere(undefined)),
          )
          .union(
            this.db
              .selectFrom('shared_space_album')
              .innerJoin('album', (j) =>
                j.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
              )
              .innerJoin('album_asset', 'album_asset.albumId', 'shared_space_album.albumId')
              .innerJoin('asset', 'asset.id', 'album_asset.assetId')
              .select('asset.createdAt as ts')
              .where('shared_space_album.spaceId', '=', spaceId)
              .where('shared_space_album.showInTimeline', '=', true)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
              .where(notPrivateWhere(undefined)),
          )
          .union(
            this.db
              .selectFrom('asset')
              .select('asset.createdAt as ts')
              // Cross-owner contributions (#764) live in album_space_asset, not album_asset. Every
              // read/timeline surface unions them via the scope helper, so this surface must too.
              .where((eb) =>
                spaceContributedAssetExists(eb, {
                  correlateAssetId: 'asset.id',
                  scope: { spaceId },
                  albumTimelineGate: 'space-tab',
                }),
              )
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
              .where(notPrivateWhere(undefined)),
          )
          .as('combined'),
      )
      .select((eb) => eb.fn.max('combined.ts').as('lastAddedAt'))
      .executeTakeFirst();
    return result?.lastAddedAt ?? undefined;
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.DATE] })
  async getNewAssetCount(spaceId: string, since: Date, privateViewer?: PrivateViewer): Promise<number> {
    const result = await this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
          .select('asset.id')
          .where('shared_space_asset.spaceId', '=', spaceId)
          .where('shared_space_asset.addedAt', '>', since)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
          .where(notPrivateWhere(privateViewer))
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
              .select('asset.id')
              .where('shared_space_library.spaceId', '=', spaceId)
              .where('asset.createdAt', '>', since)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
              .where(notPrivateWhere(privateViewer)),
          )
          .union(
            this.db
              .selectFrom('shared_space_album')
              .innerJoin('album', (j) =>
                j.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
              )
              .innerJoin('album_asset', 'album_asset.albumId', 'shared_space_album.albumId')
              .innerJoin('asset', 'asset.id', 'album_asset.assetId')
              .select('asset.id')
              .where('shared_space_album.spaceId', '=', spaceId)
              .where('shared_space_album.showInTimeline', '=', true)
              .where('asset.createdAt', '>', since)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
              .where(notPrivateWhere(privateViewer)),
          )
          .union(
            this.db
              .selectFrom('asset')
              .select('asset.id')
              // Contributions (#764) go by upload time, not album_space_asset.addedAt: only a photo already in the
              // space can be contributed, so contributing one does not make it new.
              .where((eb) =>
                spaceContributedAssetExists(eb, {
                  correlateAssetId: 'asset.id',
                  scope: { spaceId },
                  albumTimelineGate: 'space-tab',
                }),
              )
              .where('asset.createdAt', '>', since)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
              .where(notPrivateWhere(privateViewer)),
          )
          .as('combined'),
      )
      .select((eb) => eb.fn.countAll().as('count'))
      .executeTakeFirstOrThrow();
    return Number(result.count);
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.DATE] })
  async getLastContributor(
    spaceId: string,
    since: Date,
    privateViewer?: PrivateViewer,
  ): Promise<{ id: string; name: string } | undefined> {
    const contributions = this.db
      .selectFrom('shared_space_asset')
      .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
      .select(['shared_space_asset.addedById as userId', 'shared_space_asset.addedAt as ts'])
      .where('shared_space_asset.spaceId', '=', spaceId)
      .where('shared_space_asset.addedAt', '>', since)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
      .where(notPrivateWhere(privateViewer))
      .union(
        this.db
          .selectFrom('shared_space_library')
          .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
          .select(['asset.ownerId as userId', 'asset.createdAt as ts'])
          .where('shared_space_library.spaceId', '=', spaceId)
          .where('asset.createdAt', '>', since)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
          .where(notPrivateWhere(privateViewer)),
      )
      .union(
        this.db
          .selectFrom('shared_space_album')
          .innerJoin('album', (j) =>
            j.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
          )
          .innerJoin('album_asset', 'album_asset.albumId', 'shared_space_album.albumId')
          .innerJoin('asset', 'asset.id', 'album_asset.assetId')
          .select(['asset.ownerId as userId', 'asset.createdAt as ts'])
          .where('shared_space_album.spaceId', '=', spaceId)
          .where('shared_space_album.showInTimeline', '=', true)
          .where('asset.createdAt', '>', since)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
          .where(notPrivateWhere(privateViewer)),
      )
      .union(
        this.db
          .selectFrom('asset')
          .select(['asset.ownerId as userId', 'asset.createdAt as ts'])
          // Contributions (#764) go by upload time, not album_space_asset.addedAt: only a photo already in the
          // space can be contributed, so contributing one does not make it new.
          .where((eb) =>
            spaceContributedAssetExists(eb, {
              correlateAssetId: 'asset.id',
              scope: { spaceId },
              albumTimelineGate: 'space-tab',
            }),
          )
          .where('asset.createdAt', '>', since)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
          .where(notPrivateWhere(privateViewer)),
      );

    return this.db
      .selectFrom(contributions.as('contrib'))
      .innerJoin('user', (join) => join.onRef('user.id', '=', 'contrib.userId').on('user.deletedAt', 'is', null))
      .orderBy('contrib.ts', 'desc')
      .select(['user.id', 'user.name'])
      .limit(1)
      .executeTakeFirst();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async updateMemberLastViewed(spaceId: string, userId: string): Promise<void> {
    await this.db
      .updateTable('shared_space_member')
      .set({ lastViewedAt: new Date() })
      .where('spaceId', '=', spaceId)
      .where('userId', '=', userId)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getContributionCounts(spaceId: string, privateViewer?: PrivateViewer) {
    // A member's contribution = the DISTINCT set of assets they brought into the space, across the
    // same four sources getAssetCount unions (direct pool, linked library, on-timeline linked album,
    // cross-owner contribution), attributed to whoever performed that action (addedById). Each source
    // emits (userId, assetId); UNION dedupes so an asset a member added via several paths counts once.
    return this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
          .select(['shared_space_asset.addedById as userId', 'asset.id as assetId'])
          .where('shared_space_asset.spaceId', '=', spaceId)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
          .where(notPrivateWhere(privateViewer))
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
              .select(['shared_space_library.addedById as userId', 'asset.id as assetId'])
              .where('shared_space_library.spaceId', '=', spaceId)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
              .where(notPrivateWhere(privateViewer)),
          )
          .union(
            this.db
              .selectFrom('shared_space_album')
              .innerJoin('album', (join) =>
                join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
              )
              .innerJoin('album_asset', 'album_asset.albumId', 'shared_space_album.albumId')
              .innerJoin('asset', 'asset.id', 'album_asset.assetId')
              .select(['shared_space_album.addedById as userId', 'asset.id as assetId'])
              .where('shared_space_album.spaceId', '=', spaceId)
              .where('shared_space_album.showInTimeline', '=', true)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
              .where(notPrivateWhere(privateViewer)),
          )
          .union(
            this.db
              .selectFrom('album_space_asset')
              .innerJoin('shared_space_album', (join) =>
                join
                  .onRef('shared_space_album.albumId', '=', 'album_space_asset.albumId')
                  .onRef('shared_space_album.spaceId', '=', 'album_space_asset.spaceId'),
              )
              .innerJoin('album', (join) =>
                join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
              )
              .innerJoin('asset', 'asset.id', 'album_space_asset.assetId')
              .select(['album_space_asset.addedById as userId', 'asset.id as assetId'])
              .where('album_space_asset.spaceId', '=', spaceId)
              .where('shared_space_album.showInTimeline', '=', true)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
              .where(notPrivateWhere(privateViewer)),
          )
          .as('combined'),
      )
      .where('combined.userId', 'is not', null)
      .groupBy('combined.userId')
      .select(['combined.userId as addedById', (eb) => eb.fn.countAll().as('count')])
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getMemberActivity(spaceId: string, privateViewer?: PrivateViewer) {
    // The newest row per member gives both its time and its asset in one pass.
    return this.db
      .selectFrom('shared_space_asset')
      .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
      .where('shared_space_asset.spaceId', '=', spaceId)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
      .where(notPrivateWhere(privateViewer))
      .distinctOn('shared_space_asset.addedById')
      .select([
        'shared_space_asset.addedById',
        'shared_space_asset.addedAt as lastAddedAt',
        'shared_space_asset.assetId as recentAssetId',
      ])
      .orderBy('shared_space_asset.addedById')
      .orderBy('shared_space_asset.addedAt', 'desc')
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getMapMarkers(spaceId: string, privateViewer?: PrivateViewer) {
    return this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
          .select('asset.id')
          .where('shared_space_asset.spaceId', '=', spaceId)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
              .select('asset.id')
              .where('shared_space_library.spaceId', '=', spaceId)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities),
          )
          .as('combined'),
      )
      .innerJoin('asset', 'asset.id', 'combined.id')
      .innerJoin('asset_exif', 'asset.id', 'asset_exif.assetId')
      .where(notPrivateWhere(privateViewer))
      .where('asset_exif.latitude', 'is not', null)
      .where('asset_exif.longitude', 'is not', null)
      .select([
        'asset.id',
        'asset_exif.latitude',
        'asset_exif.longitude',
        'asset_exif.city',
        'asset_exif.state',
        'asset_exif.country',
      ])
      .execute();
  }

  @GenerateSql({
    params: [{ userIds: [DummyValue.UUID], visibility: AssetVisibility.Timeline }],
  })
  getFilteredMapMarkers(
    options: AssetSearchBuilderOptions &
      Pick<AssetFilter, 'aspectClasses' | 'hasUnidentifiedPeople'> & { privateViewer?: PrivateViewer },
  ) {
    // The map answers the filter panel like the timeline does, so the panel's taken, place, camera
    // and rating filters come from the shared asset filter; scope and the remaining filters (text,
    // type, favourites, tags, people, albums) stay with upstream search. The filter's asset_exif
    // EXISTS and the lat/long join below both probe asset_exif by primary key, which is cheap.
    return searchAssetBuilderLegacy(this.db, {
      ...without(options, ...assetFilterKeys),
      wholeScope: readsWholeScope(options) && !isNarrowed(options),
    })
      .$call((qb) => withAssetFilter(qb, options))
      .where(notPrivateWhere(options.privateViewer))
      .innerJoin('asset_exif', 'asset.id', 'asset_exif.assetId')
      .where('asset_exif.latitude', 'is not', null)
      .where('asset_exif.longitude', 'is not', null)
      .select([
        'asset.id',
        'asset_exif.latitude as lat',
        'asset_exif.longitude as lon',
        'asset_exif.city',
        'asset_exif.state',
        'asset_exif.country',
      ])
      .$narrowType<{ lat: NotNull; lon: NotNull }>()
      .execute();
  }

  async logActivity(
    values: { spaceId: string; userId: string; type: string; data?: Record<string, unknown> },
    db: Kysely<DB> | Transaction<DB> = this.db,
  ) {
    await db
      .insertInto('shared_space_activity')
      .values({
        spaceId: values.spaceId,
        userId: values.userId,
        type: values.type,
        data: (values.data ?? {}) as Record<string, unknown>,
      })
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, 50, 0] })
  getActivities(spaceId: string, limit: number = 50, offset: number = 0) {
    return (
      this.db
        .selectFrom('shared_space_activity')
        .leftJoin('user', 'user.id', 'shared_space_activity.userId')
        // The inviter of a member_join, kept as a text comparison so malformed activity data cannot fail a cast.
        .leftJoin('user as inviter', (join) =>
          join.on(sql`"inviter"."id"::text`, '=', sql`"shared_space_activity"."data"->>'invitedById'`),
        )
        .select([
          'shared_space_activity.id',
          'shared_space_activity.type',
          'shared_space_activity.data',
          'shared_space_activity.createdAt',
          'shared_space_activity.userId',
          'user.name',
          'user.email',
          'user.profileImagePath',
          'user.avatarColor',
          'inviter.name as invitedByName',
        ])
        .where('shared_space_activity.spaceId', '=', spaceId)
        // Drop album link/unlink entries whose album no longer exists (e.g. the abandoned create-flow
        // album deleted on navigate-away) IN SQL, not post-hoc: LIMIT must yield full pages, because
        // the client infers hasMore from a full page and advances its offset by the returned count —
        // a post-SQL filter shrinks pages, dead-ends pagination, and desyncs the offset (#752 F4).
        .where((eb) =>
          eb.or([
            eb('shared_space_activity.type', 'not in', [
              SharedSpaceActivityType.AlbumLink,
              SharedSpaceActivityType.AlbumUnlink,
            ]),
            eb.exists(
              eb
                .selectFrom('album')
                .select('album.id')
                .where('album.deletedAt', 'is', null)
                .where(sql<boolean>`album.id::text = shared_space_activity.data->>'albumId'`),
            ),
          ]),
        )
        .orderBy('shared_space_activity.createdAt', 'desc')
        // `createdAt` alone is not a total order -- every row written inside one transaction takes
        // that transaction's `now()` -- and an ambiguous order under OFFSET paging hands the client
        // a row it already has (its keyed feed then throws each_key_duplicate) or silently skips
        // one. The id makes the order total; which way it breaks the tie does not matter.
        .orderBy('shared_space_activity.id', 'desc')
        .limit(limit)
        .offset(offset)
        .execute()
    );
  }

  // ==========================================
  // Shared Space Person CRUD
  // ==========================================

  @GenerateSql({ params: [DummyValue.UUID] })
  async hasPetsBySpaceId(spaceId: string, privateViewer?: PrivateViewer): Promise<boolean> {
    const result = await this.db
      .selectFrom('shared_space_person')
      .select((eb) => eb.fn.countAll<number>().as('count'))
      .where('spaceId', '=', spaceId)
      .where('type', '=', 'pet')
      .where((eb) => spacePersonNotOnlyPrivate(eb, privateViewer))
      .executeTakeFirstOrThrow();
    return result.count > 0;
  }

  @GenerateSql(
    {
      params: [
        DummyValue.UUID,
        { withHidden: false, petsEnabled: true, limit: 50, offset: 0, named: false, minimumFaceCount: 3 },
      ],
    },
    {
      name: 'type: pet',
      params: [
        DummyValue.UUID,
        {
          withHidden: false,
          petsEnabled: true,
          limit: 50,
          offset: 0,
          named: false,
          minimumFaceCount: 3,
          type: 'pet',
        },
      ],
    },
  )
  getPersonsBySpaceId(
    spaceId: string,
    options: {
      withHidden?: boolean;
      petsEnabled?: boolean;
      limit?: number;
      offset?: number;
      named?: boolean;
      name?: string;
      takenAfter?: Date;
      takenBefore?: Date;
      minimumFaceCount?: number;
      type?: string;
      viewerUserId?: string;
      /** Private mode: a person seen only in photos hidden from the viewer is not listed. */
      privateViewer?: PrivateViewer;
    },
  ) {
    const escapedName = options.name
      ?.replaceAll('\\', String.raw`\\`)
      .replaceAll('%', String.raw`\%`)
      .replaceAll('_', String.raw`\_`);
    const namePattern = escapedName ? `%${escapedName}%` : undefined;
    const minimumFaceCount = options.minimumFaceCount;

    return (
      this.db
        .selectFrom('shared_space_person')
        // Private mode: the threshold and the order below count only the photos this viewer may see.
        .leftJoin(
          (eb) => hiddenSpacePersonCounts(eb, options.privateViewer, { spaceId }).as('hidden'),
          (join) => join.onRef('hidden.personId', '=', 'shared_space_person.id'),
        )
        .selectAll('shared_space_person')
        .where('shared_space_person.spaceId', '=', spaceId)
        .$if(!options.withHidden, (qb) => qb.where('shared_space_person.isHidden', '=', false))
        .$if(!options.petsEnabled, (qb) => qb.where('shared_space_person.type', '!=', 'pet'))
        .$if(!!options.type, (qb) => qb.where('shared_space_person.type', '=', options.type!))
        // "Pets" means the individuals pet recognition identified, not the per-species buckets the
        // detector alone produces. A bucket has no pet_search row on any of its faces. pet_search.faceId
        // IS an asset_face.id and shared_space_person_face.assetFaceId already holds that id, so this
        // joins directly — no asset_face hop, unlike the global query which needs one to reach personId.
        // This EXISTS is satisfied by ANY face of the person, not specifically a visible, in-scope one
        // — it does not reuse the visible/in-scope constraint the separate exists() below applies. A
        // pet whose only embedding-carrying face was soft-deleted or left the space still reads as an
        // individual rather than a bucket. Benign over-inclusion, matches the global list arm exactly
        // (person.repository.ts:647-660) — do not "fix" only here without doing so there too.
        // A human cluster an owner reclassified as a pet keeps its face_search rows instead, so it
        // counts as an individual too (see PersonRepository.getAllForUser).
        .$if(options.type === 'pet', (qb) =>
          qb.where((eb) =>
            eb.or([
              eb.exists(
                eb
                  .selectFrom('shared_space_person_face as spf')
                  .innerJoin('pet_search', 'pet_search.faceId', 'spf.assetFaceId')
                  .select(sql`1`.as('one'))
                  .whereRef('spf.personId', '=', 'shared_space_person.id'),
              ),
              eb.exists(
                eb
                  .selectFrom('shared_space_person_face as spf')
                  .innerJoin('face_search', 'face_search.faceId', 'spf.assetFaceId')
                  .select(sql`1`.as('one'))
                  .whereRef('spf.personId', '=', 'shared_space_person.id'),
              ),
            ]),
          ),
        )
        .$if(!!options.named, (qb) => qb.where('shared_space_person.name', '!=', ''))
        .$if(!!namePattern, (qb) =>
          qb.where(() => sql`f_unaccent("shared_space_person"."name") ILIKE f_unaccent(${namePattern}) ESCAPE '\\'`),
        )
        .$if(minimumFaceCount !== undefined, (qb) =>
          qb.where((eb) =>
            eb.or([
              eb('shared_space_person.name', '!=', ''),
              sql<boolean>`${viewerAssetCount} >= ${minimumFaceCount!}`,
              // Pets view only: pet clustering already applied its own petRecognition.minFaces
              // (shipped default 1). Layering the human threshold on top hides exactly the
              // single-photo pets this view exists to let you name.
              ...(options.type === 'pet' ? [eb('shared_space_person.type', '=', sql.lit('pet'))] : []),
            ]),
          ),
        )
        .where((eb) =>
          eb.exists(
            eb
              .selectFrom('shared_space_person_face as spf2')
              .innerJoin('asset_face as af2', 'af2.id', 'spf2.assetFaceId')
              .innerJoin('asset', 'asset.id', 'af2.assetId')
              .whereRef('spf2.personId', '=', 'shared_space_person.id')
              .where('af2.deletedAt', 'is', null)
              .where('af2.isVisible', '=', true)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
              .where(notPrivateWhere(options.privateViewer))
              .where((spaceEb) =>
                spaceEb.or([
                  spaceEb.exists(
                    spaceEb
                      .selectFrom('shared_space_asset')
                      .select('shared_space_asset.assetId')
                      .whereRef('shared_space_asset.assetId', '=', 'asset.id')
                      .where('shared_space_asset.spaceId', '=', spaceId),
                  ),
                  spaceEb.exists(
                    spaceEb
                      .selectFrom('shared_space_library')
                      .select('shared_space_library.libraryId')
                      .whereRef('shared_space_library.libraryId', '=', 'asset.libraryId')
                      .where('shared_space_library.spaceId', '=', spaceId),
                  ),
                  spaceEb.exists(
                    spaceEb
                      .selectFrom('shared_space_album')
                      .innerJoin('album', (j) =>
                        j.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
                      )
                      .innerJoin('album_asset', 'album_asset.albumId', 'shared_space_album.albumId')
                      .select('shared_space_album.albumId')
                      .whereRef('album_asset.assetId', '=', 'asset.id')
                      .where('shared_space_album.spaceId', '=', spaceId),
                  ),
                ]),
              )
              .$call((qb2) =>
                withAssetFilter(qb2, {
                  takenAfter: options.takenAfter,
                  takenBefore: options.takenBefore,
                  privateViewer: options.privateViewer,
                }),
              ),
          ),
        )
        .orderBy('shared_space_person.isHidden', 'asc')
        .$if(!!options.viewerUserId, (qb) =>
          qb.orderBy(
            identityFavorite(options.viewerUserId!, sql.ref<string | null>('shared_space_person.identityId')),
            (om) => om.desc(),
          ),
        )
        .orderBy(sql`NULLIF(BTRIM(shared_space_person.name), '')`, (om) => om.asc().nullsLast())
        .orderBy(
          sql`CASE WHEN NULLIF(BTRIM(shared_space_person.name), '') IS NULL THEN ${viewerAssetCount} END`,
          (om) => om.desc().nullsLast(),
        )
        .orderBy('shared_space_person.id')
        .$if(!!options.limit, (qb) => qb.limit(options.limit!))
        .$if(!!options.offset, (qb) => qb.offset(options.offset!))
        .execute()
    );
  }

  @GenerateSql(
    {
      params: [DummyValue.UUID, { petsEnabled: true, named: false, name: 'Alice', minimumFaceCount: 3 }],
    },
    {
      name: 'type: pet',
      params: [DummyValue.UUID, { petsEnabled: true, named: false, name: 'Alice', minimumFaceCount: 3, type: 'pet' }],
    },
  )
  async countPersonsBySpaceId(
    spaceId: string,
    options: {
      petsEnabled?: boolean;
      named?: boolean;
      name?: string;
      takenAfter?: Date;
      takenBefore?: Date;
      minimumFaceCount?: number;
      privateViewer?: PrivateViewer;
      type?: string;
    },
  ) {
    const escapedName = options.name
      ?.replaceAll('\\', String.raw`\\`)
      .replaceAll('%', String.raw`\%`)
      .replaceAll('_', String.raw`\_`);
    const namePattern = escapedName ? `%${escapedName}%` : undefined;
    const minimumFaceCount = options.minimumFaceCount;
    const visibilityFilter = sql`"asset"."visibility" IN (${sql.join(visibleSpaceAssetVisibilities)})`;
    // Private mode: the counts leave out photos hidden from the viewer.
    const privateFilter = notPrivateSql(options.privateViewer);
    // ...and the people threshold counts only the photos the viewer may see, as the list does.
    const hiddenPersonCounts = hiddenSpacePersonCounts(expressionBuilder<DB, keyof DB>(), options.privateViewer, {
      spaceId,
    });
    const takenFilter = sql.join(
      assetFilterConditions({
        takenAfter: options.takenAfter,
        takenBefore: options.takenBefore,
        privateViewer: options.privateViewer,
      }).map((condition) => sql`AND ${condition}`),
      sql` `,
    );
    const petPersonFilter = options.petsEnabled ? sql`` : sql`AND "shared_space_person"."type" != 'pet'`;
    // type filter, count-arm twin of getPersonsBySpaceId's $if(!!options.type, ...) / $if(options.type
    // === 'pet', ...) (shared-space.repository.ts ~2378-2391). Spliced into person_rows ONLY — never
    // into assignedPersonFaceFilter, which feeds detectedFaceCount and must stay unfiltered (S24).
    const typePersonFilter = options.type ? sql`AND "shared_space_person"."type" = ${options.type}` : sql``;
    // Count-arm twin of getPersonsBySpaceId's pet-individual EXISTS (shared-space.repository.ts
    // ~2400-2410) — excludes per-species buckets, which have no pet_search row on any face. This
    // EXISTS is satisfied by ANY face of the person, not specifically a visible, in-scope one: that
    // constraint is visibleFaceFilter below, a separate and independent AND clause. A pet whose only
    // embedding-carrying face was soft-deleted or left the space still reads as an individual rather
    // than a bucket. Benign over-inclusion, matches the global count arm exactly
    // (person.repository.ts:1032-1057) — do not "fix" only here without doing so there too.
    const petIndividualFilter =
      options.type === 'pet'
        ? sql`
            AND (
              EXISTS (
                SELECT 1
                FROM "shared_space_person_face" "spf"
                INNER JOIN "pet_search" ON "pet_search"."faceId" = "spf"."assetFaceId"
                WHERE "spf"."personId" = "shared_space_person"."id"
              )
              OR EXISTS (
                SELECT 1
                FROM "shared_space_person_face" "spf"
                INNER JOIN "face_search" ON "face_search"."faceId" = "spf"."assetFaceId"
                WHERE "spf"."personId" = "shared_space_person"."id"
              )
            )
          `
        : sql``;
    const namedPersonFilter = options.named ? sql`AND "shared_space_person"."name" != ''` : sql``;
    const namePersonFilter = namePattern
      ? sql`AND f_unaccent("shared_space_person"."name") ILIKE f_unaccent(${namePattern}) ESCAPE '\\'`
      : sql``;
    const minimumPersonFilter =
      minimumFaceCount === undefined
        ? sql``
        : sql`
            AND (
              "shared_space_person"."name" != ''
              OR ${viewerAssetCount} >= ${minimumFaceCount}
              ${options.type === 'pet' ? sql`OR "shared_space_person"."type" = 'pet'` : sql``}
            )
          `;
    // Always require at least one visible, in-scope face (visibility already enforced by asset_scope CTE).
    // The date bounds are already applied to asset_scope, so this naturally enforces date filtering too.
    const visibleFaceFilter = sql`
            AND EXISTS (
              SELECT 1
              FROM "shared_space_person_face"
              INNER JOIN "asset_face" ON "asset_face"."id" = "shared_space_person_face"."assetFaceId"
              INNER JOIN "asset_scope" ON "asset_scope"."assetId" = "asset_face"."assetId"
              WHERE "shared_space_person_face"."personId" = "shared_space_person"."id"
                AND "asset_face"."deletedAt" IS NULL
                AND "asset_face"."isVisible" = true
            )
          `;
    const hasAssignedPersonFaceFilter = !!options.named || !!namePattern;
    const assignedPersonFaceFilter = hasAssignedPersonFaceFilter
      ? sql`
          AND EXISTS (
            SELECT 1
            FROM "shared_space_person_face"
            INNER JOIN "shared_space_person"
              ON "shared_space_person"."id" = "shared_space_person_face"."personId"
            WHERE "shared_space_person_face"."assetFaceId" = "asset_face"."id"
              AND "shared_space_person"."spaceId" = ${spaceId}
              ${petPersonFilter}
              ${namedPersonFilter}
              ${namePersonFilter}
          )
        `
      : options.petsEnabled
        ? sql``
        : sql`
            AND NOT EXISTS (
              SELECT 1
              FROM "shared_space_person_face"
              INNER JOIN "shared_space_person"
                ON "shared_space_person"."id" = "shared_space_person_face"."personId"
              WHERE "shared_space_person_face"."assetFaceId" = "asset_face"."id"
                AND "shared_space_person"."spaceId" = ${spaceId}
                AND "shared_space_person"."type" = 'pet'
            )
          `;

    const result = await sql<{ total: number; hidden: number; detectedFaceCount: number }>`
      WITH "asset_scope" AS (
        SELECT "asset"."id" AS "assetId"
        FROM "shared_space_asset"
        INNER JOIN "asset" ON "asset"."id" = "shared_space_asset"."assetId"
        WHERE "shared_space_asset"."spaceId" = ${spaceId}
          AND "asset"."deletedAt" IS NULL
          AND "asset"."isOffline" = false
          AND ${visibilityFilter}
          AND ${privateFilter}
          ${takenFilter}
        UNION
        SELECT "asset"."id" AS "assetId"
        FROM "shared_space_library"
        INNER JOIN "asset" ON "asset"."libraryId" = "shared_space_library"."libraryId"
        WHERE "shared_space_library"."spaceId" = ${spaceId}
          AND "asset"."deletedAt" IS NULL
          AND "asset"."isOffline" = false
          AND ${visibilityFilter}
          AND ${privateFilter}
          ${takenFilter}
        UNION
        SELECT "asset"."id" AS "assetId"
        FROM "shared_space_album"
        INNER JOIN "album"
          ON "album"."id" = "shared_space_album"."albumId"
          AND "album"."deletedAt" IS NULL
        INNER JOIN "album_asset" ON "album_asset"."albumId" = "shared_space_album"."albumId"
        INNER JOIN "asset" ON "asset"."id" = "album_asset"."assetId"
        WHERE "shared_space_album"."spaceId" = ${spaceId}
          AND "asset"."deletedAt" IS NULL
          AND "asset"."isOffline" = false
          AND ${visibilityFilter}
          AND ${privateFilter}
          ${takenFilter}
      ),
      "person_rows" AS (
        SELECT
          COALESCE("shared_space_person"."identityId", "shared_space_person"."id") AS "personKey",
          "shared_space_person"."isHidden"
        FROM "shared_space_person"
        LEFT JOIN (${hiddenPersonCounts}) AS "hidden" ON "hidden"."personId" = "shared_space_person"."id"
        WHERE "shared_space_person"."spaceId" = ${spaceId}
          ${petPersonFilter}
          ${typePersonFilter}
          ${petIndividualFilter}
          ${namedPersonFilter}
          ${namePersonFilter}
          ${minimumPersonFilter}
          ${visibleFaceFilter}
      ),
      "person_keys" AS (
        SELECT "personKey", BOOL_AND("isHidden") AS "allHidden"
        FROM "person_rows"
        GROUP BY "personKey"
      ),
      "person_counts" AS (
        SELECT
          COUNT(*)::int AS "total",
          COUNT(*) FILTER (WHERE "allHidden")::int AS "hidden"
        FROM "person_keys"
      ),
      "face_counts" AS (
        SELECT COUNT(DISTINCT "asset_face"."id")::int AS "detectedFaceCount"
        FROM "asset_scope"
        INNER JOIN "asset_face" ON "asset_face"."assetId" = "asset_scope"."assetId"
        WHERE "asset_face"."deletedAt" IS NULL
          AND "asset_face"."isVisible" = true
          ${assignedPersonFaceFilter}
      )
      SELECT
        "person_counts"."total",
        "person_counts"."hidden",
        "face_counts"."detectedFaceCount"
      FROM "person_counts", "face_counts"
    `.execute(this.db);

    return result.rows[0]!;
  }

  @GenerateSql({ params: [DummyValue.UUID, { petsEnabled: true, named: false, name: 'Alice', minimumFaceCount: 3 }] })
  async getPeopleFaceStatisticsBySpaceId(
    spaceId: string,
    options: {
      petsEnabled?: boolean;
      named?: boolean;
      name?: string;
      takenAfter?: Date;
      takenBefore?: Date;
      minimumFaceCount?: number;
      privateViewer?: PrivateViewer;
    },
  ): Promise<PeopleFaceStatistics> {
    const escapedName = options.name
      ?.replaceAll('\\', String.raw`\\`)
      .replaceAll('%', String.raw`\%`)
      .replaceAll('_', String.raw`\_`);
    const namePattern = escapedName ? `%${escapedName}%` : undefined;
    const minimumFaceCount = options.minimumFaceCount;
    const visibilityFilter = sql`"asset"."visibility" IN (${sql.join(visibleSpaceAssetVisibilities)})`;
    // Private mode: the counts leave out photos hidden from the viewer.
    const privateFilter = notPrivateSql(options.privateViewer);
    // ...and the people threshold counts only the photos the viewer may see, as the list does.
    const hiddenPersonCounts = hiddenSpacePersonCounts(expressionBuilder<DB, keyof DB>(), options.privateViewer, {
      spaceId,
    });
    const takenFilter = sql.join(
      assetFilterConditions({
        takenAfter: options.takenAfter,
        takenBefore: options.takenBefore,
        privateViewer: options.privateViewer,
      }).map((condition) => sql`AND ${condition}`),
      sql` `,
    );
    const petPersonFilter = options.petsEnabled ? sql`` : sql`AND "shared_space_person"."type" != 'pet'`;
    const namedPersonFilter = options.named ? sql`AND "shared_space_person"."name" != ''` : sql``;
    const namePersonFilter = namePattern
      ? sql`AND f_unaccent("shared_space_person"."name") ILIKE f_unaccent(${namePattern}) ESCAPE '\\'`
      : sql``;
    const minimumPersonFilter =
      minimumFaceCount === undefined
        ? sql``
        : sql`
            AND (
              "shared_space_person"."name" != ''
              OR ${viewerAssetCount} >= ${minimumFaceCount}
            )
          `;
    const hasAssignedPersonFaceFilter = !!options.named || !!namePattern;
    const includeFaceFilter = hasAssignedPersonFaceFilter
      ? sql`WHERE "hasMatchingAssignment" = true`
      : options.petsEnabled
        ? sql``
        : sql`WHERE "hasPetAssignment" = false`;

    const result = await sql<PeopleFaceStatistics>`
      WITH "asset_scope" AS (
        SELECT "asset"."id" AS "assetId"
        FROM "shared_space_asset"
        INNER JOIN "asset" ON "asset"."id" = "shared_space_asset"."assetId"
        WHERE "shared_space_asset"."spaceId" = ${spaceId}
          AND "asset"."deletedAt" IS NULL
          AND "asset"."isOffline" = false
          AND ${visibilityFilter}
          AND ${privateFilter}
          ${takenFilter}
        UNION
        SELECT "asset"."id" AS "assetId"
        FROM "shared_space_library"
        INNER JOIN "asset" ON "asset"."libraryId" = "shared_space_library"."libraryId"
        WHERE "shared_space_library"."spaceId" = ${spaceId}
          AND "asset"."deletedAt" IS NULL
          AND "asset"."isOffline" = false
          AND ${visibilityFilter}
          AND ${privateFilter}
          ${takenFilter}
        UNION
        SELECT "asset"."id" AS "assetId"
        FROM "shared_space_album"
        INNER JOIN "album"
          ON "album"."id" = "shared_space_album"."albumId"
          AND "album"."deletedAt" IS NULL
        INNER JOIN "album_asset" ON "album_asset"."albumId" = "shared_space_album"."albumId"
        INNER JOIN "asset" ON "asset"."id" = "album_asset"."assetId"
        WHERE "shared_space_album"."spaceId" = ${spaceId}
          AND "asset"."deletedAt" IS NULL
          AND "asset"."isOffline" = false
          AND ${visibilityFilter}
          AND ${privateFilter}
          ${takenFilter}
      ),
      "detected_faces" AS (
        SELECT DISTINCT "asset_face"."id" AS "assetFaceId"
        FROM "asset_scope"
        INNER JOIN "asset_face" ON "asset_face"."assetId" = "asset_scope"."assetId"
        WHERE "asset_face"."deletedAt" IS NULL
          AND "asset_face"."isVisible" = true
      ),
      "face_assignments" AS (
        SELECT
          "detected_faces"."assetFaceId",
          COALESCE(BOOL_OR("shared_space_person"."type" = 'pet'), false) AS "hasPetAssignment",
          COALESCE(BOOL_OR(
            "shared_space_person"."id" IS NOT NULL
            ${petPersonFilter}
            ${namedPersonFilter}
            ${namePersonFilter}
            ${minimumPersonFilter}
          ), false) AS "hasMatchingAssignment",
          COALESCE(BOOL_OR(
            "shared_space_person"."isHidden" = false
            ${petPersonFilter}
            ${namedPersonFilter}
            ${namePersonFilter}
            ${minimumPersonFilter}
          ), false) AS "hasMatchingVisibleAssignment",
          COALESCE(BOOL_OR(
            "shared_space_person"."isHidden" = true
            ${petPersonFilter}
            ${namedPersonFilter}
            ${namePersonFilter}
            ${minimumPersonFilter}
          ), false) AS "hasMatchingHiddenAssignment"
        FROM "detected_faces"
        LEFT JOIN "shared_space_person_face"
          ON "shared_space_person_face"."assetFaceId" = "detected_faces"."assetFaceId"
        LEFT JOIN "shared_space_person"
          ON "shared_space_person"."id" = "shared_space_person_face"."personId"
          AND "shared_space_person"."spaceId" = ${spaceId}
        LEFT JOIN (${hiddenPersonCounts}) AS "hidden" ON "hidden"."personId" = "shared_space_person"."id"
        GROUP BY "detected_faces"."assetFaceId"
      ),
      "included_faces" AS (
        SELECT *
        FROM "face_assignments"
        ${includeFaceFilter}
      ),
      "matching_person_rows" AS (
        SELECT DISTINCT
          COALESCE("shared_space_person"."identityId", "shared_space_person"."id") AS "personKey",
          "shared_space_person"."isHidden",
          "shared_space_person"."name"
        FROM "detected_faces"
        INNER JOIN "shared_space_person_face"
          ON "shared_space_person_face"."assetFaceId" = "detected_faces"."assetFaceId"
        INNER JOIN "shared_space_person"
          ON "shared_space_person"."id" = "shared_space_person_face"."personId"
          AND "shared_space_person"."spaceId" = ${spaceId}
        WHERE true
          ${petPersonFilter}
          ${namedPersonFilter}
          ${namePersonFilter}
      ),
      "matching_person_keys" AS (
        SELECT
          "personKey",
          BOOL_OR("isHidden" = false AND NULLIF(BTRIM("name"), '') IS NOT NULL) AS "hasNamedVisiblePerson"
        FROM "matching_person_rows"
        GROUP BY "personKey"
      )
      SELECT
        COUNT(*)::int AS "detectedFaceCount",
        COUNT(*) FILTER (WHERE "hasMatchingVisibleAssignment" = true)::int AS "assignedVisibleFaceCount",
        (SELECT COUNT(*)::int FROM "matching_person_keys" WHERE "hasNamedVisiblePerson" = true) AS "namedVisiblePersonCount",
        COUNT(*) FILTER (
          WHERE "hasMatchingVisibleAssignment" = false
            AND "hasMatchingHiddenAssignment" = true
        )::int AS "assignedHiddenFaceCount",
        COUNT(*) FILTER (
          WHERE "hasMatchingVisibleAssignment" = false
            AND "hasMatchingHiddenAssignment" = false
        )::int AS "unassignedFaceCount"
      FROM "included_faces"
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
  async getSpacePersonStatistics(
    spaceId: string,
    personId: string,
    privateViewer?: PrivateViewer,
  ): Promise<SpacePersonStatistics> {
    const privateFilter = notPrivateSql(privateViewer);
    const result = await sql<SpacePersonStatistics>`
      WITH "target_person" AS (
        SELECT
          "id"
        FROM "shared_space_person"
        WHERE "id" = ${personId}
          AND "spaceId" = ${spaceId}
      ),
      "asset_scope" AS (
        SELECT "asset"."id" AS "assetId"
        FROM "shared_space_asset"
        INNER JOIN "asset" ON "asset"."id" = "shared_space_asset"."assetId"
        WHERE "shared_space_asset"."spaceId" = ${spaceId}
          AND "asset"."deletedAt" IS NULL
          AND "asset"."isOffline" = false
          AND "asset"."visibility" IN (${sql.join(visibleSpaceAssetVisibilities)})
          AND ${privateFilter}
        UNION
        SELECT "asset"."id" AS "assetId"
        FROM "shared_space_library"
        INNER JOIN "asset" ON "asset"."libraryId" = "shared_space_library"."libraryId"
        WHERE "shared_space_library"."spaceId" = ${spaceId}
          AND "asset"."deletedAt" IS NULL
          AND "asset"."isOffline" = false
          AND "asset"."visibility" IN (${sql.join(visibleSpaceAssetVisibilities)})
          AND ${privateFilter}
        UNION
        SELECT "asset"."id" AS "assetId"
        FROM "shared_space_album"
        INNER JOIN "album"
          ON "album"."id" = "shared_space_album"."albumId"
          AND "album"."deletedAt" IS NULL
        INNER JOIN "album_asset" ON "album_asset"."albumId" = "shared_space_album"."albumId"
        INNER JOIN "asset" ON "asset"."id" = "album_asset"."assetId"
        WHERE "shared_space_album"."spaceId" = ${spaceId}
          AND "asset"."deletedAt" IS NULL
          AND "asset"."isOffline" = false
          AND "asset"."visibility" IN (${sql.join(visibleSpaceAssetVisibilities)})
          AND ${privateFilter}
      ),
      "selected_faces" AS (
        SELECT DISTINCT
          "asset_face"."id" AS "assetFaceId",
          "asset_face"."assetId"
        FROM "target_person"
        INNER JOIN "asset_scope" ON true
        INNER JOIN "asset_face" ON "asset_face"."assetId" = "asset_scope"."assetId"
        INNER JOIN "shared_space_person_face"
          ON "shared_space_person_face"."assetFaceId" = "asset_face"."id"
          AND "shared_space_person_face"."personId" = "target_person"."id"
        WHERE "asset_face"."deletedAt" IS NULL
          AND "asset_face"."isVisible" = true
      )
      SELECT
        COUNT(DISTINCT "assetId")::int AS "assets",
        COUNT(DISTINCT "assetFaceId")::int AS "faces"
      FROM "selected_faces"
    `.execute(this.db);

    const row = result.rows[0];
    return {
      assets: row?.assets ?? 0,
      faces: row?.faces ?? 0,
    };
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getPersonById(id: string, db: Kysely<DB> | Transaction<DB> = this.db) {
    return db
      .selectFrom('shared_space_person')
      .selectAll('shared_space_person')
      .where('shared_space_person.id', '=', id)
      .executeTakeFirst();
  }

  @GenerateSql({ params: [{ spaceId: DummyValue.UUID, personId: DummyValue.UUID, assetFaceId: DummyValue.UUID }] })
  getSpaceRepresentativeFaceForUpdate(input: {
    spaceId: string;
    personId: string;
    assetFaceId: string;
    /** Private mode: a face on a photo this viewer may see (the unlocked owner's private ones included). */
    privateViewer?: PrivateViewer;
  }) {
    return this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .selectAll('asset_face')
      .where('shared_space_person.spaceId', '=', input.spaceId)
      .where('shared_space_person.id', '=', input.personId)
      .where('asset_face.id', '=', input.assetFaceId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
      .where(notPrivateWhere(input.privateViewer, 'asset_face.assetId'))
      .where((eb) =>
        eb.or([
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .select('shared_space_asset.assetId')
              .whereRef('shared_space_asset.assetId', '=', 'asset_face.assetId')
              .whereRef('shared_space_asset.spaceId', '=', 'shared_space_person.spaceId'),
          ),
          eb.exists(
            eb
              .selectFrom('shared_space_library')
              .select('shared_space_library.libraryId')
              .whereRef('shared_space_library.libraryId', '=', 'asset.libraryId')
              .whereRef('shared_space_library.spaceId', '=', 'shared_space_person.spaceId'),
          ),
          spaceAlbumAssetExists(eb, {
            correlateAssetId: 'asset_face.assetId',
            scope: { spaceIdRef: 'shared_space_person.spaceId' },
            albumTimelineGate: 'none',
          }),
        ]),
      )
      .executeTakeFirst();
  }

  @GenerateSql({ params: [{ spaceId: DummyValue.UUID, personId: DummyValue.UUID, take: 50, skip: 0 }] })
  getSpaceRepresentativeFaces(input: {
    spaceId: string;
    personId: string;
    take: number;
    skip: number;
    /** Private mode: faces on photos this viewer may see (the unlocked owner's private ones included). */
    privateViewer?: PrivateViewer;
  }) {
    return this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .selectAll('asset_face')
      .select(['asset.fileCreatedAt', 'shared_space_person.representativeFaceId'])
      .where('shared_space_person.spaceId', '=', input.spaceId)
      .where('shared_space_person.id', '=', input.personId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
      .where(notPrivateWhere(input.privateViewer, 'asset_face.assetId'))
      .where((eb) =>
        eb.or([
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .select('shared_space_asset.assetId')
              .whereRef('shared_space_asset.assetId', '=', 'asset_face.assetId')
              .whereRef('shared_space_asset.spaceId', '=', 'shared_space_person.spaceId'),
          ),
          eb.exists(
            eb
              .selectFrom('shared_space_library')
              .select('shared_space_library.libraryId')
              .whereRef('shared_space_library.libraryId', '=', 'asset.libraryId')
              .whereRef('shared_space_library.spaceId', '=', 'shared_space_person.spaceId'),
          ),
          spaceAlbumAssetExists(eb, {
            correlateAssetId: 'asset_face.assetId',
            scope: { spaceIdRef: 'shared_space_person.spaceId' },
            albumTimelineGate: 'none',
          }),
        ]),
      )
      .orderBy('asset.fileCreatedAt', 'desc')
      .orderBy('asset_face.id')
      .offset(input.skip)
      .limit(input.take + 1)
      .execute();
  }

  createPerson(values: Insertable<SharedSpacePersonTable>, db: Kysely<DB> | Transaction<DB> = this.db) {
    return db.insertInto('shared_space_person').values(values).returningAll().executeTakeFirstOrThrow();
  }

  // Race-safe insert-or-get for the `(spaceId, identityId)` unique index. Concurrent
  // SharedSpaceFaceMatch* jobs carrying faces of the same identity all miss the not-yet-committed
  // space person and then race to INSERT; the losers previously crashed the handler with a
  // duplicate-key error. ON CONFLICT DO NOTHING lets the loser fall through to re-read the winner's
  // committed row instead of throwing.
  async createOrGetPersonForIdentity(
    values: Insertable<SharedSpacePersonTable> & { spaceId: string; identityId: string },
    db: Kysely<DB> | Transaction<DB> = this.db,
  ) {
    const inserted = await db
      .insertInto('shared_space_person')
      .values(values)
      .onConflict((oc) => oc.columns(['spaceId', 'identityId']).where('identityId', 'is not', null).doNothing())
      .returningAll()
      .executeTakeFirst();
    if (inserted) {
      return inserted;
    }

    return db
      .selectFrom('shared_space_person')
      .selectAll()
      .where('spaceId', '=', values.spaceId)
      .where('identityId', '=', values.identityId)
      .executeTakeFirstOrThrow();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  getSpacePersonByIdentity(spaceId: string, identityId: string) {
    return this.db
      .selectFrom('shared_space_person')
      .selectAll()
      .where('spaceId', '=', spaceId)
      .where('identityId', '=', identityId)
      .executeTakeFirst();
  }

  async getPersonalThumbnailForSpacePerson(input: {
    userId: string;
    spaceId: string;
    identityId: string;
    /** Private mode: the viewer's own stored picture only if they may see the photo it was cut from. */
    privateViewer?: PrivateViewer;
  }): Promise<SpacePersonPersonalThumbnail | undefined> {
    const ownThumbnail = await this.db
      .selectFrom('person')
      .innerJoin('person_identity', 'person_identity.personGroupId', 'person.personGroupId')
      .select(['person.personGroupId as personId', 'person.thumbnailPath'])
      .where('person.ownerId', '=', input.userId)
      .where('person_identity.identityId', '=', input.identityId)
      .where('person.thumbnailPath', '!=', '')
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('asset_face')
              .innerJoin('asset', 'asset.id', 'asset_face.assetId')
              .select('asset_face.id')
              .whereRef('asset_face.id', '=', 'person.faceAssetId')
              .where((face) => face.not(notPrivateFor(face, input.privateViewer))),
          ),
        ),
      )
      .orderBy('person.updatedAt', 'desc')
      .orderBy('person.personGroupId')
      .executeTakeFirst();

    if (ownThumbnail) {
      return ownThumbnail;
    }

    return this.db
      .selectFrom('person')
      .innerJoin('person_identity', 'person_identity.personGroupId', 'person.personGroupId')
      .innerJoin('asset_face', 'asset_face.id', 'person.faceAssetId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .select(['person.personGroupId as personId', 'person.thumbnailPath'])
      .where('person_identity.identityId', '=', input.identityId)
      .where('person.thumbnailPath', '!=', '')
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
      .where(notPrivateWhere(undefined))
      .where((eb) =>
        eb.or([
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .whereRef('shared_space_asset.assetId', '=', 'asset.id')
              .where('shared_space_asset.spaceId', '=', input.spaceId),
          ),
          eb.exists(
            eb
              .selectFrom('shared_space_library')
              .whereRef('shared_space_library.libraryId', '=', 'asset.libraryId')
              .where('shared_space_library.spaceId', '=', input.spaceId),
          ),
        ]),
      )
      .orderBy('person.updatedAt', 'desc')
      .orderBy('person.personGroupId')
      .executeTakeFirst();
  }

  @GenerateSql({
    params: [{ spaceId: DummyValue.UUID, identityId: DummyValue.UUID, assetAdderIds: [DummyValue.UUID] }],
  })
  async getMetadataInheritanceCandidates(input: {
    spaceId: string;
    identityId: string;
    assetAdderIds?: string[];
  }): Promise<MetadataInheritanceCandidate[]> {
    const assetAdderIds = [...new Set(input.assetAdderIds)];
    const isAssetAdderSql =
      assetAdderIds.length > 0 ? sql<boolean>`person."ownerId" = ${anyUuid(assetAdderIds)}` : sql<boolean>`false`;

    const personalCandidates = await this.db
      .selectFrom('person')
      .innerJoin('person_identity', 'person_identity.personGroupId', 'person.personGroupId')
      .innerJoin('shared_space_member', (join) =>
        join
          .onRef('shared_space_member.userId', '=', 'person.ownerId')
          .on('shared_space_member.spaceId', '=', input.spaceId)
          .on('shared_space_member.sharePersonMetadata', '=', true),
      )
      .leftJoin('asset_face', (join) =>
        join
          .onRef('asset_face.personGroupId', '=', 'person.personGroupId')
          .on('asset_face.deletedAt', 'is', null)
          .on('asset_face.isVisible', 'is', true),
      )
      .leftJoin('shared_space_person_face', 'shared_space_person_face.assetFaceId', 'asset_face.id')
      .leftJoin('shared_space_person', (join) =>
        join
          .onRef('shared_space_person.id', '=', 'shared_space_person_face.personId')
          .on('shared_space_person.spaceId', '=', input.spaceId),
      )
      .select([
        'person.personGroupId as personId',
        sql<'user-person'>`'user-person'`.as('sourceProfileType'),
        'person.personGroupId as sourceProfileId',
        'person.ownerId as userId',
        'shared_space_member.role',
        'person.name',
        'person.birthDate',
        personType().as('type'),
        personSpecies().as('species'),
        'person.updatedAt',
      ])
      .select((eb) => [
        eb.fn.count('shared_space_person.id').$castTo<number>().as('supportingFaceCount'),
        isAssetAdderSql.as('isAssetAdder'),
      ])
      .where('person_identity.identityId', '=', input.identityId)
      .groupBy([
        'person.personGroupId',
        'person.ownerId',
        'shared_space_member.role',
        'person.name',
        'person.birthDate',
        'person.updatedAt',
        'isAssetAdder',
      ])
      .execute();

    if (assetAdderIds.length === 0) {
      return personalCandidates;
    }

    const visibleSpaceCandidates = await this.db
      .selectFrom('shared_space_person as source_person')
      .innerJoin('shared_space_member as source_member', (join) =>
        join
          .onRef('source_member.spaceId', '=', 'source_person.spaceId')
          .on('source_member.userId', '=', anyUuid(assetAdderIds))
          .on('source_member.showInTimeline', '=', true),
      )
      .innerJoin('shared_space_member as target_member', (join) =>
        join
          .on('target_member.spaceId', '=', input.spaceId)
          .on('target_member.userId', '=', anyUuid(assetAdderIds))
          .on('target_member.sharePersonMetadata', '=', true),
      )
      .select([
        'source_person.id as personId',
        sql<'space-person'>`'space-person'`.as('sourceProfileType'),
        'source_person.id as sourceProfileId',
        'target_member.userId as userId',
        'target_member.role',
        'source_person.type',
        'source_person.updatedAt',
      ])
      .select((eb) => [
        // Only a value someone typed, while its author is a member here who shares person names (#1317). A personal
        // alias never crosses, and an inherited copy is no source, so two spaces cannot keep a stale value alive.
        sql<string>`CASE WHEN "source_person"."nameSource" = 'manual' AND ${authorSharesHere(input.spaceId, sql.ref('source_person.nameSetById'))} THEN COALESCE("source_person"."name", '') ELSE '' END`.as(
          'name',
        ),
        sql<
          string | null
        >`CASE WHEN "source_person"."birthDateSource" = 'manual' AND ${authorSharesHere(input.spaceId, sql.ref('source_person.birthDateSetById'))} THEN "source_person"."birthDate" END`.as(
          'birthDate',
        ),
        sql<string | null>`NULL`.as('species'),
        eb.ref('source_person.faceCount').$castTo<number>().as('supportingFaceCount'),
        sql<boolean>`true`.as('isAssetAdder'),
      ])
      .where('source_person.identityId', '=', input.identityId)
      .where('source_person.spaceId', '!=', input.spaceId)
      .where('source_person.isHidden', '=', false)
      .execute();

    return [...personalCandidates, ...visibleSpaceCandidates];
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async getSpacePersonAssetAdderIds(spaceId: string, personId: string): Promise<string[]> {
    const directRows = await this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('shared_space_asset', (join) =>
        join
          .onRef('shared_space_asset.assetId', '=', 'asset_face.assetId')
          .on('shared_space_asset.spaceId', '=', spaceId),
      )
      .select('shared_space_asset.addedById as userId')
      .distinct()
      .where('shared_space_person_face.personId', '=', personId)
      .where('shared_space_asset.addedById', 'is not', null)
      .execute();

    const libraryRows = await this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .innerJoin('shared_space_library', (join) =>
        join
          .onRef('shared_space_library.libraryId', '=', 'asset.libraryId')
          .on('shared_space_library.spaceId', '=', spaceId),
      )
      .select('shared_space_library.addedById as userId')
      .distinct()
      .where('shared_space_person_face.personId', '=', personId)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('shared_space_library.addedById', 'is not', null)
      .execute();

    const albumRows = await this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .innerJoin('album_asset', 'album_asset.assetId', 'asset.id')
      .innerJoin('shared_space_album', (join) =>
        join
          .onRef('shared_space_album.albumId', '=', 'album_asset.albumId')
          .on('shared_space_album.spaceId', '=', spaceId),
      )
      .innerJoin('album', (j) =>
        j.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
      )
      .select('shared_space_album.addedById as userId')
      .distinct()
      .where('shared_space_person_face.personId', '=', personId)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('shared_space_album.addedById', 'is not', null)
      .execute();

    return [
      ...new Set(
        [...directRows, ...libraryRows, ...albumRows].filter((row) => row.userId).map((row) => row.userId as string),
      ),
    ];
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async getSpaceAssetAdder(spaceId: string, assetId: string): Promise<{ addedById: string | null } | undefined> {
    const directRow = await this.db
      .selectFrom('shared_space_asset')
      .select('addedById')
      .where('spaceId', '=', spaceId)
      .where('assetId', '=', assetId)
      .executeTakeFirst();

    if (directRow?.addedById) {
      return directRow;
    }

    const libraryRow = await this.db
      .selectFrom('shared_space_library')
      .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
      .select('shared_space_library.addedById')
      .where('shared_space_library.spaceId', '=', spaceId)
      .where('asset.id', '=', assetId)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .executeTakeFirst();

    if (libraryRow?.addedById) {
      return libraryRow;
    }

    const albumRow = await this.db
      .selectFrom('shared_space_album')
      .innerJoin('album', (join) =>
        join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
      )
      .innerJoin('album_asset', 'album_asset.albumId', 'shared_space_album.albumId')
      .innerJoin('asset', 'asset.id', 'album_asset.assetId')
      .select('shared_space_album.addedById')
      .where('shared_space_album.spaceId', '=', spaceId)
      .where('asset.id', '=', assetId)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .executeTakeFirst();

    return albumRow ?? libraryRow ?? directRow;
  }

  @GenerateSql({ params: [{ cursor: DummyValue.UUID, identityId: DummyValue.UUID, limit: 100 }] })
  getSpacePersonMetadataBackfillPage(input: { cursor?: string; identityId?: string; limit: number }) {
    return this.db
      .selectFrom('shared_space_person')
      .selectAll('shared_space_person')
      .where('identityId', 'is not', null)
      .$if(!!input.identityId, (qb) => qb.where('identityId', '=', input.identityId!))
      .$if(!!input.cursor, (qb) => qb.where('id', '>', input.cursor!))
      .orderBy('id')
      .limit(input.limit)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  getIdentityEvidenceForSpacePerson(
    spaceId: string,
    spacePersonId: string,
    candidateIdentityIds?: string[],
  ): Promise<SpacePersonIdentityEvidence[]> {
    return this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .innerJoin('person', 'person.personGroupId', 'asset_face.personGroupId')
      .innerJoin('person_identity', 'person_identity.personGroupId', 'person.personGroupId')
      .select(['person_identity.identityId', personType().as('type')])
      .select((eb) => eb.fn.count('asset_face.id').$castTo<number>().as('supportingFaceCount'))
      .where('shared_space_person_face.personId', '=', spacePersonId)
      .where((eb) =>
        eb.or([
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .select('shared_space_asset.assetId')
              .whereRef('shared_space_asset.assetId', '=', 'asset_face.assetId')
              .where('shared_space_asset.spaceId', '=', spaceId),
          ),
          eb.exists(
            eb
              .selectFrom('shared_space_library')
              .select('shared_space_library.libraryId')
              .whereRef('shared_space_library.libraryId', '=', 'asset.libraryId')
              .where('shared_space_library.spaceId', '=', spaceId),
          ),
          spaceAlbumAssetExists(eb, {
            correlateAssetId: 'asset_face.assetId',
            scope: { spaceId },
            albumTimelineGate: 'none',
          }),
        ]),
      )
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', 'is', true)
      .where('asset.deletedAt', 'is', null)
      .where('asset.visibility', '=', sql.lit(AssetVisibility.Timeline))
      .$if(!!candidateIdentityIds?.length, (qb) => qb.where('person_identity.identityId', 'in', candidateIdentityIds!))
      .groupBy(['person_identity.identityId', personType()])
      .$castTo<SpacePersonIdentityEvidence>()
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, { name: 'Updated Person' }] })
  updatePerson(id: string, values: Updateable<SharedSpacePersonTable>, db: Kysely<DB> | Transaction<DB> = this.db) {
    return db
      .updateTable('shared_space_person')
      .set(values)
      .where('id', '=', id)
      .returningAll()
      .executeTakeFirstOrThrow();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async deletePerson(id: string) {
    await this.db.deleteFrom('shared_space_person').where('id', '=', id).execute();
  }

  async addPersonFaces(
    values: Insertable<SharedSpacePersonFaceTable>[],
    options?: { skipRecount?: boolean },
    db: Kysely<DB> | Transaction<DB> = this.db,
  ) {
    if (values.length === 0) {
      return [];
    }

    // This INSERT names only shared_space_person_face, but the FK check takes FOR KEY SHARE on each
    // shared_space_person parent, in row order — an invisible deadlock participant against the
    // representativeFaceId SET NULL cascade that a concurrent asset delete drives (#864). Claim the
    // parents in id order first so this agrees with every other writer, and re-drive if it still loses.
    const parentIds = [...new Set(values.map(({ personId }) => personId))].toSorted();

    const insert = async (runner: Kysely<DB> | Transaction<DB>) => {
      await runner
        .selectFrom('shared_space_person')
        .select('id')
        .where('id', 'in', parentIds)
        .orderBy('id')
        .forUpdate()
        .execute();

      return runner
        .insertInto('shared_space_person_face')
        .values(values)
        .onConflict((oc) => oc.doNothing())
        .returningAll()
        .execute();
    };

    // Slice 5 (F10): a caller inside its own transaction (the space-confirm transaction) passes that handle
    // here and must never trigger a second `this.db` acquisition mid-transaction (issue #595) — run directly
    // on it instead of opening a nested retry-wrapped transaction. The deadlock retry only makes sense for
    // the standalone (non-transactional) caller: a caller-supplied transaction that deadlocks aborts as a
    // whole and must be re-driven by ITS caller, not retried in place here.
    const result = db.isTransaction
      ? await insert(db)
      : await retryOnDeadlock(() => this.db.transaction().execute(insert));

    if (!options?.skipRecount && result.length > 0) {
      const personIds = [...new Set(result.map((r) => r.personId))];
      await this.recountPersons(personIds, db);
    }

    return result;
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getPersonAssetIds(personId: string, privateViewer?: PrivateViewer) {
    return this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .select('asset_face.assetId')
      .distinct()
      .where('shared_space_person_face.personId', '=', personId)
      .where(notPrivateWhere(privateViewer))
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
      .where((eb) =>
        eb.or([
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .select('shared_space_asset.assetId')
              .whereRef('shared_space_asset.assetId', '=', 'asset_face.assetId')
              .whereRef('shared_space_asset.spaceId', '=', 'shared_space_person.spaceId'),
          ),
          eb.exists(
            eb
              .selectFrom('shared_space_library')
              .select('shared_space_library.libraryId')
              .whereRef('shared_space_library.libraryId', '=', 'asset.libraryId')
              .whereRef('shared_space_library.spaceId', '=', 'shared_space_person.spaceId'),
          ),
          spaceAlbumAssetExists(eb, {
            correlateAssetId: 'asset_face.assetId',
            scope: { spaceIdRef: 'shared_space_person.spaceId' },
            albumTimelineGate: 'space-tab',
          }),
        ]),
      )
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getFaceIdsForPerson(personId: string): Promise<Array<{ assetFaceId: string }>> {
    return this.db
      .selectFrom('shared_space_person_face')
      .select('assetFaceId')
      .where('personId', '=', personId)
      .execute();
  }

  async reassignPersonFaces(fromPersonId: string, toPersonId: string) {
    await this.db
      .updateTable('shared_space_person_face')
      .set({ personId: toPersonId })
      .where('personId', '=', fromPersonId)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async reassignPersonFacesSafe(fromPersonId: string, toPersonId: string, db: Kysely<DB> | Transaction<DB> = this.db) {
    // Delete faces that already exist on the target to avoid PK violation
    await db
      .deleteFrom('shared_space_person_face')
      .where('personId', '=', fromPersonId)
      .where(
        'assetFaceId',
        'in',
        db.selectFrom('shared_space_person_face').select('assetFaceId').where('personId', '=', toPersonId),
      )
      .execute();

    await db
      .updateTable('shared_space_person_face')
      .set({ personId: toPersonId })
      .where('personId', '=', fromPersonId)
      .execute();
  }

  async mergeSpacePersonProfile(
    input: {
      sourcePersonId: string;
      targetPersonId: string;
    },
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<void> {
    await this.reassignPersonFacesSafe(input.sourcePersonId, input.targetPersonId, db);

    const sourceAliases = await db
      .selectFrom('shared_space_person_alias')
      .selectAll()
      .where('personId', '=', input.sourcePersonId)
      .execute();

    for (const alias of sourceAliases) {
      await db
        .insertInto('shared_space_person_alias')
        .values({ personId: input.targetPersonId, userId: alias.userId, alias: alias.alias })
        .onConflict((oc) => oc.doNothing())
        .execute();
    }

    await db.deleteFrom('shared_space_person_alias').where('personId', '=', input.sourcePersonId).execute();

    // D1: move this space-person's verdicts to the survivor before deleting the source row.
    await retargetVerdictSpacePersonId(db, input.sourcePersonId, input.targetPersonId);

    const [deleteResult] = await db.deleteFrom('shared_space_person').where('id', '=', input.sourcePersonId).execute();
    if (Number(deleteResult.numDeletedRows ?? 0) === 0) {
      throw new Error('Space person profile not found');
    }
    await this.recountPersons([input.targetPersonId], db);
  }

  async lockSpacePeopleForMerge(personIds: string[], db: Kysely<DB> | Transaction<DB> = this.db): Promise<void> {
    if (personIds.length === 0) {
      return;
    }

    const rows = await db
      .selectFrom('shared_space_person')
      .select('id')
      .where('id', 'in', [...new Set(personIds)].toSorted())
      .orderBy('id')
      .forUpdate()
      .execute();
    if (rows.length !== new Set(personIds).size) {
      throw new Error('Space person profile not found');
    }
  }

  async updateSpacePersonIdentity(
    input: {
      personId: string;
      identityId: string;
    },
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<void> {
    await db
      .updateTable('shared_space_person')
      .set({ identityId: input.identityId })
      .where('id', '=', input.personId)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async getFirstFaceIdForPerson(personId: string): Promise<string | null> {
    const result = await this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('face_search', 'face_search.faceId', 'shared_space_person_face.assetFaceId')
      .select('shared_space_person_face.assetFaceId')
      .where('shared_space_person_face.personId', '=', personId)
      .limit(1)
      .executeTakeFirst();
    return result?.assetFaceId ?? null;
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async isSpacePersonRepresentativeFaceValid(
    personId: string,
    faceId: string,
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<boolean> {
    const row = await db
      .selectFrom('shared_space_person_face')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .select('asset_face.id')
      .where('shared_space_person_face.personId', '=', personId)
      .where('asset_face.id', '=', faceId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
      .where((eb) =>
        eb.or([
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .select('shared_space_asset.assetId')
              .whereRef('shared_space_asset.assetId', '=', 'asset_face.assetId')
              .whereRef('shared_space_asset.spaceId', '=', 'shared_space_person.spaceId'),
          ),
          eb.exists(
            eb
              .selectFrom('shared_space_library')
              .select('shared_space_library.libraryId')
              .whereRef('shared_space_library.libraryId', '=', 'asset.libraryId')
              .whereRef('shared_space_library.spaceId', '=', 'shared_space_person.spaceId'),
          ),
          spaceAlbumAssetExists(eb, {
            correlateAssetId: 'asset_face.assetId',
            scope: { spaceIdRef: 'shared_space_person.spaceId' },
            albumTimelineGate: 'none',
          }),
        ]),
      )
      .executeTakeFirst();
    return !!row;
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async getFirstValidRepresentativeFaceForPerson(
    personId: string,
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<string | null> {
    const row = await db
      .selectFrom('shared_space_person_face')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .select('asset_face.id')
      .where('shared_space_person_face.personId', '=', personId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
      .where((eb) =>
        eb.or([
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .select('shared_space_asset.assetId')
              .whereRef('shared_space_asset.assetId', '=', 'asset_face.assetId')
              .whereRef('shared_space_asset.spaceId', '=', 'shared_space_person.spaceId'),
          ),
          eb.exists(
            eb
              .selectFrom('shared_space_library')
              .select('shared_space_library.libraryId')
              .whereRef('shared_space_library.libraryId', '=', 'asset.libraryId')
              .whereRef('shared_space_library.spaceId', '=', 'shared_space_person.spaceId'),
          ),
          spaceAlbumAssetExists(eb, {
            correlateAssetId: 'asset_face.assetId',
            scope: { spaceIdRef: 'shared_space_person.spaceId' },
            albumTimelineGate: 'none',
          }),
        ]),
      )
      .orderBy('asset.fileCreatedAt', 'desc')
      .orderBy('asset_face.id')
      .executeTakeFirst();
    return row?.id ?? null;
  }

  async repairInvalidRepresentativeFaces(spaceId: string, db: Kysely<DB> | Transaction<DB> = this.db): Promise<void> {
    const people = await getWrongSpacePersonCovers(db, { spaceId });
    // The recount repairs the covers, with its lock order and deadlock retry.
    await this.recountPersons(
      people.map(({ id }) => id),
      db,
    );
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async repairOrphanedRepresentativeFaces(spaceId: string, db: Kysely<DB> | Transaction<DB> = this.db) {
    await db
      .updateTable('shared_space_person')
      .set((eb) => ({
        representativeFaceId: eb
          .selectFrom('shared_space_person_face')
          .innerJoin('face_search', 'face_search.faceId', 'shared_space_person_face.assetFaceId')
          .select('shared_space_person_face.assetFaceId')
          .whereRef('shared_space_person_face.personId', '=', 'shared_space_person.id')
          .limit(1),
      }))
      .where('shared_space_person.spaceId', '=', spaceId)
      .where('shared_space_person.representativeFaceId', 'is', null)
      .where('shared_space_person.representativeFaceSource', '=', 'auto')
      .where((eb) =>
        eb.exists(
          eb
            .selectFrom('shared_space_person_face')
            .whereRef('shared_space_person_face.personId', '=', 'shared_space_person.id'),
        ),
      )
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  @Chunked({ paramIndex: 1, mergeFn: () => {} })
  async removePersonFacesByAssetIds(spaceId: string, assetIds: string[]) {
    const assetFaceSubquery = this.db
      .selectFrom('asset_face')
      .select('asset_face.id')
      .where('asset_face.assetId', 'in', assetIds);

    const spacePersonSubquery = this.db
      .selectFrom('shared_space_person')
      .select('shared_space_person.id')
      .where('shared_space_person.spaceId', '=', spaceId);

    const affectedPersonIds = await this.db
      .selectFrom('shared_space_person_face')
      .select('personId')
      .distinct()
      .where('assetFaceId', 'in', assetFaceSubquery)
      .where('personId', 'in', spacePersonSubquery)
      .execute();

    // Reached from unlinkLibrary / AlbumDelete / AlbumAssetsRemove — during the unmap itself. The
    // asset_face cascade deletes these same junction rows, so the two can cycle (#864). A single
    // statement is its own transaction, so re-running it is all the recovery needed.
    await retryOnDeadlock(() =>
      this.db
        .deleteFrom('shared_space_person_face')
        .where('assetFaceId', 'in', assetFaceSubquery)
        .where('personId', 'in', spacePersonSubquery)
        .execute(),
    );

    if (affectedPersonIds.length > 0) {
      await this.recountPersons(affectedPersonIds.map((r) => r.personId));
    }
  }

  /**
  Spec §6.4 (Slice 4): detach one face from one space person. Unlike the two bulk removals
  above, this is the single-pair primitive the DELETE route uses.
  
  Deletes ONLY the `shared_space_person_face` projection row. Whether the face's
  `face_identity_face` link goes too is the service's call (`detachFaceFromSpacePerson`, §6.4
  revised): that link is the face's GLOBAL identity, shared by every space (§5.1).
  
  Must recount (F-32): `addPersonFaces` recounts on the way in, so a detach that skips this
  leaves `faceCount`/`assetCount` overstated — columns the people-list ordering index and the
  `minimumFaceCount` filters both read, so drift here silently reorders and hides people.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async removePersonFace(
    personId: string,
    assetFaceId: string,
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<void> {
    const result = await db
      .deleteFrom('shared_space_person_face')
      .where('personId', '=', personId)
      .where('assetFaceId', '=', assetFaceId)
      .executeTakeFirst();

    if (Number(result.numDeletedRows ?? 0n) > 0) {
      await this.recountPersons([personId], db);
    }
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async removePersonFacesByLibrary(spaceId: string, libraryId: string) {
    const albumPath = { correlateAssetId: 'asset.id', scope: { spaceId }, albumTimelineGate: 'none' } as const;
    const assetFaceSubquery = this.db
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .select('asset_face.id')
      .where('asset.libraryId', '=', libraryId)
      // A photo still in the space directly or through a linked album keeps its faces, as in
      // getAssetIdsWithoutOtherSpacePath. No library arm: an asset belongs to one library, the one being unlinked.
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .whereRef('shared_space_asset.assetId', '=', 'asset.id')
              .where('shared_space_asset.spaceId', '=', spaceId),
          ),
        ),
      )
      // The two album arms stay separate conditions: under one NOT (a OR b) Postgres cannot plan anti-joins, and
      // checks a large library photo by photo.
      .where((eb) => eb.not(linkedAlbumAssetExists(eb, albumPath)))
      .where((eb) => eb.not(spaceContributedAssetExists(eb, albumPath)));

    const spacePersonSubquery = this.db
      .selectFrom('shared_space_person')
      .select('shared_space_person.id')
      .where('shared_space_person.spaceId', '=', spaceId);

    const affectedPersonIds = await this.db
      .selectFrom('shared_space_person_face')
      .select('personId')
      .distinct()
      .where('assetFaceId', 'in', assetFaceSubquery)
      .where('personId', 'in', spacePersonSubquery)
      .execute();

    // Reached from unlinkLibrary, during the unmap itself. The asset_face cascade deletes these same
    // junction rows, so the two can cycle (#864). A single statement is its own transaction, so
    // re-running it is all the recovery needed.
    await retryOnDeadlock(() =>
      this.db
        .deleteFrom('shared_space_person_face')
        .where('assetFaceId', 'in', assetFaceSubquery)
        .where('personId', 'in', spacePersonSubquery)
        .execute(),
    );

    if (affectedPersonIds.length > 0) {
      await this.recountPersons(affectedPersonIds.map((r) => r.personId));
    }
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async getAlbumAssetIdsWithoutOtherSpacePath(spaceId: string, albumId: string): Promise<string[]> {
    // NB: arms are hand-rolled (not routed through spaceAlbumAssetExists) because the outer query
    // already selects from album_asset; the helper joins its OWN unaliased album_asset and a bare
    // correlateAssetId would resolve to the helper's join (a self-match returning every row).
    const rows = await this.db
      .selectFrom('album_asset')
      .select('album_asset.assetId')
      .where('album_asset.albumId', '=', albumId)
      // Not directly added to the space.
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .whereRef('shared_space_asset.assetId', '=', 'album_asset.assetId')
              .where('shared_space_asset.spaceId', '=', spaceId),
          ),
        ),
      )
      // Not reachable via ANOTHER linked album's own contents (album_asset), excluding this album.
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('shared_space_album')
              .innerJoin('album', (join) =>
                join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
              )
              .innerJoin('album_asset as other', 'other.albumId', 'shared_space_album.albumId')
              .whereRef('other.assetId', '=', 'album_asset.assetId')
              .where('shared_space_album.spaceId', '=', spaceId)
              .where('shared_space_album.albumId', '!=', albumId),
          ),
        ),
      )
      // Not reachable via ANOTHER linked album's cross-owner contributions (album_space_asset, #764),
      // excluding this album — the arm the read layer unions but this anti-join previously omitted.
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('shared_space_album')
              .innerJoin('album', (join) =>
                join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
              )
              .innerJoin('album_space_asset', (join) =>
                join
                  .onRef('album_space_asset.albumId', '=', 'shared_space_album.albumId')
                  .onRef('album_space_asset.spaceId', '=', 'shared_space_album.spaceId'),
              )
              .whereRef('album_space_asset.assetId', '=', 'album_asset.assetId')
              .where('shared_space_album.spaceId', '=', spaceId)
              .where('shared_space_album.albumId', '!=', albumId),
          ),
        ),
      )
      // Not reachable via a linked library.
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('shared_space_library')
              .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
              .whereRef('asset.id', '=', 'album_asset.assetId')
              .where('shared_space_library.spaceId', '=', spaceId),
          ),
        ),
      )
      .execute();

    // #752 F1 (launch review): the severed album's CONTRIBUTED memberships (album_space_asset) are
    // candidates too — an asset whose only space path was a contribution into this album must be
    // swept, or its projected faces outlive the link. Same four anti-join retention arms as above.
    // CRITICAL: the outer MUST be aliased `as cand` and every arm correlated on `cand.assetId` — the
    // method's own header documents the self-correlation footgun (the album_asset outer is why the arms
    // are hand-rolled), and here the third arm itself joins album_space_asset (as `otherContribution`),
    // so an unaliased outer `album_space_asset.assetId` correlation is ambiguous / self-matches.
    const contributedRows = await this.db
      .selectFrom('album_space_asset as cand')
      .select('cand.assetId')
      .where('cand.albumId', '=', albumId)
      .where('cand.spaceId', '=', spaceId)
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .whereRef('shared_space_asset.assetId', '=', 'cand.assetId')
              .where('shared_space_asset.spaceId', '=', spaceId),
          ),
        ),
      )
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('shared_space_album')
              .innerJoin('album', (join) =>
                join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
              )
              .innerJoin('album_asset as other', 'other.albumId', 'shared_space_album.albumId')
              .whereRef('other.assetId', '=', 'cand.assetId')
              .where('shared_space_album.spaceId', '=', spaceId)
              .where('shared_space_album.albumId', '!=', albumId),
          ),
        ),
      )
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('shared_space_album')
              .innerJoin('album', (join) =>
                join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
              )
              .innerJoin('album_space_asset as otherContribution', (join) =>
                join
                  .onRef('otherContribution.albumId', '=', 'shared_space_album.albumId')
                  .onRef('otherContribution.spaceId', '=', 'shared_space_album.spaceId'),
              )
              .whereRef('otherContribution.assetId', '=', 'cand.assetId')
              .where('shared_space_album.spaceId', '=', spaceId)
              .where('shared_space_album.albumId', '!=', albumId),
          ),
        ),
      )
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('shared_space_library')
              .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
              .whereRef('asset.id', '=', 'cand.assetId')
              .where('shared_space_library.spaceId', '=', spaceId),
          ),
        ),
      )
      .execute();

    return [...new Set([...rows, ...contributedRows].map((r) => r.assetId))];
  }

  // Per-asset analogue of getAlbumAssetIdsWithoutOtherSpacePath. Call AFTER the album_asset
  // rows for the removed assets are deleted, so "any linked album" already excludes the album
  // they were removed from. Returns the subset of assetIds with NO remaining space path.
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  @ChunkedArray({ paramIndex: 1 })
  async getAssetIdsWithoutOtherSpacePath(spaceId: string, assetIds: string[]): Promise<string[]> {
    if (assetIds.length === 0) {
      return [];
    }
    const rows = await this.db
      .selectFrom('asset')
      .select('asset.id')
      .where('asset.id', 'in', assetIds)
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .whereRef('shared_space_asset.assetId', '=', 'asset.id')
              .where('shared_space_asset.spaceId', '=', spaceId),
          ),
        ),
      )
      // Album path — BOTH the album owner's own album_asset rows AND cross-owner album_space_asset
      // contributions (#764), via the canonical scope helper. Every read/visibility surface unions
      // both arms; routing retention through the same helper keeps them in agreement. Omitting the
      // contributed arm sweeps faces for assets still visible in the space via a contribution.
      .where((eb) =>
        eb.not(
          spaceAlbumAssetExists(eb, { correlateAssetId: 'asset.id', scope: { spaceId }, albumTimelineGate: 'none' }),
        ),
      )
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('shared_space_library')
              .innerJoin('asset as libAsset', 'libAsset.libraryId', 'shared_space_library.libraryId')
              .whereRef('libAsset.id', '=', 'asset.id')
              .where('shared_space_library.spaceId', '=', spaceId),
          ),
        ),
      )
      .execute();
    return rows.map((r) => r.id);
  }

  // L6: candidate assetIds for the stale-face sweep — every asset currently referenced by a
  // shared_space_person_face row for this space's persons. Feed the result into
  // getAssetIdsWithoutOtherSpacePath to find which of them have no remaining space path (a
  // path removed outside the service — cascade delete, or a failed fire-and-forget job — never
  // ran the synchronous removePersonFacesByAssetIds cleanup that unlinkAlbum/removeMember do).
  @GenerateSql({ params: [DummyValue.UUID] })
  async getSpacePersonFaceAssetIds(spaceId: string): Promise<string[]> {
    const rows = await this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .select('asset_face.assetId')
      .distinct()
      .where('shared_space_person.spaceId', '=', spaceId)
      .execute();
    return rows.map((r) => r.assetId);
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async deleteOrphanedPersons(spaceId: string) {
    // onAssetDelete runs this immediately after recountPersons, so protecting only the recount
    // just moves the deadlock victim onto this DELETE (#864). Same treatment: resolve the orphans
    // and claim them in id order first, so this agrees on a lock order with every other writer,
    // then re-drive if the representativeFaceId cascade still picks us as the victim.
    await retryOnDeadlock(() =>
      this.db.transaction().execute(async (trx) => {
        const orphans = await trx
          .selectFrom('shared_space_person')
          .select('id')
          .where('spaceId', '=', spaceId)
          .where(hasNoFaces)
          .orderBy('id')
          .forUpdate()
          .execute();

        if (orphans.length === 0) {
          return;
        }

        await trx
          .deleteFrom('shared_space_person')
          .where(
            'id',
            'in',
            orphans.map(({ id }) => id),
          )
          // re-checked under the claim: a person that gained a face must not be deleted
          .where(hasNoFaces)
          .execute();
      }),
    );
  }

  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  async deleteOrphanedPersonsByIds(spaceId: string, personIds: string[]): Promise<void> {
    if (personIds.length === 0) {
      return;
    }

    // Same claim-then-delete ordering as deleteOrphanedPersons (#864).
    await retryOnDeadlock(() =>
      this.db.transaction().execute(async (trx) => {
        const orphans = await trx
          .selectFrom('shared_space_person')
          .select('id')
          .where('spaceId', '=', spaceId)
          .where('id', 'in', [...new Set(personIds)].toSorted())
          .where(hasNoFaces)
          .orderBy('id')
          .forUpdate()
          .execute();

        if (orphans.length === 0) {
          return;
        }

        await trx
          .deleteFrom('shared_space_person')
          .where(
            'id',
            'in',
            orphans.map(({ id }) => id),
          )
          .where(hasNoFaces)
          .execute();
      }),
    );
  }

  @GenerateSql({ params: [] })
  async deleteAllOrphanedPersons() {
    await this.db.deleteFrom('shared_space_person').where(hasNoFaces).execute();
  }

  @GenerateSql({ params: [] })
  async deleteAllPersonFaces(options: { excludePets?: boolean } = {}) {
    await this.db
      .deleteFrom('shared_space_person_face')
      // shared_space_person_face has no type of its own (personId + assetFaceId only), so the
      // pet exclusion has to go through the parent person. Human recognition resets wipe space
      // people to rebuild them; the pet copies are not theirs to destroy (F1).
      .$if(!!options.excludePets, (qb) =>
        qb.where('personId', 'not in', (eb) =>
          eb.selectFrom('shared_space_person').select('shared_space_person.id').where('type', '=', 'pet'),
        ),
      )
      .execute();
  }

  @GenerateSql({ params: [] })
  async deleteAllPersons(options: { excludePets?: boolean } = {}) {
    await this.db
      .deleteFrom('shared_space_person')
      .$if(!!options.excludePets, (qb) => qb.where('type', '!=', 'pet'))
      .execute();
  }

  @GenerateSql({ params: [] })
  async deleteAllPets() {
    // Mirror PetFaceRepository.deleteAllPets() for the shared-space copies: a pet-detection
    // reset must clear propagated pet people from every space's People view too. Deleting the
    // shared_space_person row cascades to its shared_space_person_face and _alias children, so
    // only pet-typed rows are removed and human people are left untouched.
    await this.db.deleteFrom('shared_space_person').where('type', '=', 'pet').execute();
  }

  @GenerateSql({ params: [[DummyValue.UUID]] })
  async recountPersons(personIds: string[], db: Kysely<DB> | Transaction<DB> = this.db) {
    if (personIds.length === 0) {
      return;
    }

    // A multi-row UPDATE takes its row locks in scan order, and the planner may pick a different
    // scan (so a different order) per connection.  Concurrent AssetDelete/face-match workers
    // recounting overlapping people therefore deadlocked against each other (#864).  Claim the
    // rows sorted by id first so every caller agrees on one global lock order.  The claim only
    // holds for the enclosing transaction, so open one when the caller did not supply it.
    if (db.isTransaction) {
      // A deadlock aborts the caller's entire transaction, so retrying inside it would only raise
      // "current transaction is aborted". Surfacing it lets the caller re-drive its own transaction.
      return this.recountPersonsLocked(personIds, db);
    }

    // Ordering the claim removes recount-vs-recount cycles but cannot remove every cycle: deleting
    // an asset makes Postgres lock these same rows to satisfy the representativeFaceId ON DELETE
    // SET NULL cascade, in face-deletion order, so a recount can still be picked as the victim.
    // Measured on the library-unmap repro at ~8.7k assets: 418 recount failures without this.
    return retryOnDeadlock(() => db.transaction().execute((trx) => this.recountPersonsLocked(personIds, trx)));
  }

  private async recountPersonsLocked(personIds: string[], db: Kysely<DB> | Transaction<DB>) {
    // Mirrors lockSpacePeopleForMerge, except a missing person is not an error here: a
    // concurrent worker may legitimately have deleted an orphaned person before we recount it.
    await db
      .selectFrom('shared_space_person')
      .select('id')
      .where('id', 'in', [...new Set(personIds)].toSorted())
      .orderBy('id')
      .forUpdate()
      .execute();

    await db
      .updateTable('shared_space_person')
      .set((eb) => ({
        faceCount: eb
          .selectFrom('shared_space_person_face')
          .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
          .innerJoin('asset', 'asset.id', 'asset_face.assetId')
          .where('asset_face.deletedAt', 'is', null)
          .where('asset_face.isVisible', 'is', true)
          .where('asset.deletedAt', 'is', null)
          .where('asset.visibility', '=', sql.lit(AssetVisibility.Timeline))
          .select((eb2) => eb2.fn.countAll().$castTo<number>().as('count'))
          .whereRef('shared_space_person_face.personId', '=', 'shared_space_person.id'),
        assetCount: eb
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
          .whereRef('shared_space_person_face.personId', '=', 'shared_space_person.id'),
      }))
      .where('id', 'in', personIds)
      .execute();

    await repairSpacePersonCovers(db, personIds);
  }

  // ==========================================
  // Shared Space Person Alias CRUD
  // ==========================================

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  getAlias(personId: string, userId: string) {
    return this.db
      .selectFrom('shared_space_person_alias')
      .selectAll()
      .where('personId', '=', personId)
      .where('userId', '=', userId)
      .executeTakeFirst();
  }

  upsertAlias(values: Insertable<SharedSpacePersonAliasTable>) {
    return this.db
      .insertInto('shared_space_person_alias')
      .values(values)
      .onConflict((oc) => oc.columns(['personId', 'userId']).doUpdateSet((eb) => ({ alias: eb.ref('excluded.alias') })))
      .returningAll()
      .executeTakeFirstOrThrow();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async deleteAlias(personId: string, userId: string) {
    await this.db
      .deleteFrom('shared_space_person_alias')
      .where('personId', '=', personId)
      .where('userId', '=', userId)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  getAliasesBySpaceAndUser(spaceId: string, userId: string) {
    return this.db
      .selectFrom('shared_space_person_alias')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_alias.personId')
      .where('shared_space_person.spaceId', '=', spaceId)
      .where('shared_space_person_alias.userId', '=', userId)
      .selectAll('shared_space_person_alias')
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async migrateAliases(fromPersonId: string, toPersonId: string) {
    // Get aliases from the source person
    const sourceAliases = await this.db
      .selectFrom('shared_space_person_alias')
      .selectAll()
      .where('personId', '=', fromPersonId)
      .execute();

    for (const alias of sourceAliases) {
      await this.db
        .insertInto('shared_space_person_alias')
        .values({ personId: toPersonId, userId: alias.userId, alias: alias.alias })
        .onConflict((oc) => oc.doNothing())
        .execute();
    }

    // Delete source aliases
    await this.db.deleteFrom('shared_space_person_alias').where('personId', '=', fromPersonId).execute();
  }

  // ==========================================
  // Face Matching Queries
  // ==========================================

  @GenerateSql({
    params: [DummyValue.UUID, DummyValue.VECTOR, { maxDistance: 0.6, numResults: 1 }],
  })
  findClosestSpacePerson(
    spaceId: string,
    embedding: string,
    options: { maxDistance: number; numResults: number; excludePersonIds?: string[]; type?: string },
  ): Promise<SpacePersonMatch[]> {
    return this.db.transaction().execute(async (trx) => {
      await sql`set local vchordrq.probes = ${sql.lit(probes[VectorIndex.Face])}`.execute(trx);
      return await trx
        .with('cte', (qb) =>
          qb
            .selectFrom('shared_space_person')
            .innerJoin('shared_space_person_face', 'shared_space_person_face.personId', 'shared_space_person.id')
            .innerJoin('face_search', 'face_search.faceId', 'shared_space_person_face.assetFaceId')
            .select([
              'shared_space_person.id as personId',
              'shared_space_person.name',
              'shared_space_person.identityId',
              'shared_space_person.type',
              sql<number>`face_search.embedding <=> ${embedding}`.as('distance'),
            ])
            .where('shared_space_person.spaceId', '=', spaceId)
            .$if(!!options.excludePersonIds?.length, (qb) =>
              qb.where('shared_space_person.id', 'not in', options.excludePersonIds!),
            )
            .$if(!!options.type, (qb) => qb.where('shared_space_person.type', '=', options.type!))
            .orderBy('distance')
            .limit(options.numResults),
        )
        .selectFrom('cte')
        .selectAll()
        .where('cte.distance', '<=', options.maxDistance)
        .execute();
    });
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getSpacePersonsWithEmbeddings(spaceId: string, personId?: string): Promise<SpacePersonWithEmbedding[]> {
    return this.db
      .selectFrom('shared_space_person')
      .innerJoin('shared_space_person_face', (join) =>
        join
          .onRef('shared_space_person_face.personId', '=', 'shared_space_person.id')
          .onRef('shared_space_person_face.assetFaceId', '=', 'shared_space_person.representativeFaceId'),
      )
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person.representativeFaceId')
      .innerJoin('face_search', 'face_search.faceId', 'shared_space_person.representativeFaceId')
      .select([
        'shared_space_person.id',
        'shared_space_person.name',
        'shared_space_person.type',
        'shared_space_person.identityId',
        'shared_space_person.isHidden',
        'shared_space_person.faceCount',
        'shared_space_person.representativeFaceId',
        'shared_space_person.representativeFaceSource',
        'shared_space_person.nameSource',
        'shared_space_person.nameSourceProfileType',
        'shared_space_person.nameSourceProfileId',
        'shared_space_person.nameSourceUpdatedAt',
        'shared_space_person.nameSetById',
        'face_search.embedding',
      ])
      .where('shared_space_person.spaceId', '=', spaceId)
      .$if(!!personId, (qb) => qb.where('shared_space_person.id', '=', personId!))
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, 20] })
  getSpacePersonAssignedFaceEmbeddings(spacePersonId: string, limit: number) {
    return this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('face_search', 'face_search.faceId', 'shared_space_person_face.assetFaceId')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .select('face_search.embedding')
      .where('shared_space_person_face.personId', '=', spacePersonId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', 'is', true)
      .orderBy('shared_space_person_face.assetFaceId', 'asc')
      .limit(limit)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  getAssignedFaceIdsForSpace(spaceId: string, assetFaceIds: string[]) {
    return this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .select('shared_space_person_face.assetFaceId')
      .where('shared_space_person.spaceId', '=', spaceId)
      .where('shared_space_person_face.assetFaceId', '=', anyUuid(assetFaceIds))
      .execute();
  }

  getScannableSpacePeopleWithUnassignedFaces() {
    return this.db
      .with(
        // Per space, not per person: every named person of a space without an unassigned face searched for one.
        (wb) => wb('scannable_spaces').materialized(),
        (db) =>
          db
            .selectFrom('shared_space')
            .select('shared_space.id')
            .where('shared_space.faceRecognitionEnabled', 'is', true)
            .where((eb) =>
              eb.exists(
                eb
                  .selectFrom('asset_face')
                  .innerJoin('asset', 'asset.id', 'asset_face.assetId')
                  .innerJoin('face_search', 'face_search.faceId', 'asset_face.id')
                  .select('asset_face.id')
                  .where('asset.deletedAt', 'is', null)
                  .where('asset_face.personGroupId', 'is', null)
                  .where('asset_face.deletedAt', 'is', null)
                  .where('asset_face.isVisible', 'is', true)
                  .where('asset_face.sourceType', '=', SourceType.MachineLearning)
                  .where((eb) => spaceVisibilityGate(eb))
                  .where((eb) =>
                    eb.not(
                      eb.exists(
                        eb
                          .selectFrom('shared_space_person_face')
                          .innerJoin('shared_space_person as assigned_person', (join) =>
                            join
                              .onRef('assigned_person.id', '=', 'shared_space_person_face.personId')
                              .onRef('assigned_person.spaceId', '=', 'shared_space.id'),
                          )
                          .select('shared_space_person_face.assetFaceId')
                          .whereRef('shared_space_person_face.assetFaceId', '=', 'asset_face.id'),
                      ),
                    ),
                  )
                  // All THREE space access paths (direct / linked library / linked album +
                  // cross-owner contributions) via the canonical helper.
                  .where((eb) =>
                    eb.or(
                      spaceAssetPathBranches(eb, {
                        correlateAssetId: 'asset.id',
                        correlateLibraryId: 'asset.libraryId',
                        scope: { spaceIdRef: 'shared_space.id' },
                        albumTimelineGate: 'none',
                      }),
                    ),
                  ),
              ),
            ),
      )
      .selectFrom('shared_space_person')
      .innerJoin('scannable_spaces', 'scannable_spaces.id', 'shared_space_person.spaceId')
      .select(['shared_space_person.id', 'shared_space_person.spaceId'])
      .where(sql`BTRIM("shared_space_person"."name")`, '<>', '')
      .where('shared_space_person.isHidden', 'is', false)
      .where('shared_space_person.type', '=', 'person')
      .stream();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getAssetFacesForMatching(assetId: string): Promise<AssetFaceForMatching[]> {
    return this.db
      .selectFrom('asset_face')
      .leftJoin('face_search', 'face_search.faceId', 'asset_face.id')
      .leftJoin('person', 'person.personGroupId', 'asset_face.personGroupId')
      .leftJoin('face_identity_face', 'face_identity_face.assetFaceId', 'asset_face.id')
      .select([
        'asset_face.id',
        'asset_face.assetId',
        'asset_face.personGroupId as personId',
        'face_identity_face.identityId',
        personType().as('type'),
        'face_search.embedding',
      ])
      .where('asset_face.assetId', '=', assetId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', 'is', true)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async isAssetInSpace(spaceId: string, assetId: string): Promise<boolean> {
    const result = await this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
          .select('shared_space_asset.assetId as id')
          .where('shared_space_asset.spaceId', '=', spaceId)
          .where('shared_space_asset.assetId', '=', assetId)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
              .select('asset.id')
              .where('shared_space_library.spaceId', '=', spaceId)
              .where('asset.id', '=', assetId)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities),
          )
          .union(
            this.db
              .selectFrom('shared_space_album')
              .innerJoin('album', (j) =>
                j.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
              )
              .innerJoin('album_asset', 'album_asset.albumId', 'shared_space_album.albumId')
              .innerJoin('asset', 'asset.id', 'album_asset.assetId')
              .select('asset.id')
              .where('shared_space_album.spaceId', '=', spaceId)
              .where('asset.id', '=', assetId)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities),
          )
          .union(
            this.db
              .selectFrom('asset')
              .select('asset.id')
              .where('asset.id', '=', assetId)
              // Cross-owner contributions (#764) live in album_space_asset, not album_asset. Every
              // read/timeline surface unions them via the scope helper, so this surface must too.
              .where((eb) =>
                spaceContributedAssetExists(eb, {
                  correlateAssetId: 'asset.id',
                  scope: { spaceId },
                  albumTimelineGate: 'none',
                }),
              )
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities),
          )
          .as('combined'),
      )
      .select('combined.id')
      .limit(1)
      .executeTakeFirst();
    return !!result;
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async isFaceInSpace(spaceId: string, faceId: string): Promise<boolean> {
    const result = await this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
          .innerJoin('asset_face', 'asset_face.assetId', 'shared_space_asset.assetId')
          .select('asset_face.id')
          .where('shared_space_asset.spaceId', '=', spaceId)
          .where('asset_face.id', '=', faceId)
          .where('asset_face.deletedAt', 'is', null)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where((eb) => spaceVisibilityGate(eb))
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
              .innerJoin('asset_face', 'asset_face.assetId', 'asset.id')
              .select('asset_face.id')
              .where('shared_space_library.spaceId', '=', spaceId)
              .where('asset_face.id', '=', faceId)
              .where('asset_face.deletedAt', 'is', null)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where((eb) => spaceVisibilityGate(eb)),
          )
          .union(
            this.db
              .selectFrom('shared_space_album')
              .innerJoin('album', (join) =>
                join.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
              )
              .innerJoin('album_asset', 'album_asset.albumId', 'shared_space_album.albumId')
              .innerJoin('asset', 'asset.id', 'album_asset.assetId')
              .innerJoin('asset_face', 'asset_face.assetId', 'asset.id')
              .select('asset_face.id')
              .where('shared_space_album.spaceId', '=', spaceId)
              .where('asset_face.id', '=', faceId)
              .where('asset_face.deletedAt', 'is', null)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where((eb) => spaceVisibilityGate(eb))
              .where('shared_space_album.showInTimeline', '=', true),
          )
          .as('combined'),
      )
      .select('combined.id')
      .limit(1)
      .executeTakeFirst();
    return !!result;
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  async getAssetIdForFace(faceId: string): Promise<string | null> {
    const result = await this.db
      .selectFrom('asset_face')
      .select('assetId')
      .where('id', '=', faceId)
      .where('deletedAt', 'is', null)
      .executeTakeFirst();
    return result?.assetId ?? null;
  }

  @GenerateSql({ params: [DummyValue.UUID, { limit: DummyValue.NUMBER, afterAssetId: DummyValue.UUID }] })
  getAssetIdsInSpacePage(spaceId: string, options?: { limit?: number; afterAssetId?: string }) {
    const limit = options?.limit ?? 1000;
    const afterAssetId = options?.afterAssetId;
    const combined = this.db
      .selectFrom('shared_space_asset')
      .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
      .select('shared_space_asset.assetId as id')
      .where('shared_space_asset.spaceId', '=', spaceId)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
      .union(
        this.db
          .selectFrom('shared_space_library')
          .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
          .select('asset.id')
          .where('shared_space_library.spaceId', '=', spaceId)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities),
      )
      .union(
        this.db
          .selectFrom('asset')
          .select('asset.id')
          // Album path: owner album_asset + cross-owner album_space_asset contributions (#764).
          // Face membership is NOT gated by showInTimeline, so the reconcile re-projects every album
          // asset's faces — matching the retention helper's union so projection and retention agree.
          .where((eb) =>
            spaceAlbumAssetExists(eb, { correlateAssetId: 'asset.id', scope: { spaceId }, albumTimelineGate: 'none' }),
          )
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities),
      )
      .as('combined');

    return this.db
      .selectFrom(combined)
      .select('combined.id as assetId')
      .$if(!!afterAssetId, (qb) => qb.where('combined.id', '>', afterAssetId!))
      .orderBy('combined.id', 'asc')
      .limit(limit)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getAssetIdsInSpace(spaceId: string) {
    return this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('asset', 'asset.id', 'shared_space_asset.assetId')
          .select('shared_space_asset.assetId as id')
          .where('shared_space_asset.spaceId', '=', spaceId)
          .where('asset.deletedAt', 'is', null)
          .where('asset.isOffline', '=', false)
          .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
              .select('asset.id')
              .where('shared_space_library.spaceId', '=', spaceId)
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where('asset.visibility', 'in', visibleSpaceAssetVisibilities),
          )
          .as('combined'),
      )
      .select('combined.id as assetId')
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getSpaceIdsForAsset(assetId: string) {
    return this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('shared_space', 'shared_space.id', 'shared_space_asset.spaceId')
          .select('shared_space_asset.spaceId')
          .where('shared_space_asset.assetId', '=', assetId)
          .where('shared_space.faceRecognitionEnabled', '=', true)
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('asset', 'asset.libraryId', 'shared_space_library.libraryId')
              .innerJoin('shared_space', 'shared_space.id', 'shared_space_library.spaceId')
              .select('shared_space_library.spaceId')
              .where('asset.id', '=', assetId)
              .where('shared_space.faceRecognitionEnabled', '=', true),
          )
          .union(
            this.db
              .selectFrom('shared_space_album')
              .innerJoin('album', (j) =>
                j.onRef('album.id', '=', 'shared_space_album.albumId').on('album.deletedAt', 'is', null),
              )
              .innerJoin('album_asset', 'album_asset.albumId', 'shared_space_album.albumId')
              .innerJoin('shared_space', 'shared_space.id', 'shared_space_album.spaceId')
              .select('shared_space_album.spaceId')
              .where('album_asset.assetId', '=', assetId)
              .where('shared_space.faceRecognitionEnabled', '=', true),
          )
          .as('combined'),
      )
      .select('combined.spaceId')
      .execute();
  }

  /** Every (space, photo) pair whose face matching depends on one of these faces, for spaces with recognition on. */
  @GenerateSql({ params: [[DummyValue.UUID]] })
  getFaceMatchTargets(assetFaceIds: string[]): Promise<{ spaceId: string; assetId: string }[]> {
    return this.db
      .selectFrom('asset')
      .innerJoin('shared_space', (join) => join.on('shared_space.faceRecognitionEnabled', '=', true))
      .select(['shared_space.id as spaceId', 'asset.id as assetId'])
      .where('asset.id', 'in', (eb) =>
        eb.selectFrom('asset_face').select('asset_face.assetId').where('asset_face.id', '=', anyUuid(assetFaceIds)),
      )
      .where('asset.visibility', 'in', visibleSpaceAssetVisibilities)
      .where((eb) =>
        eb.or([
          eb.exists(
            eb
              .selectFrom('shared_space_asset')
              .whereRef('shared_space_asset.assetId', '=', 'asset.id')
              .whereRef('shared_space_asset.spaceId', '=', 'shared_space.id'),
          ),
          eb.exists(
            eb
              .selectFrom('shared_space_library')
              .whereRef('shared_space_library.libraryId', '=', 'asset.libraryId')
              .whereRef('shared_space_library.spaceId', '=', 'shared_space.id'),
          ),
          spaceAlbumAssetExists(eb, {
            correlateAssetId: 'asset.id',
            scope: { spaceIdRef: 'shared_space.id' },
            albumTimelineGate: 'none',
          }),
        ]),
      )
      .execute();
  }

  /**
  Returns the (spaceId, personId) pairs for every shared-space person face that references
  an asset_face belonging to the given asset.  Must be called BEFORE the asset row is deleted
  (i.e. before the asset → asset_face → shared_space_person_face cascade runs).
  */
  @GenerateSql({ params: [DummyValue.UUID] })
  getSpacePersonsForAsset(assetId: string) {
    return this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .select(['shared_space_person.spaceId', 'shared_space_person_face.personId'])
      .distinct()
      .where('asset_face.assetId', '=', assetId)
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async isPersonFaceAssigned(assetFaceId: string, spaceId: string): Promise<boolean> {
    const result = await this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .select('shared_space_person_face.assetFaceId')
      .where('shared_space_person_face.assetFaceId', '=', assetFaceId)
      .where('shared_space_person.spaceId', '=', spaceId)
      .limit(1)
      .executeTakeFirst();
    return !!result;
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  getPersonFaceAssignmentsForSpace(assetFaceId: string, spaceId: string): Promise<SpaceFaceAssignment[]> {
    return this.db
      .selectFrom('shared_space_person_face')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .select(['shared_space_person_face.personId', 'shared_space_person.identityId', 'shared_space_person.type'])
      .where('shared_space_person_face.assetFaceId', '=', assetFaceId)
      .where('shared_space_person.spaceId', '=', spaceId)
      .orderBy('shared_space_person_face.personId')
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async removePersonFaceAssignmentsForSpaceFace(
    spaceId: string,
    assetFaceId: string,
    db: Kysely<DB> | Transaction<DB> = this.db,
  ): Promise<string[]> {
    const assignments = await db
      .selectFrom('shared_space_person_face')
      .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
      .select('shared_space_person_face.personId')
      .where('shared_space_person_face.assetFaceId', '=', assetFaceId)
      .where('shared_space_person.spaceId', '=', spaceId)
      .orderBy('shared_space_person_face.personId')
      .execute();
    const personIds = assignments.map(({ personId }) => personId);

    if (personIds.length === 0) {
      return [];
    }

    await db
      .deleteFrom('shared_space_person_face')
      .where('assetFaceId', '=', assetFaceId)
      .where('personId', 'in', personIds)
      .execute();

    return personIds;
  }

  /**
  Spec §6.6 (Slice 6, Task 3): every space person, in EVERY space (not scoped to one, unlike
  `removePersonFaceAssignmentsForSpaceFace` above) currently holding `assetFaceId`. The caller
  hard-deletes an editor-drawn face row after this; the `ON DELETE CASCADE` on
  `shared_space_person_face.assetFaceId` removes the projection rows for free but does NOT
  recount, so the caller must snapshot the affected person ids here first and recount itself.
  */
  @GenerateSql({ params: [DummyValue.UUID] })
  async getPersonIdsHoldingFace(assetFaceId: string, db: Kysely<DB> | Transaction<DB> = this.db): Promise<string[]> {
    const rows = await db
      .selectFrom('shared_space_person_face')
      .select('personId')
      .where('assetFaceId', '=', assetFaceId)
      .execute();
    return rows.map(({ personId }) => personId);
  }

  /**
  Spec §6.1 (Slice 3): every live, visible face on `assetId`, joined to the space person
  holding it in THIS space, if any — a face held by a person in a DIFFERENT space reads as
  unassigned here.
  
  That scoping has to happen INSIDE the join, in the derived table below, not as a condition on
  a second join hanging off an unscoped `shared_space_person_face`: the projection table is
  per-space, so joining it directly emits one row per space that named the face, and the
  `shared_space_person.spaceId` condition then merely NULLs the other spaces' columns instead of
  dropping their rows. The read must be one row per face — the editor's panel keys its `{#each}`
  on the face id, and Svelte aborts the render on a duplicate key, so a face named in two spaces
  used to leave the panel spinning for good (#992 field report).
  
  The hidden-person exclusions mirror `FacePersonVerdictRepository.isFaceAssignableInSpace`
  exactly (owner `person.isHidden`) plus the space-projection exclusion the asset detail read
  already applies (`shared_space_person.isHidden`, matching `asset.service.ts:135`) — so an
  editor can never attach a face this list would not show them (F-8/F-9, F-12).
  
  Reachability of `assetId` itself in `spaceId` is NOT re-checked here: the caller
  (`SharedSpaceService.getSpaceAssetFaces`) asserts that separately via `isAssetInSpace`
  before calling this, so a read of an asset that has left the space never reaches here.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async getAssetFacesForSpace(spaceId: string, assetId: string): Promise<SpaceAssetFace[]> {
    const rows = await this.db
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .leftJoin('person', 'person.personGroupId', 'asset_face.personGroupId')
      .leftJoin('asset_face_creator', 'asset_face_creator.assetFaceId', 'asset_face.id')
      // Hoisted above the derived join below on purpose: `reviewableAssetVisibility` takes an
      // ExpressionBuilder over `DB` itself, and the aliased subquery widens that to `DB & {
      // space_person }`. Where a predicate sits in the chain has no effect on the SQL.
      .where((eb) => reviewableAssetVisibility(eb))
      .leftJoin(
        (eb) =>
          eb
            .selectFrom('shared_space_person_face')
            .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
            .select([
              'shared_space_person_face.assetFaceId',
              'shared_space_person.id',
              'shared_space_person.name',
              'shared_space_person.isHidden',
            ])
            .where('shared_space_person.spaceId', '=', spaceId)
            .as('space_person'),
        (join) => join.onRef('space_person.assetFaceId', '=', 'asset_face.id'),
      )
      .select([
        'asset_face.id',
        'asset_face.boundingBoxX1',
        'asset_face.boundingBoxY1',
        'asset_face.boundingBoxX2',
        'asset_face.boundingBoxY2',
        'asset_face.imageWidth',
        'asset_face.imageHeight',
        'asset_face_creator.userId as createdBy',
        'space_person.id as spacePersonId',
        'space_person.name as spacePersonName',
      ])
      .where('asset_face.assetId', '=', assetId)
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', '=', true)
      .where('asset.deletedAt', 'is', null)
      .where('asset.isOffline', '=', false)
      .where((eb) => eb.or([eb('person.personGroupId', 'is', null), eb('person.isHidden', '=', false)]))
      .where((eb) => eb.or([eb('space_person.id', 'is', null), eb('space_person.isHidden', '=', false)]))
      .orderBy('asset_face.id')
      .execute();

    return rows.map(({ createdBy, ...row }) => ({ ...row, isEditorDrawn: createdBy !== null }));
  }

  @GenerateSql({ params: [DummyValue.UUID] })
  getPetFacesForAsset(assetId: string): Promise<PetFaceForMatching[]> {
    return this.db
      .selectFrom('asset_face')
      .innerJoin('person', 'person.personGroupId', 'asset_face.personGroupId')
      .select([
        'asset_face.id',
        'asset_face.assetId',
        'asset_face.personGroupId as personId',
        personIdentityId().as('identityId'),
        personType().as('type'),
      ])
      .where('asset_face.assetId', '=', assetId)
      .where('asset_face.deletedAt', 'is', null)
      .where(personIsPet())
      .execute();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  findSpacePersonByLinkedPersonId(spaceId: string, personId: string) {
    return this.db
      .selectFrom('shared_space_person')
      .innerJoin('shared_space_person_face', 'shared_space_person_face.personId', 'shared_space_person.id')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .selectAll('shared_space_person')
      .where('shared_space_person.spaceId', '=', spaceId)
      .where('asset_face.personGroupId', '=', personId)
      .limit(1)
      .executeTakeFirst();
  }

  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  async findSpacePersonsByLinkedPersonIds(spaceId: string, personIds: string[]) {
    if (personIds.length === 0) {
      return new Map<string, LinkedSpacePerson>();
    }

    const results = await this.db
      .selectFrom('shared_space_person')
      .innerJoin('shared_space_person_face', 'shared_space_person_face.personId', 'shared_space_person.id')
      .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
      .select([
        'shared_space_person.id',
        'shared_space_person.name',
        'shared_space_person.isHidden',
        'shared_space_person.birthDate',
        'shared_space_person.updatedAt',
        'shared_space_person.type',
        'asset_face.personGroupId as personId',
      ])
      .where('shared_space_person.spaceId', '=', spaceId)
      .where('asset_face.personGroupId', 'in', personIds)
      .groupBy([
        'shared_space_person.id',
        'shared_space_person.name',
        'shared_space_person.isHidden',
        'shared_space_person.birthDate',
        'shared_space_person.updatedAt',
        'shared_space_person.type',
        'asset_face.personGroupId',
      ])
      .execute();

    const map = new Map<string, LinkedSpacePerson>();
    for (const row of results) {
      if (row.personId) {
        map.set(row.personId, {
          id: row.id,
          isHidden: row.isHidden,
          name: row.name,
          birthDate: row.birthDate,
          updatedAt: row.updatedAt,
          type: row.type,
        });
      }
    }
    return map;
  }

  // With no space context the caller is on a personal surface (/photos), which only resolves
  // `space-person:` tokens from spaces shown on the viewer's timeline. When the asset is in several of
  // the viewer's spaces, prefer one of those, so the Info panel's person chip filters by a person
  // /photos can honour (#1115). The id tie-break keeps the pick stable.
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async findSpaceForAssetAndUser(assetId: string, userId: string) {
    return this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_asset.spaceId')
          .innerJoin('asset', (join) =>
            join.onRef('asset.id', '=', 'shared_space_asset.assetId').on('asset.deletedAt', 'is', null),
          )
          .select(['shared_space_asset.spaceId', 'shared_space_member.showInTimeline'])
          .where('shared_space_asset.assetId', '=', assetId)
          .where('shared_space_member.userId', '=', userId)
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_library.spaceId')
              .innerJoin('asset', (join) =>
                join
                  .onRef('asset.libraryId', '=', 'shared_space_library.libraryId')
                  .on('asset.id', '=', assetId)
                  .on('asset.deletedAt', 'is', null)
                  .on('asset.isOffline', '=', false),
              )
              .select(['shared_space_library.spaceId', 'shared_space_member.showInTimeline'])
              .where('shared_space_member.userId', '=', userId),
          )
          // The linked-album arm, which must exist here because it exists in
          // `checkSpaceEditAccess`: every path that grants an edit has to resolve to the space that
          // granted it, or the edit is made through a space the response never names — the face
          // affordances switch themselves off (`resolvedSpaceId`) and the owner's activity feed
          // loses the attribution row. Routed through `spaceAlbumAssetExists` rather than a
          // hand-rolled join so this arm cannot drift from the album scoping every other surface
          // uses; that helper covers cross-owner contributions (#764) in the same predicate.
          .union(
            this.db
              .selectFrom('shared_space_member')
              .innerJoin('asset', (join) => join.on('asset.id', '=', assetId).on('asset.deletedAt', 'is', null))
              .select(['shared_space_member.spaceId', 'shared_space_member.showInTimeline'])
              .where('shared_space_member.userId', '=', userId)
              .where((eb) =>
                spaceAlbumAssetExists(eb, {
                  correlateAssetId: 'asset.id',
                  scope: { spaceIdRef: 'shared_space_member.spaceId' },
                  // 'none', matching `checkSpaceEditAccess`: the two must agree on which album
                  // arm grants an edit, or the edit resolves to a space the response never names.
                  albumTimelineGate: 'none',
                }),
              ),
          )
          .as('combined'),
      )
      .select('combined.spaceId')
      .orderBy('combined.showInTimeline', 'desc')
      .orderBy('combined.spaceId', 'asc')
      .limit(1)
      .executeTakeFirst();
  }

  /**
  True when the asset's owner turned off **Share person names** in a space through which `viewerId` has the asset, as a
  member or before they left it (#917). Asks every such space, not only the one `findSpaceForAssetAndUser` picks, so the
  owner's choice does not depend on that pick.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async isUploaderWithholdingNames(assetId: string, viewerId: string): Promise<boolean> {
    const inViewerSpace: SpacePathBranchOptions = {
      correlateAssetId: 'asset.id',
      correlateLibraryId: 'asset.libraryId',
      scope: { spaceIdRef: 'shared_space_member.spaceId' },
      albumTimelineGate: 'none',
    };
    const row = await this.db
      .selectFrom('asset')
      // the viewer's own membership
      .innerJoin('shared_space_member', (join) => join.on('shared_space_member.userId', '=', viewerId))
      .select('shared_space_member.spaceId')
      .where('asset.id', '=', assetId)
      .where((eb) =>
        eb.or([
          eb.exists(
            eb
              .selectFrom('shared_space_member as uploader')
              .select('uploader.userId')
              .whereRef('uploader.spaceId', '=', 'shared_space_member.spaceId')
              .whereRef('uploader.userId', '=', 'asset.ownerId')
              .where('uploader.sharePersonMetadata', '=', false),
          ),
          eb.exists(
            eb
              .selectFrom('shared_space_withheld_names as former')
              .select('former.userId')
              .whereRef('former.spaceId', '=', 'shared_space_member.spaceId')
              .whereRef('former.userId', '=', 'asset.ownerId'),
          ),
        ]),
      )
      .where((eb) => eb.or(spaceAssetPathBranches(eb, inViewerSpace)))
      .limit(1)
      .executeTakeFirst();
    return !!row;
  }

  /**
  Expand a set of asset ids to include every other (non-deleted) asset that
  shares a stack with any of them. Assets with no stack map to themselves.
  Used to keep shared-space membership stack-atomic: adding/removing any
  member of a stack must add/remove the whole stack, otherwise a stack child
  can end up contributed to a space while its collapse-primary is not — the
  asset then counts toward the space but never renders in the (stack-collapsed)
  timeline. See discussion #751.
  */
  async getStackedAssetIds(assetIds: string[], visibilities?: AssetVisibility[]): Promise<string[]> {
    if (assetIds.length === 0) {
      return [];
    }

    const rows = await this.db
      .selectFrom('asset')
      .select('asset.id')
      .where('asset.deletedAt', 'is', null)
      .$if(!!visibilities && visibilities.length > 0, (qb) => qb.where('asset.visibility', 'in', visibilities!))
      .where((eb) =>
        eb.or([
          eb('asset.id', 'in', assetIds),
          eb(
            'asset.stackId',
            'in',
            eb
              .selectFrom('asset as seed')
              .select('seed.stackId')
              .where('seed.id', 'in', assetIds)
              .where('seed.stackId', 'is not', null),
          ),
        ]),
      )
      .execute();

    return rows.map((row) => row.id);
  }
}
