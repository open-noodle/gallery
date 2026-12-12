import { BadRequestException } from '@nestjs/common';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetVisibility, Permission } from 'src/enum.js';
import type { AccessRepository } from 'src/repositories/access.repository.js';
import type { SuperAdministratorAuditDetails } from 'src/schema/tables/super-administrator.table.js';

// Cross-user authority of a selected super-administrator (specs/2026-11-22-super-administrator-design.md). The role is
// always on: an active administrator signed in with a session, holding a row in super_administrator, reaches every
// user's unlocked content through the ordinary interface. API keys, shared links, Locked assets and permanent deletion
// never take part. Each grant runs only over the ids every other rule refused, so owners, partners and Space members
// take their usual paths and write no audit row.

type Kind = 'asset' | 'album' | 'user' | 'space' | 'stack';
type Rule = { kind: Kind; write: boolean };

const read = (kind: Kind): Rule => ({ kind, write: false });
const write = (kind: Kind): Rule => ({ kind, write: true });

export const superAdministratorRules: Partial<Record<Permission, Rule>> = {
  [Permission.AssetRead]: read('asset'),
  [Permission.AssetView]: read('asset'),
  [Permission.AssetDownload]: read('asset'),
  [Permission.AssetEditGet]: read('asset'),
  [Permission.AssetEditCreate]: write('asset'),
  [Permission.AssetEditDelete]: write('asset'),
  // Adding another user's photo to an album or a shared link. The album or link stays the caller's own.
  [Permission.AssetShare]: write('asset'),

  [Permission.AlbumRead]: read('album'),
  [Permission.AlbumDownload]: read('album'),
  [Permission.AlbumUpdate]: write('album'),
  [Permission.AlbumDelete]: write('album'),
  [Permission.AlbumShare]: write('album'),
  [Permission.AlbumAssetCreate]: write('album'),
  [Permission.AlbumAssetDelete]: write('album'),
  [Permission.AlbumUserCreate]: write('album'),
  [Permission.AlbumUserUpdate]: write('album'),
  [Permission.AlbumUserDelete]: write('album'),

  // Browsing one user's library, the way Immich shows a partner's timeline.
  [Permission.TimelineRead]: read('user'),

  [Permission.SharedSpaceRead]: read('space'),
  [Permission.StackRead]: read('stack'),
};

/** True only for a session an active super-administrator signed in with. */
export const isSuperAdministrator = async (access: AccessRepository, auth: AuthDto): Promise<boolean> =>
  !!auth.session &&
  !auth.apiKey &&
  !auth.sharedLink &&
  auth.user.isAdmin &&
  access.superAdministrator.isActive(auth.user.id);

const lookup = (access: AccessRepository, kind: Kind, ids: Set<string>) => {
  switch (kind) {
    case 'asset': {
      return access.superAdministrator.checkAssets(ids);
    }
    case 'album': {
      return access.superAdministrator.checkAlbums(ids);
    }
    case 'user': {
      return access.superAdministrator.checkUsers(ids);
    }
    case 'space': {
      return access.superAdministrator.checkSpaces(ids);
    }
    case 'stack': {
      return access.superAdministrator.checkStacks(ids);
    }
  }
};

// Upstream's owner arm of Permission.AssetDelete (utils/access.ts). A shared-link session owns nothing here.
const ownedAssets = (access: AccessRepository, auth: AuthDto, ids: string[]) =>
  auth.sharedLink
    ? Promise.resolve(new Set<string>())
    : access.asset.checkOwnerAccess(auth.user.id, new Set(ids), auth.session?.hasElevatedPermission);

const lookupGranted = async (access: AccessRepository, auth: AuthDto, kind: Kind, ids: Set<string>) =>
  ids.size === 0 || !(await isSuperAdministrator(access, auth)) ? new Map<string, string>() : lookup(access, kind, ids);

/** The super-administrator arm of checkAccess, run after upstream's and the fork's grants. */
export const withSuperAdministratorGrant = async (
  access: AccessRepository,
  { auth, permission, ids }: { auth: AuthDto; permission: Permission; ids: Set<string> },
  granted: Set<string>,
): Promise<Set<string>> => {
  const rule = superAdministratorRules[permission];
  if (!rule) {
    return granted;
  }
  const targets = await lookupGranted(access, auth, rule.kind, ids.difference(granted));
  // An entry records that the role let this caller act on that target. Callers that filter a selection write the
  // allowed part, so an entry is kept even when another id of the same request was refused.
  if (rule.write) {
    await access.superAdministrator.audit(auth.user.id, permission, targets);
  }
  return granted.union(targets);
};

/**
Other users' unlocked assets a super-administrator may edit or manage, with their owners. Write sites audit them with
auditSuperAdministratorAssets once every requested id has passed.
*/
export const superAdministratorAssets = (access: AccessRepository, auth: AuthDto, ids: Set<string>) =>
  lookupGranted(access, auth, 'asset', ids);

/** The creator of a Space a super-administrator may read or manage with owner authority, or undefined. */
export const superAdministratorSpaceOwner = async (access: AccessRepository, auth: AuthDto, spaceId: string) => {
  const spaces = await lookupGranted(access, auth, 'space', new Set([spaceId]));
  return spaces.get(spaceId);
};

export const auditSuperAdministratorAssets = (
  access: AccessRepository,
  auth: AuthDto,
  operation: string,
  targets: Map<string, string>,
  details?: SuperAdministratorAuditDetails,
) => access.superAdministrator.audit(auth.user.id, operation, targets, details);

/** The fields an edit request sets, for the activity log. Ids and unset fields are left out. */
export const changedFields = (change: object): string[] =>
  Object.entries(change)
    .filter(([key, value]) => value !== undefined && key !== 'ids')
    .map(([key]) => key)
    .toSorted();

export type AssetManageChange = {
  visibility?: AssetVisibility;
  livePhotoVideoId?: string | null;
  duplicateId?: string | null;
};

/** Moving into Locked, re-linking a motion video and duplicate grouping stay with the asset's owner. */
export const isOwnerOnlyChange = ({ visibility, livePhotoVideoId, duplicateId }: AssetManageChange) =>
  visibility === AssetVisibility.Locked || livePhotoVideoId !== undefined || duplicateId !== undefined;

/**
Assets whose visibility the caller may change: the owner's, then a super-administrator's over other users' unlocked
assets. Moving another user's asset into Locked, re-linking its motion video and duplicate grouping stay with the owner.
Called where AssetService.update and updateAll gate those owner-only fields.
*/
export const checkAssetManageAccess = async (
  access: AccessRepository,
  auth: AuthDto,
  ids: string[],
  change: AssetManageChange,
): Promise<Set<string>> => {
  const owned = await ownedAssets(access, auth, ids);
  // The edit gate (requireAssetEditAccess) has already recorded the change with its fields.
  const targets = isOwnerOnlyChange(change)
    ? new Map<string, string>()
    : await superAdministratorAssets(access, auth, new Set(ids).difference(owned));
  return owned.union(targets);
};

/**
Moving to trash and restoring from it: the owner (Permission.AssetDelete), then a super-administrator over other users'
unlocked assets. Permanent deletion (`force`) stays with the owner, so a request that mixes in another user's asset
is refused before anything is written.
*/
export const requireAssetTrashAccess = async (
  access: AccessRepository,
  auth: AuthDto,
  ids: string[],
  { force, operation }: { force?: boolean; operation: 'asset.trash' | 'asset.restore' },
) => {
  const owned = await ownedAssets(access, auth, ids);
  const remaining = new Set(ids).difference(owned);
  const targets = force ? new Map<string, string>() : await superAdministratorAssets(access, auth, remaining);
  if (ids.some((id) => !owned.has(id) && !targets.has(id))) {
    throw new BadRequestException(`Not found or no ${Permission.AssetDelete} access`);
  }
  await auditSuperAdministratorAssets(access, auth, operation, targets);
};
