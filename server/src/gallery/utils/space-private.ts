// Private mode in Space and album-activity paths that are not one SQL query (specs/2026-12-27-private-mode-design.md,
// "Where it applies", Spaces and activity).
import { BadRequestException } from '@nestjs/common';
import { AuthDto } from 'src/dtos/auth.dto.js';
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
