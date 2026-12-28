import { sql, type ExpressionBuilder, type Kysely, type ReferenceExpression } from 'kysely';
import { ChunkedSet, DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { isPrivate, notPrivateFor, privateUnlocked, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { DB } from 'src/schema/index.js';
import { withDefaultVisibility } from 'src/utils/database.js';
import { asBaseEb } from 'src/utils/shared-link-space-tether.js';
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
  @ChunkedSet({ paramIndex: 1 })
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
  @ChunkedSet({ paramIndex: 2 })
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
  @ChunkedSet({ paramIndex: 1 })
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

/** What the ids of a permission name: the photo itself, one of its files, or one of its faces. */
export type PrivateIdKind = 'asset' | 'assetFile' | 'face';

/** Private mode (specs/2026-12-27-private-mode-design.md, "By-id access narrows in `checkAccess`"). */
export class AssetPrivateAccess {
  constructor(private db: Kysely<DB>) {}

  /** Whether the photo is marked private, for the owner's `isPrivate` field on the asset response. */
  @GenerateSql({ params: [DummyValue.UUID] })
  async isMarked(assetId: string): Promise<boolean> {
    const row = await this.db
      .selectFrom('asset')
      .select((eb) => isPrivate(eb, 'asset.id').as('isPrivate'))
      .where('asset.id', '=', assetId)
      .executeTakeFirst();
    return !!row?.isPrivate;
  }

  /**
  Of `ids`, those already on the individual link that the viewer may see. Link reads leave out every private photo, even
  for its unlocked owner (a visitor is never the owner), so an add checks the stored rows too: the unlocked owner is told
  "duplicate" rather than the insert failing, and anyone else gets the answer a photo they may not share gets.
  */
  @GenerateSql({
    params: [DummyValue.UUID, { userId: DummyValue.UUID, sessionId: DummyValue.UUID }, [DummyValue.UUID]],
  })
  async getLinkAssetIdsSeenBy(sharedLinkId: string, viewer: PrivateViewer | undefined, ids: string[]) {
    if (ids.length === 0) {
      return new Set<string>();
    }
    const rows = await this.db
      .selectFrom('shared_link_asset')
      .innerJoin('asset', 'asset.id', 'shared_link_asset.assetId')
      .select('shared_link_asset.assetId')
      .where('shared_link_asset.sharedLinkId', '=', sharedLinkId)
      .where('shared_link_asset.assetId', 'in', ids)
      .where((eb) => notPrivateFor(eb, viewer))
      .execute();
    return new Set(rows.map(({ assetId }) => assetId));
  }

  /**
  Whether a comment or like may name the photo in the album: it is in the album (what the activity foreign key onto
  `album_asset` accepts) and the viewer may see it. A private photo the viewer may not see answers as one that is not
  in the album.
  */
  @GenerateSql({ params: [{ userId: DummyValue.UUID, sessionId: DummyValue.UUID }, DummyValue.UUID, DummyValue.UUID] })
  async isAlbumPhotoFor(viewer: PrivateViewer | undefined, albumId: string, assetId: string): Promise<boolean> {
    const row = await this.db
      .selectFrom('album_asset')
      .innerJoin('asset', 'asset.id', 'album_asset.assetId')
      .select('album_asset.assetId')
      .where('album_asset.albumId', '=', albumId)
      .where('album_asset.assetId', '=', assetId)
      .where((eb) => notPrivateFor(eb, viewer))
      .executeTakeFirst();
    return !!row;
  }

  /**
  The ids whose photo the viewer may not see: a private photo that is not the viewer's own while their session is
  unlocked (no viewer: every private photo), or a Live Photo video half whose still is such a photo. checkAccess drops
  them from what it grants. Ids of rows that do not exist are not returned; nothing grants those anyway.
  */
  @GenerateSql({ params: [{ userId: DummyValue.UUID, sessionId: DummyValue.UUID }, 'asset', DummyValue.UUID_SET] })
  @ChunkedSet({ paramIndex: 2 })
  async getDeniedIds(viewer: PrivateViewer | undefined, kind: PrivateIdKind, ids: Set<string>) {
    if (ids.size === 0) {
      return new Set<string>();
    }

    const denied = (eb: ExpressionBuilder<DB, 'asset'>) =>
      eb.or([
        eb.not(notPrivateFor(eb, viewer)),
        eb.exists(
          eb
            .selectFrom('asset as still')
            .select(eb.lit(1).as('denied'))
            .whereRef('still.livePhotoVideoId', '=', 'asset.id')
            .where((still) => still.not(notPrivateFor(asBaseEb(still), viewer, 'still.id', 'still.ownerId'))),
        ),
      ]);

    const rows = await (kind === 'asset'
      ? this.db
          .selectFrom('asset')
          .select('asset.id')
          .where('asset.id', 'in', [...ids])
          .where(denied)
          .execute()
      : kind === 'assetFile'
        ? this.db
            .selectFrom('asset_file')
            .innerJoin('asset', 'asset.id', 'asset_file.assetId')
            .select('asset_file.id')
            .where('asset_file.id', 'in', [...ids])
            .where(denied)
            .execute()
        : this.db
            .selectFrom('asset_face')
            .innerJoin('asset', 'asset.id', 'asset_face.assetId')
            .select('asset_face.id')
            .where('asset_face.id', 'in', [...ids])
            .where(denied)
            .execute());
    return new Set(rows.map((row) => row.id));
  }

  /**
  Who may get a websocket push carrying these photos, sent to `userId`: `privateIds` are the private ones (a Live
  Photo video half through its still), and `sessionIds` the user's sessions unlocked for the private ones they own.
  A private photo of someone else is pushed to nobody. With no private photo among `assetIds` it costs one query.
  */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID_SET] })
  async getPrivatePushRecipients(userId: string, assetIds: Set<string>) {
    const privateIds = await this.getDeniedIds(undefined, 'asset', assetIds);
    if (privateIds.size === 0) {
      return { privateIds, ownedIds: new Set<string>(), sessionIds: [] as string[] };
    }

    const [owned, sessions] = await Promise.all([
      this.db
        .selectFrom('asset')
        .select('asset.id')
        .where('asset.id', 'in', [...privateIds])
        .where('asset.ownerId', '=', userId)
        .execute(),
      this.db.selectFrom('session').select('session.id').where('session.userId', '=', userId).execute(),
    ]);
    const ownedIds = new Set(owned.map((row) => row.id));
    if (ownedIds.size === 0 || sessions.length === 0) {
      return { privateIds, ownedIds, sessionIds: [] as string[] };
    }

    const unlocked = (await this.db
      .selectNoFrom((eb) =>
        sessions.map(({ id }, index) => sql<boolean>`${privateUnlocked(asBaseEb(eb), id)}`.as(`s${index}`)),
      )
      .executeTakeFirstOrThrow()) as Record<string, boolean>;
    return {
      privateIds,
      ownedIds,
      sessionIds: sessions.filter((_, index) => unlocked[`s${index}`]).map(({ id }) => id),
    };
  }
}
