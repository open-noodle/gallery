import { BadRequestException, ForbiddenException, Injectable, NotFoundException } from '@nestjs/common';
import { Kysely, Transaction } from 'kysely';
import { AssetFace, SharedSpacePerson } from 'src/database.js';
import { OnEvent, OnJob } from 'src/decorators.js';
import { MapAlbumDto, mapAlbum } from 'src/dtos/album.dto.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import type { FilteredMapMarkerDto } from 'src/dtos/gallery-map.dto.js';
import type { MapMarkerResponseDto } from 'src/dtos/map.dto.js';
import { mapNotification } from 'src/dtos/notification.dto.js';
import {
  PeopleFaceStatisticsResponseDto,
  PersonFacePageQueryDto,
  PersonFacePageResponseDto,
  PersonFaceSuggestionPageQueryDto,
  PersonFaceSuggestionPageResponseDto,
  PersonStatisticsResponseDto,
} from 'src/dtos/person.dto.js';
import {
  SharedSpacePeopleStatisticsResponseDto,
  SharedSpacePersonAliasDto,
  SharedSpacePersonMergeDto,
  SharedSpacePersonResponseDto,
  SharedSpacePersonUpdateDto,
  SpaceAssetFaceResponseDto,
  SpacePeopleQueryDto,
  SpaceRepresentativeFaceUpdateDto,
} from 'src/dtos/shared-space-person.dto.js';
import {
  SHARED_SPACE_ALBUM_FOLDER_NAME_MAX,
  SharedSpaceActivityResponseDto,
  SharedSpaceAlbumFolderCreateDto,
  SharedSpaceAlbumFolderDto,
  SharedSpaceAlbumFolderMoveAlbumDto,
  SharedSpaceAlbumFolderUpdateDto,
  SharedSpaceAlbumLinkUpdateDto,
  SharedSpaceAlbumMemberTimelineDto,
  SharedSpaceAssetAddDto,
  SharedSpaceAssetLinkedAlbumDto,
  SharedSpaceAssetRemoveDto,
  SharedSpaceCreateDto,
  SharedSpaceLibraryLinkDto,
  SharedSpaceLinkedAlbumDto,
  SharedSpaceLinkedLibraryDto,
  SharedSpaceMemberCreateDto,
  SharedSpaceMemberMetadataContributionDto,
  SharedSpaceMemberPreferencesDto,
  SharedSpaceMemberResponseDto,
  SharedSpaceMemberTimelineDto,
  SharedSpaceMemberUpdateDto,
  SharedSpaceResponseDto,
  SharedSpaceTimelineHidePreviewDto,
  SharedSpaceUpdateDto,
} from 'src/dtos/shared-space.dto.js';
import {
  AssetType,
  AssetVisibility,
  CacheControl,
  ImmichWorker,
  JobName,
  JobStatus,
  NotificationLevel,
  NotificationType,
  Permission,
  QueueName,
  SharedSpaceActivityType,
  SharedSpaceRole,
  SourceType,
  SystemMetadataKey,
  UserAvatarColor,
} from 'src/enum.js';
import { requireSpaceShareAccess } from 'src/gallery/utils/access-grants.js';
import { privateAssetHidden, unhiddenAssetIds, withoutPrivateHidden } from 'src/gallery/utils/access-private.js';
import { privateViewer, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { coversHiddenFor, spaceCoverFor } from 'src/gallery/utils/cover-stand-in.js';
import {
  resolveSpaceMemberManagement,
  type ServerMemberPermissionSettings,
  type SpaceMemberPermissionSettings,
} from 'src/gallery/utils/space-member-management.js';
import {
  redactPrivateActivityAssets,
  redactPrivateActivityPeople,
  requireAssetNotPrivateFor,
} from 'src/gallery/utils/space-private.js';
import { frameTimeForPlayer } from 'src/gallery/utils/video-faces.js';
import { AlbumAssetCount } from 'src/repositories/album.repository.js';
import type { ArgOf } from 'src/repositories/event.repository.js';
import { SpaceMergeConflictPair } from 'src/repositories/face-identity.repository.js';
import {
  SHARED_SPACE_ALBUM_FOLDER_MAX_DEPTH,
  visibleSpaceAssetVisibilities,
  type SpaceFaceAssignment,
  type SpacePersonWithEmbedding,
} from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import {
  buildAutomaticReconciliationClaim,
  chooseAutomaticTargetIdentity,
  filterUnambiguousReconciliationClaims,
  type ReconciliationClaim,
} from 'src/services/accessible-identity-reconciliation.js';
import { BaseService } from 'src/services/base.service.js';
import type { JobOf } from 'src/types.js';
import { convertFaceBoxToOriginalImageSpace, getDimensions } from 'src/utils/asset.util.js';
import { retryOnDeadlock } from 'src/utils/database.js';
import { asDateString, asDateTimeString } from 'src/utils/date.js';
import { isSuggestionScanTarget } from 'src/utils/face-repair.js';
import { ImmichMediaResponse } from 'src/utils/file.js';
import { createCrossOwnerMergeAuthorizer } from 'src/utils/merge-policy.js';
import { mimeTypes } from 'src/utils/mime-types.js';
import { isFaceSuggestionEnabled } from 'src/utils/misc.js';
import { transformFaceBoundingBox } from 'src/utils/transform.js';

const ROLE_HIERARCHY: Record<SharedSpaceRole, number> = {
  [SharedSpaceRole.Viewer]: 0,
  [SharedSpaceRole.Editor]: 1,
  [SharedSpaceRole.Owner]: 2,
};

const getSharedSpaceRoleScore = (role: string) => ROLE_HIERARCHY[role as SharedSpaceRole] ?? 0;
const getMetadataSourceScore = (sourceProfileType?: string | null) => (sourceProfileType === 'user-person' ? 1 : 0);

/**
The provenance of a name someone typed into space person `personId` (#1317): the name crosses into another space
only while `authorId` is a member there, so every path that stores a typed name records them.
*/
const typedNameFields = (personId: string, authorId: string) => ({
  nameSource: 'manual' as const,
  nameSourceProfileType: 'space-person' as const,
  nameSourceProfileId: personId,
  nameSourceUpdatedAt: new Date(),
  nameSetById: authorId,
});

/** nameSource collapse precedence: a manually-set name wins over an inherited/auto/empty one. */
const NAME_SOURCE_PRECEDENCE: Record<string, number> = {
  manual: 3,
  inherited: 2,
  auto: 1,
  none: 0,
};
const getNameSourcePrecedence = (nameSource: string) => NAME_SOURCE_PRECEDENCE[nameSource] ?? 0;

// §6.3.1: an owner person and an identity-less space person with the same non-empty name are taken
// to be the same human. Case and surrounding whitespace are not meaningful in a person's name.
const isSamePersonName = (ownerPersonName: string | null | undefined, spacePersonName: string) => {
  const owner = ownerPersonName?.trim().toLocaleLowerCase();
  return !!owner && owner === spacePersonName.trim().toLocaleLowerCase();
};

/** Editors typed two different names for the two people of a space, which says that they are two. */
const isNamedApart = (pair: SpaceMergeConflictPair) =>
  pair.sourceNameSource === 'manual' &&
  pair.targetNameSource === 'manual' &&
  !isSamePersonName(pair.sourceName, pair.targetName);

/**
Upper bound on chained {@link SharedSpaceService.handleSharedSpacePersonDedup} passes for one
space. Each job runs a single pass and re-queues the next; this caps the chain so a pathological
always-reappears bug can't queue passes forever.
*/
export const SHARED_SPACE_DEDUP_MAX_PASSES = 100;

/**
Root is depth 1; the cap is inclusive, so a folder at depth 10 cannot take a child.

Defined in the repository — the writer enforces it under the advisory lock — and re-exported
here, which is where every caller has always imported it from.
*/
export { SHARED_SPACE_ALBUM_FOLDER_MAX_DEPTH } from 'src/repositories/shared-space.repository.js';
/** Bounds the whole-space folder fetch the web client uses to render the tree. */
export const SHARED_SPACE_ALBUM_FOLDER_MAX_PER_SPACE = 500;

/**
The three folder-write rejection messages, in one place.

All three are load-bearing STRINGS, not just copy. The mobile client has no error codes to work
with — `_folderErrorKey` in `mobile/lib/pages/library/spaces/space_albums.page.dart`
substring-matches each of these to choose a specific toast over a generic one, against the
fragments in `mobile/lib/pages/library/spaces/space_album_folder_errors.dart`. Rewording any of
them past its fragment silently downgrades mobile to "something went wrong".

`shared-space.service.spec.ts` asserts each message still contains the fragment mobile looks
for, so that coupling fails a test rather than failing quietly in the app.

The name-conflict message is additionally shared by the optimistic pre-check
({@link SharedSpaceService.assertNoAlbumFolderNameConflict}) and the raced-23505 mapper
({@link SharedSpaceService.withAlbumFolderConstraintsMapped}), so the two 400 paths cannot
drift apart in wording.
*/
export const SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE = 'A folder with that name already exists here';

/** @see SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE — mobile matches on 'nesting is limited to'. */
export const sharedSpaceAlbumFolderDepthMessage = (resultingDepth: number) =>
  `Folder nesting is limited to ${SHARED_SPACE_ALBUM_FOLDER_MAX_DEPTH} levels (this would be ${resultingDepth})`;

/** @see SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE — mobile matches on 'is limited to' plus 'folders'. */
export const SHARED_SPACE_ALBUM_FOLDER_CAP_MESSAGE = `A space is limited to ${SHARED_SPACE_ALBUM_FOLDER_MAX_PER_SPACE} folders`;

/**
Why a promote-on-delete was refused, worded per cause.

The `parent` arm exists because the two collisions need opposite advice. A `sibling` collision is
genuinely at the destination — the user should look there. A `parent` collision is with the
folder being deleted itself, which still holds its unique-index entry while its children are
promoted past it; pointing at "the destination" sends the user to a parent where nothing is
wrong, and the actual fix is to rename the child. The old wording claimed `destination` for both,
and for the nameless raced case too.

Unlike the depth/cap/name-conflict messages, mobile does NOT map these onto a localized string —
`space_album_folder_errors.dart` has no 'Cannot delete:' fragment, so all three surface as the
generic "Unable to delete folder" there. That is a separate gap; the wording still has to be
right for web, which shows the server message verbatim.
*/
export const sharedSpaceAlbumFolderPromotionConflictMessage = (
  name: string,
  reason: 'sibling' | 'parent' | 'unknown',
): string => {
  if (reason === 'parent' && name) {
    return `Cannot delete: "${name}" has the same name as the folder you are deleting. Rename it first`;
  }
  if (reason === 'sibling' && name) {
    return `Cannot delete: "${name}" would collide with a folder that already exists at the destination`;
  }
  return 'Cannot delete: promoting a child folder would collide with an existing folder name';
};

/**
The foreign keys that point AT a folder row. Used by
{@link SharedSpaceService.withAlbumFolderConstraintsMapped} to recognise "the folder was
deleted underneath us" and nothing else.

Keyed on the constraint name rather than on error code 23503 alone, because the same writes
touch other foreign keys: a `shared_space_album` row also references the album and the space,
so a blanket 23503 → "Folder not found" would confidently misreport a concurrently-deleted
album as a missing folder.
*/
const SHARED_SPACE_ALBUM_FOLDER_REFERENCE_CONSTRAINTS = new Set([
  // shared_space_album.folderId -> shared_space_album_folder.id
  'shared_space_album_folderId_fkey',
  // shared_space_album_folder.parentId -> shared_space_album_folder.id (self)
  'shared_space_album_folder_parentId_fkey',
]);

/**
The partial unique indexes that enforce case-insensitive sibling-name uniqueness — the only two
ways a folder write can legitimately raise 23505.

Narrowed by name for the same reason {@link SHARED_SPACE_ALBUM_FOLDER_REFERENCE_CONSTRAINTS} is:
the wrapped operations touch more than these indexes. `linkAlbum` wraps `addAlbum`, whose
transaction also writes `shared_space_album` and `album_space_asset`, so a blanket 23505 →
"A folder with that name already exists here" would report a re-linked album as a folder-name
clash — naming a folder the caller never mentioned.
*/
const SHARED_SPACE_ALBUM_FOLDER_NAME_CONSTRAINTS = new Set([
  'shared_space_album_folder_nested_name_key',
  'shared_space_album_folder_root_name_key',
]);

type SpacePersonMatchResult = {
  id: string;
  identityId?: string | null;
  sourceIdentityId?: string | null;
  type?: string | null;
};

type SharedSpaceIdentityReconciliationClaim = ReconciliationClaim & {
  spacePersonId: string;
  targetIdentityId: string;
  sourceIdentityId: string;
};

type SpacePersonSuggestionScanCandidate = Pick<SharedSpacePerson, 'id' | 'spaceId' | 'name' | 'isHidden' | 'type'>;

type SpacePersonMetadataInheritanceResult = {
  didInherit: boolean;
  suggestionScanCandidate?: SpacePersonSuggestionScanCandidate;
};

@Injectable()
export class SharedSpaceService extends BaseService {
  private sharedSpaceFaceMatchBatchSize = 1000;

  async create(auth: AuthDto, dto: SharedSpaceCreateDto): Promise<SharedSpaceResponseDto> {
    const space = await this.sharedSpaceRepository.create({
      name: dto.name,
      description: dto.description ?? null,
      color: dto.color ?? 'primary',
      createdById: auth.user.id,
    });

    await this.sharedSpaceRepository.addMember({
      spaceId: space.id,
      userId: auth.user.id,
      role: SharedSpaceRole.Owner,
    });

    return {
      ...this.mapSpace(space),
      memberManagement: await this.memberManagementFor(SharedSpaceRole.Owner, space),
    };
  }

  async getAll(auth: AuthDto): Promise<SharedSpaceResponseDto[]> {
    const spaces = await this.sharedSpaceRepository.getAllByUserId(auth.user.id);
    // One config read per call, not per space.
    const { server } = await this.getConfig({ withCache: false });

    const results: SharedSpaceResponseDto[] = [];
    const hiddenCovers = await coversHiddenFor(
      this.accessRepository,
      auth,
      spaces.map((space) => space.thumbnailAssetId),
    );
    // Spaces stay one at a time so a user in many spaces does not take over the connection pool; the reads for
    // one space are independent, so they run side by side, as in get() (#817).
    for (const space of spaces) {
      const [members, { count: assetCount, recentAssets }, albumCount, membership, links] = await Promise.all([
        this.sharedSpaceRepository.getMembers(space.id),
        this.sharedSpaceRepository.getAssetSummary(space.id, undefined, privateViewer(auth)),
        this.sharedSpaceRepository.getLinkedAlbumCount(space.id),
        // Recency badge data
        this.sharedSpaceRepository.getMember(space.id, auth.user.id),
        auth.user.isAdmin ? this.sharedSpaceRepository.getLinkedLibraries(space.id) : undefined,
      ]);
      let newAssetCount: number;
      let lastContributor: { id: string; name: string } | null = null;

      if (membership?.lastViewedAt) {
        newAssetCount = await this.sharedSpaceRepository.getNewAssetCount(
          space.id,
          membership.lastViewedAt,
          privateViewer(auth),
        );
        if (newAssetCount > 0) {
          const contributor = await this.sharedSpaceRepository.getLastContributor(
            space.id,
            membership.lastViewedAt,
            privateViewer(auth),
          );
          lastContributor = contributor ?? null;
        }
      } else {
        newAssetCount = assetCount;
      }

      let linkedLibraries: SharedSpaceLinkedLibraryDto[] | undefined;
      if (links) {
        const libraries = await Promise.all(links.map((link) => this.libraryRepository.get(link.libraryId)));
        linkedLibraries = [];
        for (const [index, link] of links.entries()) {
          const library = libraries[index];
          if (library) {
            linkedLibraries.push({
              libraryId: link.libraryId,
              libraryName: library.name,
              addedById: link.addedById,
              createdAt: (link.createdAt as unknown as Date).toISOString(),
            });
          }
        }
      }

      const recentAssetIds: string[] = [];
      const recentAssetThumbhashes: string[] = [];
      for (const asset of recentAssets) {
        if (!asset.thumbhash) {
          continue;
        }

        recentAssetIds.push(asset.id);
        recentAssetThumbhashes.push(Buffer.from(asset.thumbhash).toString('base64'));
      }

      results.push({
        ...this.mapSpace(space),
        ...spaceCoverFor(space, hiddenCovers, recentAssets),
        memberManagement: await this.memberManagementFor(
          membership?.role as SharedSpaceRole | undefined,
          space,
          server,
        ),
        memberCount: members.length,
        assetCount,
        albumCount,
        recentAssetIds,
        recentAssetThumbhashes,
        members: members.map((m) => this.mapMember(m)),
        newAssetCount,
        lastContributor,
        linkedLibraries,
      });
    }
    return results;
  }

  async get(auth: AuthDto, id: string): Promise<SharedSpaceResponseDto> {
    const membership = await this.requireMembership(auth, id);

    // Independent reads; the asset summary dominates, so run them side by side.
    const [space, members, { count: assetCount, recentAssets }, newAssetCount] = await Promise.all([
      this.sharedSpaceRepository.getById(id),
      this.sharedSpaceRepository.getMembers(id),
      this.sharedSpaceRepository.getAssetSummary(id, undefined, privateViewer(auth)),
      membership.lastViewedAt
        ? this.sharedSpaceRepository.getNewAssetCount(id, membership.lastViewedAt, privateViewer(auth))
        : 0,
    ]);
    if (!space) {
      throw new BadRequestException('Shared space not found');
    }

    // Private mode: a cover the caller can't see is not missing; it stays stored, and they get a stand-in.
    const hiddenCovers = await coversHiddenFor(this.accessRepository, auth, [space.thumbnailAssetId]);
    let { thumbnailAssetId } = space;
    if (thumbnailAssetId && !hiddenCovers.has(thumbnailAssetId)) {
      const activeIds = new Set(recentAssets.map((a) => a.id));
      if (assetCount === 0 || (assetCount <= activeIds.size && !activeIds.has(thumbnailAssetId))) {
        thumbnailAssetId = null;
        await this.sharedSpaceRepository.update(id, { thumbnailAssetId: null });
      }
    }

    let hasPets: boolean | undefined;
    if (space.faceRecognitionEnabled) {
      hasPets = await this.sharedSpaceRepository.hasPetsBySpaceId(id, privateViewer(auth));
    }

    let linkedLibraries: SharedSpaceLinkedLibraryDto[] | undefined;
    if (auth.user.isAdmin) {
      const links = await this.sharedSpaceRepository.getLinkedLibraries(space.id);
      linkedLibraries = [];
      for (const link of links) {
        const library = await this.libraryRepository.get(link.libraryId);
        if (library) {
          linkedLibraries.push({
            libraryId: link.libraryId,
            libraryName: library.name,
            addedById: link.addedById,
            createdAt: (link.createdAt as unknown as Date).toISOString(),
          });
        }
      }
    }

    const recentAssetIds: string[] = [];
    const recentAssetThumbhashes: string[] = [];
    for (const asset of recentAssets) {
      if (!asset.thumbhash) {
        continue;
      }

      recentAssetIds.push(asset.id);
      recentAssetThumbhashes.push(Buffer.from(asset.thumbhash).toString('base64'));
    }

    return {
      ...this.mapSpace(space),
      memberManagement: await this.memberManagementFor(membership.role as SharedSpaceRole, space),
      ...spaceCoverFor({ ...space, thumbnailAssetId }, hiddenCovers, recentAssets),
      memberCount: members.length,
      assetCount,
      recentAssetIds,
      recentAssetThumbhashes,
      members: members.map((m) => this.mapMember(m)),
      newAssetCount,
      lastViewedAt: membership.lastViewedAt ? (membership.lastViewedAt as unknown as Date).toISOString() : null,
      linkedLibraries,
      hasPets,
    };
  }

  async update(auth: AuthDto, id: string, dto: SharedSpaceUpdateDto): Promise<SharedSpaceResponseDto> {
    // Space-wide processing settings stay owner-only: faceRecognitionEnabled gates ML work and
    // the People tab for every member (and queues a full re-match when switched on), petsEnabled
    // changes the whole space's people list. Naming/appearance (name, description, color) and the
    // cover are editor-level. The check runs against the WHOLE dto before any write, so a mixed
    // payload from an editor is rejected outright rather than partially applied.
    // The member-management switches are owner-only too, including a reset to null: an editor must not be
    // able to undo an owner's choice.
    const isOwnerOnlySettingsUpdate =
      dto.faceRecognitionEnabled !== undefined ||
      dto.petsEnabled !== undefined ||
      dto.editorsCanAddMembers !== undefined ||
      dto.editorsCanChangeRoles !== undefined;
    const minimumRole = isOwnerOnlySettingsUpdate ? SharedSpaceRole.Owner : SharedSpaceRole.Editor;
    const callerMembership = await this.requireRole(auth, id, minimumRole);

    // Validate thumbnail asset belongs to the space
    if (dto.thumbnailAssetId !== undefined && dto.thumbnailAssetId !== null) {
      const isInSpace = await this.sharedSpaceRepository.isAssetInSpace(id, dto.thumbnailAssetId);
      // Private mode: a cover is any photo the caller can see, a private one included for its unlocked owner.
      if (!isInSpace || (await privateAssetHidden(this.accessRepository, auth, dto.thumbnailAssetId))) {
        throw new BadRequestException('Thumbnail asset must belong to the space');
      }
    }

    // Reset crop position when cover photo changes
    const thumbnailCropY = dto.thumbnailAssetId === undefined ? dto.thumbnailCropY : null;

    const existing = await this.sharedSpaceRepository.getById(id);

    // Build update payload with only defined fields — Kysely's .set() with all-undefined
    // values produces an empty SET clause and a SQL syntax error.
    const updatePayload: Parameters<typeof this.sharedSpaceRepository.update>[1] = {};
    if (dto.name !== undefined) {
      updatePayload.name = dto.name;
    }
    if (dto.description !== undefined) {
      updatePayload.description = dto.description;
    }
    if (dto.thumbnailAssetId !== undefined) {
      updatePayload.thumbnailAssetId = dto.thumbnailAssetId;
    }
    if (thumbnailCropY !== undefined) {
      updatePayload.thumbnailCropY = thumbnailCropY;
    }
    if (dto.color !== undefined) {
      updatePayload.color = dto.color;
    }
    if (dto.faceRecognitionEnabled !== undefined) {
      updatePayload.faceRecognitionEnabled = dto.faceRecognitionEnabled;
    }
    if (dto.petsEnabled !== undefined) {
      updatePayload.petsEnabled = dto.petsEnabled;
    }
    if (dto.editorsCanAddMembers !== undefined) {
      updatePayload.editorsCanAddMembers = dto.editorsCanAddMembers;
    }
    if (dto.editorsCanChangeRoles !== undefined) {
      updatePayload.editorsCanChangeRoles = dto.editorsCanChangeRoles;
    }

    const space =
      Object.keys(updatePayload).length > 0 && existing
        ? await this.sharedSpaceRepository.update(id, updatePayload)
        : existing;

    if (!space) {
      throw new BadRequestException('Space not found');
    }

    if (existing) {
      if (dto.name !== undefined && dto.name !== existing.name) {
        await this.sharedSpaceRepository.logActivity({
          spaceId: id,
          userId: auth.user.id,
          type: SharedSpaceActivityType.SpaceRename,
          data: { oldName: existing.name, newName: dto.name },
        });
      }
      if (dto.color !== undefined && dto.color !== existing.color) {
        await this.sharedSpaceRepository.logActivity({
          spaceId: id,
          userId: auth.user.id,
          type: SharedSpaceActivityType.SpaceColorChange,
          data: { oldColor: existing.color, newColor: dto.color },
        });
      }
      if (dto.thumbnailAssetId !== undefined && dto.thumbnailAssetId !== existing.thumbnailAssetId) {
        await this.sharedSpaceRepository.logActivity({
          spaceId: id,
          userId: auth.user.id,
          type: SharedSpaceActivityType.CoverChange,
          data: { assetId: dto.thumbnailAssetId },
        });
      }

      // Queue face matching when toggling from disabled to enabled
      if (dto.faceRecognitionEnabled === true && !existing.faceRecognitionEnabled) {
        await this.jobRepository.queue({
          name: JobName.SharedSpaceFaceMatchAll,
          data: { spaceId: id },
        });
      }
    }

    const hiddenCovers = await coversHiddenFor(this.accessRepository, auth, [space.thumbnailAssetId]);
    const { recentAssets: recent } =
      hiddenCovers.size > 0
        ? await this.sharedSpaceRepository.getAssetSummary(id, 1, privateViewer(auth))
        : { recentAssets: [] };
    return {
      ...this.mapSpace(space),
      ...spaceCoverFor(space, hiddenCovers, recent),
      memberManagement: await this.memberManagementFor(callerMembership.role as SharedSpaceRole, space),
    };
  }

  async remove(auth: AuthDto, id: string): Promise<void> {
    await this.requireRole(auth, id, SharedSpaceRole.Owner);
    // Capture the space's linked albums BEFORE the cascade delete removes the link rows,
    // so the post-commit reconcile can target them.
    const affectedAlbumIds = (await this.sharedSpaceRepository.getLinkedAlbumIds(id)) ?? [];
    await this.sharedSpaceRepository.remove(id);
    await this.queueAlbumGrantReconcile(affectedAlbumIds);
    await this.queueSpacePersonMetadataBackfill();
  }

  async getMembers(auth: AuthDto, spaceId: string): Promise<SharedSpaceMemberResponseDto[]> {
    await this.requireMembership(auth, spaceId);

    const [members, contributions, activity] = await Promise.all([
      this.sharedSpaceRepository.getMembers(spaceId),
      this.sharedSpaceRepository.getContributionCounts(spaceId, privateViewer(auth)),
      this.sharedSpaceRepository.getMemberActivity(spaceId, privateViewer(auth)),
    ]);

    const countMap = new Map(contributions.map((c) => [c.addedById, Number(c.count)]));
    const activityMap = new Map(activity.map((a) => [a.addedById, a]));

    const enriched = members.map((member) => ({
      ...this.mapMember(member),
      contributionCount: countMap.get(member.userId) ?? 0,
      lastActiveAt: activityMap.get(member.userId)?.lastAddedAt
        ? (activityMap.get(member.userId)!.lastAddedAt as unknown as Date).toISOString()
        : null,
      recentAssetId: activityMap.get(member.userId)?.recentAssetId ?? null,
    }));

    // Sort: owner first, then by contribution count desc
    return enriched.toSorted((a, b) => {
      const aIsOwner = a.role === SharedSpaceRole.Owner ? 1 : 0;
      const bIsOwner = b.role === SharedSpaceRole.Owner ? 1 : 0;
      if (aIsOwner !== bIsOwner) {
        return bIsOwner - aIsOwner;
      }
      return (b.contributionCount ?? 0) - (a.contributionCount ?? 0);
    });
  }

  async addMember(
    auth: AuthDto,
    spaceId: string,
    dto: SharedSpaceMemberCreateDto,
  ): Promise<SharedSpaceMemberResponseDto> {
    const caller = await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    // The permission gate runs before the existing-member check, so an editor without permission cannot probe
    // who is a member through the 400 below.
    if (caller.role !== SharedSpaceRole.Owner) {
      const management = await this.memberManagementForSpace(caller.role as SharedSpaceRole, spaceId);
      if (!management.canAddMembers) {
        throw new ForbiddenException('Not allowed to add members');
      }
      if (dto.role === SharedSpaceRole.Owner) {
        throw new ForbiddenException('Only an owner can add an owner');
      }
      if (dto.role === SharedSpaceRole.Editor && !management.canChangeRoles) {
        throw new ForbiddenException('Not allowed to add an editor');
      }
    }

    const existing = await this.sharedSpaceRepository.getMember(spaceId, dto.userId);
    if (existing) {
      throw new BadRequestException('User is already a member of this space');
    }

    const role = dto.role ?? SharedSpaceRole.Viewer;
    await this.sharedSpaceRepository.addMember({ spaceId, userId: dto.userId, role });

    const member = await this.sharedSpaceRepository.getMember(spaceId, dto.userId);
    if (!member) {
      throw new BadRequestException('Failed to add member');
    }

    await this.sharedSpaceRepository.logActivity({
      spaceId,
      userId: dto.userId,
      type: SharedSpaceActivityType.MemberJoin,
      data: { role, invitedById: auth.user.id },
    });

    await this.queueSpacePersonMetadataBackfill();
    // M7: this member-join can race a concurrent album-link into this space (each create-side
    // trigger fans out from its own row only and can miss the other's just-committed one), so
    // reconcile over the space's currently-linked albums to self-heal any missed grant.
    const linkedAlbumIds = (await this.sharedSpaceRepository.getLinkedAlbumIds(spaceId)) ?? [];
    await this.queueAlbumGrantReconcile(linkedAlbumIds);
    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (space?.faceRecognitionEnabled) {
      await this.jobRepository.queue({
        name: JobName.SharedSpaceFaceMatchAll,
        data: { spaceId },
      });
    }
    await this.queueSpaceIdentityReconciliation({ spaceId, userId: dto.userId });

    return this.mapMember(member);
  }

  async updateMember(
    auth: AuthDto,
    spaceId: string,
    userId: string,
    dto: SharedSpaceMemberUpdateDto,
  ): Promise<SharedSpaceMemberResponseDto> {
    const caller = await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);
    const callerIsOwner = caller.role === SharedSpaceRole.Owner;

    if (!callerIsOwner) {
      const management = await this.memberManagementForSpace(caller.role as SharedSpaceRole, spaceId);
      if (!management.canChangeRoles) {
        throw new ForbiddenException('Not allowed to change roles');
      }
    }

    if (auth.user.id === userId) {
      throw new BadRequestException('Cannot change your own role');
    }

    const existingMember = await this.sharedSpaceRepository.getMember(spaceId, userId);
    if (!existingMember) {
      throw new BadRequestException('Member not found');
    }

    // Editors manage only viewers and editors: they can neither touch an owner nor make one.
    if (!callerIsOwner) {
      if (existingMember.role === SharedSpaceRole.Owner) {
        throw new ForbiddenException("Cannot change an owner's role");
      }
      if (dto.role === SharedSpaceRole.Owner) {
        throw new ForbiddenException('Only an owner can add an owner');
      }
    }

    // rbac-4: a promoted co-Owner must not be able to demote the space creator.
    // The creator is always an Owner member (create() inserts them); keeping the
    // role at Owner is a harmless no-op, anything lower is a demotion → reject.
    // testq-6: fail-closed, not fail-open — existingMember above already proves a member row exists for
    // this spaceId, and the membership FK guarantees its space row exists too, so a missing getById
    // result here is a data-integrity fault, not a legitimate "no space" case. Silently skipping the
    // creator-demotion guard on a lookup miss (the previous `space &&` short-circuit) would let a
    // repository-shape refactor that changed how getById fails disable this guard with no test noticing.
    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space) {
      throw new NotFoundException('Space not found');
    }
    if (userId === space.createdById && dto.role !== SharedSpaceRole.Owner) {
      throw new ForbiddenException('Cannot demote the space creator');
    }

    const oldRole = existingMember.role;
    await this.sharedSpaceRepository.updateMember(spaceId, userId, { role: dto.role });

    const member = await this.sharedSpaceRepository.getMember(spaceId, userId);
    if (!member) {
      throw new BadRequestException('Member not found');
    }

    await this.sharedSpaceRepository.logActivity({
      spaceId,
      userId: auth.user.id,
      type: SharedSpaceActivityType.MemberRoleChange,
      data: { targetUserId: userId, oldRole, newRole: dto.role },
    });

    await this.queueSpacePersonMetadataBackfill();

    return this.mapMember(member);
  }

  async updateMemberTimeline(
    auth: AuthDto,
    spaceId: string,
    dto: SharedSpaceMemberTimelineDto,
  ): Promise<SharedSpaceMemberResponseDto> {
    return this.updateMemberPreferences(auth, spaceId, { showInTimeline: dto.showInTimeline });
  }

  async updateMemberPreferences(
    auth: AuthDto,
    spaceId: string,
    dto: SharedSpaceMemberPreferencesDto,
  ): Promise<SharedSpaceMemberResponseDto> {
    await this.requireMembership(auth, spaceId);

    const updates: { showInTimeline?: boolean; sharePersonMetadata?: boolean; shareFavorites?: boolean } = {};
    if (dto.showInTimeline !== undefined) {
      updates.showInTimeline = dto.showInTimeline;
    }
    if (dto.sharePersonMetadata !== undefined) {
      updates.sharePersonMetadata = dto.sharePersonMetadata;
    }
    // Shared favorites: the caller's own row only, any role (specs/2026-12-05-shared-favorites-design.md).
    if (dto.shareFavorites !== undefined) {
      updates.shareFavorites = dto.shareFavorites;
    }

    if (Object.keys(updates).length > 0) {
      await this.sharedSpaceRepository.updateMember(spaceId, auth.user.id, updates);
      // Sharing favorites touches no person metadata: only the two person-facing settings need the backfill.
      if (updates.showInTimeline !== undefined || updates.sharePersonMetadata !== undefined) {
        await this.queueSpacePersonMetadataBackfill();
      }
    }

    const member = await this.sharedSpaceRepository.getMember(spaceId, auth.user.id);
    if (!member) {
      throw new BadRequestException('Member not found');
    }

    return this.mapMember(member);
  }

  // The per-member half of "hide from timeline" (#1041). Deliberately gated on MEMBERSHIP, not on
  // album-edit rights: this is the caller's own viewing preference and changes nothing anyone else
  // sees. The shared shared_space_album.showInTimeline flag — which does affect everyone, and is
  // editor-gated — is a different switch, updated by updateAlbumLink.
  //
  // There is no userId parameter anywhere on this path: writing another member's row is
  // unrepresentable, not merely forbidden.
  async updateAlbumTimelineForMember(
    auth: AuthDto,
    spaceId: string,
    albumId: string,
    dto: SharedSpaceAlbumMemberTimelineDto,
  ): Promise<void> {
    await this.requireMembership(auth, spaceId);
    await this.requireAlbumLinked(spaceId, albumId);

    await (dto.showInTimeline
      ? this.sharedSpaceRepository.unhideAlbumForUser(spaceId, albumId, auth.user.id)
      : this.sharedSpaceRepository.hideAlbumForUser(spaceId, albumId, auth.user.id));
  }

  // #1041 slice 12 (§8.1) — how many of the CALLER's own photos would leave THEIR OWN timeline if
  // they hid this whole space.
  //
  // This is NOT computed by diffing two in-memory hypothetical `TimelineHiddenScope`s: the real
  // timeline predicate's "another visible path rescues this asset" arm
  // (gallery/utils/time-bucket-filter.ts `withTimeBucketAssetFilters`'s `timelineSpaceIds` branch) re-checks LIVE
  // per-user state for some path types, so an in-memory simulation of that arm would silently
  // disagree with reality whenever a photo has more than one path into a space (S6/S4-shaped
  // cases in the design doc's truth table). Instead this performs the REAL write — flipping
  // showInTimeline — inside a transaction, measures the REAL post-write count with the exact same
  // query the live timeline uses, and rolls back: Postgres transactions see their own uncommitted
  // writes, so the read observes the hide as if it had already happened, and nothing is ever
  // persisted. Read-only from the caller's perspective — the dialog can be opened and cancelled
  // freely — and membership-gated.
  async getTimelineHidePreview(auth: AuthDto, spaceId: string): Promise<SharedSpaceTimelineHidePreviewDto> {
    await this.requireMembership(auth, spaceId);
    const callerId = auth.user.id;

    const before = await this.countOwnTimeline(auth);
    // Both reads run inside the SAME rolled-back transaction, so they observe one consistent
    // hypothetical state: `after` is the whole timeline, `retained` narrows it to this space.
    const { after, retained } = await this.sharedSpaceRepository.previewInRolledBackTransaction(
      (trx) => this.sharedSpaceRepository.updateMember(spaceId, callerId, { showInTimeline: false }, trx).then(),
      async (trx) => ({
        after: await this.countOwnTimeline(auth, trx),
        retained: await this.countOwnTimeline(auth, trx, spaceId),
      }),
    );

    // Clamped: the hypothetical write only ever adds a hide, so `after` can never legitimately
    // exceed `before` — the floor is defensive, not a normal code path.
    return { hiddenAssetCount: Math.max(0, before - after), retainedAssetCount: retained };
  }

  // Album equivalent of getTimelineHidePreview above — how many of the caller's own photos would
  // leave their own timeline if they hid just this one album (their own row only; never a
  // cross-member number). Same real-write-then-rollback approach, writing a
  // shared_space_album_hidden row instead of flipping the member's showInTimeline flag.
  async getAlbumTimelineHidePreview(
    auth: AuthDto,
    spaceId: string,
    albumId: string,
  ): Promise<SharedSpaceTimelineHidePreviewDto> {
    await this.requireMembership(auth, spaceId);
    await this.requireAlbumLinked(spaceId, albumId);
    const callerId = auth.user.id;

    const before = await this.countOwnTimeline(auth);
    // Both reads run inside the SAME rolled-back transaction, so they observe one consistent
    // hypothetical state — mirrors getTimelineHidePreview above.
    const { after, retained } = await this.sharedSpaceRepository.previewInRolledBackTransaction(
      (trx) => this.sharedSpaceRepository.hideAlbumForUser(spaceId, albumId, callerId, trx),
      async (trx) => ({
        after: await this.countOwnTimeline(auth, trx),
        retained: await this.countOwnTimeline(auth, trx, undefined, { spaceId, albumId }),
      }),
    );

    return { hiddenAssetCount: Math.max(0, before - after), retainedAssetCount: retained };
  }

  // The caller's own merged-personal-timeline asset count, exactly as `/timeline/buckets` would
  // compute it (userId + withSharedSpaces=true). Optionally bound to a transaction handle so the
  // preview methods above can re-run it against their own uncommitted write.
  //
  // `spaceId` narrows the same count to assets reachable through that one space, which is how
  // `retainedAssetCount` is measured: after the hypothetical hide, anything still counted here is a
  // photo of that space some OTHER visible path is keeping on the timeline (§3).
  private async countOwnTimeline(
    auth: AuthDto,
    db?: Kysely<DB> | Transaction<DB>,
    spaceId?: string,
    // #1041 follow-up: narrows the same count to ONE linked album, which is how the album preview's
    // `retainedAssetCount` is measured. Scoping to the album (not its space) matters — a space-wide
    // count would include photos that were never in the album, and the dialog's sentence is about
    // the album.
    album?: { spaceId: string; albumId: string },
  ): Promise<number> {
    const callerId = auth.user.id;
    const scope = await this.resolveViewerScope(auth, 'timeline', { userId: callerId, withSharedSpaces: true }, db);
    return this.galleryAssetRepository.getTimelineAssetCount(
      {
        userIds: [callerId],
        callerId,
        timelineSpaceIds: scope.timelineSpaceIds,
        hiddenScope: scope.hiddenScope,
        visibleSpaceIds: scope.visibleSpaceIds,
        spaceId,
        albumId: album?.albumId,
        albumSpaceIds: album ? [album.spaceId] : undefined,
        privateViewer: scope.privateViewer,
      },
      db,
    );
  }

  async updateMemberMetadataContribution(
    auth: AuthDto,
    spaceId: string,
    userId: string,
    dto: SharedSpaceMemberMetadataContributionDto,
  ): Promise<SharedSpaceMemberResponseDto> {
    if (dto.sharePersonMetadata) {
      throw new BadRequestException('Cannot enable person metadata contribution for another member');
    }

    if (!auth.user.isAdmin) {
      await this.requireRole(auth, spaceId, SharedSpaceRole.Owner);
    }

    const target = await this.sharedSpaceRepository.getMember(spaceId, userId);
    if (!target) {
      throw new BadRequestException('Member not found');
    }

    await this.sharedSpaceRepository.updateMember(spaceId, userId, { sharePersonMetadata: false });
    await this.queueSpacePersonMetadataBackfill();

    const member = await this.sharedSpaceRepository.getMember(spaceId, userId);
    if (!member) {
      throw new BadRequestException('Member not found');
    }

    return this.mapMember(member);
  }

  async removeMember(auth: AuthDto, spaceId: string, userId: string): Promise<void> {
    const isSelf = auth.user.id === userId;
    const space = await this.sharedSpaceRepository.getById(spaceId);
    const affectedAlbumIds = (await this.sharedSpaceRepository.getLinkedAlbumIds(spaceId)) ?? [];

    if (isSelf) {
      const member = await this.requireMembership(auth, spaceId);
      if (member.role === SharedSpaceRole.Owner) {
        throw new BadRequestException('Owner cannot leave the space');
      }
      const unlinkedAlbumIds = await this.removeMemberAndOwnedAlbumsAtomically(spaceId, userId);
      await this.cleanupDepartingMemberFaces(spaceId, unlinkedAlbumIds, space?.faceRecognitionEnabled ?? false);
      await this.sharedSpaceRepository.logActivity({
        spaceId,
        userId,
        type: SharedSpaceActivityType.MemberLeave,
        data: {},
      });
      await this.logDepartingMemberAlbumUnlinks(spaceId, userId, unlinkedAlbumIds);
      await this.queueSpacePersonMetadataBackfill();
      await this.queueAlbumGrantReconcile(affectedAlbumIds);
      return;
    }

    await this.requireRole(auth, spaceId, SharedSpaceRole.Owner);
    // rbac-4: a promoted co-Owner must not be able to remove the space creator
    // (the creator is always an Owner member, so their sync/grants would otherwise
    // survive removal forever). Deleting the whole space via remove() is still allowed.
    // testq-6: fail-closed here too (see the identical guard in updateMember) — requireRole above
    // already proves a member row exists for this spaceId, so the membership FK guarantees the space
    // row exists; a missing getById result is a data-integrity fault, not license to skip the guard.
    if (!space) {
      throw new NotFoundException('Space not found');
    }
    if (space.createdById === userId) {
      throw new ForbiddenException('Cannot remove the space creator');
    }
    const unlinkedAlbumIds = await this.removeMemberAndOwnedAlbumsAtomically(spaceId, userId);
    await this.cleanupDepartingMemberFaces(spaceId, unlinkedAlbumIds, space?.faceRecognitionEnabled ?? false);
    await this.sharedSpaceRepository.logActivity({
      spaceId,
      userId: auth.user.id,
      type: SharedSpaceActivityType.MemberRemove,
      data: { removedUserId: userId },
    });
    await this.logDepartingMemberAlbumUnlinks(spaceId, auth.user.id, unlinkedAlbumIds);
    await this.queueSpacePersonMetadataBackfill();
    await this.queueAlbumGrantReconcile(affectedAlbumIds);
  }

  // L16: cleanupDepartingMemberAlbums (removeMemberAndOwnedAlbumsAtomically /
  // removeOwnedAlbumLinksAddedBy) silently auto-unlinked a departing member's own albums —
  // remaining members had no record in the activity feed of which album vanished or why. Log
  // one AlbumUnlink per auto-removed album, alongside the MemberLeave/MemberRemove entry
  // already logged by the caller. `actingUserId` mirrors that entry's `userId` (the leaver on
  // self-leave, the removing Owner on an admin removal). Album lookup can miss (M9: the
  // departing member's own album may already be TRASHED by the time we log) — fall back to a
  // generic name rather than an empty string.
  private async logDepartingMemberAlbumUnlinks(
    spaceId: string,
    actingUserId: string,
    unlinkedAlbumIds: string[],
  ): Promise<void> {
    for (const albumId of unlinkedAlbumIds) {
      const album = await this.albumRepository.getById(albumId);
      await this.sharedSpaceRepository.logActivity({
        spaceId,
        userId: actingUserId,
        type: SharedSpaceActivityType.AlbumUnlink,
        data: { albumId, albumName: album?.albumName ?? 'Deleted album' },
      });
    }
  }

  /**
  Expand a set of asset ids to include every live sibling that shares a stack
  with them, so shared-space membership stays stack-atomic (discussion #751).
  The explicitly-passed ids are always preserved (even if soft-deleted) so an
  explicit add/remove is never silently dropped; the added siblings are the
  live stack members only.
  */
  private async expandStackAssetIds(assetIds: string[], visibilities?: AssetVisibility[]): Promise<string[]> {
    const stacked = await this.sharedSpaceRepository.getStackedAssetIds(assetIds, visibilities);
    return [...new Set([...assetIds, ...stacked])];
  }

  async addAssets(auth: AuthDto, spaceId: string, dto: SharedSpaceAssetAddDto): Promise<void> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);
    // Stacks are atomic in a space: contributing any member contributes the
    // whole stack. Otherwise a stack child can be added without its
    // collapse-primary and would count toward the space but never render in the
    // stack-collapsed timeline (#751). Auto-expanded siblings are restricted to
    // space-eligible visibility so we never pull a Hidden/Locked frame in, and
    // access is checked on the full expanded set so we never contribute a
    // sibling the actor cannot share. Inaccessible automatic siblings are omitted;
    // every explicitly requested id must still pass (#1330).
    const expandedAssetIds = await this.expandStackAssetIds(dto.assetIds, visibleSpaceAssetVisibilities);
    // rbac-2: AssetRead's space arm (checkSpaceAccess) includes an un-role-gated shared_space_album branch,
    // so a space Viewer of a space linking album X could read X's assets and re-add them as DIRECT assets
    // into a space they own — gaining edit access over the owner's assets via checkSpaceEditAccess. AssetShare
    // (owner ∪ partner only, no album/space arm) closes the read→re-share→write escalation. Upstream's AssetShare now
    // also admits album members (immich-32609), so this checks the narrower pre-32609 rule explicitly.
    const assetIds = await requireSpaceShareAccess(this.accessRepository, auth, dto.assetIds, expandedAssetIds);
    const inserted = await this.sharedSpaceRepository.addAssets(
      assetIds.map((assetId) => ({ spaceId, assetId, addedById: auth.user.id })),
    );

    const shown = await unhiddenAssetIds(
      this.accessRepository,
      inserted.map(({ assetId }) => assetId),
    );
    if (inserted.length === 0 || shown.length > 0) {
      await this.sharedSpaceRepository.update(spaceId, { lastActivityAt: new Date() });
      const shownIds = new Set(shown);
      await this.sharedSpaceRepository.logActivity({
        spaceId,
        userId: auth.user.id,
        type: SharedSpaceActivityType.AssetAdd,
        data: { count: shown.length, assetIds: dto.assetIds.filter((id) => shownIds.has(id)).slice(0, 4) },
      });
    }

    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (space?.faceRecognitionEnabled) {
      await this.jobRepository.queueAll(
        assetIds.map((assetId) => ({
          name: JobName.SharedSpaceFaceMatch as const,
          data: { spaceId, assetId },
        })),
      );
    }
  }

  async queueBulkAdd(auth: AuthDto, spaceId: string): Promise<{ spaceId: string }> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);
    await this.jobRepository.queue({
      name: JobName.SharedSpaceBulkAddAssets,
      data: { spaceId, userId: auth.user.id },
    });
    return { spaceId };
  }

  async linkLibrary(auth: AuthDto, spaceId: string, dto: SharedSpaceLibraryLinkDto): Promise<void> {
    if (!auth.user.isAdmin) {
      throw new ForbiddenException('Only admins can link libraries to spaces');
    }

    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    const library = await this.libraryRepository.get(dto.libraryId);
    if (!library) {
      throw new BadRequestException('Library not found');
    }

    const result = await this.sharedSpaceRepository.addLibrary({
      spaceId,
      libraryId: dto.libraryId,
      addedById: auth.user.id,
    });

    // Only queue face sync for newly created links (not duplicates)
    // eslint-disable-next-line unicorn/prefer-early-return
    if (result) {
      const space = await this.sharedSpaceRepository.getById(spaceId);
      if (space?.faceRecognitionEnabled) {
        await this.jobRepository.queue({
          name: JobName.SharedSpaceLibraryFaceSync,
          data: { spaceId, libraryId: dto.libraryId },
        });
      }
    }
  }

  async linkAlbum(auth: AuthDto, spaceId: string, albumId: string, folderId?: string | null): Promise<void> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);
    // Actor must own or be an editor of the album (cannot re-share a read-only album).
    // AlbumUpdate = owner ∪ album_user-editor and is NOT extended by the space grant → no circularity.
    await this.requireAccess({ auth, permission: Permission.AlbumUpdate, ids: [albumId] });

    // A-09: validate the destination BEFORE creating the link, so a bad folderId cannot leave a
    // half-finished link behind.
    if (folderId) {
      const folder = await this.sharedSpaceRepository.getAlbumFolderById(spaceId, folderId);
      if (!folder) {
        throw new BadRequestException('Folder not found');
      }
    }

    // A-10: the placement rides along on the INSERT rather than following it as a second write,
    // so a first-time link into a folder is atomic — there is no window in which the row exists
    // at the root, and no failure mode where the caller sees an error but the album is silently
    // linked one level up from where they asked for it.
    const result = await this.withAlbumFolderConstraintsMapped(
      () =>
        this.sharedSpaceRepository.addAlbum({
          spaceId,
          albumId,
          addedById: auth.user.id,
          folderId: folderId ?? null,
        }),
      'Folder not found',
    );

    // Only queue face sync for newly created links (not idempotent re-links).
    if (result) {
      await this.sharedSpaceRepository.update(spaceId, { lastActivityAt: new Date() });
      const space = await this.sharedSpaceRepository.getById(spaceId);
      if (space?.faceRecognitionEnabled) {
        await this.jobRepository.queue({
          name: JobName.SharedSpaceAlbumFaceSync,
          data: { spaceId, albumId },
        });
      }
      const album = await this.albumRepository.getById(albumId);
      await this.sharedSpaceRepository.logActivity({
        spaceId,
        userId: auth.user.id,
        type: SharedSpaceActivityType.AlbumLink,
        data: { albumId, albumName: album?.albumName ?? '' },
      });
      // M7: a member-join and this album-link can land in overlapping transactions and each
      // create-side trigger can miss the other's just-committed row, leaving a member of this
      // space without a grant for the newly-linked album. The reconcile self-heals it.
      await this.queueAlbumGrantReconcile([albumId]);
    }

    // addAlbum is `onConflict doNothing`, so its folderId only ever applies to a row it actually
    // inserted. Re-linking an album that is already linked (result is falsy) must still honour
    // the requested folder, which needs its own UPDATE — the one case where the placement is a
    // second write, and the only case where it can lose a race with a folder delete.
    if (folderId && !result) {
      await this.withAlbumFolderConstraintsMapped(
        () => this.sharedSpaceRepository.setAlbumLinkFolder(spaceId, albumId, folderId),
        'Folder not found',
      );
    }
  }

  async unlinkAlbum(auth: AuthDto, spaceId: string, albumId: string): Promise<void> {
    // rbac-6: current-space Editors curate space links; ADDITIONALLY the album owner can always
    // revoke a link to their own album, even without space membership (otherwise an owner cannot
    // discover or undo an editor's link). The Editor path short-circuits, so it is not weakened.
    const member = await this.sharedSpaceRepository.getMember(spaceId, auth.user.id);
    const isSpaceEditor = !!member && getSharedSpaceRoleScore(member.role) >= ROLE_HIERARCHY[SharedSpaceRole.Editor];
    if (!isSpaceEditor) {
      const ownedAlbums = await this.checkAccess({ auth, permission: Permission.AlbumDelete, ids: [albumId] });
      if (!ownedAlbums.has(albumId)) {
        throw new ForbiddenException('Insufficient role');
      }
    }

    // Fork RBAC (Slice 4 / M11): the owner arm authorizes on album ownership only and never verified
    // the album is actually linked to this space. Without this guard, logActivity below injects an
    // AlbumUnlink row into an arbitrary space's feed (activity spam via a leaked spaceId), and a
    // nonexistent spaceId 500s on the FK. Guard both paths: no link -> 404, before any side effect.
    const linked = await this.sharedSpaceRepository.hasAlbumLink(spaceId, albumId);
    if (!linked) {
      throw new NotFoundException('Album is not linked to this space');
    }

    const album = await this.albumRepository.getById(albumId);
    await this.sharedSpaceRepository.removeAlbum(spaceId, albumId);
    // After the link is gone: checked before, this and a library unlinked at the same moment each see the other's route.
    const orphanedAssetIds = await this.sharedSpaceRepository.getAlbumAssetIdsWithoutOtherSpacePath(spaceId, albumId);
    await this.sharedSpaceRepository.logActivity({
      spaceId,
      userId: auth.user.id,
      type: SharedSpaceActivityType.AlbumUnlink,
      data: { albumId, albumName: album?.albumName ?? '' },
    });
    if (orphanedAssetIds.length > 0) {
      await this.sharedSpaceRepository.removePersonFacesByAssetIds(spaceId, orphanedAssetIds);
      await this.sharedSpaceRepository.deleteOrphanedPersons(spaceId);
      await this.queueSpacePersonMetadataBackfill();
    }
    // correctness-4: reconcile grants for the just-unlinked album (its grant revocation
    // in shared_space_album_delete_audit could have lost a delete to a concurrent revocation).
    await this.queueAlbumGrantReconcile([albumId]);
  }

  async updateAlbumLink(
    auth: AuthDto,
    spaceId: string,
    albumId: string,
    dto: SharedSpaceAlbumLinkUpdateDto,
  ): Promise<void> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);
    await this.sharedSpaceRepository.setAlbumShowInTimeline(spaceId, albumId, dto.showInTimeline);
  }

  async setAlbumFolder(
    auth: AuthDto,
    spaceId: string,
    albumId: string,
    dto: SharedSpaceAlbumFolderMoveAlbumDto,
  ): Promise<void> {
    // Space Editor only — album ownership is deliberately not required. Folders are
    // space-scoped metadata, so any editor may reorganise any linked album. Matches
    // updateAlbumLink, which gates on space Editor alone.
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    const folderId = dto.folderId ?? null;

    if (folderId !== null) {
      // Space-scoped lookup: this is the only thing preventing a cross-space placement,
      // since PG14 cannot express the composite FK that would enforce it in the schema.
      const folder = await this.sharedSpaceRepository.getAlbumFolderById(spaceId, folderId);
      if (!folder) {
        throw new BadRequestException('Folder not found');
      }
    }

    // Mapped, not raw: the getAlbumFolderById check above and this write are two statements, so
    // another editor deleting the folder in between turns the write into a foreign-key violation
    // rather than the 400 the check would have produced (C-03).
    const updated = await this.withAlbumFolderConstraintsMapped(
      () => this.sharedSpaceRepository.setAlbumLinkFolder(spaceId, albumId, folderId),
      'Folder not found',
    );
    if (!updated) {
      throw new BadRequestException('Album is not linked to this space');
    }
  }

  async getLinkedAlbums(auth: AuthDto, spaceId: string): Promise<SharedSpaceLinkedAlbumDto[]> {
    await this.requireMembership(auth, spaceId);
    const rows = await this.sharedSpaceRepository.getLinkedAlbums(spaceId, privateViewer(auth));
    if (rows.length === 0) {
      return [];
    }
    const metadata = await this.albumRepository.getMetadataForIds(
      rows.map((row) => row.id),
      { forUserId: auth.user.id, privateViewer: privateViewer(auth) },
    );
    const byId: Record<string, AlbumAssetCount> = {};
    for (const m of metadata) {
      byId[m.albumId] = m;
    }
    const hiddenAlbumIds = new Set(await this.sharedSpaceRepository.getHiddenAlbumIdsForUser(spaceId, auth.user.id));
    return rows.map((row) => {
      const { albumUsers: _albumUsers, ...albumFields } = mapAlbum(row as unknown as MapAlbumDto);
      return {
        ...albumFields,
        ownerId: (row as unknown as { ownerId: string }).ownerId,
        startDate: asDateTimeString(byId[row.id]?.startDate ?? undefined),
        endDate: asDateTimeString(byId[row.id]?.endDate ?? undefined),
        assetCount: byId[row.id]?.assetCount ?? 0,
        lastModifiedAssetTimestamp: asDateTimeString(byId[row.id]?.lastModifiedAssetTimestamp ?? undefined),
        showInTimeline: row.showInTimeline,
        addedById: row.addedById,
        linkedAt: (row.linkedAt as unknown as Date).toISOString(),
        hiddenFromMyTimeline: hiddenAlbumIds.has(row.id),
        folderId: row.folderId,
      };
    });
  }

  async getAlbumFolders(auth: AuthDto, spaceId: string): Promise<SharedSpaceAlbumFolderDto[]> {
    // Membership first: a folder name is itself information, so a non-member gets 403 rather
    // than an empty list that would confirm the space exists.
    await this.requireMembership(auth, spaceId);
    const rows = await this.sharedSpaceRepository.getAlbumFoldersBySpace(spaceId);
    return rows.map((row) => this.mapAlbumFolder(row));
  }

  async createAlbumFolder(
    auth: AuthDto,
    spaceId: string,
    dto: SharedSpaceAlbumFolderCreateDto,
  ): Promise<SharedSpaceAlbumFolderDto> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    const name = this.normalizeAlbumFolderName(dto.name);
    const parentId = dto.parentId ?? null;

    if (parentId) {
      // getAlbumFolderById is space-scoped, so a cross-space parent and a missing parent are
      // the same 400 — deliberately, so neither confirms the other space's contents.
      const parent = await this.sharedSpaceRepository.getAlbumFolderById(spaceId, parentId);
      if (!parent) {
        throw new BadRequestException('Parent folder not found');
      }
      const ancestors = await this.sharedSpaceRepository.getAlbumFolderAncestors(parentId);
      const depth = ancestors.length + 1;
      if (depth > SHARED_SPACE_ALBUM_FOLDER_MAX_DEPTH) {
        throw new BadRequestException(sharedSpaceAlbumFolderDepthMessage(depth));
      }
    }

    await this.assertNoAlbumFolderNameConflict(spaceId, parentId, name, null);

    // The per-space cap is enforced INSIDE the repository's locked transaction, not by a count
    // here followed by an insert: that ordering is a TOCTOU, and under READ COMMITTED any number
    // of concurrent creates sitting at the cap minus one all read the same count and all insert.
    const result = await this.withAlbumFolderConstraintsMapped(
      () =>
        this.sharedSpaceRepository.createAlbumFolder(
          {
            spaceId,
            parentId,
            name,
            createdById: auth.user.id,
          },
          SHARED_SPACE_ALBUM_FOLDER_MAX_PER_SPACE,
        ),
      'Parent folder not found',
    );
    if (result.outcome === 'cap') {
      throw new BadRequestException(SHARED_SPACE_ALBUM_FOLDER_CAP_MESSAGE);
    }
    return this.mapAlbumFolder(result.folder);
  }

  async updateAlbumFolder(
    auth: AuthDto,
    spaceId: string,
    folderId: string,
    dto: SharedSpaceAlbumFolderUpdateDto,
  ): Promise<void> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    const folder = await this.sharedSpaceRepository.getAlbumFolderById(spaceId, folderId);
    if (!folder) {
      throw new BadRequestException('Folder not found');
    }

    if (dto.name === undefined && dto.parentId === undefined) {
      throw new BadRequestException('Nothing to update');
    }

    const isMove = dto.parentId !== undefined;
    const destinationParentId = isMove ? (dto.parentId ?? null) : folder.parentId;
    const name = dto.name === undefined ? folder.name : this.normalizeAlbumFolderName(dto.name);

    if (isMove && destinationParentId !== null) {
      if (destinationParentId === folderId) {
        throw new BadRequestException('A folder cannot be moved into itself');
      }

      const target = await this.sharedSpaceRepository.getAlbumFolderById(spaceId, destinationParentId);
      if (!target) {
        throw new BadRequestException('Destination folder not found');
      }

      const targetAncestors = await this.sharedSpaceRepository.getAlbumFolderAncestors(destinationParentId);
      if (targetAncestors.some((ancestor) => ancestor.id === folderId)) {
        throw new BadRequestException('A folder cannot be moved into one of its own descendants');
      }

      const subtree = await this.sharedSpaceRepository.getAlbumFolderSubtree(folderId);
      const height = Math.max(...subtree.map((node) => node.depth));
      const resultingDepth = targetAncestors.length + 1 + height;
      if (resultingDepth > SHARED_SPACE_ALBUM_FOLDER_MAX_DEPTH) {
        throw new BadRequestException(sharedSpaceAlbumFolderDepthMessage(resultingDepth));
      }
    }

    // excludeId = folderId: renaming to the current name, or moving into the current parent,
    // must not collide with the row being modified. This is an optimistic pre-check against the
    // intended END state — moveAlbumFolderChecked applies the rename and the reparent in the
    // same statement, so the row is never persisted mid-transition under a name/parent
    // combination this check didn't clear (B-1: a two-statement move-then-rename could write the
    // folder into the destination still under its OLD name, colliding with a same-named sibling
    // already there even though the new name would have been fine).
    await this.assertNoAlbumFolderNameConflict(spaceId, destinationParentId, name, folderId);

    if (isMove) {
      const outcome = await this.withAlbumFolderConstraintsMapped(
        () =>
          this.sharedSpaceRepository.moveAlbumFolderChecked(
            spaceId,
            folderId,
            destinationParentId,
            dto.name === undefined ? undefined : name,
          ),
        'Destination folder not found',
      );
      if (outcome === 'cycle') {
        throw new BadRequestException('A folder cannot be moved into one of its own descendants');
      }
      if (outcome === 'notfound') {
        throw new BadRequestException('Folder not found');
      }
      // The locked re-check refused on depth. The pre-check above already passed, so this is the
      // raced case: another move committed between the two and deepened either the destination or
      // this folder's own subtree. The repository reports the depth it actually computed, which is
      // the one worth showing — the pre-check's number is stale by definition here.
      if (typeof outcome === 'object') {
        throw new BadRequestException(sharedSpaceAlbumFolderDepthMessage(outcome.depth));
      }
      return;
    }

    // A rename touches no foreign key, so the 23503 arm of the mapper is unreachable here; the
    // message is supplied for uniformity, not because a rename can hit it.
    //
    // Which is exactly why the return value has to be checked. The rename is check-then-write like
    // every other folder path, so another editor can delete the folder between the
    // getAlbumFolderById above and this UPDATE — and because no foreign key is involved, that
    // race raises nothing at all: the UPDATE simply matches zero rows. Discarding the boolean
    // hands the caller a 204 for a rename that never happened. setAlbumFolder and the move branch
    // both already 400 on their own version of this race.
    const updated = await this.withAlbumFolderConstraintsMapped(
      () => this.sharedSpaceRepository.updateAlbumFolder(spaceId, folderId, { name }),
      'Folder not found',
    );
    if (!updated) {
      throw new BadRequestException('Folder not found');
    }
  }

  async deleteAlbumFolder(auth: AuthDto, spaceId: string, folderId: string): Promise<void> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    // Promotion happens inside the repository transaction: direct children move up one level,
    // then the row is deleted. Grandchildren keep their parents, and no album is ever unlinked.
    // 'conflict' means a direct child's name already exists among the destination parent's other
    // children (spec F-04 explicitly permits the same name under different parents, so this is
    // reachable) — refuse the delete rather than silently renaming the user's folder, matching
    // the move path's own refuse-don't-rename behaviour (M-07).
    const result = await this.sharedSpaceRepository.deleteAlbumFolderPromotingChildren(spaceId, folderId);
    if (result.outcome === 'notfound') {
      throw new BadRequestException('Folder not found');
    }
    if (result.outcome === 'conflict') {
      throw new BadRequestException(sharedSpaceAlbumFolderPromotionConflictMessage(result.name, result.reason));
    }
  }

  // `??` (not a default parameter) also covers a null name.
  // eslint-disable-next-line unicorn/prefer-default-parameters
  private normalizeAlbumFolderName(rawName: string): string {
    const name = (rawName ?? '').trim();
    if (!name) {
      throw new BadRequestException('Folder name cannot be empty');
    }
    if (name.length > SHARED_SPACE_ALBUM_FOLDER_NAME_MAX) {
      throw new BadRequestException(`Folder name cannot exceed ${SHARED_SPACE_ALBUM_FOLDER_NAME_MAX} characters`);
    }
    return name;
  }

  private async assertNoAlbumFolderNameConflict(
    spaceId: string,
    parentId: string | null,
    name: string,
    excludeId: string | null,
  ): Promise<void> {
    const conflict = await this.sharedSpaceRepository.hasSiblingAlbumFolderName(spaceId, parentId, name, excludeId);
    if (conflict) {
      throw new BadRequestException(SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE);
    }
  }

  /**
  Maps the two ways a folder write can lose a race with another editor onto the same 400s the
  service's own pre-checks produce. Every other error propagates unchanged — the same error
  object, not rewrapped — so neither arm can swallow a genuine failure.
  
  **23505, a name collision.** The pre-check above (assertNoAlbumFolderNameConflict) is
  optimistic — see moveAlbumFolderChecked's comment on why a full re-check under lock isn't
  worth the cost for plain create/rename/move. A concurrent request can still race past it and
  hit one of the partial unique indexes (shared_space_album_folder_nested_name_key /
  _root_name_key). Mapped to the same shared message the pre-check throws.
  
  **23503, the folder was deleted underneath us.** Every folder write here is
  check-then-write, and another editor can delete the folder in between: `setAlbumFolder`
  validates with getAlbumFolderById and then writes `folderId`, `moveAlbumFolderChecked` reads
  its target and then reparents. Postgres rejects the write with a foreign-key violation, and
  without this arm that surfaced as a 500 — design §5.7 C-03 promises the move 400s, and the
  medium test `C-03b` in shared-space-album-folder.repository.spec.ts pins the raw repository
  behaviour being mapped here. [missingMessage] is the caller's own wording for that folder,
  so a missing destination and a missing placement target don't have to share one message.
  
  Only constraints in {@link SHARED_SPACE_ALBUM_FOLDER_REFERENCE_CONSTRAINTS} count — see that
  constant for why the error code alone is not enough.
  */
  private async withAlbumFolderConstraintsMapped<T>(operation: () => Promise<T>, missingMessage: string): Promise<T> {
    try {
      return await operation();
    } catch (error) {
      const { code, constraint_name, constraint } = (error ?? {}) as {
        code?: string;
        constraint_name?: string;
        constraint?: string;
      };
      // BOTH spellings, deliberately. Kysely's postgres.js dialect — what this server actually
      // runs on — names the field `constraint_name` (postgres/src/connection.js maps Postgres
      // error field 110 to it), while node-postgres calls the same field `constraint`. Reading
      // only the node-postgres spelling makes this whole arm a silent no-op in production while
      // unit tests that hand-roll the error object still pass; the medium test C-03b is what
      // pins the real runtime shape.
      const violated = constraint_name ?? constraint;
      // A 23505 with no constraint name still maps: the pre-check makes a name clash overwhelmingly
      // the likeliest cause on these paths, and reporting it as a 500 would be worse. Only a
      // NAMED, recognisably-unrelated constraint propagates.
      if (code === '23505' && (!violated || SHARED_SPACE_ALBUM_FOLDER_NAME_CONSTRAINTS.has(violated))) {
        throw new BadRequestException(SHARED_SPACE_ALBUM_FOLDER_NAME_CONFLICT_MESSAGE);
      }
      if (code === '23503' && violated && SHARED_SPACE_ALBUM_FOLDER_REFERENCE_CONSTRAINTS.has(violated)) {
        throw new BadRequestException(missingMessage);
      }
      throw error;
    }
  }

  private mapAlbumFolder(row: {
    id: string;
    spaceId: string;
    parentId: string | null;
    name: string;
    createdById: string | null;
    createdAt: Date;
    updatedAt: Date;
  }): SharedSpaceAlbumFolderDto {
    return {
      id: row.id,
      spaceId: row.spaceId,
      parentId: row.parentId,
      name: row.name,
      createdById: row.createdById,
      createdAt: row.createdAt.toISOString(),
      updatedAt: row.updatedAt.toISOString(),
    };
  }

  async unlinkLibrary(auth: AuthDto, spaceId: string, libraryId: string): Promise<void> {
    if (!auth.user.isAdmin) {
      throw new ForbiddenException('Only admins can unlink libraries from spaces');
    }

    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    await this.sharedSpaceRepository.removeLibrary(spaceId, libraryId);
    await this.sharedSpaceRepository.removePersonFacesByLibrary(spaceId, libraryId);
    await this.sharedSpaceRepository.deleteOrphanedPersons(spaceId);
    await this.queueSpacePersonMetadataBackfill();
  }

  async markSpaceViewed(auth: AuthDto, spaceId: string): Promise<void> {
    await this.requireMembership(auth, spaceId);
    await this.sharedSpaceRepository.updateMemberLastViewed(spaceId, auth.user.id);
  }

  // C3: the space activity feed is readable by any member (SharedSpaceRead + membership). Most
  // activity `data` blobs are space-scoped ids/names members can already see, but a *propagated*
  // PersonMerge (written by identity-merge-propagation when a user merges people in another space
  // or their personal library) carries cross-space + personal-library UUIDs. Redact PersonMerge
  // down to the member-safe fields the in-space direct merge already uses.
  private redactActivityData(type: SharedSpaceActivityType, data: Record<string, unknown>): Record<string, unknown> {
    if (type !== SharedSpaceActivityType.PersonMerge) {
      return data;
    }
    const safe: Record<string, unknown> = {};
    for (const key of ['personName', 'count', 'activityRole'] as const) {
      if (data[key] !== undefined) {
        safe[key] = data[key];
      }
    }
    return safe;
  }

  async getActivities(
    auth: AuthDto,
    spaceId: string,
    query: { limit?: number; offset?: number },
  ): Promise<SharedSpaceActivityResponseDto[]> {
    await this.requireMembership(auth, spaceId);

    const activities = await redactPrivateActivityPeople(
      this.galleryPersonRepository,
      auth,
      await redactPrivateActivityAssets(
        this.accessRepository,
        auth,
        await this.sharedSpaceRepository.getActivities(spaceId, query.limit ?? 50, query.offset ?? 0),
      ),
    );

    // Resolve the CURRENT album name for link/unlink activities. The name is captured at link time,
    // which is empty for the create-album flow (create empty → link → name later) and stale after a
    // rename; resolving it live from the stored albumId keeps the feed accurate.
    const albumIds = [
      ...new Set(
        activities
          .filter((a) => a.type === SharedSpaceActivityType.AlbumLink || a.type === SharedSpaceActivityType.AlbumUnlink)
          .map((a) => (a.data as Record<string, unknown>)?.albumId)
          .filter((id): id is string => typeof id === 'string'),
      ),
    ];
    const albumNameRows = albumIds.length > 0 ? await this.sharedSpaceRepository.getAlbumNamesByIds(albumIds) : [];
    const albumNames = new Map(albumNameRows.map((a) => [a.id, a.albumName]));

    return activities
      .filter((a) => {
        // Drop album link/unlink activities whose album no longer exists — e.g. an abandoned create-flow
        // album that was auto-deleted on navigate-away. Otherwise it lingers with a stale/empty name for
        // an album that's gone. Albums that still exist (incl. unlinked ones) keep their history.
        if (a.type === SharedSpaceActivityType.AlbumLink || a.type === SharedSpaceActivityType.AlbumUnlink) {
          const albumId = (a.data as Record<string, unknown>)?.albumId;
          return typeof albumId === 'string' && albumNames.has(albumId);
        }
        return true;
      })
      .map((a) => {
        const data = this.redactActivityData(a.type as SharedSpaceActivityType, a.data as Record<string, unknown>);
        if (
          (a.type === SharedSpaceActivityType.AlbumLink || a.type === SharedSpaceActivityType.AlbumUnlink) &&
          typeof data.albumId === 'string' &&
          albumNames.has(data.albumId)
        ) {
          data.albumName = albumNames.get(data.albumId);
        }
        if (a.type === SharedSpaceActivityType.MemberJoin && a.invitedByName) {
          data.invitedByName = a.invitedByName;
        }
        if (
          (a.type === SharedSpaceActivityType.MemberRemove || a.type === SharedSpaceActivityType.MemberRoleChange) &&
          a.memberName
        ) {
          data.memberName = a.memberName;
        }
        return {
          id: a.id,
          type: a.type,
          data,
          createdAt: (a.createdAt as unknown as Date).toISOString(),
          userId: a.userId,
          userName: a.name,
          userEmail: a.email,
          userProfileImagePath: a.profileImagePath,
          userAvatarColor: a.avatarColor,
        };
      });
  }

  async removeAssets(auth: AuthDto, spaceId: string, dto: SharedSpaceAssetRemoveDto): Promise<string[]> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space) {
      throw new NotFoundException('Space not found');
    }
    // Only DIRECT space members can be removed here. Stack atomicity (#751) then expands from those
    // direct selections — never from an album-projected asset, which would otherwise drag a
    // directly-added stack sibling out of the space (S5). removeAssets deletes only shared_space_asset
    // rows and returns exactly the ids it deleted, so any album-only sibling in the expanded set is a
    // harmless no-op and never counted as removed.
    const directAssetIds = await this.sharedSpaceRepository.getDirectAssetIds(spaceId, dto.assetIds);
    // Private mode: a photo the caller cannot see (picked by id or pulled in as a stack sibling) is as good as absent.
    const expandedAssetIds = await withoutPrivateHidden(
      this.accessRepository,
      auth,
      new Set(await this.expandStackAssetIds(directAssetIds)),
    );
    const removedAssetIds = await this.sharedSpaceRepository.removeAssets(spaceId, [...expandedAssetIds]);

    // Nothing was actually a direct member (e.g. only album-projected assets were selected) — the
    // removal is a true no-op, so we skip the activity log and thumbnail/face bookkeeping and report
    // that zero assets were removed (the client must not claim success it did not achieve).
    if (removedAssetIds.length === 0) {
      return [];
    }

    const lastAddedAt = await this.sharedSpaceRepository.getLastAssetAddedAt(spaceId);
    const updateData: { lastActivityAt: Date | null; thumbnailAssetId?: null } = {
      lastActivityAt: lastAddedAt ?? null,
    };

    if (space?.thumbnailAssetId && removedAssetIds.includes(space.thumbnailAssetId)) {
      updateData.thumbnailAssetId = null;
    }

    await this.sharedSpaceRepository.update(spaceId, updateData);

    const shownRemoved = await unhiddenAssetIds(this.accessRepository, removedAssetIds);
    if (shownRemoved.length > 0) {
      await this.sharedSpaceRepository.logActivity({
        spaceId,
        userId: auth.user.id,
        type: SharedSpaceActivityType.AssetRemove,
        data: { count: shownRemoved.length },
      });
    }

    // Multi-path face retention: an asset removed as a DIRECT space asset may still
    // be in the space via a linked album or library — only sweep faces for assets
    // that have no other path into the space (space-album feature).
    const orphanedAssetIds = await this.sharedSpaceRepository.getAssetIdsWithoutOtherSpacePath(
      spaceId,
      removedAssetIds,
    );
    if (orphanedAssetIds.length > 0) {
      await this.sharedSpaceRepository.removePersonFacesByAssetIds(spaceId, orphanedAssetIds);
      await this.sharedSpaceRepository.deleteOrphanedPersons(spaceId);
      await this.queueSpacePersonMetadataBackfill();
    }

    return removedAssetIds;
  }

  /**
  The linked albums that project the given assets into this space. The web uses this to explain why
  "Remove from space" removed nothing for an album-projected asset (it's present via a linked album,
  not as a direct member) and to name the album the user should manage it in. Membership-gated: only
  surfaces albums linked to a space the caller belongs to (the same visibility as `getLinkedAlbums`).
  */
  async getAssetLinkedAlbums(
    auth: AuthDto,
    spaceId: string,
    dto: SharedSpaceAssetRemoveDto,
  ): Promise<SharedSpaceAssetLinkedAlbumDto[]> {
    await this.requireMembership(auth, spaceId);
    // Private mode: a photo the caller cannot see is in no album for them.
    const assetIds = await withoutPrivateHidden(this.accessRepository, auth, new Set(dto.assetIds));
    if (assetIds.size === 0) {
      return [];
    }
    return this.sharedSpaceRepository.getLinkedAlbumsContainingAssets(spaceId, [...assetIds]);
  }

  async getMapMarkers(auth: AuthDto, id: string) {
    await this.requireAccess({ auth, permission: Permission.SharedSpaceRead, ids: [id] });

    const markers = await this.sharedSpaceRepository.getMapMarkers(id, privateViewer(auth));
    return markers.map((marker) => ({
      id: marker.id,
      lat: marker.latitude!,
      lon: marker.longitude!,
      city: marker.city ?? null,
      state: marker.state ?? null,
      country: marker.country ?? null,
    }));
  }

  async getFilteredMapMarkers(auth: AuthDto, dto: FilteredMapMarkerDto): Promise<MapMarkerResponseDto[]> {
    // A space and an album are two different, mutually-exclusive scopes for this endpoint — the
    // space scope requires shared_space_asset membership in that specific space, while the album
    // scope (see below) is bounded by album access alone. Combining them isn't a query this endpoint
    // supports; reject loudly with a 400 rather than guess at an intersection. (Mirrors
    // search.service.ts:122-124.)
    if (dto.spaceId && dto.albumId) {
      throw new BadRequestException('Cannot use both spaceId and albumId');
    }

    if (dto.spaceId) {
      await this.requireAccess({ auth, permission: Permission.SharedSpaceRead, ids: [dto.spaceId] });
    }

    // An album query is scoped by album ACCESS, never by asset owner (see userIds below).
    if (dto.albumId) {
      await this.requireAccess({ auth, permission: Permission.AlbumRead, ids: [dto.albumId] });
    }

    // Under a space scope the endpoint's person ids are that space's people. The album map matches the
    // album grid on SCOPE: album ACCESS (checked above) is the boundary, so the viewer's timeline spaces
    // never widen or re-gate it (#656) — see the `filtered-map` row in src/utils/viewer-scope.ts for
    // when they widen the query and when they only resolve person tokens.
    const scope = await this.resolveViewerScope(auth, 'filtered-map', {
      ...dto,
      personIds: dto.spaceId ? undefined : dto.personIds,
      spacePersonIds: dto.spaceId ? dto.personIds : undefined,
    });

    const markers = await this.sharedSpaceRepository.getFilteredMapMarkers({
      // Album ACCESS is the scope (checked above), never asset ownership: leaving userIds set would
      // hide the album owner's pins from a viewer of a shared album — the issue #656 bug class, which
      // album.service.ts:112-123 calls out by name. albumAccessIsBoundary opts the album branch out of
      // albumConfinedToViewer's shared-space re-gate: album membership is already the
      // boundary here, matching the grid and the old map endpoint — see the comment above.
      userIds: dto.spaceId || dto.albumId ? undefined : [auth.user.id],
      // #763: the favourite overlay resolves against the CALLER, which userIds no longer names on
      // the space/album arms above.
      authUserId: auth.user.id,
      spaceId: dto.spaceId,
      albumAccessIsBoundary: !!dto.albumId,
      timelineSpaceIds: scope.timelineSpaceIds,
      privateViewer: scope.privateViewer,
      personIds: scope.personIds,
      spacePersonIds: scope.spacePersonIds,
      identityIds: scope.identityIds,
      forceEmptyResult: scope.forceEmptyResult,
      tagIds: dto.tagIds,
      aspectClasses: dto.aspectClasses,
      hasUnidentifiedPeople: dto.hasUnidentifiedPeople,
      make: dto.make,
      model: dto.model,
      rating: dto.rating,
      description: dto.description,
      originalFileName: dto.originalFileName,
      ocr: dto.ocr,
      type: dto.type === 'IMAGE' ? AssetType.Image : dto.type === 'VIDEO' ? AssetType.Video : undefined,
      takenAfter: dto.takenAfter,
      takenBefore: dto.takenBefore,
      isFavorite: dto.isFavorite,
      isNotInAlbum: dto.isNotInAlbum,
      isInAlbum: dto.isInAlbum,
      city: dto.city,
      country: dto.country,
      lensModel: dto.lensModel,
      state: dto.state,
      ownerId: dto.ownerId,
      albumIds: dto.albumId ? [dto.albumId] : undefined,
      // D4: an album query matches the album GRID, which shows Archive | Timeline
      // (withDefaultVisibility, database.ts) — an archived, geotagged album asset appeared in the
      // grid with no pin on the map. The accepted caveat is that another member's archived asset in
      // the album now gets a pin, exactly as the grid already shows it. The widening is EXACTLY one
      // visibility state: Hidden and Locked stay out (the mode is a two-value IN, not the absence of
      // a clause, which would admit both), and Trashed stays out via the deletedAt predicate.
      // Every other branch (plain map, space map) is unchanged: Timeline only.
      visibility: dto.albumId ? 'timeline-or-archive' : AssetVisibility.Timeline,
      // D1: personMatchAny/tagMatchAny are deliberately NOT set. This was the only caller in the
      // server that asked searchAssetBuilder for OR matching (database.ts:721,724) — every timeline
      // path ANDs. The map is reached from a surface whose chips it carries verbatim (/photos' map
      // icon forwards ?people=alice,bob), so ORing them showed ~double the pins for identical chips,
      // made the cluster panel (which ANDs) contradict its own pin count, and made "Add all N to…"
      // advertise the OR count while collecting the AND set. The repository still supports OR for
      // callers that want it; the map simply stops asking.
    });

    return markers.map((marker) => ({
      id: marker.id,
      lat: marker.lat,
      lon: marker.lon,
      city: marker.city ?? null,
      state: marker.state ?? null,
      country: marker.country ?? null,
    }));
  }

  async getSpacePeople(
    auth: AuthDto,
    spaceId: string,
    query?: SpacePeopleQueryDto,
  ): Promise<SharedSpacePersonResponseDto[]> {
    await this.requireMembership(auth, spaceId);

    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space?.faceRecognitionEnabled) {
      return [];
    }

    const { machineLearning } = await this.getConfig({ withCache: false });
    const persons = await this.sharedSpaceRepository.getPersonsBySpaceId(spaceId, {
      withHidden: query?.withHidden ?? false,
      petsEnabled: space.petsEnabled,
      limit: query?.limit,
      offset: query?.offset,
      named: query?.named,
      name: query?.name,
      takenAfter: query?.takenAfter,
      takenBefore: query?.takenBefore,
      minimumFaceCount: machineLearning.facialRecognition.minFaces,
      type: query?.type,
      viewerUserId: auth.user.id,
      privateViewer: privateViewer(auth),
    });

    const aliases =
      persons.length > 0 ? await this.sharedSpaceRepository.getAliasesBySpaceAndUser(spaceId, auth.user.id) : [];
    const aliasMap = new Map(aliases.map((a) => [a.personId, a.alias]));
    const favorites = await this.galleryPersonRepository.getFavoriteIdentityIds(
      auth.user.id,
      persons.flatMap(({ identityId }) => identityId ?? []),
    );

    // Private mode: counts and face as this viewer sees them (GalleryPersonRepository.getSpacePersonViewerFields).
    const seen = await this.galleryPersonRepository.getSpacePersonViewerFields(
      persons.map(({ id }) => id),
      privateViewer(auth),
    );
    return persons.map((person) =>
      this.mapSpacePerson(
        { ...person, ...seen.get(person.id) },
        aliasMap.get(person.id) ?? null,
        !!person.identityId && favorites.has(person.identityId),
      ),
    );
  }

  async getSpacePeopleStatistics(
    auth: AuthDto,
    spaceId: string,
    query?: SpacePeopleQueryDto,
  ): Promise<SharedSpacePeopleStatisticsResponseDto> {
    await this.requireMembership(auth, spaceId);

    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space?.faceRecognitionEnabled) {
      return { total: 0, hidden: 0, detectedFaceCount: 0 };
    }

    const { machineLearning } = await this.getConfig({ withCache: false });
    return this.sharedSpaceRepository.countPersonsBySpaceId(spaceId, {
      petsEnabled: space.petsEnabled,
      named: query?.named,
      name: query?.name,
      takenAfter: query?.takenAfter,
      takenBefore: query?.takenBefore,
      minimumFaceCount: machineLearning.facialRecognition.minFaces,
      type: query?.type,
      privateViewer: privateViewer(auth),
    });
  }

  async getSpacePeopleFaceStatistics(
    auth: AuthDto,
    spaceId: string,
    query?: SpacePeopleQueryDto,
  ): Promise<PeopleFaceStatisticsResponseDto> {
    await this.requireMembership(auth, spaceId);

    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space?.faceRecognitionEnabled) {
      return {
        detectedFaceCount: 0,
        assignedVisibleFaceCount: 0,
        namedVisiblePersonCount: 0,
        assignedHiddenFaceCount: 0,
        unassignedFaceCount: 0,
      };
    }

    const { machineLearning } = await this.getConfig({ withCache: false });
    return this.sharedSpaceRepository.getPeopleFaceStatisticsBySpaceId(spaceId, {
      petsEnabled: space.petsEnabled,
      named: query?.named,
      name: query?.name,
      takenAfter: query?.takenAfter,
      takenBefore: query?.takenBefore,
      minimumFaceCount: machineLearning.facialRecognition.minFaces,
      privateViewer: privateViewer(auth),
    });
  }

  async getSpacePersonFaces(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    dto: PersonFacePageQueryDto,
  ): Promise<PersonFacePageResponseDto> {
    await this.requireMembership(auth, spaceId);
    const person = await this.sharedSpaceRepository.getPersonById(personId);
    if (!person || person.spaceId !== spaceId) {
      throw new BadRequestException('Person not found');
    }

    const take = dto.size;
    const skip = (dto.page - 1) * dto.size;
    const rows = await this.sharedSpaceRepository.getSpaceRepresentativeFaces({
      spaceId,
      personId,
      take,
      skip,
      privateViewer: privateViewer(auth),
    });
    const page = rows.slice(0, take);

    return {
      faces: page.map((face) => ({
        id: face.id,
        assetId: face.assetId,
        imageHeight: face.imageHeight,
        imageWidth: face.imageWidth,
        boundingBoxX1: face.boundingBoxX1,
        boundingBoxX2: face.boundingBoxX2,
        boundingBoxY1: face.boundingBoxY1,
        boundingBoxY2: face.boundingBoxY2,
        sourceType: face.sourceType,
        fileCreatedAt: asDateTimeString(face.fileCreatedAt) ?? undefined,
        isRepresentative: face.id === person.representativeFaceId,
      })),
      hasNextPage: rows.length > take,
    };
  }

  async getSpacePersonFaceSuggestions(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    dto: PersonFaceSuggestionPageQueryDto,
  ): Promise<PersonFaceSuggestionPageResponseDto> {
    const member = await this.requireMembership(auth, spaceId);
    if (ROLE_HIERARCHY[member.role as SharedSpaceRole] < ROLE_HIERARCHY[SharedSpaceRole.Editor]) {
      return { total: 0, items: [] };
    }

    await this.requireSpacePersonInSpace(spaceId, personId);

    if (!(await this.areSpacePersonSuggestionsEnabled({ withCache: true }))) {
      return { total: 0, items: [] };
    }

    const distanceConfig = await this.getFaceSuggestionDistanceConfig();
    const result = await this.facePersonVerdictRepository.getPendingForSpacePerson(spaceId, personId, {
      ...distanceConfig,
      page: dto.page,
      size: dto.size,
      privateViewer: privateViewer(auth),
    });

    return {
      total: result.total,
      items: result.items.map((item) => ({
        assetFaceId: item.assetFaceId,
        assetId: item.assetId,
        distance: item.distance,
        imageWidth: item.imageWidth,
        imageHeight: item.imageHeight,
        boundingBoxX1: item.boundingBoxX1,
        boundingBoxX2: item.boundingBoxX2,
        boundingBoxY1: item.boundingBoxY1,
        boundingBoxY2: item.boundingBoxY2,
        fileCreatedAt: item.fileCreatedAt?.toISOString(),
        videoFrameTime: frameTimeForPlayer(item),
      })),
    };
  }

  // S11 (F24): the return value is the acted/no-op signal the controller maps to 200/204 — mirrors the
  // personal confirmFaceSuggestion twin.
  async confirmSpacePersonFaceSuggestion(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    assetFaceId: string,
  ): Promise<boolean> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);
    const person = await this.requireSpacePersonInSpace(spaceId, personId);

    if (!(await this.areSpacePersonSuggestionsEnabled({ withCache: true }))) {
      return false;
    }

    const distanceConfig = await this.getFaceSuggestionDistanceConfig();
    const isPending = await this.facePersonVerdictRepository.hasPendingForSpacePerson(spaceId, person.id, assetFaceId, {
      ...distanceConfig,
      privateViewer: privateViewer(auth),
    });
    if (!isPending) {
      return false;
    }

    // Slice 5 (F10): the four writes below used to be autocommit — a crash between replaceFaceIdentity and
    // addPersonFaces left a 'manual'-linked face attached to nobody, excluded from every suggestion read and
    // every cleanup scan, with no repair path (processSpaceFaceMatch early-returns on `!face.personId`). One
    // transaction makes the whole confirm all-or-nothing, mirroring the personal confirm path. Every call
    // below threads `trx` — never `this.db` inside this callback (issue #595).
    let ownerChanged = false;
    const claimed = await this.databaseRepository.runInTransaction(async (trx) => {
      // Ensured up front, before the claim, so claimPendingForSpacePerson's own negative-verdict
      // exclusion (matched by identityId as well as spacePersonId) has a non-null identityId to join
      // against even when this confirm turns out to be a no-op below.
      await this.faceIdentityRepository.ensureSpacePersonIdentity(person.id, trx);
      // Claim the queue row first so a double-submit resolves exactly once. No 'confirmed' status is written:
      // the durable positive verdict is the manual identity link set inside linkFaceToSpacePerson below.
      // Slice 3 (F5): pass the SAME band `hasPendingForSpacePerson` just checked, so the claim itself is gated
      // by the identical eligibility — not just the read that preceded it.
      const claimed = await this.facePersonVerdictRepository.claimPendingForSpacePerson(
        person.id,
        assetFaceId,
        { ...distanceConfig, privateViewer: privateViewer(auth) },
        trx,
      );
      if (claimed === 0) {
        return claimed;
      }

      // The suggestion confirm only ever handles an unassigned face (that is what made it pending in the
      // first place), so it always writes the identity — see linkFaceToSpacePerson's doc comment for the one
      // caller that passes false. ensureSpacePersonIdentity above already created it; this re-fetches the
      // same row (idempotent) so linkFaceToSpacePerson stays the single implementation of the write.
      ownerChanged = await this.linkFaceToSpacePerson(trx, person, assetFaceId, { writeIdentity: true });
      return claimed;
    });
    if (ownerChanged) {
      await this.faceAssignmentService.queueSpaceFaceMatches([assetFaceId], { editedIn: spaceId });
    }
    return claimed > 0;
  }

  /**
  The single implementation of "this face belongs to this space person" (spec §6.3).
  
  `writeIdentity: false` is §6.3.1 row 3 — the face already belongs to an owner `person`
  carrying a different identity. Writing the identity there would re-point an identity the
  OWNER's person depends on, and `applyResolvedPersonMetadata` resolves the owner's own view
  of names and ages through exactly that identity. Space-person reads go through
  `shared_space_person_face`, not the identity layer, so the projection alone is enough for
  the space to show the new name while the owner's library stays untouched.

  Returns whether the owner's side changed, which the other spaces of the photo are matched by: the caller queues that
  once its transaction has committed.
  */
  private async linkFaceToSpacePerson(
    trx: Transaction<DB>,
    person: SharedSpacePerson,
    assetFaceId: string,
    { writeIdentity }: { writeIdentity: boolean },
  ): Promise<boolean> {
    // §3: read first -- whether the owner is a space member, and which of the owner's people already
    // holds this face, decide both the identity below and the owner-layer write at the end.
    const ownerLink = await this.facePersonVerdictRepository.getFaceOwnerLink(person.spaceId, assetFaceId, trx);

    // §6.3.1 (revised): the identity is now resolved on BOTH paths, not just the writeIdentity one.
    // Propagating the edit to the owner's `asset_face.personId` needs an identity to bridge the space
    // person onto a person the owner owns, so a space person that has never carried one gets it here.
    //
    // A space person with no identity yet, carrying the same name as the owner's person on this face,
    // is the same human: it adopts that person's identity, so the owner keeps one "Dad" instead of
    // gaining a second one beside it. A different name is a correction (F-36) and gets a fresh
    // identity as before. ensureSpacePersonIdentity ignores the hint once the person has an identity.
    const adoptIdentityId =
      ownerLink?.ownerIsSpaceMember && isSamePersonName(ownerLink.ownerPersonName, person.name)
        ? ownerLink.identityId
        : null;
    const identity = await this.faceIdentityRepository.ensureSpacePersonIdentity(person.id, trx, {
      adoptIdentityId,
    });

    if (writeIdentity) {
      await this.faceIdentityRepository.replaceFaceIdentity(
        { assetFaceId, identityId: identity.id, source: 'manual' },
        trx,
      );
      // Slice 8 (F15): the editor just stated a fact ("this face IS this space person") that contradicts
      // any durable rejected/ignored row for this SAME target. As with the personal confirm,
      // claimPendingForSpacePerson's own eligibility gate already refuses the claim whenever such a row
      // exists (identical spacePersonId/identityId match), so this call is defense-in-depth rather than
      // something a fresh confirm can currently observe deleting a row. Scoped to this space person only.
      await this.facePersonVerdictRepository.clearNegativeForTarget(
        { spacePersonId: person.id, identityId: identity.id },
        [assetFaceId],
        trx,
      );
    }
    await this.facePersonVerdictRepository.drainPendingForFaces([assetFaceId], trx);
    // D3: write the space projection so getAssignedFaceIdsForSpace excludes this face from the same space's
    // next scan, for every space person — not just this one. addPersonFaces is onConflict().doNothing(), so
    // this is idempotent if a concurrent face-match backfill already wrote the same row.
    await this.sharedSpaceRepository.addPersonFaces([{ personId: person.id, assetFaceId }], undefined, trx);

    // §6.3.1 (revised): propagate the attach into the OWNER's layer so the space and the owner's own
    // library agree about who is in the photo. This deliberately reverses the original decision to
    // keep `asset_face.personGroupId` untouched -- see the section for why the insulated model was
    // dropped. The owner may have never named this human, in which case a person row is created for
    // them (an editor naming a face can therefore add a person to the owner's People page).
    //
    // §3: only when the owner is a member of this space. An owner reached through a linked album
    // never joined it, so the space has no say over their library and the edit stays in the
    // projection above -- the insulated model, which `writeIdentity: false` completes for row 3.
    if (!ownerLink?.ownerIsSpaceMember) {
      return false;
    }
    const ownerPerson = await this.galleryPersonRepository.getOrCreateOwnerPersonForIdentity(
      {
        ownerId: ownerLink.assetOwnerId,
        identityId: identity.id,
        name: person.name,
        type: person.type,
      },
      trx,
    );
    await this.galleryPersonRepository.setFaceOwnerPerson(
      { assetFaceId, personGroupId: ownerPerson.personGroupId },
      trx,
    );
    return true;
  }

  /**
  #734 follow-up (spec §6.3): attach a space person to a face directly — no pending ML
  suggestion required, unlike `confirmSpacePersonFaceSuggestion` above.
  
  The transaction below shares `linkFaceToSpacePerson` with that method (Slice 2), so the two
  can never drift on what "this face belongs to this space person" means.
  
  Idempotent: `addPersonFaces` is onConflict-doNothing and `replaceFaceIdentity` upserts, so
  a double-submit is a no-op. Returns whether it acted, matching the S11 convention on the
  sibling confirm/reject routes (a 200-vs-204 status signal is unreadable through
  @oazapfts/runtime's ok()).
  */
  async attachFaceToSpacePerson(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    assetFaceId: string,
  ): Promise<boolean> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);
    const person = await this.requireSpacePersonInSpace(spaceId, personId);

    if (!(await this.facePersonVerdictRepository.isFaceAssignableInSpace(spaceId, assetFaceId, privateViewer(auth)))) {
      throw new BadRequestException('Face not found');
    }

    const ownerChanged = await this.databaseRepository.runInTransaction(async (trx) => {
      // F-37: lock first, before any read below, so a second concurrent attach on this SAME face
      // waits for this transaction to commit rather than racing its own read of who holds the
      // face right now.
      await this.facePersonVerdictRepository.lockFaceForAssignment(assetFaceId, trx);

      // §6.3.1: does this face already belong to one of the OWNER's own people? If so, and that
      // person's identity differs from (or is absent, and so can never equal) the target space
      // person's own identity, the attach is still granted but must NOT rewrite the face's global
      // identity — see linkFaceToSpacePerson's doc comment for why the projection alone suffices.
      const ownerLink = await this.facePersonVerdictRepository.getFaceOwnerLink(spaceId, assetFaceId, trx);
      // §6.3.1 (revised): row 3 -- "the owner already named this face as someone else" -- no longer
      // skips the identity write when the owner is a space member. Propagating only
      // `asset_face.personId` while pinning the identity would leave the owner's OWN two layers
      // disagreeing about one face: the person row would say "Uncle Tom" while `face_identity_face`
      // still said "Dad", and applyResolvedPersonMetadata resolves the owner's names and birthdays
      // through the identity. That split is precisely what the original §6.3.1 existed to prevent, so
      // the editor's edit moves both layers together.
      //
      // §3: an owner who is NOT a space member keeps the original insulated row 3 -- the owner layer
      // is not propagated (see linkFaceToSpacePerson), so the identity they name the face by must not
      // be re-pointed either. The negative verdict stops the suggestion pipeline re-offering the face.
      const writeIdentity =
        !!ownerLink?.ownerIsSpaceMember ||
        !ownerLink?.personGroupId ||
        (ownerLink.identityId !== null && ownerLink.identityId === person.identityId);
      if (!writeIdentity) {
        await this.facePersonVerdictRepository.markRejectedForSpacePerson(
          person.id,
          assetFaceId,
          { identityId: ownerLink!.identityId, source: 'suggestion', actorId: auth.user.id },
          trx,
        );
      }

      // F-13 (spec §6.3): reassign — attaching a face already held by a DIFFERENT space person in
      // this same space moves it. Remove every current holder's projection row (a plain re-attach
      // to the SAME person is a harmless no-op here, since linkFaceToSpacePerson re-adds it below),
      // recount the ones that actually changed (§6.4), and record a negative verdict for each so
      // the suggestion pipeline does not immediately re-offer the face back to them.
      const allRemovedPersonIds = await this.sharedSpaceRepository.removePersonFaceAssignmentsForSpaceFace(
        spaceId,
        assetFaceId,
        trx,
      );
      const removedPersonIds = allRemovedPersonIds.filter((removedPersonId) => removedPersonId !== person.id);
      if (removedPersonIds.length > 0) {
        await this.sharedSpaceRepository.recountPersons(removedPersonIds, trx);
        for (const removedPersonId of removedPersonIds) {
          await this.facePersonVerdictRepository.markRejectedForSpacePerson(
            removedPersonId,
            assetFaceId,
            { source: 'suggestion', actorId: auth.user.id },
            trx,
          );
        }
      }

      const ownerChanged = await this.linkFaceToSpacePerson(trx, person, assetFaceId, { writeIdentity });

      // §6.7 (F-24/F-26): attribute the attach in the space's activity feed, unless the actor
      // owns the asset -- an owner naming their own photos should not flood their own feed,
      // matching #992's asset_edit rule. Ownership comes from the ASSET (ownerLink.assetOwnerId
      // above), never from the actor's space role. Written inside this same transaction so a row
      // can never describe a link that then rolled back.
      if (ownerLink?.assetOwnerId !== auth.user.id) {
        await this.sharedSpaceRepository.logActivity(
          {
            spaceId,
            userId: auth.user.id,
            type: SharedSpaceActivityType.PersonFaceAssign,
            data: { personId: person.id, personName: person.name, count: 1 },
          },
          trx,
        );
      }

      return ownerChanged;
    });
    if (ownerChanged) {
      await this.faceAssignmentService.queueSpaceFaceMatches([assetFaceId], { editedIn: spaceId });
    }
    return true;
  }

  /**
  Spec §6.4 (Slice 4, revised): detach a face from a space person. Removes the space's
  `shared_space_person_face` projection row and, where the owner layer is the space's to touch,
  the face's `face_identity_face` link to this person's identity and the owner's tag. Like attach,
  the identity change reaches every space sharing that identity (§5.1).
  
  Writes a negative verdict first so the suggestion pipeline does not immediately re-offer the
  face back to this same person, mirroring the reassign arm of `attachFaceToSpacePerson`.
  
  F-38: `isFaceAssignableInSpace` is re-checked here at write time, never trusted from the
  §6.1 read — a face the read returned a moment ago may have left the space since.
  */
  async detachFaceFromSpacePerson(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    assetFaceId: string,
  ): Promise<boolean> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);
    const person = await this.requireSpacePersonInSpace(spaceId, personId);

    if (!(await this.facePersonVerdictRepository.isFaceAssignableInSpace(spaceId, assetFaceId, privateViewer(auth)))) {
      throw new BadRequestException('Face not found');
    }

    const unlinked = await this.databaseRepository.runInTransaction(async (trx) => {
      // §6.7: read before the face's projection row is removed below, for the asset owner id it
      // carries. Since §6.3.1 was revised the personGroupId/identityId half is used too -- see the
      // owner-layer clear at the end of this transaction.
      const ownerLink = await this.facePersonVerdictRepository.getFaceOwnerLink(spaceId, assetFaceId, trx);

      // §6.4 (revised): every person grid -- the owner's person page and the space's filtered timeline,
      // which resolves a space person to its identity -- reads `face_identity_face`, so a detach that
      // leaves the face linked to this person's identity keeps the photo on their grid. Take the link
      // off whenever the owner layer is ours to touch, the same gate attach's `writeIdentity` uses: an
      // owner who is a space member, or one who never named this face (the identity is then only what
      // a space attach gave it). A non-member's own tag keeps its identity (§3).
      const unlinkIdentity = !!person.identityId && (!!ownerLink?.ownerIsSpaceMember || !ownerLink?.personGroupId);

      // With the link gone, the verdict is the only record that the face is not this human, so it
      // carries the identity for identity-keyed readers too.
      await this.facePersonVerdictRepository.markRejectedForSpacePerson(
        person.id,
        assetFaceId,
        { identityId: unlinkIdentity ? person.identityId : undefined, source: 'suggestion', actorId: auth.user.id },
        trx,
      );
      await this.sharedSpaceRepository.removePersonFace(person.id, assetFaceId, trx);
      if (unlinkIdentity) {
        // Conditional on the link still naming this person: a face whose identity is some other human
        // was never a statement about the person being detached.
        await this.faceIdentityRepository.unlinkFaceFromIdentity({ assetFaceId, identityId: person.identityId! }, trx);
      }

      // §6.3.1 (revised): propagate the detach into the OWNER's layer, so a face unassigned in the
      // space also stops being tagged on the owner's own copy of the photo. Without this the space
      // projection and `asset_face.personGroupId` disagree, and the asset-detail People row -- which
      // is seeded from `asset_face.personGroupId` -- keeps showing the person the editor just removed.
      //
      // The identity comparison is the guard: it clears the tag ONLY when the owner's person is the
      // same human as the space person being detached. An editor detaching "Uncle Tom" must never
      // null out the owner's unrelated "Dad" tag on that face, so a mismatch is left alone.
      // §3: and never for an owner outside the space -- their tag is theirs, not the space's.
      if (
        ownerLink?.ownerIsSpaceMember &&
        ownerLink.personGroupId &&
        person.identityId &&
        ownerLink.identityId === person.identityId
      ) {
        await this.galleryPersonRepository.setFaceOwnerPerson(
          { assetFaceId, personGroupId: null, expectedPersonGroupId: ownerLink.personGroupId },
          trx,
        );
      }

      // §6.7 (F-25/F-26): the detach twin of attachFaceToSpacePerson's attribution above --
      // same owner-self exemption, same in-transaction write.
      if (ownerLink?.assetOwnerId !== auth.user.id) {
        await this.sharedSpaceRepository.logActivity(
          {
            spaceId,
            userId: auth.user.id,
            type: SharedSpaceActivityType.PersonFaceDetach,
            data: { personId: person.id, personName: person.name, count: 1 },
          },
          trx,
        );
      }

      return unlinkIdentity;
    });
    if (unlinked) {
      await this.faceAssignmentService.queueSpaceFaceMatches([assetFaceId], { editedIn: spaceId });
    }
    return true;
  }

  /**
  Spec §6.2 (Slice 4): create a space person, optionally attaching a seed face ("add a name").
  
  When `assetFaceId` is present this is create-and-attach, and it runs as ONE transaction
  (F-15) — a crash between the create and the attach would leave a nameless orphan person in
  the space's people list, the same failure mode `confirmSpacePersonFaceSuggestion` guards
  against for the suggestion path.
  
  F-33: the `(spaceId, identityId)` unique index is the trap. A face whose identity a detach
  left in place (a non-member owner's own tag, §3), or one linked by ML backfill, may already
  resolve to an identity that some OTHER space person here already holds.
  `createOrGetPersonForIdentity` is used whenever the seed face already carries an identity, so
  that case returns the existing person instead of racing a plain insert into a duplicate key.
  */
  async createSpacePerson(
    auth: AuthDto,
    spaceId: string,
    dto: { name?: string; assetFaceId?: string },
  ): Promise<SharedSpacePersonResponseDto> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    const name = dto.name?.trim() ? dto.name : '';
    if (!dto.assetFaceId) {
      let created = await this.sharedSpaceRepository.createPerson({ spaceId, name: '' });
      if (name) {
        created = await this.sharedSpaceRepository.updatePerson(created.id, {
          name,
          ...typedNameFields(created.id, auth.user.id),
        });
      }
      return this.mapSpacePerson(created, null);
    }

    const assetFaceId = dto.assetFaceId;
    if (!(await this.facePersonVerdictRepository.isFaceAssignableInSpace(spaceId, assetFaceId, privateViewer(auth)))) {
      throw new BadRequestException('Face not found');
    }

    // #864-shaped: SharedSpacePersonDedup (queued on every real asset-add, see the class doc)
    // touches this same space's `shared_space_person` rows concurrently with an interactive
    // create — `lockFaceForAssignment` below and the dedup pass's own recount can take their
    // locks in different orders, so Postgres occasionally picks this transaction as the deadlock
    // victim (`deadlock detected`, seen under real concurrent load; a bare medium test with jobs
    // mocked out never exercises it). Re-drive the whole transaction rather than surface a 500 or
    // silently drop the create.
    const person = await retryOnDeadlock(() =>
      this.databaseRepository.runInTransaction(async (trx) => {
        // Mirrors attachFaceToSpacePerson's F-37 lock: two concurrent creates seeded from the SAME
        // face must not both succeed with two different new people each holding a projection row.
        await this.facePersonVerdictRepository.lockFaceForAssignment(assetFaceId, trx);

        const existingIdentityId = await this.faceIdentityRepository.getIdentityIdForFace(assetFaceId, trx);
        let created = existingIdentityId
          ? await this.sharedSpaceRepository.createOrGetPersonForIdentity(
              { spaceId, identityId: existingIdentityId, name: '' },
              trx,
            )
          : await this.sharedSpaceRepository.createPerson({ spaceId, name: '' }, trx);

        // The identity's space person can already exist, unnamed: SharedSpaceFaceMatch creates one
        // whenever it reaches this face first. The caller asked for a person with this name, so name
        // that row rather than hand back a blank one. A person someone already named keeps its name
        // and its author.
        if (name && !created.name.trim()) {
          created = await this.sharedSpaceRepository.updatePerson(
            created.id,
            { name, ...typedNameFields(created.id, auth.user.id) },
            trx,
          );
        }

        await this.linkFaceToSpacePerson(trx, created, assetFaceId, { writeIdentity: true });
        return created;
      }),
    );

    const alias = await this.sharedSpaceRepository.getAlias(person.id, auth.user.id);
    return this.mapSpacePerson(
      await this.spacePersonAsSeenBy(auth, person),
      alias?.alias ?? null,
      await this.isSpacePersonFavorite(auth, person),
    );
  }

  /**
  Spec §6.1 (Slice 3): the face boxes on one asset, space-scoped. Editor-only — the response
  exposes faces nobody has named yet, which a Viewer has no business seeing.
  
  The hidden-person exclusion lives in the repository read (`getAssetFacesForSpace`) so it
  cannot drift from `isFaceAssignableInSpace`'s write-side exclusion — an editor must never be
  able to attach a face this list would not show them (F-8/F-9).
  
  Boxes are STORED against the original bytes, and the client renders the edited preview and
  crops each face out of it, so they are projected on the way out — the same transform the
  owner's twin read applies (`PersonService.getFacesById` → `mapFaces`), and the exact inverse of
  the one `createSpaceAssetFace` applies on the way in. Returning them raw put this endpoint on
  the opposite convention from its own write, so every crop in the editor's panel was cut from
  the wrong region of an edited asset — and #992 is what makes editing a MEMBER's asset possible,
  so an edited member asset is an ordinary case here, not an exotic one.
  */
  async getSpaceAssetFaces(auth: AuthDto, spaceId: string, assetId: string): Promise<SpaceAssetFaceResponseDto[]> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    if (!(await this.sharedSpaceRepository.isAssetInSpace(spaceId, assetId))) {
      // Deliberate non-disclosure, matching attachFaceToSpacePerson's 'Face not found' — an editor
      // probing ids learns nothing about whether the asset exists at all.
      throw new BadRequestException('Asset not found');
    }
    await requireAssetNotPrivateFor(this.accessRepository, auth, assetId);

    const faces = await this.sharedSpaceRepository.getAssetFacesForSpace(spaceId, assetId);
    if (faces.length === 0) {
      return [];
    }

    const asset = await this.assetRepository.getById(assetId, { edits: true, exifInfo: true });
    const edits = asset?.edits ?? [];
    const dimensions = asset?.exifInfo ? getDimensions(asset.exifInfo) : { width: 0, height: 0 };
    // `transformFaceBoundingBox` is already a no-op without edits; the dimension check is the one
    // extra guard, because an edited asset with no exif dimensions would otherwise scale every box
    // by zero and collapse it to a point. A stored box is wrong-but-recognisable there, a collapsed
    // one is not. The write twin refuses outright instead (F-17) — a read still has to render.
    const canProject = dimensions.width > 0 && dimensions.height > 0;

    return faces.map((face) => {
      const box = {
        boundingBoxX1: face.boundingBoxX1,
        boundingBoxY1: face.boundingBoxY1,
        boundingBoxX2: face.boundingBoxX2,
        boundingBoxY2: face.boundingBoxY2,
        imageWidth: face.imageWidth,
        imageHeight: face.imageHeight,
      };

      return {
        id: face.id,
        ...(canProject ? transformFaceBoundingBox(box, edits, dimensions) : box),
        spacePersonId: face.spacePersonId,
        spacePersonName: face.spacePersonName,
        isEditorDrawn: face.isEditorDrawn,
      };
    });
  }

  /**
  Spec §6.5 (Slice 6, Task 2): draw a face box on a member's asset.
  
  Coordinates arrive in the (possibly edited) PREVIEW image's space — #992 lets an editor
  rotate a member's asset, so a rotated preview is a likely path, not an exotic one (F-16).
  `convertFaceBoxToOriginalImageSpace` is the SAME transform `PersonService.createFace` uses
  for the owner path, so the two can never drift on this geometry (a drift here silently
  misplaces boxes).
  
  The created face gets `personId = NULL` (never the owner's), `sourceType = Manual`, and
  an `asset_face_creator` row for `auth.user.id` — the record §6.6 uses to decide whether the
  editor may later delete it, never `sourceType` (see that section's doc comment for why). It is then attached
  to the target space person through `linkFaceToSpacePerson`, always with `writeIdentity:
  true`: a face this call just created cannot already belong to one of the owner's own people
  (§6.3.1), so the identity-skip override case never applies here.
  */
  async createSpaceAssetFace(
    auth: AuthDto,
    spaceId: string,
    assetId: string,
    dto: {
      x: number;
      y: number;
      width: number;
      height: number;
      imageWidth: number;
      imageHeight: number;
      spacePersonId: string;
    },
  ): Promise<SpaceAssetFaceResponseDto> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    if (!(await this.sharedSpaceRepository.isAssetInSpace(spaceId, assetId))) {
      // Deliberate non-disclosure, matching getSpaceAssetFaces/attachFaceToSpacePerson's
      // 'Asset not found' / 'Face not found' — an editor probing ids learns nothing about
      // whether the asset exists at all.
      throw new BadRequestException('Asset not found');
    }
    await requireAssetNotPrivateFor(this.accessRepository, auth, assetId);
    const person = await this.requireSpacePersonInSpace(spaceId, dto.spacePersonId);

    const asset = await this.assetRepository.getById(assetId, { edits: true, exifInfo: true });
    if (!asset) {
      throw new NotFoundException('Asset not found');
    }

    // §3: a drawn box is a new `asset_face` row on the OWNER's asset, which shows up in their own
    // face data. That is a write to the owner's library, so it needs the #992 rule: the owner must
    // be a member of this space. Naming an existing face on a non-member's asset stays allowed
    // (F-6) because that write stays in the space's projection.
    if (asset.ownerId !== auth.user.id && !(await this.sharedSpaceRepository.getMember(spaceId, asset.ownerId))) {
      throw new ForbiddenException('Faces can only be drawn on photos from members of this space');
    }

    const { topLeft, bottomRight, imageWidth, imageHeight } = convertFaceBoxToOriginalImageSpace(dto, asset);
    const boundingBoxX1 = Math.round(topLeft.x);
    const boundingBoxY1 = Math.round(topLeft.y);
    const boundingBoxX2 = Math.round(bottomRight.x);
    const boundingBoxY2 = Math.round(bottomRight.y);

    const faceId = await this.databaseRepository.runInTransaction(async (trx) => {
      const faceId = await this.personRepository.createAssetFace(
        {
          assetId,
          personGroupId: null,
          imageHeight,
          imageWidth,
          boundingBoxX1,
          boundingBoxX2,
          boundingBoxY1,
          boundingBoxY2,
          sourceType: SourceType.Manual,
        },
        trx,
      );
      await this.facePersonVerdictRepository.addFaceCreator(faceId, auth.user.id, trx);

      await this.linkFaceToSpacePerson(trx, person, faceId, { writeIdentity: true });
      return faceId;
    });
    await this.faceAssignmentService.queueSpaceFaceMatches([faceId], { editedIn: spaceId });

    return {
      id: faceId,
      boundingBoxX1,
      boundingBoxY1,
      boundingBoxX2,
      boundingBoxY2,
      imageWidth,
      imageHeight,
      spacePersonId: person.id,
      spacePersonName: person.name,
      // This call is the only writer of an asset_face_creator row (§6.5) — always
      // editor-drawn, never a detection.
      isEditorDrawn: true,
    };
  }

  /**
  Spec §6.6 (Slice 6, Task 3): delete a face box an EDITOR of this space drew (§6.5).
  
  Deletable iff the face has an `asset_face_creator` row AND the face is reachable in a space where
  the actor is Owner/Editor — NEVER `sourceType`. `PersonService.createFace` already writes
  `SourceType.Manual` for an OWNER-drawn box too, so gating on `sourceType === Manual` would let
  a space editor delete boxes the owner drew by hand — the exact regression this whole design
  exists to avoid. A detected face (no creator row) is refused: `FaceDelete` stays
  owner-only for those.
  
  Hard-deletes the row. `shared_space_person_face` and `face_identity_face` both cascade away
  (`ON DELETE CASCADE`) in EVERY space holding this face, not just this one — the box itself is
  being destroyed, not merely detached here — but the cascade does not recount, so every
  affected space person is snapshotted first and recounted afterward (mirrors §6.4's detach).
  */
  async deleteSpaceAssetFace(auth: AuthDto, spaceId: string, assetFaceId: string): Promise<void> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    if (!(await this.facePersonVerdictRepository.isFaceReachableInSpace(spaceId, assetFaceId, privateViewer(auth)))) {
      // Deliberate non-disclosure, matching the sibling attach/detach/draw routes.
      throw new BadRequestException('Face not found');
    }

    const createdBy = await this.facePersonVerdictRepository.getFaceCreatedBy(assetFaceId);
    if (!createdBy) {
      // Not editor-drawn (a detection, or an existing pre-Slice-6 row) — refused, same message as
      // above so an editor cannot distinguish "wrong space" from "not deletable" by probing ids.
      throw new BadRequestException('Face not found');
    }

    await this.databaseRepository.runInTransaction(async (trx) => {
      const personIds = await this.sharedSpaceRepository.getPersonIdsHoldingFaces([assetFaceId], trx);
      await this.personRepository.deleteAssetFace(assetFaceId, trx);
      if (personIds.length > 0) {
        await this.sharedSpaceRepository.recountPersons(personIds, trx);
      }
    });
  }

  // D9/D2: reachability (RBAC — is this face's asset in the space at all), not pendingness, gates a space
  // reject/ignore; then the upsert runs unconditionally, same as the personal path. This matches the personal
  // path's semantics (a reject/ignore on a drained-but-otherwise-valid target still records) while still
  // refusing a face whose asset has genuinely left the space. Carries the target's identity + acting user,
  // same as a cleanup verdict, so the negative-verdict row answers "not this person" everywhere the identity
  // is checked and records who made the call.
  // S11 (F24): returns whether a row was actually written — the acted/no-op signal the controller maps to
  // 200/204, mirroring the personal reject/ignore twins.
  private async resolveSpacePersonFaceSuggestion(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    assetFaceId: string,
    action: 'rejected' | 'ignored',
  ): Promise<boolean> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);
    const person = await this.requireSpacePersonInSpace(spaceId, personId);
    const reachable = await this.facePersonVerdictRepository.isFaceReachableInSpace(
      spaceId,
      assetFaceId,
      privateViewer(auth),
    );
    if (!reachable) {
      return false;
    }

    const identity = await this.faceIdentityRepository.ensureSpacePersonIdentity(person.id);
    const opts = { identityId: identity.id, source: 'suggestion' as const, actorId: auth.user.id };
    const affected = await (action === 'rejected'
      ? this.facePersonVerdictRepository.markRejectedForSpacePerson(person.id, assetFaceId, opts)
      : this.facePersonVerdictRepository.markIgnoredForSpacePerson(person.id, assetFaceId, opts));
    return affected > 0;
  }

  async rejectSpacePersonFaceSuggestion(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    assetFaceId: string,
  ): Promise<boolean> {
    return this.resolveSpacePersonFaceSuggestion(auth, spaceId, personId, assetFaceId, 'rejected');
  }

  async ignoreSpacePersonFaceSuggestion(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    assetFaceId: string,
  ): Promise<boolean> {
    return this.resolveSpacePersonFaceSuggestion(auth, spaceId, personId, assetFaceId, 'ignored');
  }

  async dismissSpacePersonFaceSuggestion(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    assetFaceId: string,
  ): Promise<boolean> {
    return this.rejectSpacePersonFaceSuggestion(auth, spaceId, personId, assetFaceId);
  }

  async updateSpacePersonRepresentativeFace(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    dto: SpaceRepresentativeFaceUpdateDto,
  ): Promise<SharedSpacePersonResponseDto> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);
    const person = await this.sharedSpaceRepository.getPersonById(personId);
    if (!person || person.spaceId !== spaceId) {
      throw new BadRequestException('Person not found');
    }

    if (dto.assetFaceId === null) {
      const representativeFaceId =
        person.representativeFaceId &&
        (await this.sharedSpaceRepository.isSpacePersonRepresentativeFaceValid(person.id, person.representativeFaceId))
          ? person.representativeFaceId
          : await this.sharedSpaceRepository.getFirstValidRepresentativeFaceForPerson(person.id);
      const updated = await this.sharedSpaceRepository.updatePerson(person.id, {
        representativeFaceSource: 'auto',
        representativeFaceId,
      });
      // Back to automatic: let the cover job pick for it (specs/2026-11-21-person-cover-quality-design.md).
      await this.jobRepository.queue({ name: JobName.SpacePersonCover, data: { id: person.id } });
      const alias = await this.sharedSpaceRepository.getAlias(person.id, auth.user.id);
      return this.mapSpacePerson(
        await this.spacePersonAsSeenBy(auth, updated),
        alias?.alias ?? null,
        await this.isSpacePersonFavorite(auth, updated),
      );
    }

    const face = await this.sharedSpaceRepository.getSpaceRepresentativeFaceForUpdate({
      spaceId,
      personId,
      assetFaceId: dto.assetFaceId,
      // The unlocked owner may choose a face on their private photo; everyone else then sees a stand-in.
      privateViewer: privateViewer(auth),
    });
    if (!face) {
      throw new BadRequestException('Representative face must belong to the space person');
    }

    const updated = await this.sharedSpaceRepository.updatePerson(person.id, {
      representativeFaceId: face.id,
      representativeFaceSource: 'manual',
    });
    await this.personCoverRepository.recordSpaceHandPick(person.id, face.id);
    if (person.identityId) {
      await this.faceIdentityRepository.updateRepresentativeFace({
        identityId: person.identityId,
        assetFaceId: face.id,
      });
    }
    const alias = await this.sharedSpaceRepository.getAlias(person.id, auth.user.id);
    return this.mapSpacePerson(
      await this.spacePersonAsSeenBy(auth, updated),
      alias?.alias ?? null,
      await this.isSpacePersonFavorite(auth, updated),
    );
  }

  async getSpacePerson(auth: AuthDto, spaceId: string, personId: string): Promise<SharedSpacePersonResponseDto> {
    await this.requireMembership(auth, spaceId);

    const person = await this.sharedSpaceRepository.getPersonById(personId);
    if (!person || person.spaceId !== spaceId) {
      throw new BadRequestException('Person not found');
    }

    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space?.petsEnabled && person.type === 'pet') {
      throw new BadRequestException('Person not found');
    }

    await this.requireSpacePersonShown(auth, personId);

    const alias = await this.sharedSpaceRepository.getAlias(personId, auth.user.id);

    return this.mapSpacePerson(
      await this.spacePersonAsSeenBy(auth, person),
      alias?.alias ?? null,
      await this.isSpacePersonFavorite(auth, person),
    );
  }

  async getSpacePersonStatistics(
    auth: AuthDto,
    spaceId: string,
    personId: string,
  ): Promise<PersonStatisticsResponseDto> {
    await this.requireMembership(auth, spaceId);

    const person = await this.sharedSpaceRepository.getPersonById(personId);
    if (!person || person.spaceId !== spaceId) {
      throw new BadRequestException('Person not found');
    }

    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space?.petsEnabled && person.type === 'pet') {
      throw new BadRequestException('Person not found');
    }

    await this.requireSpacePersonShown(auth, personId);
    return this.sharedSpaceRepository.getSpacePersonStatistics(spaceId, personId, privateViewer(auth));
  }

  /** Private mode: a space person seen only on photos this viewer may not see is not found. */
  private async requireSpacePersonShown(auth: AuthDto, personId: string) {
    const hidden = await this.galleryPersonRepository.getSpacePeopleHiddenFor([personId], privateViewer(auth));
    if (hidden.has(personId)) {
      throw new BadRequestException('Person not found');
    }
  }

  async getSpacePersonThumbnail(auth: AuthDto, spaceId: string, personId: string): Promise<ImmichMediaResponse> {
    await this.requireMembership(auth, spaceId);

    const person = await this.sharedSpaceRepository.getPersonById(personId);
    if (!person || person.spaceId !== spaceId) {
      throw new NotFoundException();
    }

    const viewer = privateViewer(auth);
    if (person.representativeFaceSource === 'manual') {
      return this.spacePersonFaceThumbnail(viewer, spaceId, person.id);
    }

    if (person.identityId) {
      const personalThumbnail = await this.sharedSpaceRepository.getPersonalThumbnailForSpacePerson({
        userId: auth.user.id,
        spaceId,
        identityId: person.identityId,
        privateViewer: viewer,
      });

      if (personalThumbnail) {
        return this.backendMedia.serveFromBackend(
          personalThumbnail.thumbnailPath,
          mimeTypes.lookup(personalThumbnail.thumbnailPath),
          CacheControl.PrivateWithoutCache,
        );
      }
    }

    if (!person.representativeFaceId) {
      throw new NotFoundException();
    }

    const isInSpace = await this.sharedSpaceRepository.isFaceInSpace(spaceId, person.representativeFaceId);
    if (!isInSpace) {
      throw new NotFoundException();
    }

    let face: AssetFace;
    try {
      face = await this.personRepository.getFaceById(person.representativeFaceId, { viewingUserId: auth.user.id });
    } catch {
      throw new NotFoundException();
    }
    if (!face) {
      throw new NotFoundException();
    }
    if (await privateAssetHidden(this.accessRepository, auth, face.assetId)) {
      return this.spacePersonFaceThumbnail(viewer, spaceId, person.id);
    }

    const sourcePath = await this.backendMedia.getFaceThumbnailSource(face);
    if (!sourcePath) {
      throw new NotFoundException();
    }

    return this.backendMedia.generateFaceThumbnailResponse(face, sourcePath);
  }

  /**
  Private mode: the crop of the face the space person names for this viewer (their `representativeFaceId`), the chosen
  one or, when they may not see its photo, the stand-in (specs/2026-12-27-private-mode-design.md, "Counts and covers").
  */
  private async spacePersonFaceThumbnail(viewer: PrivateViewer | undefined, spaceId: string, personId: string) {
    const seen = await this.galleryPersonRepository.getSpacePersonViewerFields([personId], viewer);
    const assetFaceId = seen.get(personId)?.representativeFaceId;
    const face = assetFaceId
      ? await this.sharedSpaceRepository.getSpaceRepresentativeFaceForUpdate({
          spaceId,
          personId,
          assetFaceId,
          privateViewer: viewer,
        })
      : undefined;
    const sourcePath = face ? await this.backendMedia.getFaceThumbnailSource(face) : undefined;
    if (!face || !sourcePath) {
      throw new NotFoundException();
    }
    return this.backendMedia.generateFaceThumbnailResponse(face, sourcePath);
  }

  async getSpacePersonFaceThumbnail(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    faceId: string,
  ): Promise<ImmichMediaResponse> {
    await this.requireMembership(auth, spaceId);
    const face = await this.sharedSpaceRepository.getSpaceRepresentativeFaceForUpdate({
      spaceId,
      personId,
      assetFaceId: faceId,
      privateViewer: privateViewer(auth),
    });
    if (!face) {
      throw new NotFoundException();
    }

    const sourcePath = await this.backendMedia.getFaceThumbnailSource(face);
    if (!sourcePath) {
      throw new NotFoundException();
    }

    return this.backendMedia.generateFaceThumbnailResponse(face, sourcePath);
  }

  async updateSpacePerson(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    dto: SharedSpacePersonUpdateDto,
  ): Promise<SharedSpacePersonResponseDto> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    const person = await this.sharedSpaceRepository.getPersonById(personId);
    if (!person || person.spaceId !== spaceId) {
      throw new BadRequestException('Person not found');
    }

    if (dto.representativeFaceId) {
      const isInSpace = await this.sharedSpaceRepository.isFaceInSpace(spaceId, dto.representativeFaceId);
      // Private mode: a face on a photo the caller cannot see is not in the Space for them (as in
      // updateSpacePersonRepresentativeFace); its unlocked owner may still choose it.
      const assetId = isInSpace ? await this.sharedSpaceRepository.getAssetIdForFace(dto.representativeFaceId) : null;
      if (!assetId || (await privateAssetHidden(this.accessRepository, auth, assetId))) {
        throw new BadRequestException('Representative face must belong to an asset in the space');
      }
    }

    const sharedPersonUpdates: Parameters<typeof this.sharedSpaceRepository.updatePerson>[1] = {
      isHidden: dto.isHidden,
      representativeFaceId: dto.representativeFaceId,
    };
    if (dto.name !== undefined) {
      Object.assign(sharedPersonUpdates, { name: dto.name, ...typedNameFields(personId, auth.user.id) });
    }

    const hasSharedPersonUpdates = Object.values(sharedPersonUpdates).some((value) => value !== undefined);
    if (hasSharedPersonUpdates) {
      await this.sharedSpaceRepository.updatePerson(personId, sharedPersonUpdates);
    }

    if (dto.birthDate !== undefined) {
      await this.sharedSpaceRepository.updatePerson(personId, {
        birthDate: dto.birthDate,
        birthDateSource: 'manual',
        birthDateSourceProfileType: 'space-person',
        birthDateSourceProfileId: personId,
        birthDateSourceUpdatedAt: new Date(),
        birthDateSetById: auth.user.id,
      });
    }

    if (person.identityId && (dto.name !== undefined || dto.birthDate !== undefined || dto.isHidden !== undefined)) {
      await this.queueSpacePersonMetadataBackfill(person.identityId);
    }

    if (dto.name !== undefined) {
      const candidate = {
        id: personId,
        spaceId,
        name: dto.name,
        isHidden: dto.isHidden ?? person.isHidden,
        type: person.type,
      };
      if (isSuggestionScanTarget(candidate) && dto.name.trim() !== person.name.trim()) {
        const suggestionsEnabled = await this.areSpacePersonSuggestionsEnabled({ withCache: false });
        if (suggestionsEnabled && (await this.isSpaceFaceRecognitionEnabled(spaceId))) {
          await this.jobRepository.queue({ name: JobName.SpacePersonSuggestionScan, data: { id: personId } });
        }
      }
    }

    const alias = await this.sharedSpaceRepository.getAlias(personId, auth.user.id);

    const enriched = await this.sharedSpaceRepository.getPersonById(personId);
    if (!enriched) {
      throw new BadRequestException('Person not found');
    }

    await this.sharedSpaceRepository.logActivity({
      spaceId,
      userId: auth.user.id,
      type: SharedSpaceActivityType.PersonUpdate,
      data: { personId, personName: enriched.name ?? '' },
    });

    return this.mapSpacePerson(
      await this.spacePersonAsSeenBy(auth, enriched),
      alias?.alias ?? null,
      await this.isSpacePersonFavorite(auth, enriched),
    );
  }

  async deleteSpacePerson(auth: AuthDto, spaceId: string, personId: string): Promise<void> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    const person = await this.sharedSpaceRepository.getPersonById(personId);
    if (!person || person.spaceId !== spaceId) {
      throw new BadRequestException('Person not found');
    }

    // Private mode: once deleted, a person seen only on private photos can't be looked up; the feed withholds its name.
    const hidden = await this.galleryPersonRepository.getSpacePeopleHiddenFor([personId]);
    const privateOnly = hidden.has(personId);
    await this.sharedSpaceRepository.deletePerson(personId);
    if (person.identityId) {
      await this.queueSpacePersonMetadataBackfill(person.identityId);
    }

    await this.sharedSpaceRepository.logActivity({
      spaceId,
      userId: auth.user.id,
      type: SharedSpaceActivityType.PersonDelete,
      data: { personId, personName: person.name || '', ...(privateOnly && { privateOnly }) },
    });
  }

  async deduplicateSpacePeople(auth: AuthDto, spaceId: string): Promise<void> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Owner);

    await this.jobRepository.queue({
      name: JobName.SharedSpacePersonDedup,
      data: { spaceId },
    });
  }

  async backfillSpacePersonMetadata(input: {
    cursor?: string;
    identityId?: string;
    limit: number;
  }): Promise<{ processed: number; inherited: number; skipped: number; nextCursor?: string }> {
    const limit = Math.max(1, input.limit);
    const people = await this.sharedSpaceRepository.getSpacePersonMetadataBackfillPage({
      cursor: input.cursor,
      identityId: input.identityId,
      limit,
    });

    let inherited = 0;
    let skipped = 0;
    const suggestionScanCandidates: SpacePersonSuggestionScanCandidate[] = [];
    for (const person of people) {
      if (!person.identityId) {
        skipped++;
        continue;
      }
      const assetAdderIds = await this.sharedSpaceRepository.getSpacePersonAssetAdderIds(person.spaceId, person.id);
      const inheritance = await this.inheritSpacePersonMetadata(
        person.spaceId,
        person.id,
        person.identityId,
        assetAdderIds,
      );
      if (inheritance.didInherit) {
        inherited++;
        if (inheritance.suggestionScanCandidate) {
          suggestionScanCandidates.push(inheritance.suggestionScanCandidate);
        }
      } else {
        skipped++;
      }
    }

    await this.queueSpacePersonSuggestionScans(suggestionScanCandidates);

    return {
      processed: people.length,
      inherited,
      skipped,
      ...(people.length === limit && { nextCursor: people.at(-1)?.id }),
    };
  }

  private async queueSpacePersonMetadataBackfill(identityId?: string | null): Promise<void> {
    await this.jobRepository.queue({
      name: JobName.SharedSpacePersonMetadataBackfill,
      data: identityId ? { identityId } : {},
    });
  }

  @OnJob({ name: JobName.SharedSpaceAlbumGrantReconcile, queue: QueueName.BackgroundTask })
  async handleSharedSpaceAlbumGrantReconcile(job: JobOf<JobName.SharedSpaceAlbumGrantReconcile>): Promise<JobStatus> {
    await this.sharedSpaceRepository.reconcileAlbumGrants(job.albumIds ?? []);
    return JobStatus.Success;
  }

  // L8: low-frequency nightly backstop (see queue.service.ts's handleNightlyJobs). Sweeps every
  // album with a live grant, independent of which code path linked/unlinked it — this is what
  // catches cascade-deletion strands and any residual gap M6/L7's targeted fixes don't reach.
  @OnJob({ name: JobName.SharedSpaceAlbumGrantReconcileSweep, queue: QueueName.BackgroundTask })
  async handleSharedSpaceAlbumGrantReconcileSweep(): Promise<JobStatus> {
    const albumIds = await this.sharedSpaceRepository.getAllGrantedAlbumIds();
    await this.sharedSpaceRepository.reconcileAlbumGrants(albumIds);
    return JobStatus.Success;
  }

  // One-time recovery for the pre-idempotency-fix crashes: the duplicate-key failures left
  // SharedSpaceFaceMatch*/reconciliation jobs in the failed set with `removeOnFail` unset, where
  // they permanently occupy their stable dedup jobIds — BullMQ silently ignores any later add()
  // with the same id, so identity maintenance could never re-queue exactly the crashed work.
  // Deliberately NOT `removeOnFail: true` on the job options: jobs that fail *after* this cleanup
  // stay visible in the failed set until the same work is queued again, which clears them
  // (QueueMaintenanceRepository.prepareStableJobAdd). They used to stay parked, but since immich-32860
  // any thrown error fails a job, and one temporary error must not stop a photo's matching for good.
  // The flag is written after the sweep so a crash mid-cleanup retries on the next boot
  // (removals are idempotent), and only a non-zero cleanup kicks identity maintenance.
  @OnEvent({ name: 'AppBootstrap', workers: [ImmichWorker.Microservices] })
  async onBootstrap(): Promise<void> {
    // Two independent one-time sweeps, each gated by its OWN state key. They must not share a gate: an
    // instance that already ran the shared-space sweep below has SharedSpaceFaceJobCleanupState.cleanedAt
    // set forever, so folding the H8 prefixes into that gate would make the H8 sweep a permanent no-op on
    // every instance that boots after this fix — exactly the instances carrying the stuck jobIds it exists
    // to clear.
    await this.cleanupBlockedSharedSpaceFaceJobs();
    await this.cleanupBlockedPersonSuggestionScanJobs();
  }

  private async cleanupBlockedSharedSpaceFaceJobs(): Promise<void> {
    const state = await this.systemMetadataRepository.get(SystemMetadataKey.SharedSpaceFaceJobCleanupState);
    if (state?.cleanedAt) {
      return;
    }

    const prefixes = ['shared-space-face-match', 'space-identity-reconcile-'];
    const removed =
      (await this.queueMaintenanceRepository.removeFailedJobsByJobIdPrefix(QueueName.PeopleBackfill, prefixes)) +
      (await this.queueMaintenanceRepository.removeFailedJobsByJobIdPrefix(QueueName.FacialRecognition, prefixes));

    if (removed > 0) {
      this.logger.log(
        `Removed ${removed} failed shared-space face job(s) that were blocking their dedup jobIds; queueing face identity maintenance`,
      );
      await this.jobRepository.queue({ name: JobName.FaceIdentityBackfill, data: {} });
    }

    await this.systemMetadataRepository.set(SystemMetadataKey.SharedSpaceFaceJobCleanupState, {
      cleanedAt: new Date().toISOString(),
    });
  }

  // H8: one-time recovery for PersonSuggestionScan/SpacePersonSuggestionScan jobs that failed before
  // job.repository.ts set removeOnFail on those two job options. Those failures permanently occupy their
  // stable per-person dedup jobId — BullMQ silently ignores any later add() with the same id, so that
  // person's suggestion queue never refills, with no log and no admin-visible symptom. removeOnFail now
  // protects every NEW failure; this sweep clears the ones that got stuck before that fix shipped. Both
  // job types run only on QueueName.PeopleBackfill (person.service.ts), so there is no FacialRecognition
  // arm to sweep here, unlike cleanupBlockedSharedSpaceFaceJobs above.
  private async cleanupBlockedPersonSuggestionScanJobs(): Promise<void> {
    const state = await this.systemMetadataRepository.get(SystemMetadataKey.PersonSuggestionScanJobCleanupState);
    if (state?.cleanedAt) {
      return;
    }

    const prefixes = ['person-suggestion-scan/', 'space-person-suggestion-scan/'];
    const removed = await this.queueMaintenanceRepository.removeFailedJobsByJobIdPrefix(
      QueueName.PeopleBackfill,
      prefixes,
    );

    if (removed > 0) {
      this.logger.log(`Removed ${removed} failed person-suggestion-scan job(s) that were blocking their dedup jobIds`);
    }

    await this.systemMetadataRepository.set(SystemMetadataKey.PersonSuggestionScanJobCleanupState, {
      cleanedAt: new Date().toISOString(),
    });
  }

  // Self-heal backstop (see queue.service.ts's handleNightlyJobs): re-queues identity reconciliation
  // for every face-enabled space. A member's local person that was left unlinked from the space
  // identity — by the pre-fix crash or the multi-face reconciliation bail — collapses into one tile
  // on the next sweep, without the user doing anything.
  @OnJob({ name: JobName.SharedSpaceIdentityReconciliationSweep, queue: QueueName.BackgroundTask })
  async handleSharedSpaceIdentityReconciliationSweep(): Promise<JobStatus> {
    const spaceIds = await this.sharedSpaceRepository.getFaceRecognitionEnabledSpaceIds();
    for (const spaceId of spaceIds) {
      await this.queueSpaceIdentityReconciliation({ spaceId });
    }
    // #1317: queued after the reconciliations on the same FacialRecognition queue, so it sees their joins.
    if (await this.faceIdentityRepository.hasCrossOwnerRepairWork()) {
      await this.jobRepository.queue({ name: JobName.FaceIdentityCrossOwnerRepair, data: {} });
    }
    return JobStatus.Success;
  }

  // correctness-4: enqueue a post-commit reconciliation for the given albums. Idempotent
  // and deadlock-free — it runs after the triggering transaction commits, resolving the
  // TOCTOU race in the delete-side grant-revocation triggers. No-op for an empty set.
  private async queueAlbumGrantReconcile(albumIds: string[]): Promise<void> {
    const unique = [...new Set(albumIds)];
    if (unique.length === 0) {
      return;
    }
    await this.jobRepository.queue({
      name: JobName.SharedSpaceAlbumGrantReconcile,
      data: { albumIds: unique },
    });
  }

  /**
  L7: delete the membership row and unlink the departing user's OWNED albums (albums-6)
  in ONE transaction, so a failure between the two can never leave the ex-member's own
  album linked with no membership row backing it (or vice versa). Fork rule: never run
  `this.db` queries inside a Kysely transaction() callback — both repo calls thread the
  `trx` handle instead (mirrors recountPersons). Returns the unlinked album ids so the
  caller can run face cleanup (outside the transaction — see cleanupDepartingMemberFaces)
  and enqueue grant reconciliation.
  */
  private async removeMemberAndOwnedAlbumsAtomically(spaceId: string, userId: string): Promise<string[]> {
    return this.databaseRepository.runInTransaction(async (trx) => {
      await this.sharedSpaceRepository.removeMember(spaceId, userId, trx);
      return (await this.sharedSpaceRepository.removeOwnedAlbumLinksAddedBy(spaceId, userId, trx)) ?? [];
    });
  }

  /**
  albums-6 / L6: clean up any now-orphaned space person faces for the departing member's
  just-unlinked albums (mirrors unlinkAlbum's cleanup). Deliberately OUTSIDE the membership
  transaction (no `this.db` inside a Kysely transaction()) and re-drivable: a failure here
  doesn't roll back the already-committed membership/album-link removal — it falls back to
  the durable per-space reconcile (enqueueSpaceFaceProjectionReconcile / L6's stale-face
  sweep) instead of silently leaving stale face rows.
  */
  private async cleanupDepartingMemberFaces(
    spaceId: string,
    unlinkedAlbumIds: string[],
    faceRecognitionEnabled: boolean,
  ): Promise<void> {
    if (!faceRecognitionEnabled || unlinkedAlbumIds.length === 0) {
      return;
    }
    try {
      for (const albumId of unlinkedAlbumIds) {
        const orphanedAssetIds = await this.sharedSpaceRepository.getAlbumAssetIdsWithoutOtherSpacePath(
          spaceId,
          albumId,
        );
        if (orphanedAssetIds.length > 0) {
          await this.sharedSpaceRepository.removePersonFacesByAssetIds(spaceId, orphanedAssetIds);
        }
      }
      await this.sharedSpaceRepository.deleteOrphanedPersons(spaceId);
    } catch (error) {
      this.logger.error(`Failed to clean up departing-member space person faces for space ${spaceId}: ${error}`);
      await this.enqueueSpaceFaceProjectionReconcile([spaceId]);
    }
  }

  private async queueSpaceIdentityReconciliation(input: {
    spaceId: string;
    userId?: string;
    spacePersonId?: string;
  }): Promise<void> {
    await this.jobRepository.queue({
      name: JobName.SharedSpaceIdentityReconciliation,
      data: input,
    });
  }

  async mergeSpacePeople(
    auth: AuthDto,
    spaceId: string,
    targetPersonId: string,
    dto: SharedSpacePersonMergeDto,
  ): Promise<void> {
    await this.requireRole(auth, spaceId, SharedSpaceRole.Editor);

    if (dto.ids.length === 0) {
      throw new BadRequestException('No source people provided');
    }

    const target = await this.sharedSpaceRepository.getPersonById(targetPersonId);
    if (!target || target.spaceId !== spaceId) {
      throw new BadRequestException('Person not found');
    }

    if (dto.ids.includes(targetPersonId)) {
      throw new BadRequestException('Cannot merge a person into themselves');
    }

    const sources = [];
    for (const sourceId of dto.ids) {
      const source = await this.sharedSpaceRepository.getPersonById(sourceId);
      if (!source || source.spaceId !== spaceId) {
        throw new BadRequestException('Source person not found in this space');
      }
      sources.push(source);
    }

    // Same cross-owner policy as every other merge path (#733). An in-space merge propagates out to every
    // scope the identities are attached to, including other users' libraries, so if it would combine two of
    // another user's people it needs the instance toggle and an explicit acknowledgement.
    //
    // Resolve the toggle BEFORE the merge transaction opens: the authorizer runs inside that transaction while it
    // holds the instance-wide advisory lock, and reading config there would query a second pool connection a
    // saturated pool cannot grant, deadlocking every merge (#595). The authorizer gets an already-resolved value.
    const { server } = await this.getConfig({ withCache: false });
    // Capture the source people's face ids before the merge so any pending suggestions for
    // those faces can be resolved once the merge reassigns them to the target person.
    const movedFaceIds: Array<{ assetFaceId: string }> = [];
    for (const source of sources) {
      movedFaceIds.push(...(await this.sharedSpaceRepository.getFaceIdsForPerson(source.id)));
    }

    await this.identityMergePropagationService.mergeSpacePeople(
      auth,
      spaceId,
      targetPersonId,
      dto.ids,
      createCrossOwnerMergeAuthorizer(() => Promise.resolve(server), dto),
    );

    await this.facePersonVerdictRepository.drainPendingForFaces(movedFaceIds.map(({ assetFaceId }) => assetFaceId));
    await this.sharedSpaceRepository.logActivity({
      spaceId,
      userId: auth.user.id,
      type: SharedSpaceActivityType.PersonMerge,
      // personId lets the feed withhold the name from viewers who may not see the person (private mode).
      data: { personId: targetPersonId, personName: target.name ?? '', count: dto.ids.length },
    });
  }

  async setSpacePersonAlias(
    auth: AuthDto,
    spaceId: string,
    personId: string,
    dto: SharedSpacePersonAliasDto,
  ): Promise<void> {
    await this.requireMembership(auth, spaceId);

    const person = await this.sharedSpaceRepository.getPersonById(personId);
    if (!person || person.spaceId !== spaceId) {
      throw new BadRequestException('Person not found');
    }

    await this.sharedSpaceRepository.upsertAlias({
      personId,
      userId: auth.user.id,
      alias: dto.alias,
    });
  }

  async deleteSpacePersonAlias(auth: AuthDto, spaceId: string, personId: string): Promise<void> {
    await this.requireMembership(auth, spaceId);
    await this.sharedSpaceRepository.deleteAlias(personId, auth.user.id);
  }

  async getSpacePersonAssets(auth: AuthDto, spaceId: string, personId: string): Promise<string[]> {
    await this.requireMembership(auth, spaceId);

    const person = await this.sharedSpaceRepository.getPersonById(personId);
    if (!person || person.spaceId !== spaceId) {
      throw new BadRequestException('Person not found');
    }

    const assets = await this.sharedSpaceRepository.getPersonAssetIds(personId, privateViewer(auth));
    return assets.map((a) => a.assetId);
  }

  @OnJob({ name: JobName.SharedSpaceIdentityReconciliation, queue: QueueName.FacialRecognition })
  async handleSharedSpaceIdentityReconciliation(
    job: JobOf<JobName.SharedSpaceIdentityReconciliation>,
  ): Promise<JobStatus> {
    return this.reconcileSharedSpaceIdentities(job);
  }

  private async reconcileSharedSpaceIdentities(
    job: JobOf<JobName.SharedSpaceIdentityReconciliation>,
  ): Promise<JobStatus> {
    const space = await this.sharedSpaceRepository.getById(job.spaceId);
    if (!space || !space.faceRecognitionEnabled) {
      return JobStatus.Skipped;
    }

    const { machineLearning } = await this.getConfig({ withCache: true });
    const maxDistance = machineLearning.facialRecognition.maxDistance;

    let members;
    if (job.userId) {
      const member = await this.sharedSpaceRepository.getMember(job.spaceId, job.userId);
      members = member ? [member] : [];
    } else {
      members = await this.sharedSpaceRepository.getMembers(job.spaceId);
    }

    for (const member of members) {
      // Re-read per member: a claim applied for an earlier member can merge a space person's identity away or
      // fold a duplicate space person into another, and a stale target would fail the whole run (#1317).
      const spacePeopleWithEmbeddings = await this.sharedSpaceRepository.getSpacePersonsWithEmbeddings(
        job.spaceId,
        job.spacePersonId,
      );
      const spacePeople = spacePeopleWithEmbeddings.filter(
        (person) => (!job.spacePersonId || person.id === job.spacePersonId) && person.identityId && !person.isHidden,
      );
      const claims: SharedSpaceIdentityReconciliationClaim[] = [];
      for (const spacePerson of spacePeople) {
        const claim = await this.findStrictSpacePersonLocalIdentityClaim({
          spaceId: job.spaceId,
          memberUserId: member.userId,
          spacePerson,
          maxDistance,
        });
        if (claim) {
          claims.push(claim);
        }
      }

      for (const claim of filterUnambiguousReconciliationClaims(claims) as SharedSpaceIdentityReconciliationClaim[]) {
        await this.applySharedSpaceIdentityReconciliationClaim(claim);
      }
    }

    return JobStatus.Success;
  }

  private async findStrictSpacePersonLocalIdentityClaim(input: {
    spaceId: string;
    memberUserId: string;
    spacePerson: {
      id: string;
      identityId?: string | null;
      type: string;
      embedding: string;
      isHidden: boolean;
    };
    maxDistance: number;
  }): Promise<SharedSpaceIdentityReconciliationClaim | undefined> {
    const targetIdentityId = input.spacePerson.identityId;
    if (!targetIdentityId || input.spacePerson.isHidden) {
      return;
    }

    // #1317: only faces the space can see — the member's assets reachable through this space (direct,
    // linked library or linked album, visibility-gated). An owner-scoped scan here bound the member's
    // PRIVATE faces into the space identity, where every other account on that identity could see them.
    const matches = await this.faceSearchRepository.searchFaces({
      spaceId: input.spaceId,
      spaceAssetOwnerId: input.memberUserId,
      embedding: input.spacePerson.embedding,
      maxDistance: input.maxDistance,
      numResults: 2,
      hasPerson: true,
    });

    // Dedup by identity: the member's nearest faces (searchFaces returns raw face rows, not distinct
    // people) are often several faces of their own single person. Those collapse to one candidate
    // identity — only a genuinely ambiguous match against two *distinct* local identities should bail.
    const candidateIdentityIds = new Set<string>();
    for (const match of matches) {
      if (!match.personGroupId) {
        continue;
      }

      const person = await this.personRepository.getByGroupIdOnly(match.personGroupId);
      if (!person || person.isHidden || person.type !== input.spacePerson.type) {
        continue;
      }

      const identity = await this.faceIdentityRepository.ensurePersonIdentity(person.personGroupId);
      if (identity.id === targetIdentityId) {
        return;
      }

      candidateIdentityIds.add(identity.id);
    }

    if (candidateIdentityIds.size !== 1) {
      return;
    }
    const [candidateIdentityId] = candidateIdentityIds;

    const { sourceIdentityId, targetIdentityId: selectedTargetIdentityId } = chooseAutomaticTargetIdentity({
      bridge: 'member-join',
      localIdentityId: candidateIdentityId,
      spaceIdentityId: targetIdentityId,
    });
    const claim = buildAutomaticReconciliationClaim({
      bridge: 'member-join',
      localIdentityId: candidateIdentityId,
      spaceIdentityId: targetIdentityId,
      sourceIdentityId,
      targetIdentityId: selectedTargetIdentityId,
      sourceProfileKey: `user:${input.memberUserId}:${candidateIdentityId}`,
      targetProfileKey: `space-person:${input.spacePerson.id}`,
      hasAccessBridge: true,
      compatibleType: true,
      hasEmbedding: true,
      hiddenOrIgnored: false,
      alreadySameIdentity: false,
      sameOwnerConflict: false,
      sameSpaceConflict: false,
    });

    return claim
      ? {
          ...claim,
          spacePersonId: input.spacePerson.id,
        }
      : undefined;
  }

  private async applySharedSpaceIdentityReconciliationClaim(
    claim: SharedSpaceIdentityReconciliationClaim,
  ): Promise<void> {
    // An earlier claim in this run may have moved the space person to another identity or folded it away.
    const spacePerson = await this.sharedSpaceRepository.getPersonById(claim.spacePersonId);
    if (spacePerson?.identityId !== claim.targetIdentityId) {
      this.logger.debug(`Skipping stale identity reconciliation claim for space person ${claim.spacePersonId}`);
      return;
    }

    const identities = { targetIdentityId: claim.targetIdentityId, sourceIdentityIds: [claim.sourceIdentityId] };
    const conflicts = await this.faceIdentityRepository.getMergeConflicts(identities);

    // A personal-profile conflict means a single owner has two local people on the two identities.
    // Auto-collapsing a user's own people could be wrong, so we still refuse to merge here.
    if (conflicts.personalProfileConflictCount > 0) {
      this.logger.warn(
        `Skipping shared-space identity reconciliation for space person ${claim.spacePersonId}: personal-profile conflict`,
      );
      return;
    }

    // The same as in dedup, or this would join what dedup just kept apart. Before the collapse, which cannot be undone.
    const spacePairs =
      conflicts.spaceProfileConflictCount > 0
        ? await this.faceIdentityRepository.getSpaceMergeConflictPairs(identities)
        : [];
    if (
      spacePairs.some((pair) => isNamedApart(pair)) ||
      (await this.faceIdentityRepository.isAutomaticMergeRefused(identities))
    ) {
      this.logger.debug(
        `Skipping shared-space identity reconciliation for space person ${claim.spacePersonId}: refused`,
      );
      return;
    }

    // A space-profile conflict means the same space already has two space-people on the two
    // identities — they are the same real person bridged by a member's local profile, but dedup
    // can never close their embedding gap, so reconciliation is the only path. Collapse them
    // (loser folded into the higher-precedence survivor) before merging, otherwise mergeIdentities
    // would bail forever on the (spaceId, identityId) unique index.
    if (conflicts.spaceProfileConflictCount > 0) {
      await this.collapseSameSpaceReconciliationConflicts(claim);
    }

    await this.faceIdentityRepository.mergeIdentities({ ...identities, source: 'shared-space-evidence' });
    await this.queueSpacePersonMetadataBackfill(claim.targetIdentityId);
  }

  /**
  Collapses every same-space `shared_space_person` pair that would block the identity merge.
  For each pair the survivor is chosen by nameSource precedence (manual > inherited > auto >
  none), tie-broken by face count then id; the loser's faces and aliases move to the survivor and
  the loser row is deleted. The survivor's winning name is preserved by construction (it always
  has at least the loser's nameSource precedence). The subsequent mergeIdentities then sets the
  survivor onto the canonical target identity without colliding.
  */
  private async collapseSameSpaceReconciliationConflicts(
    claim: Pick<SharedSpaceIdentityReconciliationClaim, 'targetIdentityId' | 'sourceIdentityId'>,
  ): Promise<void> {
    const pairs = await this.faceIdentityRepository.getSpaceMergeConflictPairs({
      targetIdentityId: claim.targetIdentityId,
      sourceIdentityIds: [claim.sourceIdentityId],
    });

    for (const pair of pairs) {
      const target = {
        id: pair.targetId,
        name: pair.targetName,
        nameSource: pair.targetNameSource,
        faceCount: pair.targetFaceCount,
      };
      const source = {
        id: pair.sourceId,
        name: pair.sourceName,
        nameSource: pair.sourceNameSource,
        faceCount: pair.sourceFaceCount,
      };
      const [survivor, loser] = this.chooseSpaceConflictSurvivor(target, source);

      this.logger.log(
        `Collapsing same-space identity conflict in space ${pair.spaceId}: folding ${loser.id} (${loser.name || 'unnamed'}, ${loser.nameSource}) into ${survivor.id} (${survivor.name || 'unnamed'}, ${survivor.nameSource})`,
      );

      await this.sharedSpaceRepository.reassignPersonFacesSafe(loser.id, survivor.id);
      await this.sharedSpaceRepository.migrateAliases(loser.id, survivor.id);
      await this.sharedSpaceRepository.deletePerson(loser.id);
      await this.sharedSpaceRepository.recountPersons([survivor.id]);
    }
  }

  private chooseSpaceConflictSurvivor<T extends { id: string; nameSource: string; faceCount: number }>(
    a: T,
    b: T,
  ): [survivor: T, loser: T] {
    const [survivor, loser] = [a, b].toSorted((x, y) => {
      const precedenceDelta = getNameSourcePrecedence(y.nameSource) - getNameSourcePrecedence(x.nameSource);
      if (precedenceDelta !== 0) {
        return precedenceDelta;
      }
      const faceDelta = y.faceCount - x.faceCount;
      if (faceDelta !== 0) {
        return faceDelta;
      }
      return x.id.localeCompare(y.id);
    });
    return [survivor, loser];
  }

  @OnJob({ name: JobName.SharedSpaceFaceMatch, queue: QueueName.FacialRecognition })
  async handleSharedSpaceFaceMatch({
    spaceId,
    assetId,
    source,
  }: JobOf<JobName.SharedSpaceFaceMatch>): Promise<JobStatus> {
    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space || !space.faceRecognitionEnabled) {
      return JobStatus.Skipped;
    }

    const affectedPersonIds = await this.processSpaceFaceMatch(spaceId, assetId, {
      refreshExactMetadata: source === 'identity-backfill',
    });
    for (const spacePersonId of affectedPersonIds) {
      await this.queueSpaceIdentityReconciliation({ spaceId, spacePersonId });
    }

    // Queue dedup pass (jobId deduplication prevents queue spam)
    await this.jobRepository.queue({
      name: JobName.SharedSpacePersonDedup,
      data: { spaceId },
    });

    return JobStatus.Success;
  }

  @OnJob({ name: JobName.SharedSpaceFaceMatchFromBackfill, queue: QueueName.PeopleBackfill })
  async handleSharedSpaceFaceMatchFromBackfill({
    spaceId,
    assetId,
  }: JobOf<JobName.SharedSpaceFaceMatchFromBackfill>): Promise<JobStatus> {
    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space || !space.faceRecognitionEnabled) {
      return JobStatus.Skipped;
    }

    const affectedPersonIds = await this.processSpaceFaceMatch(spaceId, assetId, {
      refreshExactMetadata: true,
    });
    for (const spacePersonId of affectedPersonIds) {
      await this.queueSpaceIdentityReconciliation({ spaceId, spacePersonId });
    }

    await this.jobRepository.queue({
      name: JobName.SharedSpacePersonDedup,
      data: { spaceId },
    });

    return JobStatus.Success;
  }

  @OnJob({ name: JobName.SharedSpaceLibraryFaceSync, queue: QueueName.FacialRecognition })
  async handleSharedSpaceLibraryFaceSync(job: JobOf<JobName.SharedSpaceLibraryFaceSync>): Promise<JobStatus> {
    const space = await this.sharedSpaceRepository.getById(job.spaceId);
    if (!space || !space.faceRecognitionEnabled) {
      return JobStatus.Skipped;
    }

    const linkExists = await this.sharedSpaceRepository.hasLibraryLink(job.spaceId, job.libraryId);
    if (!linkExists) {
      return JobStatus.Skipped;
    }

    const batchSize = 1000;
    let afterAssetId: string | undefined;
    let affectedAny = false;

    while (true) {
      // Re-check link each batch to handle concurrent unlink
      const stillLinked = await this.sharedSpaceRepository.hasLibraryLink(job.spaceId, job.libraryId);
      if (!stillLinked) {
        this.logger.log(`Library ${job.libraryId} was unlinked from space ${job.spaceId} during sync, stopping`);
        break;
      }

      const assets = await this.galleryAssetRepository.getByLibraryIdWithFaces(job.libraryId, batchSize, afterAssetId);
      if (assets.length === 0) {
        break;
      }

      for (const asset of assets) {
        const affectedPersonIds = await this.processSpaceFaceMatch(job.spaceId, asset.id);
        affectedAny ||= affectedPersonIds.length > 0;
      }

      afterAssetId = assets.at(-1)!.id;
    }

    if (affectedAny) {
      await this.queueSpaceIdentityReconciliation({ spaceId: job.spaceId });
    }

    // Queue dedup pass after library sync completes
    await this.jobRepository.queue({
      name: JobName.SharedSpacePersonDedup,
      data: { spaceId: job.spaceId },
    });

    return JobStatus.Success;
  }

  @OnJob({ name: JobName.SharedSpaceAlbumFaceSync, queue: QueueName.FacialRecognition })
  async handleSharedSpaceAlbumFaceSync(job: JobOf<JobName.SharedSpaceAlbumFaceSync>): Promise<JobStatus> {
    const space = await this.sharedSpaceRepository.getById(job.spaceId);
    if (!space || !space.faceRecognitionEnabled) {
      return JobStatus.Skipped;
    }

    const linkExists = await this.sharedSpaceRepository.hasAlbumLink(job.spaceId, job.albumId);
    if (!linkExists) {
      return JobStatus.Skipped;
    }

    const batchSize = 1000;
    let afterAssetId: string | undefined;
    let affectedAny = false;

    while (true) {
      // Re-check link each batch to handle concurrent unlink
      const stillLinked = await this.sharedSpaceRepository.hasAlbumLink(job.spaceId, job.albumId);
      if (!stillLinked) {
        this.logger.log(`Album ${job.albumId} was unlinked from space ${job.spaceId} during sync, stopping`);
        break;
      }

      const assets = await this.galleryAssetRepository.getByAlbumIdWithFaces(
        job.albumId,
        job.spaceId,
        batchSize,
        afterAssetId,
      );
      if (assets.length === 0) {
        break;
      }

      for (const asset of assets) {
        const affectedPersonIds = await this.processSpaceFaceMatch(job.spaceId, asset.id);
        affectedAny ||= affectedPersonIds.length > 0;
      }

      afterAssetId = assets.at(-1)!.id;
    }

    if (affectedAny) {
      await this.queueSpaceIdentityReconciliation({ spaceId: job.spaceId });
    }

    // Queue dedup pass after album sync completes
    await this.jobRepository.queue({
      name: JobName.SharedSpacePersonDedup,
      data: { spaceId: job.spaceId },
    });

    return JobStatus.Success;
  }

  @OnJob({ name: JobName.SharedSpaceFaceMatchAll, queue: QueueName.FacialRecognition })
  async handleSharedSpaceFaceMatchAll({ spaceId }: JobOf<JobName.SharedSpaceFaceMatchAll>): Promise<JobStatus> {
    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space || !space.faceRecognitionEnabled) {
      return JobStatus.Skipped;
    }

    // L6: this is the durable per-space reconcile's entry point — sweep any
    // shared_space_person_face row left behind by a space-path removal that didn't go through
    // unlinkAlbum/removeMember's synchronous cleanup (cascade delete, failed fire-and-forget job).
    await this.sweepStaleSpacePersonFaces(spaceId);

    await this.jobRepository.queue({
      name: JobName.SharedSpaceFaceMatchPage,
      data: { spaceId },
    });

    return JobStatus.Success;
  }

  // L6: delete shared_space_person_face rows whose asset has no remaining space path in this
  // space, then recount + drop any person left with zero faces. Reuses the same
  // getAssetIdsWithoutOtherSpacePath "any live path?" check the synchronous cleanup paths use.
  private async sweepStaleSpacePersonFaces(spaceId: string): Promise<void> {
    const candidateAssetIds = await this.sharedSpaceRepository.getSpacePersonFaceAssetIds(spaceId);
    if (candidateAssetIds.length === 0) {
      return;
    }
    const staleAssetIds = await this.sharedSpaceRepository.getAssetIdsWithoutOtherSpacePath(spaceId, candidateAssetIds);
    if (staleAssetIds.length === 0) {
      return;
    }
    await this.sharedSpaceRepository.removePersonFacesByAssetIds(spaceId, staleAssetIds);
    await this.sharedSpaceRepository.deleteOrphanedPersons(spaceId);
  }

  @OnJob({ name: JobName.SharedSpaceFaceMatchPage, queue: QueueName.FacialRecognition })
  async handleSharedSpaceFaceMatchPage({
    spaceId,
    afterAssetId,
    batchSize,
  }: JobOf<JobName.SharedSpaceFaceMatchPage>): Promise<JobStatus> {
    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space || !space.faceRecognitionEnabled) {
      return JobStatus.Skipped;
    }

    const { pageSize, propagatedBatchSize } = this.getSharedSpaceFaceMatchPageSize(batchSize);
    const assets = await this.sharedSpaceRepository.getAssetIdsInSpacePage(spaceId, {
      limit: pageSize + 1,
      ...(afterAssetId && { afterAssetId }),
    });

    if (assets.length === 0) {
      if (afterAssetId) {
        await this.queueSharedSpaceFaceMatchFinalFollowUp(spaceId);
      }
      return JobStatus.Success;
    }

    const assetsToProcess = assets.slice(0, pageSize);
    const hasNextPage = assets.length > pageSize;

    for (const { assetId } of assetsToProcess) {
      await this.processSpaceFaceMatch(spaceId, assetId);
    }

    const lastProcessedAssetId = assetsToProcess.at(-1)?.assetId;
    if (hasNextPage && lastProcessedAssetId) {
      const nextPageSpace = await this.sharedSpaceRepository.getById(spaceId);
      if (!nextPageSpace || !nextPageSpace.faceRecognitionEnabled) {
        return JobStatus.Success;
      }

      await this.jobRepository.queue({
        name: JobName.SharedSpaceFaceMatchPage,
        data: {
          spaceId,
          afterAssetId: lastProcessedAssetId,
          ...(propagatedBatchSize && { batchSize: propagatedBatchSize }),
        },
      });
      return JobStatus.Success;
    }

    await this.queueSharedSpaceFaceMatchFinalFollowUp(spaceId);

    return JobStatus.Success;
  }

  private getSharedSpaceFaceMatchPageSize(batchSize: number | undefined): {
    pageSize: number;
    propagatedBatchSize?: number;
  } {
    const candidate = batchSize ?? this.sharedSpaceFaceMatchBatchSize;
    const finiteCandidate = Number.isFinite(candidate) ? candidate : this.sharedSpaceFaceMatchBatchSize;
    const pageSize = Math.min(this.sharedSpaceFaceMatchBatchSize, Math.max(1, Math.floor(finiteCandidate)));
    const propagatedBatchSize =
      batchSize !== undefined && Number.isFinite(batchSize) && batchSize > 0 ? pageSize : undefined;

    return { pageSize, propagatedBatchSize };
  }

  private async queueSharedSpaceFaceMatchFinalFollowUp(spaceId: string): Promise<void> {
    const finalSpace = await this.sharedSpaceRepository.getById(spaceId);
    if (!finalSpace || !finalSpace.faceRecognitionEnabled) {
      return;
    }

    await this.jobRepository.queue({
      name: JobName.SharedSpacePersonDedup,
      data: { spaceId },
    });

    await this.queueSpaceIdentityReconciliation({ spaceId });
  }

  @OnJob({ name: JobName.SharedSpacePersonDedup, queue: QueueName.FacialRecognition })
  async handleSharedSpacePersonDedup(job: JobOf<JobName.SharedSpacePersonDedup>): Promise<JobStatus> {
    const space = await this.sharedSpaceRepository.getById(job.spaceId);
    if (!space || !space.faceRecognitionEnabled) {
      this.logger.debug(`Dedup skipped for space ${job.spaceId}: ${space ? 'face recognition disabled' : 'not found'}`);
      return JobStatus.Skipped;
    }

    // Single-flight: at most one dedup chain per space. Only the initial trigger (pass 1) is gated —
    // a follow-up (pass >= 2) IS the running chain and must continue. The bare initial jobId only
    // de-duplicates triggers while pass 1 is in flight; once a chain advances to pass-scoped
    // follow-ups the bare id frees, so without this guard the next external trigger (e.g. a bulk
    // face-assign run) starts a parallel chain — doubling the work and reviving the
    // removeOnComplete/stalled-recovery orphan race on the shared pass-scoped jobIds.
    const pass = job.pass ?? 1;
    if (pass === 1 && (await this.queueMaintenanceRepository.hasInFlightDedupChain(job.spaceId))) {
      this.logger.debug(`Dedup skipped for space ${job.spaceId}: a dedup chain is already running`);
      return JobStatus.Skipped;
    }

    const { machineLearning } = await this.getConfig({ withCache: true });
    const maxDistance = machineLearning.facialRecognition.maxDistance;

    // Repair persons that have faces but lost their representativeFaceId
    // (e.g., after force-detection reset). Without this, they are invisible
    // to getSpacePersonsWithEmbeddings due to the INNER JOIN on face_search.
    await this.sharedSpaceRepository.repairInvalidRepresentativeFaces(job.spaceId);
    await this.sharedSpaceRepository.repairOrphanedRepresentativeFaces(job.spaceId);

    // One pass per job. A single in-process up-to-100-pass loop on a large space (e.g. Hagen's
    // 563k-asset space) easily ran for minutes — far longer than BullMQ's 30s lock. When the lock
    // expired mid-pass the entry could be orphaned in the "active" list with no recovery, starving
    // the whole concurrency-1 FacialRecognition queue (core face recognition included). Each
    // invocation now does exactly ONE pass and re-queues a fresh, short follow-up when a merge
    // happened, carrying a pass counter that is capped to prevent a runaway chain.
    const affectedIdentityIds = new Set<string>();
    let mergedAny = false;

    const persons = await this.sharedSpaceRepository.getSpacePersonsWithEmbeddings(job.spaceId);
    this.logger.log(`Dedup pass ${pass} for space ${job.spaceId}: ${persons.length} persons to check`);

    if (persons.length <= 1) {
      // Safety net: drop space-persons left with no faces.
      await this.sharedSpaceRepository.deleteOrphanedPersons(job.spaceId);
      return JobStatus.Success;
    }

    const deletedIds = new Set<string>();
    const targetIds = new Set<string>();
    let passMerges = 0;

    for (const person of persons) {
      if (deletedIds.has(person.id)) {
        continue;
      }

      if (person.isHidden) {
        continue;
      }

      const matches = await this.sharedSpaceRepository.findClosestSpacePerson(job.spaceId, person.embedding, {
        maxDistance,
        numResults: 2,
        excludePersonIds: [person.id, ...deletedIds],
        type: person.type,
      });

      if (matches.length === 0) {
        continue;
      }

      const compatibleMatches: Array<{ person: (typeof persons)[number]; distance: number }> = [];
      for (const match of matches) {
        const matchPerson = persons.find((p) => p.id === match.personId);
        if (!matchPerson || deletedIds.has(match.personId)) {
          this.logger.debug(
            `Dedup: skipping stale match ${match.personId} for person ${person.id} (already merged in this pass)`,
          );
          continue;
        }
        if (matchPerson.isHidden || matchPerson.type !== person.type) {
          continue;
        }
        compatibleMatches.push({ person: matchPerson, distance: match.distance });
      }

      if (compatibleMatches.length !== 1) {
        continue;
      }

      const { person: matchPerson, distance } = compatibleMatches[0];

      if (
        person.identityId &&
        matchPerson.identityId &&
        person.identityId !== matchPerson.identityId &&
        !(await this.mayJoinSpacePeopleIdentities(person, matchPerson, { maxDistance, deletedIds: [...deletedIds] }))
      ) {
        this.logger.debug(`Dedup: keeping ${person.id} and ${matchPerson.id} apart`);
        continue;
      }

      // Determine target (more faces) and source
      const [target, source] =
        person.faceCount >= matchPerson.faceCount ? [person, matchPerson] : [matchPerson, person];

      this.logger.log(
        `Dedup: merging person ${source.id} (${source.name || 'unnamed'}, ${source.faceCount} faces) into ${target.id} (${target.name || 'unnamed'}, ${target.faceCount} faces), distance=${distance.toFixed(4)}`,
      );

      // Reassign faces and migrate aliases
      const movedFaceIds = await this.sharedSpaceRepository.getFaceIdsForPerson(source.id);
      await this.sharedSpaceRepository.reassignPersonFacesSafe(source.id, target.id);
      await this.facePersonVerdictRepository.drainPendingForFaces(movedFaceIds.map(({ assetFaceId }) => assetFaceId));
      await this.sharedSpaceRepository.migrateAliases(source.id, target.id);

      // Refresh representativeFaceId to a face with a valid embedding from the merged pool
      if (target.representativeFaceSource !== 'manual') {
        const newRepFace = await this.sharedSpaceRepository.getFirstFaceIdForPerson(target.id);
        if (newRepFace && newRepFace !== target.representativeFaceId) {
          try {
            await this.sharedSpaceRepository.updatePerson(target.id, { representativeFaceId: newRepFace });
          } catch (error) {
            this.logger.warn(`Dedup: failed to update representativeFaceId for target ${target.id}: ${error}`);
          }
        }
      }

      // Determine merged properties
      const updates: Parameters<typeof this.sharedSpaceRepository.updatePerson>[1] = {};
      if (!target.name && source.name) {
        // The name keeps its provenance, so a typed name still crosses spaces only with its author (#1317).
        const typedHere = source.nameSourceProfileType === 'space-person' && source.nameSourceProfileId === source.id;
        Object.assign(updates, {
          name: source.name,
          nameSource: source.nameSource,
          nameSourceProfileType: source.nameSourceProfileType,
          nameSourceProfileId: typedHere ? target.id : source.nameSourceProfileId,
          nameSourceUpdatedAt: source.nameSourceUpdatedAt,
          nameSetById: source.nameSetById,
        });
      }

      // Update and delete separately so deletePerson still runs if updatePerson fails
      try {
        if (Object.keys(updates).length > 0) {
          await this.sharedSpaceRepository.updatePerson(target.id, updates);
        }
      } catch (error) {
        // Target may have been concurrently deleted — faces were already reassigned, continue to delete source
        this.logger.warn(`Dedup: updatePerson failed for target ${target.id}: ${error}`);
      }

      try {
        await this.sharedSpaceRepository.deletePerson(source.id);
      } catch (error) {
        // Source may have been concurrently deleted — safe to ignore
        this.logger.warn(`Dedup: deletePerson failed for source ${source.id}: ${error}`);
      }

      // Only now that the source is gone: while both are in the space, mergeIdentities refuses the pair, and the next
      // match of their photos would split the two people again (#1682).
      const identityId = target.identityId ?? source.identityId;
      if (identityId) {
        if (!target.identityId) {
          await this.sharedSpaceRepository.updatePerson(target.id, { identityId });
        } else if (source.identityId && source.identityId !== identityId) {
          await this.collapseSameSpaceReconciliationConflicts({
            targetIdentityId: identityId,
            sourceIdentityId: source.identityId,
          });
          await this.faceIdentityRepository.mergeIdentities({
            targetIdentityId: identityId,
            sourceIdentityIds: [source.identityId],
            source: 'shared-space-evidence',
          });
        }
        await this.inheritSpacePersonMetadata(job.spaceId, target.id, identityId);
        affectedIdentityIds.add(identityId);
      }

      deletedIds.add(source.id);
      targetIds.add(target.id);
      passMerges++;
      mergedAny = true;
    }

    if (targetIds.size > 0) {
      await this.sharedSpaceRepository.recountPersons([...targetIds]);
    }

    // Clean up orphaned persons (no faces linked) as a safety net. Cheap and idempotent, so it runs
    // each pass rather than only on convergence.
    await this.sharedSpaceRepository.deleteOrphanedPersons(job.spaceId);

    for (const identityId of affectedIdentityIds) {
      await this.queueSpacePersonMetadataBackfill(identityId);
    }

    this.logger.log(`Dedup pass ${pass} for space ${job.spaceId} complete: ${passMerges} merges`);

    // Re-queue a fresh, short follow-up pass while merges are still happening, capped to avoid a
    // runaway chain. The follow-up uses a pass-scoped jobId (see QueueMaintenanceRepository.getJobOptions) so it
    // enqueues even though this job is still "active".
    if (mergedAny) {
      if (pass < SHARED_SPACE_DEDUP_MAX_PASSES) {
        await this.jobRepository.queue({
          name: JobName.SharedSpacePersonDedup,
          data: { spaceId: job.spaceId, pass: pass + 1 },
        });
      } else {
        this.logger.error(
          `Dedup for space ${job.spaceId} reached the ${SHARED_SPACE_DEDUP_MAX_PASSES}-pass cap — stopping to prevent a runaway chain`,
        );
      }
    }

    return JobStatus.Success;
  }

  /**
  Whether dedup may join the identities of two look-alike people of a space, and so the people themselves: joined
  without their identities, they would come apart at the next match. An identity reaches every account and space it is
  on, so this asks the rules for automatic merges (specs/2026-05-05-accessible-identity-merge-cases-design.md).
  */
  private async mayJoinSpacePeopleIdentities(
    person: SpacePersonWithEmbedding,
    match: SpacePersonWithEmbedding,
    options: { maxDistance: number; deletedIds: string[] },
  ): Promise<boolean> {
    const identities = { targetIdentityId: person.identityId!, sourceIdentityIds: [match.identityId!] };
    // One owner with a person on each identity keeps the two apart (#1227).
    const { personalProfileConflictCount } = await this.faceIdentityRepository.getMergeConflicts(identities);
    if (personalProfileConflictCount > 0 || (await this.faceIdentityRepository.isAutomaticMergeRefused(identities))) {
      return false;
    }

    for (const pair of await this.faceIdentityRepository.getSpaceMergeConflictPairs(identities)) {
      if (isNamedApart(pair)) {
        return false;
      }

      // Each must look like nobody but the other, in every space that shows both, or it could be somebody else.
      for (const { embedding, type } of [person, match]) {
        const rivals = await this.sharedSpaceRepository.findClosestSpacePerson(pair.spaceId, embedding, {
          maxDistance: options.maxDistance,
          numResults: 1,
          excludePersonIds: [pair.sourceId, pair.targetId, ...options.deletedIds],
          type,
        });
        if (rivals.length > 0) {
          return false;
        }
      }
    }
    return true;
  }

  @OnJob({ name: JobName.SharedSpacePersonMetadataBackfill, queue: QueueName.PeopleBackfill })
  async handleSharedSpacePersonMetadataBackfill({
    cursor,
    identityId,
    limit = 1000,
    restore,
  }: JobOf<JobName.SharedSpacePersonMetadataBackfill>): Promise<JobStatus> {
    const result = await this.backfillSpacePersonMetadata({ cursor, identityId, limit });
    if (result.nextCursor) {
      await this.jobRepository.queue({
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: { cursor: result.nextCursor, identityId, limit, restore },
      });
    } else if (restore) {
      await this.systemMetadataRepository.set(SystemMetadataKey.SpacePersonMetadataRestoreState, {
        finishedAt: new Date().toISOString(),
      });
    }
    return JobStatus.Success;
  }

  @OnJob({ name: JobName.SharedSpaceBulkAddAssets, queue: QueueName.BackgroundTask })
  async handleSharedSpaceBulkAddAssets({
    spaceId,
    userId,
  }: JobOf<JobName.SharedSpaceBulkAddAssets>): Promise<JobStatus> {
    const member = await this.sharedSpaceRepository.getMember(spaceId, userId);
    if (!member || ROLE_HIERARCHY[member.role as SharedSpaceRole] < ROLE_HIERARCHY[SharedSpaceRole.Editor]) {
      return JobStatus.Skipped;
    }

    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space) {
      return JobStatus.Skipped;
    }

    let count: number;
    try {
      count = await this.sharedSpaceRepository.bulkAddUserAssets(spaceId, userId);
    } catch (error) {
      this.logger.error(`Bulk add assets failed for space ${spaceId}: ${error}`);
      return JobStatus.Failed;
    }

    if (count === 0) {
      return JobStatus.Success;
    }

    await this.sharedSpaceRepository.update(spaceId, { lastActivityAt: new Date() });

    await this.sharedSpaceRepository.logActivity({
      spaceId,
      userId,
      type: SharedSpaceActivityType.AssetAdd,
      data: { count, bulk: true },
    });

    if (space.faceRecognitionEnabled) {
      await this.jobRepository.queue({
        name: JobName.SharedSpaceFaceMatchAll,
        data: { spaceId },
      });
    }

    const notification = await this.notificationRepository.create({
      userId,
      type: NotificationType.Custom,
      level: NotificationLevel.Success,
      title: 'Bulk add complete',
      description: `${count} photos added to space`,
      data: JSON.stringify({ spaceId }),
    });
    this.websocketRepository.clientSend('on_notification', userId, mapNotification(notification));

    return JobStatus.Success;
  }

  private async processSpaceFaceMatch(
    spaceId: string,
    assetId: string,
    options: { refreshExactMetadata?: boolean } = {},
  ): Promise<string[]> {
    const isAssetInSpace = await this.sharedSpaceRepository.isAssetInSpace(spaceId, assetId);
    if (!isAssetInSpace) {
      return [];
    }

    const spaceAsset = await this.sharedSpaceRepository.getSpaceAssetAdder(spaceId, assetId);
    const assetAdderId = spaceAsset?.addedById ?? null;
    const affectedPersonIds = new Set<string>();
    const recountPersonIds = new Set<string>();
    const stalePersonIds = new Set<string>();
    let maxDistance: number | undefined;

    const faces = await this.sharedSpaceRepository.getAssetFacesForMatching(assetId);
    for (const face of faces) {
      const selectedSpaceAssignments = await this.getSpaceFaceAssignments(spaceId, face);

      // Strict gate: only faces native recognition has already assigned to a global
      // person are eligible to join a space-person. This guarantees every face in a
      // space-person belongs to a density-validated native cluster and eliminates the
      // single-face chaining bug reported in #272.
      if (!face.personId) {
        // Somebody took it off this person, here or in another space (#1227). Old rows without such a verdict stay
        // (specs/2026-04-08-space-face-clustering-design.md), and so does the face of a person its owner deleted.
        if (!face.identityId && (await this.isTakenOff(face.id, selectedSpaceAssignments))) {
          for (const personId of await this.sharedSpaceRepository.removePersonFaceAssignmentsForSpaceFace(
            spaceId,
            face.id,
          )) {
            recountPersonIds.add(personId);
            stalePersonIds.add(personId);
          }
        }
        continue;
      }

      if (face.identityId === null) {
        continue;
      }

      let spacePerson: SpacePersonMatchResult;
      if (face.identityId) {
        const type = face.type ?? 'person';
        const identitySpacePerson = await this.findOrCreateCompatibleSpacePersonForIdentity({
          spaceId,
          faceId: face.id,
          personId: face.personId,
          identityId: face.identityId,
          type,
        });

        if (
          identitySpacePerson &&
          this.isExactSelectedSpaceAssignment(selectedSpaceAssignments, {
            personId: identitySpacePerson.id,
            identityId: face.identityId,
            type,
          })
        ) {
          if (options.refreshExactMetadata) {
            await this.inheritSpacePersonMetadata(spaceId, identitySpacePerson.id, face.identityId, assetAdderId);
          }
          continue;
        }

        if (selectedSpaceAssignments.length > 0) {
          const removedPersonIds = await this.sharedSpaceRepository.removePersonFaceAssignmentsForSpaceFace(
            spaceId,
            face.id,
          );
          for (const personId of removedPersonIds) {
            recountPersonIds.add(personId);
            stalePersonIds.add(personId);
          }
        }

        if (!identitySpacePerson) {
          continue;
        }

        spacePerson = identitySpacePerson;
      } else {
        if (selectedSpaceAssignments.length > 0) {
          continue;
        }
        if (!face.embedding) {
          continue;
        }
        if (maxDistance === undefined) {
          const { machineLearning } = await this.getConfig({ withCache: true });
          maxDistance = machineLearning.facialRecognition.maxDistance;
        }
        spacePerson = await this.findOrCreateSpacePersonForLegacyFace({
          spaceId,
          faceId: face.id,
          personId: face.personId,
          embedding: face.embedding,
          maxDistance,
        });
      }

      await this.sharedSpaceRepository.addPersonFaces([{ personId: spacePerson.id, assetFaceId: face.id }], {
        skipRecount: true,
      });
      let inheritedIdentityId = spacePerson.identityId ?? null;
      if (
        spacePerson.identityId &&
        spacePerson.sourceIdentityId &&
        spacePerson.identityId !== spacePerson.sourceIdentityId
      ) {
        inheritedIdentityId = await this.mergeIdentitiesForSpacePersonEvidence({
          spaceId,
          targetSpacePersonId: spacePerson.id,
          candidateIdentityIds: [spacePerson.identityId, spacePerson.sourceIdentityId],
        });
        await this.queueSpacePersonMetadataBackfill(inheritedIdentityId);
      }
      if (inheritedIdentityId) {
        await this.inheritSpacePersonMetadata(spaceId, spacePerson.id, inheritedIdentityId, assetAdderId);
      }
      affectedPersonIds.add(spacePerson.id);
      recountPersonIds.add(spacePerson.id);
    }

    // Process pet faces (detected by pet detection, no embeddings)
    const petFaces = await this.sharedSpaceRepository.getPetFacesForAsset(assetId);
    for (const petFace of petFaces) {
      const selectedSpaceAssignments = await this.getSpaceFaceAssignments(spaceId, petFace);

      if (!petFace.personId) {
        continue;
      }

      let spacePerson: SpacePersonMatchResult | undefined;
      if (petFace.identityId) {
        spacePerson = await this.findOrCreateCompatibleSpacePersonForIdentity({
          spaceId,
          faceId: petFace.id,
          personId: petFace.personId,
          identityId: petFace.identityId,
          type: 'pet',
        });

        if (
          spacePerson &&
          this.isExactSelectedSpaceAssignment(selectedSpaceAssignments, {
            personId: spacePerson.id,
            identityId: petFace.identityId,
            type: 'pet',
          })
        ) {
          if (options.refreshExactMetadata) {
            await this.inheritSpacePersonMetadata(spaceId, spacePerson.id, petFace.identityId, assetAdderId);
          }
          continue;
        }

        if (selectedSpaceAssignments.length > 0) {
          const removedPersonIds = await this.sharedSpaceRepository.removePersonFaceAssignmentsForSpaceFace(
            spaceId,
            petFace.id,
          );
          for (const personId of removedPersonIds) {
            recountPersonIds.add(personId);
            stalePersonIds.add(personId);
          }
        }

        if (!spacePerson) {
          continue;
        }
      } else {
        if (selectedSpaceAssignments.length > 0) {
          continue;
        }
        const existingSpacePerson = await this.sharedSpaceRepository.findSpacePersonByLinkedPersonId(
          spaceId,
          petFace.personId,
        );
        const representativeFaceId = existingSpacePerson
          ? petFace.id
          : await this.getNewSpacePersonRepresentativeFaceId({
              spaceId,
              fallbackFaceId: petFace.id,
              personalPersonId: petFace.personId,
            });
        spacePerson =
          existingSpacePerson ??
          (await this.sharedSpaceRepository.createPerson({
            spaceId,
            name: '',
            representativeFaceId,
            type: 'pet',
          }));
      }

      await this.sharedSpaceRepository.addPersonFaces([{ personId: spacePerson.id, assetFaceId: petFace.id }], {
        skipRecount: true,
      });
      if (spacePerson.identityId) {
        await this.inheritSpacePersonMetadata(spaceId, spacePerson.id, spacePerson.identityId, assetAdderId);
      }
      affectedPersonIds.add(spacePerson.id);
      recountPersonIds.add(spacePerson.id);
    }

    if (recountPersonIds.size > 0) {
      await this.sharedSpaceRepository.recountPersons([...recountPersonIds]);
    }
    if (stalePersonIds.size > 0) {
      await this.sharedSpaceRepository.deleteOrphanedPersonsByIds(spaceId, [...stalePersonIds]);
    }
    return [...affectedPersonIds];
  }

  /**
  The space people holding a face. When recognition made a new person of an old one's faces, the old one's space person
  is handed over first, so the face is already where it belongs (#1683).
  */
  private async getSpaceFaceAssignments(
    spaceId: string,
    face: { id: string; personId: string | null; identityId?: string | null },
  ): Promise<SpaceFaceAssignment[]> {
    const assignments = await this.sharedSpaceRepository.getPersonFaceAssignmentsForSpace(face.id, spaceId);
    for (const { identityId } of face.personId && face.identityId ? assignments : []) {
      if (
        identityId &&
        identityId !== face.identityId &&
        (await this.faceIdentityRepository.carryOverRegroupedPerson(identityId, face.identityId!))
      ) {
        await this.queueSpacePersonMetadataBackfill(face.identityId);
        return this.sharedSpaceRepository.getPersonFaceAssignmentsForSpace(face.id, spaceId);
      }
    }
    return assignments;
  }

  private async findOrCreateCompatibleSpacePersonForIdentity(input: {
    spaceId: string;
    faceId: string;
    personId: string;
    identityId: string;
    type: string;
  }): Promise<SpacePersonMatchResult | undefined> {
    const existingByIdentity = await this.sharedSpaceRepository.getSpacePersonByIdentity(
      input.spaceId,
      input.identityId,
    );
    if (existingByIdentity) {
      if (existingByIdentity.type && existingByIdentity.type !== input.type) {
        return undefined;
      }
      return existingByIdentity;
    }

    const representativeFaceId = await this.getNewSpacePersonRepresentativeFaceId({
      spaceId: input.spaceId,
      fallbackFaceId: input.faceId,
      personalPersonId: input.personId,
    });

    // Race-safe create: concurrent SharedSpaceFaceMatch* jobs carrying faces of this same identity
    // may have created the space person between our getSpacePersonByIdentity check above and here.
    // createOrGetPersonForIdentity returns the winner's row instead of crashing on the
    // (spaceId, identityId) unique index; re-apply the type-compat check since the raced-in row may
    // belong to a different type.
    const spacePerson = await this.sharedSpaceRepository.createOrGetPersonForIdentity({
      spaceId: input.spaceId,
      identityId: input.identityId,
      name: '',
      representativeFaceId,
      type: input.type,
    });
    if (spacePerson.type && spacePerson.type !== input.type) {
      return undefined;
    }
    return spacePerson;
  }

  /** Whether a human said the face is not the person holding it. */
  private async isTakenOff(assetFaceId: string, assignments: SpaceFaceAssignment[]): Promise<boolean> {
    for (const { personId: spacePersonId, identityId } of assignments) {
      const settled = await this.faceAssignmentService.getSettledFaceIds([assetFaceId], { spacePersonId, identityId });
      if (settled.size > 0) {
        return true;
      }
    }
    return false;
  }

  private isExactSelectedSpaceAssignment(
    assignments: SpaceFaceAssignment[],
    target: { personId: string; identityId: string; type: string },
  ): boolean {
    return (
      assignments.length === 1 &&
      assignments[0].personId === target.personId &&
      assignments[0].identityId === target.identityId &&
      assignments[0].type === target.type
    );
  }

  private async findOrCreateSpacePersonForLegacyFace(input: {
    spaceId: string;
    faceId: string;
    personId: string;
    embedding: string;
    maxDistance: number;
  }): Promise<SpacePersonMatchResult> {
    const existingSpacePerson = await this.sharedSpaceRepository.findSpacePersonByLinkedPersonId(
      input.spaceId,
      input.personId,
    );

    if (existingSpacePerson) {
      return existingSpacePerson;
    }

    const matches = await this.sharedSpaceRepository.findClosestSpacePerson(input.spaceId, input.embedding, {
      maxDistance: input.maxDistance,
      numResults: 1,
    });

    if (matches.length > 0) {
      return { id: matches[0].personId, identityId: matches[0].identityId ?? null };
    }

    const representativeFaceId = await this.getNewSpacePersonRepresentativeFaceId({
      spaceId: input.spaceId,
      fallbackFaceId: input.faceId,
      personalPersonId: input.personId,
    });

    return this.sharedSpaceRepository.createPerson({
      spaceId: input.spaceId,
      name: '',
      representativeFaceId,
      type: 'person',
    });
  }

  private async getNewSpacePersonRepresentativeFaceId(input: {
    spaceId: string;
    fallbackFaceId: string;
    personalPersonId: string | null;
  }): Promise<string> {
    if (!input.personalPersonId) {
      return input.fallbackFaceId;
    }

    const person = await this.personRepository.getByGroupIdOnly(input.personalPersonId);
    if (!person?.thumbnailPath || !person.faceAssetId) {
      return input.fallbackFaceId;
    }

    if (person.faceAssetId === input.fallbackFaceId) {
      return input.fallbackFaceId;
    }

    const isFeatureFaceInSpace = await this.sharedSpaceRepository.isFaceInSpace(input.spaceId, person.faceAssetId);
    return isFeatureFaceInSpace ? person.faceAssetId : input.fallbackFaceId;
  }

  private async mergeIdentitiesForSpacePersonEvidence(input: {
    spaceId: string;
    targetSpacePersonId: string;
    candidateIdentityIds: string[];
  }): Promise<string> {
    const targetSpacePerson = await this.sharedSpaceRepository.getPersonById(input.targetSpacePersonId);
    const candidates = [...new Set(input.candidateIdentityIds.filter(Boolean))];
    const evidence = await this.sharedSpaceRepository.getIdentityEvidenceForSpacePerson(
      input.spaceId,
      input.targetSpacePersonId,
      candidates,
    );

    if (!targetSpacePerson || targetSpacePerson.spaceId !== input.spaceId || evidence.length === 0) {
      return candidates[0];
    }

    const types = new Set(evidence.map((item) => item.type));
    if (types.size > 1) {
      this.logger.warn(`Skipping identity merge for space person ${input.targetSpacePersonId}: incompatible types`);
      return (
        targetSpacePerson.identityId ??
        evidence.toSorted((a, b) => a.identityId.localeCompare(b.identityId))[0].identityId
      );
    }

    // Hoisted so the ternary's branches don't share a trailing `.identityId`
    // (unicorn/prefer-minimal-ternary). Safe to evaluate eagerly: when `evidence`
    // is empty, `evidence.some(...)` is false, so the old code took this same
    // branch and threw identically.
    const strongestEvidenceIdentityId = evidence.toSorted((a, b) => {
      const supportDelta = b.supportingFaceCount - a.supportingFaceCount;
      return supportDelta === 0 ? a.identityId.localeCompare(b.identityId) : supportDelta;
    })[0].identityId;
    const targetIdentityId =
      targetSpacePerson.identityId && evidence.some((item) => item.identityId === targetSpacePerson.identityId)
        ? targetSpacePerson.identityId
        : strongestEvidenceIdentityId;

    const sourceIdentityIds = evidence
      .map((item) => item.identityId)
      .filter((identityId) => identityId !== targetIdentityId)
      .toSorted();

    if (sourceIdentityIds.length > 0) {
      await this.faceIdentityRepository.mergeIdentities({
        targetIdentityId,
        sourceIdentityIds,
        source: 'shared-space-evidence',
      });
    }

    if (targetSpacePerson.identityId !== targetIdentityId) {
      await this.sharedSpaceRepository.updatePerson(input.targetSpacePersonId, { identityId: targetIdentityId });
    }

    return targetIdentityId;
  }

  private async inheritSpacePersonMetadata(
    spaceId: string,
    spacePersonId: string,
    identityId: string,
    assetAdderIdOrIds?: string | string[] | null,
  ): Promise<SpacePersonMetadataInheritanceResult> {
    const person = await this.sharedSpaceRepository.getPersonById(spacePersonId);
    if (!person || person.spaceId !== spaceId) {
      return { didInherit: false };
    }
    const assetAdderIds = Array.isArray(assetAdderIdOrIds)
      ? assetAdderIdOrIds
      : assetAdderIdOrIds
        ? [assetAdderIdOrIds]
        : [];

    const metadataCandidates = await this.sharedSpaceRepository.getMetadataInheritanceCandidates({
      spaceId,
      identityId,
      assetAdderIds,
    });
    const candidates = metadataCandidates.filter((item) => item.type === person.type);
    const updates: Parameters<typeof this.sharedSpaceRepository.updatePerson>[1] = {};
    const now = new Date();
    const nameCandidates = candidates.filter((candidate) => candidate.name.trim().length > 0);
    const birthDateCandidates = candidates.filter((candidate) => candidate.birthDate !== null);
    const nameCandidate = this.selectMetadataCandidate(nameCandidates, (candidate) => candidate.name.trim());
    const birthDateCandidate = this.selectMetadataCandidate(
      birthDateCandidates,
      (candidate) => asDateString(candidate.birthDate) ?? '',
    );

    if ((person.nameSource === 'none' || person.nameSource === 'inherited') && nameCandidate) {
      const nameSourceProfileType = nameCandidate.candidate.sourceProfileType ?? 'user-person';
      const nameSourceProfileId = nameCandidate.candidate.sourceProfileId ?? nameCandidate.candidate.personId;
      // Skip when the inherited value and its provenance are unchanged — the metadata backfill scans
      // every space person, and re-stamping nameSourceUpdatedAt rewrites the row (updatedAt trigger)
      // on every pass even though nothing changed.
      const nameUnchanged =
        person.nameSource === 'inherited' &&
        person.name === nameCandidate.value &&
        person.nameSourceProfileType === nameSourceProfileType &&
        person.nameSourceProfileId === nameSourceProfileId;
      if (!nameUnchanged) {
        updates.name = nameCandidate.value;
        updates.nameSource = 'inherited';
        updates.nameSourceProfileType = nameSourceProfileType;
        updates.nameSourceProfileId = nameSourceProfileId;
        updates.nameSourceUpdatedAt = now;
      }
    } else if (person.nameSource === 'inherited' && nameCandidates.length === 0) {
      updates.name = '';
      updates.nameSource = 'none';
      updates.nameSourceProfileType = null;
      updates.nameSourceProfileId = null;
      updates.nameSourceUpdatedAt = null;
    }

    if ((person.birthDateSource === 'none' || person.birthDateSource === 'inherited') && birthDateCandidate) {
      const birthDateSourceProfileType = birthDateCandidate.candidate.sourceProfileType ?? 'user-person';
      const birthDateSourceProfileId =
        birthDateCandidate.candidate.sourceProfileId ?? birthDateCandidate.candidate.personId;
      const birthDateUnchanged =
        person.birthDateSource === 'inherited' &&
        asDateString(person.birthDate) === birthDateCandidate.value &&
        person.birthDateSourceProfileType === birthDateSourceProfileType &&
        person.birthDateSourceProfileId === birthDateSourceProfileId;
      if (!birthDateUnchanged) {
        updates.birthDate = birthDateCandidate.value;
        updates.birthDateSource = 'inherited';
        updates.birthDateSourceProfileType = birthDateSourceProfileType;
        updates.birthDateSourceProfileId = birthDateSourceProfileId;
        updates.birthDateSourceUpdatedAt = now;
      }
    } else if (person.birthDateSource === 'inherited' && birthDateCandidates.length === 0) {
      updates.birthDate = null;
      updates.birthDateSource = 'none';
      updates.birthDateSourceProfileType = null;
      updates.birthDateSourceProfileId = null;
      updates.birthDateSourceUpdatedAt = null;
    }

    if (Object.keys(updates).length > 0) {
      await this.sharedSpaceRepository.updatePerson(spacePersonId, updates);
      const nextName = updates.name ?? person.name;
      const nameChanged = typeof updates.name === 'string' && updates.name.trim() !== person.name.trim();
      return {
        didInherit: true,
        ...(nameChanged &&
          isSuggestionScanTarget({ ...person, name: nextName }) && {
            suggestionScanCandidate: { ...person, name: nextName },
          }),
      };
    }
    return { didInherit: false };
  }

  private async areSpacePersonSuggestionsEnabled({ withCache }: { withCache: boolean }): Promise<boolean> {
    const { machineLearning } = await this.getConfig({ withCache });
    return isFaceSuggestionEnabled(machineLearning);
  }

  private async isSpaceFaceRecognitionEnabled(spaceId: string, cache = new Map<string, boolean>()): Promise<boolean> {
    const cached = cache.get(spaceId);
    if (cached !== undefined) {
      return cached;
    }

    const space = await this.sharedSpaceRepository.getById(spaceId);
    const enabled = !!space?.faceRecognitionEnabled;
    cache.set(spaceId, enabled);
    return enabled;
  }

  private async queueSpacePersonSuggestionScans(candidates: SpacePersonSuggestionScanCandidate[]): Promise<void> {
    if (candidates.length === 0) {
      return;
    }

    const suggestionsEnabled = await this.areSpacePersonSuggestionsEnabled({ withCache: false });
    if (!suggestionsEnabled) {
      return;
    }

    const queuedIds = new Set<string>();
    const spaceEnabledCache = new Map<string, boolean>();
    const jobs: Array<{ name: JobName.SpacePersonSuggestionScan; data: { id: string } }> = [];
    for (const candidate of candidates) {
      if (queuedIds.has(candidate.id) || !isSuggestionScanTarget(candidate)) {
        continue;
      }

      if (!(await this.isSpaceFaceRecognitionEnabled(candidate.spaceId, spaceEnabledCache))) {
        continue;
      }

      queuedIds.add(candidate.id);
      jobs.push({ name: JobName.SpacePersonSuggestionScan, data: { id: candidate.id } });
    }

    if (jobs.length > 0) {
      await this.jobRepository.queueAll(jobs);
    }
  }

  private selectMetadataCandidate<
    T extends { role: string; isAssetAdder: boolean; supportingFaceCount: number; sourceProfileType?: string | null },
  >(candidates: T[], getValue: (candidate: T) => string): { candidate: T; value: string } | null {
    if (candidates.length === 0) {
      return null;
    }

    const ranked = candidates
      .map((candidate) => ({ candidate, value: getValue(candidate) }))
      .toSorted((a, b) => {
        const roleDelta = getSharedSpaceRoleScore(b.candidate.role) - getSharedSpaceRoleScore(a.candidate.role);
        if (roleDelta !== 0) {
          return roleDelta;
        }
        const assetAdderDelta = Number(b.candidate.isAssetAdder) - Number(a.candidate.isAssetAdder);
        if (assetAdderDelta !== 0) {
          return assetAdderDelta;
        }
        const faceDelta = b.candidate.supportingFaceCount - a.candidate.supportingFaceCount;
        if (faceDelta !== 0) {
          return faceDelta;
        }
        const sourceDelta =
          getMetadataSourceScore(b.candidate.sourceProfileType) - getMetadataSourceScore(a.candidate.sourceProfileType);
        if (sourceDelta !== 0) {
          return sourceDelta;
        }
        return 0;
      });

    const best = ranked[0].candidate;
    const topCandidates = ranked.filter(
      (item) =>
        getSharedSpaceRoleScore(item.candidate.role) === getSharedSpaceRoleScore(best.role) &&
        item.candidate.isAssetAdder === best.isAssetAdder &&
        item.candidate.supportingFaceCount === best.supportingFaceCount &&
        getMetadataSourceScore(item.candidate.sourceProfileType) === getMetadataSourceScore(best.sourceProfileType),
    );
    const values = new Set(topCandidates.map((item) => item.value));
    return values.size === 1 ? ranked[0] : null;
  }

  private async requireMembership(auth: AuthDto, spaceId: string) {
    const member = await this.sharedSpaceRepository.getMember(spaceId, auth.user.id);
    if (!member) {
      throw new ForbiddenException('Not a member of this space');
    }
    return member;
  }

  private async requireRole(auth: AuthDto, spaceId: string, minimumRole: SharedSpaceRole) {
    const member = await this.requireMembership(auth, spaceId);
    if (ROLE_HIERARCHY[member.role as SharedSpaceRole] < ROLE_HIERARCHY[minimumRole]) {
      throw new ForbiddenException('Insufficient role');
    }
    return member;
  }

  // #1041: our write path INSERTs into shared_space_album_hidden, which carries a composite FK to
  // shared_space_album(spaceId, albumId) (slice 1). Without this guard an unlinked album would
  // surface as a raw Postgres FK-violation 500 instead of a clean 400. Reuses the existing
  // hasAlbumLink helper (shared-space.repository.ts) rather than adding a new query for the same
  // check updateAlbumLink's sibling, updateSharedSpaceAlbum, already relies on indirectly.
  private async requireAlbumLinked(spaceId: string, albumId: string): Promise<void> {
    const linked = await this.sharedSpaceRepository.hasAlbumLink(spaceId, albumId);
    if (!linked) {
      throw new BadRequestException('Album is not linked to this space');
    }
  }

  private async requireSpacePersonInSpace(spaceId: string, personId: string): Promise<SharedSpacePerson> {
    const person = await this.sharedSpaceRepository.getPersonById(personId);
    if (!person || person.spaceId !== spaceId) {
      throw new BadRequestException('Person not found');
    }
    return person;
  }

  private async getFaceSuggestionDistanceConfig() {
    const { machineLearning } = await this.getConfig({ withCache: false });
    return {
      maxDistance: machineLearning.facialRecognition.maxDistance,
      suggestionMaxDistance: machineLearning.facialRecognition.suggestions.maxDistance,
    };
  }

  private async memberManagementFor(
    role: SharedSpaceRole | undefined,
    space: SpaceMemberPermissionSettings,
    server?: ServerMemberPermissionSettings,
  ) {
    if (!server) {
      ({ server } = await this.getConfig({ withCache: false }));
    }
    return resolveSpaceMemberManagement(role, space, server);
  }

  private async memberManagementForSpace(role: SharedSpaceRole, spaceId: string) {
    const space = await this.sharedSpaceRepository.getById(spaceId);
    if (!space) {
      throw new NotFoundException('Space not found');
    }
    return this.memberManagementFor(role, space);
  }

  private mapMember(member: {
    userId: string;
    name: string;
    email: string;
    role: string;
    joinedAt: unknown;
    profileImagePath: string;
    profileChangedAt: unknown;
    avatarColor: string | null;
    showInTimeline: boolean;
    sharePersonMetadata: boolean;
    shareFavorites: boolean;
  }): SharedSpaceMemberResponseDto {
    return {
      userId: member.userId,
      name: member.name,
      email: member.email,
      role: member.role as SharedSpaceRole,
      joinedAt: (member.joinedAt as Date).toISOString(),
      profileImagePath: member.profileImagePath,
      profileChangedAt: (member.profileChangedAt as Date).toISOString(),
      avatarColor: member.avatarColor ?? undefined,
      showInTimeline: member.showInTimeline,
      sharePersonMetadata: member.sharePersonMetadata,
      shareFavorites: member.shareFavorites,
    };
  }

  private mapSpace(space: {
    id: string;
    name: string;
    description: string | null;
    createdById: string;
    createdAt: unknown;
    updatedAt: unknown;
    thumbnailAssetId?: string | null;
    thumbnailCropY?: number | null;
    color?: string | null;
    faceRecognitionEnabled?: boolean;
    petsEnabled?: boolean;
    lastActivityAt?: Date | null;
  }): SharedSpaceResponseDto {
    return {
      id: space.id,
      name: space.name,
      description: space.description,
      createdById: space.createdById,
      createdAt: (space.createdAt as Date).toISOString(),
      updatedAt: (space.updatedAt as Date).toISOString(),
      thumbnailAssetId: space.thumbnailAssetId ?? null,
      thumbnailCropY: space.thumbnailCropY ?? null,
      color: (space.color as UserAvatarColor) ?? null,
      faceRecognitionEnabled: space.faceRecognitionEnabled ?? true,
      petsEnabled: space.petsEnabled ?? true,
      lastActivityAt: space.lastActivityAt ? space.lastActivityAt.toISOString() : null,
    };
  }

  private async isSpacePersonFavorite(auth: AuthDto, person: { identityId?: string | null }): Promise<boolean> {
    if (!person.identityId) {
      return false;
    }
    const favorites = await this.galleryPersonRepository.getFavoriteIdentityIds(auth.user.id, [person.identityId]);
    return favorites.has(person.identityId);
  }

  /** Private mode: `person` with the counts and face `auth` sees (GalleryPersonRepository.getSpacePersonViewerFields). */
  private async spacePersonAsSeenBy<T extends { id: string }>(auth: AuthDto, person: T): Promise<T> {
    const seen = await this.galleryPersonRepository.getSpacePersonViewerFields([person.id], privateViewer(auth));
    return { ...person, ...seen.get(person.id) };
  }

  private mapSpacePerson(
    person: SharedSpacePerson,
    alias: string | null,
    isFavorite = false,
  ): SharedSpacePersonResponseDto {
    return {
      id: person.id,
      spaceId: person.spaceId,
      name: person.name || '',
      thumbnailPath: '',
      isHidden: person.isHidden,
      birthDate: asDateString(person.birthDate),
      representativeFaceId: person.representativeFaceId,
      representativeFaceSource: person.representativeFaceSource ?? 'auto',
      faceCount: person.faceCount,
      assetCount: person.assetCount,
      alias,
      isFavorite,
      createdAt: (person.createdAt as unknown as Date).toISOString(),
      updatedAt: (person.updatedAt as unknown as Date).toISOString(),
      type: person.type,
    };
  }

  // C2: after a transient failure in a best-effort face-people projection handler, enqueue the
  // durable per-space reconcile (SharedSpaceFaceMatchAll → paged re-projection + dedup recount +
  // deleteOrphanedPersons) so the projection converges. Idempotent (jobId is per-space); never throws.
  private async enqueueSpaceFaceProjectionReconcile(spaceIds: string[]): Promise<void> {
    const uniqueSpaceIds = [...new Set(spaceIds)];
    if (uniqueSpaceIds.length === 0) {
      return;
    }
    try {
      await this.jobRepository.queueAll(
        uniqueSpaceIds.map((spaceId) => ({ name: JobName.SharedSpaceFaceMatchAll as const, data: { spaceId } })),
      );
    } catch (error) {
      this.logger.error(
        `Failed to enqueue space face-projection reconcile for spaces ${uniqueSpaceIds.join(', ')}: ${error}`,
      );
    }
  }

  // Space people sync is a best-effort side effect of an album mutation. EventRepository.onEvent
  // awaits handlers inline and does not isolate their errors, so a throw here would bubble up and
  // fail the user's album add/remove. Guard the whole body in try/catch: face matches are also
  // recoverable via the post-detection backfill, so logging and moving on is correct. On failure,
  // fall back to the durable per-space reconcile (C2) so the projection still converges.
  @OnEvent({ name: 'AlbumAssetsAdd' })
  async onAlbumAssetsAdd({ albumId, assetIds }: ArgOf<'AlbumAssetsAdd'>): Promise<void> {
    if (assetIds.length === 0) {
      return;
    }
    let faceEnabledSpaceIds: string[];
    try {
      const spaces = await this.sharedSpaceRepository.getSpacesLinkedToAlbum(albumId);
      faceEnabledSpaceIds = spaces.filter((space) => space.faceRecognitionEnabled).map((space) => space.spaceId);
    } catch (error) {
      this.logger.error(`Failed to resolve spaces for album ${albumId} face-people sync: ${error}`);
      return;
    }
    try {
      const jobs = faceEnabledSpaceIds.flatMap((spaceId) =>
        assetIds.map((assetId) => ({ name: JobName.SharedSpaceFaceMatch as const, data: { spaceId, assetId } })),
      );
      if (jobs.length > 0) {
        await this.jobRepository.queueAll(jobs);
      }
    } catch (error) {
      this.logger.error(`Failed to sync space people after adding assets to album ${albumId}: ${error}`);
      await this.enqueueSpaceFaceProjectionReconcile(faceEnabledSpaceIds);
    }
  }

  // Emit-timing note: AssetDelete fires AFTER the asset row and its DB cascade
  // (asset → asset_face → shared_space_person_face) have already run.  By the time this
  // handler executes, those rows are gone.  The affected (spaceId, personId) pairs are
  // therefore captured at the emit site in asset.service.ts BEFORE deletion via
  // sharedSpaceRepository.getSpacePersonsForAsset() and forwarded in the payload.
  @OnEvent({ name: 'AssetDelete' })
  async onAssetDelete({ assetId, affectedSpacePersons }: ArgOf<'AssetDelete'>): Promise<void> {
    if (!affectedSpacePersons || affectedSpacePersons.length === 0) {
      return;
    }
    // Group personIds by spaceId: one recount + orphan-cleanup pass per space.
    const spacePersonMap = new Map<string, string[]>();
    for (const { spaceId, personId } of affectedSpacePersons) {
      let ids = spacePersonMap.get(spaceId);
      if (!ids) {
        ids = [];
        spacePersonMap.set(spaceId, ids);
      }
      ids.push(personId);
    }
    try {
      for (const [spaceId, personIds] of spacePersonMap) {
        await this.sharedSpaceRepository.recountPersons(personIds);
        await this.sharedSpaceRepository.deleteOrphanedPersons(spaceId);
      }
    } catch (error) {
      this.logger.error(`Failed to sync space people after deleting asset ${assetId}: ${error}`);
      await this.enqueueSpaceFaceProjectionReconcile(spacePersonMap.keys().toArray());
    }
  }

  @OnEvent({ name: 'AlbumDelete' })
  async onAlbumDelete({ albumId }: ArgOf<'AlbumDelete'>): Promise<void> {
    let faceEnabledSpaceIds: string[];
    try {
      const spaces = await this.sharedSpaceRepository.getSpacesLinkedToAlbum(albumId);
      faceEnabledSpaceIds = spaces.filter((space) => space.faceRecognitionEnabled).map((space) => space.spaceId);
    } catch (error) {
      this.logger.error(`Failed to resolve spaces for album ${albumId} face-people sync: ${error}`);
      return;
    }
    try {
      let anyOrphanWork = false;
      for (const spaceId of faceEnabledSpaceIds) {
        const orphaned = await this.sharedSpaceRepository.getAlbumAssetIdsWithoutOtherSpacePath(spaceId, albumId);
        if (orphaned.length === 0) {
          continue;
        }
        await this.sharedSpaceRepository.removePersonFacesByAssetIds(spaceId, orphaned);
        await this.sharedSpaceRepository.deleteOrphanedPersons(spaceId);
        anyOrphanWork = true;
      }
      if (anyOrphanWork) {
        await this.queueSpacePersonMetadataBackfill();
      }
    } catch (error) {
      this.logger.error(`Failed to sync space people after deleting album ${albumId}: ${error}`);
      await this.enqueueSpaceFaceProjectionReconcile(faceEnabledSpaceIds);
    }
  }

  @OnEvent({ name: 'AlbumAssetsRemove' })
  async onAlbumAssetsRemove({ albumId, assetIds }: ArgOf<'AlbumAssetsRemove'>): Promise<void> {
    if (assetIds.length === 0) {
      return;
    }
    let faceEnabledSpaceIds: string[];
    try {
      const spaces = await this.sharedSpaceRepository.getSpacesLinkedToAlbum(albumId);
      faceEnabledSpaceIds = spaces.filter((space) => space.faceRecognitionEnabled).map((space) => space.spaceId);
    } catch (error) {
      this.logger.error(`Failed to resolve spaces for album ${albumId} face-people sync: ${error}`);
      return;
    }
    try {
      let anyOrphanWork = false;
      for (const spaceId of faceEnabledSpaceIds) {
        const orphaned = await this.sharedSpaceRepository.getAssetIdsWithoutOtherSpacePath(spaceId, assetIds);
        if (orphaned.length === 0) {
          continue;
        }
        await this.sharedSpaceRepository.removePersonFacesByAssetIds(spaceId, orphaned);
        await this.sharedSpaceRepository.deleteOrphanedPersons(spaceId);
        anyOrphanWork = true;
      }
      if (anyOrphanWork) {
        await this.queueSpacePersonMetadataBackfill();
      }
    } catch (error) {
      this.logger.error(`Failed to sync space people after removing assets from album ${albumId}: ${error}`);
      await this.enqueueSpaceFaceProjectionReconcile(faceEnabledSpaceIds);
    }
  }

  // LibraryService.handleSyncFiles: queue face match for spaces linked to the library. Errors propagate, so a failure
  // fails the sync job as it did when this ran inline.
  @OnEvent({ name: 'LibraryAssetsCreate' })
  async onLibraryAssetsCreate({ libraryId, assetIds }: ArgOf<'LibraryAssetsCreate'>): Promise<void> {
    if (assetIds.length === 0) {
      return;
    }
    const linkedSpaces = await this.sharedSpaceRepository.getSpacesLinkedToLibrary(libraryId);
    for (const link of linkedSpaces) {
      if (link.faceRecognitionEnabled) {
        for (const assetId of assetIds) {
          await this.jobRepository.queue({
            name: JobName.SharedSpaceFaceMatch,
            data: { spaceId: link.spaceId, assetId },
          });
        }
      }
    }
  }
}
