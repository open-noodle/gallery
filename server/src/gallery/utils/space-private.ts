// Private mode in Space and album-activity paths that are not one SQL query (specs/2026-12-27-private-mode-design.md,
// "Where it applies", Spaces and activity).
import { BadRequestException } from '@nestjs/common';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { SharedSpaceActivityType } from 'src/gallery/enum.js';
import type { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { privateViewer } from 'src/gallery/utils/asset-private.js';
import { AccessRepository } from 'src/repositories/access.repository.js';

/**
Refuses an asset the caller may not see under private mode, with the same answer as a missing one: the faces of a
Space asset, a comment or like on an album photo. No asset id (an album-level comment) passes.
*/
export const requireAssetNotPrivateFor = async (access: AccessRepository, auth: AuthDto, assetId?: string | null) => {
  if (!assetId) {
    return;
  }
  const denied = await access.assetPrivate.getDeniedIds(privateViewer(auth), 'asset', new Set([assetId]));
  if (denied.size > 0) {
    throw new BadRequestException('Asset not found');
  }
};

/**
Refuses a comment or like naming a photo that is not in the album, or one the caller may not see under private mode,
with one answer for both: Immich lets the foreign key onto `album_asset` refuse the first, which would tell a private
photo (refused here) from any other id. No asset id (an album-level comment or like) passes.
*/
export const requireAlbumPhotoFor = async (
  access: AccessRepository,
  auth: AuthDto,
  albumId: string,
  assetId?: string | null,
) => {
  if (assetId && !(await access.assetPrivate.isAlbumPhotoFor(privateViewer(auth), albumId, assetId))) {
    throw new BadRequestException('Asset not found');
  }
};

const assetIdsOf = (data: unknown): string[] => {
  if (!data || typeof data !== 'object') {
    return [];
  }
  const { assetId, assetIds } = data as { assetId?: unknown; assetIds?: unknown };
  return [
    ...(typeof assetId === 'string' ? [assetId] : []),
    ...(Array.isArray(assetIds) ? assetIds.filter((id): id is string => typeof id === 'string') : []),
  ];
};

/**
The Space activity feed names photos in its rows' `data` (`asset_add`: the first four `assetIds`; `cover_change`:
`assetId`). Rows stay, so the feed's offset paging is unchanged; a photo the viewer may not see is taken out of them.
*/
export const redactPrivateActivityAssets = async <T extends { data: unknown }>(
  access: AccessRepository,
  auth: AuthDto,
  activities: T[],
): Promise<T[]> => {
  const ids = new Set(activities.flatMap((activity) => assetIdsOf(activity.data)));
  if (ids.size === 0) {
    return activities;
  }
  const denied = await access.assetPrivate.getDeniedIds(privateViewer(auth), 'asset', ids);
  if (denied.size === 0) {
    return activities;
  }
  return activities.map((activity) => {
    if (assetIdsOf(activity.data).every((id) => !denied.has(id))) {
      return activity;
    }
    const data = { ...(activity.data as Record<string, unknown>) };
    if (typeof data.assetId === 'string' && denied.has(data.assetId)) {
      delete data.assetId;
    }
    if (Array.isArray(data.assetIds)) {
      data.assetIds = data.assetIds.filter((id) => !(typeof id === 'string' && denied.has(id)));
    }
    return { ...activity, data };
  });
};

/** The Space activities that name a space person in their `data` (`personName`, and `personId` where it is kept). */
const PERSON_ACTIVITIES = new Set<string>([
  SharedSpaceActivityType.PersonUpdate,
  SharedSpaceActivityType.PersonDelete,
  SharedSpaceActivityType.PersonMerge,
  SharedSpaceActivityType.PersonFaceAssign,
  SharedSpaceActivityType.PersonFaceDetach,
]);

/**
A feed row naming a space person the viewer may not see (seen only on private photos hidden from them) keeps its place,
for the feed's offset paging, but loses the person's name and id. A deleted person can no longer be looked up, so its row
carries `privateOnly` from the moment of deleting (`SharedSpaceService.deleteSpacePerson`): that name is withheld from
everyone. `privateOnly` itself is never sent.
*/
export const redactPrivateActivityPeople = async <T extends { type: string; data: unknown }>(
  galleryPerson: GalleryPersonRepository,
  auth: AuthDto,
  activities: T[],
): Promise<T[]> => {
  const named = (activity: T) =>
    PERSON_ACTIVITIES.has(activity.type) && !!activity.data && typeof activity.data === 'object'
      ? (activity.data as { personId?: unknown; privateOnly?: unknown })
      : undefined;
  const personIds = new Set(
    activities.map((activity) => named(activity)?.personId).filter((id): id is string => typeof id === 'string'),
  );
  const hidden = await galleryPerson.getSpacePeopleHiddenFor([...personIds], privateViewer(auth));
  return activities.map((activity) => {
    const data = named(activity);
    if (!data) {
      return activity;
    }
    const withheld = data.privateOnly === true || (typeof data.personId === 'string' && hidden.has(data.personId));
    if (!withheld && data.privateOnly === undefined) {
      return activity;
    }
    const { privateOnly: _privateOnly, ...rest } = activity.data as Record<string, unknown>;
    if (withheld) {
      delete rest.personName;
      delete rest.personId;
    }
    return { ...activity, data: rest };
  });
};
