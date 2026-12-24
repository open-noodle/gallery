import { sql, type ExpressionBuilder, type Kysely, type ReferenceExpression } from 'kysely';
import { chunk } from 'lodash-es';
import {
  Chunked,
  ChunkedArray,
  ChunkedSet,
  DATABASE_PARAMETER_CHUNK_SIZE,
  DummyValue,
  GenerateSql,
} from 'src/decorators.js';
import { AlbumUserRole, AssetVisibility, SharedSpaceRole, UserStatus } from 'src/enum.js';
import { notifyOwnersOfSuperAdministratorChange } from 'src/gallery/utils/super-administrator-notification.js';
import { DB } from 'src/schema/index.js';
import type { SuperAdministratorAuditDetails } from 'src/schema/tables/super-administrator.table.js';
import { withDefaultVisibility } from 'src/utils/database.js';
import {
  sharedWithViewer,
  spaceAlbumAssetExists,
  spaceAssetPathBranches,
  spaceVisibilityGate,
  spaceVisibleAssetVisibilities,
} from 'src/utils/shared-space-album-scope.js';

// Fork access checks, mounted on AccessRepository next to upstream's inner classes (spaceAlbum, spaceAsset,
// galleryPerson, sharedSpace) so upstream's classes keep only upstream methods. The grants built on them live in
// src/gallery/utils/access-grants.ts.

// The space asset checks name every id six times: by id and by live photo video, in each of three branches.
const SPACE_ASSET_CHUNK_SIZE = Math.floor(DATABASE_PARAMETER_CHUNK_SIZE / 6);

export class SpaceAlbumAccess {
  constructor(private db: Kysely<DB>) {}

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 1 })
  async checkSpaceLinkedAlbumAccess(userId: string, albumIds: Set<string>) {
    if (albumIds.size === 0) {
      return new Set<string>();
    }

    return this.db
      .selectFrom('album')
      .select('album.id')
      .distinct()
      .innerJoin('shared_space_album', 'shared_space_album.albumId', 'album.id')
      .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_album.spaceId')
      .where('album.id', 'in', [...albumIds])
      .where('album.deletedAt', 'is', null)
      .where('shared_space_member.userId', '=', userId)
      .where('shared_space_member.role', 'in', [SharedSpaceRole.Owner, SharedSpaceRole.Editor])
      .execute()
      .then((albums) => new Set(albums.map((album) => album.id)));
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 1 })
  async checkSpaceLinkedAlbumReadAccess(userId: string, albumIds: Set<string>) {
    if (albumIds.size === 0) {
      return new Set<string>();
    }

    return this.db
      .selectFrom('album')
      .select('album.id')
      .distinct()
      .innerJoin('shared_space_album', 'shared_space_album.albumId', 'album.id')
      .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_album.spaceId')
      .where('album.id', 'in', [...albumIds])
      .where('album.deletedAt', 'is', null)
      .where('shared_space_member.userId', '=', userId)
      .execute()
      .then((albums) => new Set(albums.map((album) => album.id)));
  }
}

export class SpaceAssetAccess {
  constructor(private db: Kysely<DB>) {}

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 1, chunkSize: SPACE_ASSET_CHUNK_SIZE })
  async checkSpaceAccess(userId: string, assetIds: Set<string>) {
    if (assetIds.size === 0) {
      return new Set<string>();
    }

    return this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_asset.spaceId')
          .innerJoin('asset', (join) =>
            join.onRef('asset.id', '=', 'shared_space_asset.assetId').on('asset.deletedAt', 'is', null),
          )
          .select(['asset.id', 'asset.livePhotoVideoId'])
          .where('shared_space_member.userId', '=', userId)
          .where((eb) => spaceVisibilityGate(eb))
          .where((eb) =>
            eb.or([eb('asset.id', 'in', [...assetIds]), eb('asset.livePhotoVideoId', 'in', [...assetIds])]),
          )
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_library.spaceId')
              .innerJoin('asset', (join) =>
                join
                  .onRef('asset.libraryId', '=', 'shared_space_library.libraryId')
                  .on('asset.deletedAt', 'is', null)
                  .on('asset.isOffline', '=', false),
              )
              .select(['asset.id', 'asset.livePhotoVideoId'])
              .where('shared_space_member.userId', '=', userId)
              .where((eb) => spaceVisibilityGate(eb))
              .where((eb) =>
                eb.or([eb('asset.id', 'in', [...assetIds]), eb('asset.livePhotoVideoId', 'in', [...assetIds])]),
              ),
          )
          .union(
            this.db
              .selectFrom('asset')
              .select(['asset.id', 'asset.livePhotoVideoId'])
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where((eb) => spaceVisibilityGate(eb))
              .where((eb) =>
                eb.or([eb('asset.id', 'in', [...assetIds]), eb('asset.livePhotoVideoId', 'in', [...assetIds])]),
              )
              // A linked album's own rows, or a contribution made through that same space (#764).
              .where((eb) =>
                spaceAlbumAssetExists(eb, {
                  correlateAssetId: 'asset.id',
                  scope: { memberUserId: userId },
                  albumTimelineGate: 'none',
                }),
              ),
          )
          .as('combined'),
      )
      .select(['combined.id', 'combined.livePhotoVideoId'])
      .execute()
      .then((assets) => {
        const allowedIds = new Set<string>();
        for (const asset of assets) {
          if (asset.id && assetIds.has(asset.id)) {
            allowedIds.add(asset.id);
          }
          if (asset.livePhotoVideoId && assetIds.has(asset.livePhotoVideoId)) {
            allowedIds.add(asset.livePhotoVideoId);
          }
        }
        return allowedIds;
      });
  }

  /**
  A stack is readable when every photo StackRepository.getById returns for it (live, default visibilities)
  is readable through a space, so the stack never hands out a photo the member cannot see.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 1 })
  async checkSpaceStackAccess(userId: string, stackIds: Set<string>) {
    if (stackIds.size === 0) {
      return new Set<string>();
    }

    const assets = await this.db
      .selectFrom('asset')
      .select(['asset.id', 'asset.stackId'])
      .where('asset.stackId', 'in', [...stackIds])
      .where('asset.deletedAt', 'is', null)
      .$call(withDefaultVisibility)
      .execute();
    const readable = await this.checkSpaceAccess(userId, new Set(assets.map((asset) => asset.id)));

    const allowed = new Set<string>();
    const denied = new Set<string>();
    for (const { id, stackId } of assets) {
      if (stackId) {
        (readable.has(id) ? allowed : denied).add(stackId);
      }
    }
    return allowed.difference(denied);
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 2, chunkSize: SPACE_ASSET_CHUNK_SIZE })
  async checkSpaceAccessForSpace(userId: string, spaceId: string, assetIds: Set<string>) {
    if (assetIds.size === 0) {
      return new Set<string>();
    }

    return this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_asset.spaceId')
          .innerJoin('asset', (join) =>
            join.onRef('asset.id', '=', 'shared_space_asset.assetId').on('asset.deletedAt', 'is', null),
          )
          .select(['asset.id', 'asset.livePhotoVideoId'])
          .where('shared_space_member.userId', '=', userId)
          .where('shared_space_asset.spaceId', '=', spaceId)
          .where((eb) => spaceVisibilityGate(eb))
          .where((eb) =>
            eb.or([eb('asset.id', 'in', [...assetIds]), eb('asset.livePhotoVideoId', 'in', [...assetIds])]),
          )
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_library.spaceId')
              .innerJoin('asset', (join) =>
                join
                  .onRef('asset.libraryId', '=', 'shared_space_library.libraryId')
                  .on('asset.deletedAt', 'is', null)
                  .on('asset.isOffline', '=', false),
              )
              .select(['asset.id', 'asset.livePhotoVideoId'])
              .where('shared_space_member.userId', '=', userId)
              .where('shared_space_library.spaceId', '=', spaceId)
              .where((eb) => spaceVisibilityGate(eb))
              .where((eb) =>
                eb.or([eb('asset.id', 'in', [...assetIds]), eb('asset.livePhotoVideoId', 'in', [...assetIds])]),
              ),
          )
          .union(
            this.db
              .selectFrom('asset')
              .select(['asset.id', 'asset.livePhotoVideoId'])
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where((eb) => spaceVisibilityGate(eb))
              .where((eb) =>
                eb.or([eb('asset.id', 'in', [...assetIds]), eb('asset.livePhotoVideoId', 'in', [...assetIds])]),
              )
              // A linked album's own rows, or a contribution made through that same space (#764).
              .where((eb) =>
                spaceAlbumAssetExists(eb, {
                  correlateAssetId: 'asset.id',
                  scope: { memberUserId: userId, spaceId },
                  albumTimelineGate: 'none',
                }),
              ),
          )
          .as('combined'),
      )
      .select(['combined.id', 'combined.livePhotoVideoId'])
      .execute()
      .then((assets) => {
        const allowedIds = new Set<string>();
        for (const asset of assets) {
          if (asset.id && assetIds.has(asset.id)) {
            allowedIds.add(asset.id);
          }
          if (asset.livePhotoVideoId && assetIds.has(asset.livePhotoVideoId)) {
            allowedIds.add(asset.livePhotoVideoId);
          }
        }
        return allowedIds;
      });
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 1, chunkSize: SPACE_ASSET_CHUNK_SIZE })
  async checkSpaceEditAccess(userId: string, assetIds: Set<string>) {
    if (assetIds.size === 0) {
      return new Set<string>();
    }

    return this.db
      .selectFrom(
        this.db
          .selectFrom('shared_space_asset')
          .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_asset.spaceId')
          .innerJoin('asset', (join) =>
            join.onRef('asset.id', '=', 'shared_space_asset.assetId').on('asset.deletedAt', 'is', null),
          )
          .select(['asset.id', 'asset.livePhotoVideoId'])
          .where('shared_space_member.userId', '=', userId)
          .where((eb) => spaceVisibilityGate(eb))
          .where((eb) =>
            eb.or([eb('asset.id', 'in', [...assetIds]), eb('asset.livePhotoVideoId', 'in', [...assetIds])]),
          )
          .where('shared_space_member.role', 'in', ['editor', 'owner'])
          .where((eb) =>
            eb.exists(
              eb
                .selectFrom('shared_space_member as owner_member')
                .select(eb.lit(1).as('exists'))
                .whereRef('owner_member.spaceId', '=', 'shared_space_asset.spaceId')
                .whereRef('owner_member.userId', '=', 'asset.ownerId'),
            ),
          )
          .union(
            this.db
              .selectFrom('shared_space_library')
              .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_library.spaceId')
              .innerJoin('asset', (join) =>
                join
                  .onRef('asset.libraryId', '=', 'shared_space_library.libraryId')
                  .on('asset.deletedAt', 'is', null)
                  .on('asset.isOffline', '=', false),
              )
              .select(['asset.id', 'asset.livePhotoVideoId'])
              .where('shared_space_member.userId', '=', userId)
              .where((eb) => spaceVisibilityGate(eb))
              .where((eb) =>
                eb.or([eb('asset.id', 'in', [...assetIds]), eb('asset.livePhotoVideoId', 'in', [...assetIds])]),
              )
              .where('shared_space_member.role', 'in', ['editor', 'owner'])
              .where((eb) =>
                eb.exists(
                  eb
                    .selectFrom('shared_space_member as owner_member')
                    .select(eb.lit(1).as('exists'))
                    .whereRef('owner_member.spaceId', '=', 'shared_space_library.spaceId')
                    .whereRef('owner_member.userId', '=', 'asset.ownerId'),
                ),
              ),
          )
          .union(
            this.db
              .selectFrom('asset')
              .innerJoin('shared_space_member', (join) =>
                join
                  .on('shared_space_member.userId', '=', userId)
                  .on('shared_space_member.role', 'in', [SharedSpaceRole.Editor, SharedSpaceRole.Owner]),
              )
              .select(['asset.id', 'asset.livePhotoVideoId'])
              .where('asset.deletedAt', 'is', null)
              .where('asset.isOffline', '=', false)
              .where((eb) => spaceVisibilityGate(eb))
              .where((eb) =>
                eb.or([eb('asset.id', 'in', [...assetIds]), eb('asset.livePhotoVideoId', 'in', [...assetIds])]),
              )
              // The album leg. `spaceIdRef` correlates the album's space to the actor's OWN membership
              // row, which is what makes the owner-is-member check below bind to the same space (spec
              // §2.4). Gate 'none' on purpose: editability must not follow a timeline display toggle.
              .where((eb) =>
                spaceAlbumAssetExists(eb, {
                  correlateAssetId: 'asset.id',
                  scope: { spaceIdRef: 'shared_space_member.spaceId' },
                  albumTimelineGate: 'none',
                }),
              )
              .where((eb) =>
                eb.exists(
                  eb
                    .selectFrom('shared_space_member as owner_member')
                    .select(eb.lit(1).as('exists'))
                    .whereRef('owner_member.spaceId', '=', 'shared_space_member.spaceId')
                    .whereRef('owner_member.userId', '=', 'asset.ownerId'),
                ),
              ),
          )
          .as('combined'),
      )
      .select(['combined.id', 'combined.livePhotoVideoId'])
      .execute()
      .then((assets) => {
        const allowedIds = new Set<string>();
        for (const asset of assets) {
          if (asset.id && assetIds.has(asset.id)) {
            allowedIds.add(asset.id);
          }
          if (asset.livePhotoVideoId && assetIds.has(asset.livePhotoVideoId)) {
            allowedIds.add(asset.livePhotoVideoId);
          }
        }
        return allowedIds;
      });
  }
}

export class GalleryPersonAccess {
  constructor(private db: Kysely<DB>) {}

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 1 })
  async checkOwnerAccess(userId: string, personGroupIds: Set<string>) {
    if (personGroupIds.size === 0) {
      return new Set<string>();
    }

    return this.db
      .selectFrom('person')
      .select('person.personGroupId')
      .where('person.personGroupId', 'in', [...personGroupIds])
      .where('person.ownerId', '=', userId)
      .execute()
      .then((persons) => new Set(persons.map((person) => person.personGroupId)));
  }

  /**
  Fork (#869 follow-up): read access to a PERSON is granted off any one reachable face, but the person
  thumbnail is a crop of one specific photo — the representative face `person.faceAssetId` points at.
  Returns the subset whose representative face does NOT sit in the Locked Folder; a person with no
  representative face at all has no locked source to leak and stays in the set.
  */
  @GenerateSql({ params: [DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 0 })
  async checkUnlockedThumbnailAccess(personIds: Set<string>) {
    if (personIds.size === 0) {
      return new Set<string>();
    }

    return this.db
      .selectFrom('person')
      .select('person.personGroupId')
      .leftJoin('asset_face', 'asset_face.id', 'person.faceAssetId')
      .leftJoin('asset', 'asset.id', 'asset_face.assetId')
      .where('person.personGroupId', 'in', [...personIds])
      .where((eb) => eb.or([eb('asset.visibility', 'is', null), eb('asset.visibility', '!=', AssetVisibility.Locked)]))
      .execute()
      .then((persons) => new Set(persons.map((person) => person.personGroupId)));
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 1 })
  async checkSharedSpaceAccess(userId: string, personIds: Set<string>) {
    if (personIds.size === 0) {
      return new Set<string>();
    }

    return this.db
      .selectFrom('person')
      .select('person.personGroupId')
      .where('person.personGroupId', 'in', [...personIds])
      .where((eb) =>
        eb.exists(
          eb
            .selectFrom('asset_face')
            .innerJoin('asset', (join) =>
              join
                .onRef('asset.id', '=', 'asset_face.assetId')
                .on('asset.deletedAt', 'is', null)
                // rbac-7 (deny-only widening): widen from Timeline-only to the shareable set
                // (Timeline + Archive) so a person appearing only on Archived space assets — shown in the
                // space people grid via getPersonsBySpaceId — is also granted PersonRead. Never Hidden/Locked.
                .on('asset.visibility', 'in', spaceVisibleAssetVisibilities),
            )
            .whereRef('asset_face.personGroupId', '=', 'person.personGroupId')
            .where('asset_face.deletedAt', 'is', null)
            .where('asset_face.isVisible', 'is', true)
            .where((eb) =>
              eb.or(
                spaceAssetPathBranches(eb, {
                  correlateAssetId: 'asset.id',
                  correlateLibraryId: 'asset.libraryId',
                  scope: { memberUserId: userId },
                  albumTimelineGate: 'none',
                }),
              ),
            ),
        ),
      )
      .execute()
      .then((persons) => new Set(persons.map((person) => person.personGroupId)));
  }

  // Fork RBAC (Slice 3 / M2): checkSharedSpaceAccess above proves PersonRead reachability for ANY
  // space role (including Viewer). Mutating the owner's GLOBAL representative face must be limited
  // to the owner or an Editor/Owner of a space the person is shared through — this mirrors
  // checkSharedSpaceAccess exactly except for the added `memberRole` filter.
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 1 })
  async checkSharedSpaceEditAccess(userId: string, personIds: Set<string>) {
    if (personIds.size === 0) {
      return new Set<string>();
    }

    return this.db
      .selectFrom('person')
      .select('person.personGroupId')
      .where('person.personGroupId', 'in', [...personIds])
      .where((eb) =>
        eb.exists(
          eb
            .selectFrom('asset_face')
            .innerJoin('asset', (join) =>
              join
                .onRef('asset.id', '=', 'asset_face.assetId')
                .on('asset.deletedAt', 'is', null)
                // rbac-7 (deny-only widening): widen from Timeline-only to the shareable set
                // (Timeline + Archive) so a person appearing only on Archived space assets — shown in the
                // space people grid via getPersonsBySpaceId — is also granted PersonRead. Never Hidden/Locked.
                .on('asset.visibility', 'in', spaceVisibleAssetVisibilities),
            )
            .whereRef('asset_face.personGroupId', '=', 'person.personGroupId')
            .where('asset_face.deletedAt', 'is', null)
            .where('asset_face.isVisible', 'is', true)
            // Only a space the person's owner belongs to: the owner's layer is never edited through a space they
            // never joined (the rule linkFaceToSpacePerson and createSpaceAssetFace apply). The alias keeps it apart
            // from the helper's own shared_space_member joins; the cast only widens the builder type for that alias.
            .innerJoin('shared_space_member as owner_membership', (join) =>
              join.onRef('owner_membership.userId', '=', 'person.ownerId'),
            )
            .where((eb) =>
              eb.or(
                spaceAssetPathBranches(eb as unknown as ExpressionBuilder<DB, keyof DB>, {
                  correlateAssetId: 'asset.id',
                  correlateLibraryId: 'asset.libraryId',
                  scope: {
                    memberUserId: userId,
                    memberRole: [SharedSpaceRole.Owner, SharedSpaceRole.Editor],
                    spaceIdRef: 'owner_membership.spaceId' as ReferenceExpression<DB, keyof DB>,
                  },
                  albumTimelineGate: 'none',
                }),
              ),
            ),
        ),
      )
      .execute()
      .then((persons) => new Set(persons.map((person) => person.personGroupId)));
  }
}

export class SharedSpaceAccess {
  constructor(private db: Kysely<DB>) {}

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 1 })
  async checkMemberAccess(userId: string, spaceIds: Set<string>) {
    if (spaceIds.size === 0) {
      return new Set<string>();
    }

    return this.db
      .selectFrom('shared_space_member')
      .select('shared_space_member.spaceId')
      .where('shared_space_member.spaceId', 'in', [...spaceIds])
      .where('shared_space_member.userId', '=', userId)
      .execute()
      .then((rows) => new Set(rows.map((row) => row.spaceId)));
  }

  /** Tags on an asset shared with the user through a space: the non-owned half of TagRepository.getAll. */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 1 })
  async checkTagAccess(userId: string, tagIds: Set<string>) {
    if (tagIds.size === 0) {
      return new Set<string>();
    }

    return this.db
      .selectFrom('tag_asset')
      .innerJoin('asset', 'asset.id', 'tag_asset.assetId')
      .select('tag_asset.tagId')
      .distinct()
      .where('tag_asset.tagId', 'in', [...tagIds])
      .where((eb) => sharedWithViewer(eb, { scope: { memberUserId: userId }, albumTimelineGate: 'none' }))
      .execute()
      .then((rows) => new Set(rows.map((row) => row.tagId)));
  }
}

// Merges the per-chunk id → owner maps of SuperAdministratorAccess.
const ChunkedMap = Chunked({
  paramIndex: 0,
  mergeFn: (maps: Map<string, string>[]) => new Map(maps.flatMap((map) => [...map])),
});

// The cross-user grants of a selected super-administrator (specs/2026-11-22-super-administrator-design.md). Each check
// covers every user's content except Locked assets, and content whose owner is deleted or deactivated. Only
// src/gallery/utils/super-administrator-access.ts calls these, after it has confirmed the caller holds the role.
export class SuperAdministratorAccess {
  constructor(private db: Kysely<DB>) {}

  @GenerateSql({ params: [DummyValue.UUID] })
  async isActive(userId: string) {
    const row = await this.db
      .selectFrom('super_administrator')
      .innerJoin('user', 'user.id', 'super_administrator.userId')
      .select('user.id')
      .where('user.id', '=', userId)
      .where('user.isAdmin', '=', true)
      .where('user.status', '=', UserStatus.Active)
      .where('user.deletedAt', 'is', null)
      .executeTakeFirst();
    return !!row;
  }

  @GenerateSql({ params: [DummyValue.UUID_SET] })
  @ChunkedMap
  async checkAssets(assetIds: Set<string>) {
    if (assetIds.size === 0) {
      return new Map<string, string>();
    }

    const rows = await this.db
      .selectFrom('asset')
      .innerJoin('user as owner', 'owner.id', 'asset.ownerId')
      .select(['asset.id', 'asset.ownerId'])
      .where('asset.id', 'in', [...assetIds])
      .where('asset.visibility', '!=', AssetVisibility.Locked)
      // The motion video of a live photo stays Hidden when its photo is locked.
      .where((eb) =>
        eb.not(
          eb.exists(
            eb
              .selectFrom('asset as still')
              .select('still.id')
              .whereRef('still.livePhotoVideoId', '=', 'asset.id')
              .where('still.visibility', '=', AssetVisibility.Locked),
          ),
        ),
      )
      .where('owner.status', '=', UserStatus.Active)
      .where('owner.deletedAt', 'is', null)
      .execute();
    return new Map(rows.map((row) => [row.id, row.ownerId]));
  }

  @GenerateSql({ params: [DummyValue.UUID_SET] })
  @ChunkedMap
  async checkAlbums(albumIds: Set<string>) {
    if (albumIds.size === 0) {
      return new Map<string, string>();
    }

    const rows = await this.db
      .selectFrom('album')
      .innerJoin('album_user', (join) =>
        join.onRef('album_user.albumId', '=', 'album.id').on('album_user.role', '=', sql.lit(AlbumUserRole.Owner)),
      )
      .innerJoin('user as owner', 'owner.id', 'album_user.userId')
      .select(['album.id', 'album_user.userId as ownerId'])
      .where('album.id', 'in', [...albumIds])
      .where('album.deletedAt', 'is', null)
      .where('owner.status', '=', UserStatus.Active)
      .where('owner.deletedAt', 'is', null)
      .execute();
    return new Map(rows.map((row) => [row.id, row.ownerId]));
  }

  @GenerateSql({ params: [DummyValue.UUID_SET] })
  @ChunkedMap
  async checkUsers(userIds: Set<string>) {
    if (userIds.size === 0) {
      return new Map<string, string>();
    }

    const rows = await this.db
      .selectFrom('user')
      .select('user.id')
      .where('user.id', 'in', [...userIds])
      .where('user.status', '=', UserStatus.Active)
      .where('user.deletedAt', 'is', null)
      .execute();
    return new Map(rows.map((row) => [row.id, row.id]));
  }

  @GenerateSql({ params: [DummyValue.UUID_SET] })
  @ChunkedMap
  async checkSpaces(spaceIds: Set<string>) {
    if (spaceIds.size === 0) {
      return new Map<string, string>();
    }

    const rows = await this.db
      .selectFrom('shared_space')
      .select(['shared_space.id', 'shared_space.createdById'])
      .where('shared_space.id', 'in', [...spaceIds])
      .execute();
    return new Map(rows.map((row) => [row.id, row.createdById]));
  }

  @GenerateSql({ params: [DummyValue.UUID_SET] })
  @ChunkedMap
  async checkStacks(stackIds: Set<string>) {
    if (stackIds.size === 0) {
      return new Map<string, string>();
    }

    const rows = await this.db
      .selectFrom('stack')
      .innerJoin('asset as primary', 'primary.id', 'stack.primaryAssetId')
      .innerJoin('user as owner', 'owner.id', 'stack.ownerId')
      .select(['stack.id', 'stack.ownerId'])
      .where('stack.id', 'in', [...stackIds])
      .where('primary.visibility', '!=', AssetVisibility.Locked)
      .where('owner.status', '=', UserStatus.Active)
      .where('owner.deletedAt', 'is', null)
      .execute();
    return new Map(rows.map((row) => [row.id, row.ownerId]));
  }

  /**
  Records a write that only the super-administrator grant allowed: one entry per target, with the real actor, the
  content owner and the target, and one notification for each owner reached. `details` is shared by every target, or
  built per target when each has its own values before the change. All of it is stored or none, at one `createdAt`.
  */
  async audit(
    actorId: string,
    operation: string,
    targets: Map<string, string | null>,
    details:
      SuperAdministratorAuditDetails | null | ((targetId: string) => SuperAdministratorAuditDetails | null) = null,
  ) {
    if (targets.size === 0) {
      return;
    }
    const detailsFor = typeof details === 'function' ? details : () => details;
    const entries = [...targets].map(([targetId, ownerId]) => ({
      actorId,
      operation,
      targetId,
      ownerId,
      details: detailsFor(targetId),
    }));
    await this.db.transaction().execute(async (trx) => {
      // Five parameters an entry.
      for (const batch of chunk(entries, Math.floor(DATABASE_PARAMETER_CHUNK_SIZE / 5))) {
        await trx.insertInto('super_administrator_activity').values(batch).execute();
      }
      await notifyOwnersOfSuperAdministratorChange(trx, actorId, operation, targets.values());
    });
  }

  /** The user's own tags on the given assets, for the log entry of a tagging. Other people's tags stay private. */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  @ChunkedArray({ paramIndex: 1 })
  async getAssetTags(userId: string, assetIds: Set<string>) {
    if (assetIds.size === 0) {
      return [];
    }
    return this.db
      .selectFrom('tag_asset')
      .innerJoin('tag', 'tag.id', 'tag_asset.tagId')
      .select(['tag_asset.assetId', 'tag_asset.tagId', 'tag.value'])
      .where('tag_asset.assetId', 'in', [...assetIds])
      .where('tag.userId', '=', userId)
      .execute();
  }

  /** What an asset edit can change, read before the edit so the log shows each value before and after. */
  @GenerateSql({ params: [DummyValue.UUID_SET] })
  @ChunkedArray()
  async getAssetValues(assetIds: Set<string>) {
    if (assetIds.size === 0) {
      return [];
    }
    return this.db
      .selectFrom('asset')
      .leftJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
      .select([
        'asset.id',
        'asset.visibility',
        'asset_exif.dateTimeOriginal',
        'asset_exif.timeZone',
        'asset_exif.description',
        'asset_exif.latitude',
        'asset_exif.longitude',
        'asset_exif.rating',
      ])
      .where('asset.id', 'in', [...assetIds])
      .execute();
  }
}
