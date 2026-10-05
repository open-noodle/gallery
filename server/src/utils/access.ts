import { BadRequestException, UnauthorizedException } from '@nestjs/common';
import { AuthSharedLink } from 'src/database.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { PersonUserRole } from 'src/dtos/person.dto.js';
import { AlbumUserRole, Permission } from 'src/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { PersonId } from 'src/repositories/person.repository.js';

export type GrantedRequest = {
  requested: Permission[];
  current: Permission[];
};

export const isGranted = ({ requested, current }: GrantedRequest) => {
  if (current.includes(Permission.All)) {
    return true;
  }

  return new Set(current).isSupersetOf(new Set(requested));
};

export const areSetsEqual = <T>(setA: Set<T>, setB: Set<T>): boolean => {
  return setA.size === setB.size && setA.isSupersetOf(setB);
};

export type AccessRequest = {
  auth: AuthDto;
  permission: Permission;
  ids: Set<string> | string[];
};

export type AccessPersonRequest = {
  auth: AuthDto;
  permission: Permission;
  ids: Set<PersonId> | PersonId[];
};

type SharedLinkAccessRequest = { sharedLink: AuthSharedLink; permission: Permission; ids: Set<string> };
type OtherAccessRequest = { auth: AuthDto; permission: Permission; ids: Set<string> };

export const requireUploadAccess = (auth: AuthDto | null): AuthDto => {
  if (!auth || (auth.sharedLink && !auth.sharedLink.allowUpload)) {
    throw new UnauthorizedException();
  }
  return auth;
};

export const requireQuota = (auth: AuthDto, size: number) => {
  if (auth.user.quotaSizeInBytes !== null && auth.user.quotaSizeInBytes < auth.user.quotaUsageInBytes + size) {
    throw new BadRequestException('Quota has been exceeded!');
  }
};

export const requireAccess = async (access: AccessRepository, request: AccessRequest) => {
  const allowedIds = await checkAccess(access, request);
  if (!areSetsEqual(new Set(request.ids), allowedIds)) {
    throw new BadRequestException(`Not found or no ${request.permission} access`);
  }
};

const PERSON_READ_ROLES = [PersonUserRole.Read, PersonUserRole.Write, PersonUserRole.Admin];
const PERSON_WRITE_ROLES = [PersonUserRole.Write, PersonUserRole.Admin];
const PERSON_ADMIN_ROLES = [PersonUserRole.Admin];

const asStringSet = (source: Set<PersonId>): Set<string> =>
  new Set(source.values().map((item) => `${item.personGroupId}/$${item.ownerId}`));

export const requirePersonAccess = async (access: AccessRepository, request: AccessPersonRequest) => {
  const allowedIds = await checkPersonAccess(access, request);
  if (!areSetsEqual(asStringSet(new Set(request.ids)), asStringSet(allowedIds))) {
    throw new BadRequestException(`Not found or no ${request.permission} access`);
  }
};

export const checkPersonAccess = async (
  access: AccessRepository,
  { ids, auth, permission }: AccessPersonRequest,
): Promise<Set<PersonId>> => {
  const idSet = Array.isArray(ids) ? new Set(ids) : ids;
  if (idSet.size === 0) {
    return new Set<PersonId>();
  }

  switch (permission) {
    case Permission.PersonRead: {
      return access.person.checkAccess(auth.user.id, idSet, PERSON_READ_ROLES);
    }

    case Permission.PersonUpdate: {
      return access.person.checkAccess(auth.user.id, idSet, PERSON_WRITE_ROLES);
    }

    case Permission.PersonDelete:
    case Permission.PersonMerge: {
      return access.person.checkAccess(auth.user.id, idSet, PERSON_ADMIN_ROLES);
    }

    default: {
      return new Set();
    }
  }
};

export const requireLivePhotoAccess = async (access: AccessRepository, auth: AuthDto, livePhotoVideoId: string) => {
  if (!auth.sharedLink) {
    return requireAccess(access, { auth, permission: Permission.AssetUpdate, ids: [livePhotoVideoId] });
  }

  const ids = new Set([livePhotoVideoId]);
  const [linked, owned] = await Promise.all([
    access.asset.checkSharedLinkAccess(auth.sharedLink.id, ids),
    access.asset.checkOwnerAccess(auth.user.id, ids, false),
  ]);
  if (!linked.intersection(owned).has(livePhotoVideoId)) {
    throw new BadRequestException(`Not found or no ${Permission.AssetUpdate} permission`);
  }
};

export const checkAccess = async (
  access: AccessRepository,
  { ids, auth, permission }: AccessRequest,
): Promise<Set<string>> => {
  const idSet = Array.isArray(ids) ? new Set(ids) : ids;
  if (idSet.size === 0) {
    return new Set<string>();
  }

  return auth.sharedLink
    ? checkSharedLinkAccess(access, { sharedLink: auth.sharedLink, permission, ids: idSet })
    : checkOtherAccess(access, { auth, permission, ids: idSet });
};

const checkSharedLinkAccess = async (
  access: AccessRepository,
  request: SharedLinkAccessRequest,
): Promise<Set<string>> => {
  const { sharedLink, permission, ids } = request;
  const sharedLinkId = sharedLink.id;

  switch (permission) {
    case Permission.AssetRead: {
      return await access.asset.checkSharedLinkAccess(sharedLinkId, ids);
    }

    case Permission.AssetView: {
      return await access.asset.checkSharedLinkAccess(sharedLinkId, ids);
    }

    case Permission.AssetDownload: {
      return sharedLink.allowDownload ? await access.asset.checkSharedLinkAccess(sharedLinkId, ids) : new Set();
    }

    case Permission.AssetUpload: {
      return sharedLink.allowUpload ? ids : new Set();
    }

    case Permission.AlbumRead: {
      return await access.album.checkSharedLinkAccess(sharedLinkId, ids);
    }

    case Permission.AlbumDownload: {
      return sharedLink.allowDownload ? await access.album.checkSharedLinkAccess(sharedLinkId, ids) : new Set();
    }

    case Permission.AlbumAssetCreate: {
      return sharedLink.allowUpload ? await access.album.checkSharedLinkAccess(sharedLinkId, ids) : new Set();
    }

    default: {
      return new Set<string>();
    }
  }
};

const checkOtherAccess = async (access: AccessRepository, request: OtherAccessRequest): Promise<Set<string>> => {
  const { auth, permission, ids } = request;

  switch (permission) {
    // uses album id
    case Permission.ActivityCreate: {
      return await access.activity.checkCreateAccess(auth.user.id, ids);
    }

    // uses activity id
    case Permission.ActivityDelete: {
      const isOwner = await access.activity.checkOwnerAccess(auth.user.id, ids);
      const isAlbumOwner = await access.activity.checkAlbumOwnerAccess(auth.user.id, ids.difference(isOwner));
      return isOwner.union(isAlbumOwner);
    }

    case Permission.AssetRead: {
      const isOwner = await access.asset.checkOwnerAccess(auth.user.id, ids, auth.session?.hasElevatedPermission);
      const isAlbum = await access.asset.checkAlbumAccess(auth.user.id, ids.difference(isOwner));
      const isPartner = await access.asset.checkPartnerAccess(
        auth.user.id,
        ids.difference(isOwner).difference(isAlbum),
      );
      const isSpace = await access.asset.checkSpaceAccess(
        auth.user.id,
        ids.difference(isOwner).difference(isAlbum).difference(isPartner),
      );
      return isOwner.union(isAlbum).union(isPartner).union(isSpace);
    }

    case Permission.AssetShare: {
      const isOwner = await access.asset.checkOwnerAccess(auth.user.id, ids, false);
      const isAlbum = await access.asset.checkAlbumAccess(auth.user.id, ids.difference(isOwner));
      const isPartner = await access.asset.checkPartnerAccess(
        auth.user.id,
        ids.difference(isOwner).difference(isAlbum),
      );
      return isOwner.union(isAlbum).union(isPartner);
    }

    case Permission.AssetFileDownload: {
      return access.assetFile.checkOwnerAccess(auth.user.id, ids, auth.session?.hasElevatedPermission);
    }

    case Permission.AssetView: {
      const isOwner = await access.asset.checkOwnerAccess(auth.user.id, ids, auth.session?.hasElevatedPermission);
      const isAlbum = await access.asset.checkAlbumAccess(auth.user.id, ids.difference(isOwner));
      const isPartner = await access.asset.checkPartnerAccess(
        auth.user.id,
        ids.difference(isOwner).difference(isAlbum),
      );
      const isSpace = await access.asset.checkSpaceAccess(
        auth.user.id,
        ids.difference(isOwner).difference(isAlbum).difference(isPartner),
      );
      return isOwner.union(isAlbum).union(isPartner).union(isSpace);
    }

    case Permission.AssetDownload: {
      const isOwner = await access.asset.checkOwnerAccess(auth.user.id, ids, auth.session?.hasElevatedPermission);
      const isAlbum = await access.asset.checkAlbumAccess(auth.user.id, ids.difference(isOwner));
      const isPartner = await access.asset.checkPartnerAccess(
        auth.user.id,
        ids.difference(isOwner).difference(isAlbum),
      );
      const isSpace = await access.asset.checkSpaceAccess(
        auth.user.id,
        ids.difference(isOwner).difference(isAlbum).difference(isPartner),
      );
      return isOwner.union(isAlbum).union(isPartner).union(isSpace);
    }

    case Permission.AssetUpdate:
    case Permission.AssetEditGet:
    case Permission.AssetEditCreate:
    case Permission.AssetEditDelete: {
      // #734: asset edits (rotate/crop/trim and revert) follow the same rule as AssetUpdate —
      // owner OR space Owner/Editor over a member's asset. Folded into one case: the two used to
      // be separate, byte-identical blocks, which is two places the rule could silently drift.
      //
      // AssetEditGet is included for consistency, not because a call site needs it today:
      // AssetService.getAssetEdits gates per-asset on AssetRead (which already admits space
      // members via checkSpaceAccess), and AssetEditGet currently reaches only the controller's
      // route-scope decorator, never checkAccess. Leaving it owner-only here would make it
      // narrower than the read path it names, so a future call site routed through it would
      // silently disagree with Create and Delete.
      const isOwner = await access.asset.checkOwnerAccess(auth.user.id, ids, auth.session?.hasElevatedPermission);
      const isSpaceEditor = await access.asset.checkSpaceEditAccess(auth.user.id, ids.difference(isOwner));
      return isOwner.union(isSpaceEditor);
    }

    case Permission.AssetDelete: {
      return await access.asset.checkOwnerAccess(auth.user.id, ids, auth.session?.hasElevatedPermission);
    }

    case Permission.AssetCopy: {
      return await access.asset.checkOwnerAccess(auth.user.id, ids, auth.session?.hasElevatedPermission);
    }

    case Permission.AssetFileRead:
    case Permission.AssetFileDelete: {
      return await access.assetFile.checkOwnerAccess(auth.user.id, ids, auth.session?.hasElevatedPermission);
    }

    case Permission.AlbumRead: {
      const isOwner = await access.album.checkOwnerAccess(auth.user.id, ids);
      const isShared = await access.album.checkSharedAlbumAccess(
        auth.user.id,
        ids.difference(isOwner),
        AlbumUserRole.Viewer,
      );
      const granted = isOwner.union(isShared);
      const isSpaceLinked = await access.album.checkSpaceLinkedAlbumReadAccess(auth.user.id, ids.difference(granted));
      return granted.union(isSpaceLinked);
    }

    case Permission.AlbumAssetCreate: {
      const isOwner = await access.album.checkOwnerAccess(auth.user.id, ids);
      const isShared = await access.album.checkSharedAlbumAccess(
        auth.user.id,
        ids.difference(isOwner),
        AlbumUserRole.Editor,
      );
      const granted = isOwner.union(isShared);
      const isSpaceLinked = await access.album.checkSpaceLinkedAlbumAccess(auth.user.id, ids.difference(granted));
      return granted.union(isSpaceLinked);
    }

    case Permission.AlbumUpdate: {
      const isOwner = await access.album.checkOwnerAccess(auth.user.id, ids);
      const isShared = await access.album.checkSharedAlbumAccess(
        auth.user.id,
        ids.difference(isOwner),
        AlbumUserRole.Editor,
      );
      return isOwner.union(isShared);
    }

    case Permission.AlbumDelete: {
      return await access.album.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.AlbumShare: {
      const isOwner = await access.album.checkOwnerAccess(auth.user.id, ids);
      const isShared = await access.album.checkSharedAlbumAccess(
        auth.user.id,
        ids.difference(isOwner),
        AlbumUserRole.Editor,
      );
      return isOwner.union(isShared);
    }

    case Permission.AlbumDownload: {
      const isOwner = await access.album.checkOwnerAccess(auth.user.id, ids);
      const isShared = await access.album.checkSharedAlbumAccess(
        auth.user.id,
        ids.difference(isOwner),
        AlbumUserRole.Viewer,
      );
      const granted = isOwner.union(isShared);
      const isSpaceLinked = await access.album.checkSpaceLinkedAlbumReadAccess(auth.user.id, ids.difference(granted));
      return granted.union(isSpaceLinked);
    }

    case Permission.AlbumAssetDelete: {
      const isOwner = await access.album.checkOwnerAccess(auth.user.id, ids);
      const isShared = await access.album.checkSharedAlbumAccess(
        auth.user.id,
        ids.difference(isOwner),
        AlbumUserRole.Editor,
      );
      const granted = isOwner.union(isShared);
      const isSpaceLinked = await access.album.checkSpaceLinkedAlbumAccess(auth.user.id, ids.difference(granted));
      return granted.union(isSpaceLinked);
    }

    case Permission.AssetUpload: {
      return ids.has(auth.user.id) ? new Set([auth.user.id]) : new Set<string>();
    }

    case Permission.ArchiveRead: {
      return ids.has(auth.user.id) ? new Set([auth.user.id]) : new Set();
    }

    case Permission.DuplicateRead:
    case Permission.DuplicateDelete: {
      return access.duplicate.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.AuthDeviceDelete: {
      return await access.authDevice.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.FaceDelete: {
      return access.person.checkFaceOwnerAccess(auth.user.id, ids);
    }

    case Permission.NotificationRead:
    case Permission.NotificationUpdate:
    case Permission.NotificationDelete: {
      return access.notification.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.TagAsset:
    case Permission.TagRead:
    case Permission.TagUpdate:
    case Permission.TagDelete: {
      return await access.tag.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.TimelineRead: {
      const isOwner = ids.has(auth.user.id) ? new Set([auth.user.id]) : new Set<string>();
      const isPartner = await access.timeline.checkPartnerAccess(auth.user.id, ids.difference(isOwner));
      return isOwner.union(isPartner);
    }

    case Permission.TimelineDownload: {
      return ids.has(auth.user.id) ? new Set([auth.user.id]) : new Set();
    }

    case Permission.MemoryRead: {
      return access.memory.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.MemoryUpdate: {
      return access.memory.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.MemoryDelete: {
      return access.memory.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.PersonCreate: {
      return access.person.checkFaceOwnerAccess(auth.user.id, ids);
    }

    case Permission.PersonRead: {
      // Owners always have access; shared-space members may also read a person (e.g. the
      // representative-face picker and thumbnails) when the person's faces appear on assets
      // shared with them. Mutations (update/delete/merge) stay owner-only below.
      const isOwner = await access.person.checkOwnerAccess(auth.user.id, ids);
      const isShared = await access.person.checkSharedSpaceAccess(auth.user.id, ids.difference(isOwner));
      return isOwner.union(isShared);
    }

    case Permission.PersonUpdate:
    case Permission.PersonDelete:
    case Permission.PersonMerge: {
      return await access.person.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.PersonReassign: {
      return access.person.checkFaceOwnerAccess(auth.user.id, ids);
    }

    case Permission.ClusterGroupAdmin: {
      return access.clusterGroup.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.ClusterGroupRead: {
      const isMember = await access.clusterGroup.checkOwnerAccess(auth.user.id, ids);
      const isInvited = await access.clusterGroup.checkInviteAccess(auth.user.id, ids.difference(isMember));
      return isMember.union(isInvited);
    }

    case Permission.ClusterGroupLeave:
    case Permission.ClusterGroupRequestCreate: {
      return access.clusterGroup.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.ClusterGroupRequestDelete: {
      const isOwner = await access.clusterGroupRequest.checkOwnerAccess(auth.user.id, ids);
      const isGroupMember = await access.clusterGroupRequest.checkGroupAccess(auth.user.id, ids);
      return isOwner.union(isGroupMember);
    }

    case Permission.ClusterGroupRequestRead: {
      return access.clusterGroupRequest.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.PartnerUpdate: {
      return access.partner.checkUpdateAccess(auth.user.id, ids);
    }

    case Permission.PasskeyRead:
    case Permission.PasskeyUpdate:
    case Permission.PasskeyDelete: {
      return access.passkey.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.SessionRead:
    case Permission.SessionUpdate:
    case Permission.SessionDelete:
    case Permission.SessionLock: {
      return access.session.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.StackRead: {
      return access.stack.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.StackUpdate: {
      return access.stack.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.StackDelete: {
      return access.stack.checkOwnerAccess(auth.user.id, ids);
    }

    case Permission.SharedSpaceRead: {
      return await access.sharedSpace.checkMemberAccess(auth.user.id, ids);
    }

    case Permission.WorkflowRead:
    case Permission.WorkflowUpdate:
    case Permission.WorkflowDelete:
    case Permission.WorkflowLogs: {
      return access.workflow.checkOwnerAccess(auth.user.id, ids);
    }

    default: {
      return new Set<string>();
    }
  }
};

/**
 * True when the caller reaches an album through a DIRECT grant — album owner or a shared album_user
 * (Viewer+) — as opposed to ONLY via shared-space membership (checkSpaceLinkedAlbumReadAccess, no role
 * filter). Mirrors the `granted` set computed in the AlbumRead case above, i.e. everything AlbumRead
 * grants BEFORE the space-linked arm is unioned in.
 *
 * When AlbumRead passed but this returns false, the caller is a "space-only reader". Used to deny
 * album-level activity (C1) and strip participant PII (security-8) for those callers, while leaving
 * genuine owners/participants untouched.
 */
export const hasDirectAlbumReadAccess = async (
  access: AccessRepository,
  userId: string,
  albumId: string,
): Promise<boolean> => {
  const ids = new Set([albumId]);
  const isOwner = await access.album.checkOwnerAccess(userId, ids);
  if (isOwner.has(albumId)) {
    return true;
  }
  const isShared = await access.album.checkSharedAlbumAccess(userId, ids, AlbumUserRole.Viewer);
  return isShared.has(albumId);
};

export const requireElevatedPermission = (auth: AuthDto) => {
  if (!auth.session?.hasElevatedPermission) {
    throw new UnauthorizedException('Elevated permission is required');
  }
};
