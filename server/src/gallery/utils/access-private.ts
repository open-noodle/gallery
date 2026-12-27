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
export const privateIdKind = (permission: Permission): PrivateIdKind | undefined => {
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
  access: AccessRepository,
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
