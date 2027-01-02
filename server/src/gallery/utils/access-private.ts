// Private mode in by-id access (specs/2026-12-27-private-mode-design.md, "By-id access narrows in `checkAccess`").
// utils/access.ts checkAccess hands its whole decision, upstream's branches and the gallery grants, to
// withPrivateNarrowing, which drops the ids of private photos the caller may not see. Narrowing the result rather
// than each case keeps a new upstream permission or arm covered without changes.
import { AuthDto } from 'src/dtos/auth.dto.js';
import { Permission } from 'src/enum.js';
import type { PrivateIdKind } from 'src/gallery/repositories/access.repository.js';
import { privateViewer } from 'src/gallery/utils/asset-private.js';
import { AccessRepository } from 'src/repositories/access.repository.js';

/**
What a permission's ids name, when they name a photo. Every `asset.*` permission takes asset ids but upload (the user
id) and statistics (no ids); `assetFile.*` takes file ids; `face.*`, person create and reassign take face ids.
Everything else (albums, Spaces, people, stacks, memories, tags, ...) is narrowed where its contents are read.
*/
const privateIdKind = (permission: Permission): PrivateIdKind | undefined => {
  if (permission === Permission.AssetUpload || permission === Permission.AssetStatistics) {
    return undefined;
  }
  if (permission.startsWith('asset.')) {
    return 'asset';
  }
  if (permission.startsWith('assetFile.')) {
    return 'assetFile';
  }
  if (
    permission.startsWith('face.') ||
    permission === Permission.PersonCreate ||
    permission === Permission.PersonReassign
  ) {
    return 'face';
  }
  return undefined;
};

/**
Runs `decide` (upstream's access branches) beside the private lookup, so a thumbnail costs no extra round trip, and
returns what `decide` granted minus the private photos the caller may not see. Only the owner, on an unlocked
session, keeps a private photo: for reads, writes and `AssetShare` alike. A shared link, an API key and every other
user never do.
*/
export const withPrivateNarrowing = async (
  access: AccessRepository,
  { auth, permission, ids }: { auth: AuthDto; permission: Permission; ids: Set<string> },
  decide: () => Promise<Set<string>>,
): Promise<Set<string>> => {
  const kind = privateIdKind(permission);
  if (!kind) {
    return decide();
  }
  const [granted, denied] = await Promise.all([
    decide(),
    access.assetPrivate.getDeniedIds(privateViewer(auth), kind, ids),
  ]);
  return denied.size === 0 ? granted : granted.difference(denied);
};

/** The ids of `ids` the caller may see as far as private mode goes, for fork checks that bypass checkAccess. */
export const withoutPrivateDenied = async (
  access: Pick<AccessRepository, 'assetPrivate'>,
  auth: AuthDto,
  ids: Set<string>,
  granted: Set<string>,
): Promise<Set<string>> => {
  if (granted.size === 0) {
    return granted;
  }
  const denied = await access.assetPrivate.getDeniedIds(privateViewer(auth), 'asset', ids);
  return denied.size === 0 ? granted : granted.difference(denied);
};

/**
`ids` without the photos private mode hides from the caller, for writes that act on a parent's photos without asking
`checkAccess` about each (removing from an album, a tag, a memory, a link; "already in it" answers). A hidden photo is
as good as absent: the caller gets the answer a photo that is not there gets, and it is not changed.
*/
export const withoutPrivateHidden = (access: Pick<AccessRepository, 'assetPrivate'>, auth: AuthDto, ids: Set<string>) =>
  withoutPrivateDenied(access, auth, ids, ids);

/** Whether the one photo `assetId` is hidden from the caller by private mode. */
export const privateAssetHidden = async (
  access: Pick<AccessRepository, 'assetPrivate'>,
  auth: AuthDto,
  assetId: string,
): Promise<boolean> => {
  const shown = await withoutPrivateHidden(access, auth, new Set([assetId]));
  return shown.size === 0;
};

/**
The photos of `assetIds` no one is kept from (none is private), in their order, for what a write tells everyone it
reaches: a Space activity row (the feed is shared, so a private photo is neither counted nor named in it; a Locked
one cannot be in a Space at all; asked when the row is written, as it keeps only a count and four ids), an album's
"new photos" notification.
*/
export const unhiddenAssetIds = async (access: AccessRepository, assetIds: string[]): Promise<string[]> => {
  if (assetIds.length === 0) {
    return assetIds;
  }
  const denied = await access.assetPrivate.getDeniedIds(undefined, 'asset', new Set(assetIds));
  return denied.size === 0 ? assetIds : assetIds.filter((id) => !denied.has(id));
};
