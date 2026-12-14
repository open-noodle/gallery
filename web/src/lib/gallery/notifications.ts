import { CleanupRoute } from '#lib/gallery/cleanup/cleanup-route.ts';
import { Route } from '#lib/route.ts';
import type { NotificationDto } from '@immich/sdk';
import { t } from 'svelte-i18n';
import { derived } from 'svelte/store';
import { goto } from '$app/navigation';

/**
Gallery's notification rows: upstream `Custom` rows carrying a versioned `data.gallery` payload
(specs/2026-12-14-mobile-notifications-design.md, "API contract"). A row whose payload is
missing, of another version, of an unknown kind or malformed is treated as an upstream row.
*/
type GalleryNotification =
  | {
      kind: 'spaceNewAssets';
      spaceId: string;
      spaceName: string;
      actorNames: string[];
      actorCount: number;
      count: number;
    }
  | { kind: 'spaceInvite'; spaceId: string; spaceName: string; inviterName: string }
  | { kind: 'memory'; memoryId: string; memoryType?: string; yearsAgo?: number; assetCount: number }
  | { kind: 'cleanup'; newCount: number };

type Payload = Record<string, unknown>;

const isString = (value: unknown): value is string => typeof value === 'string' && value.length > 0;
const isCount = (value: unknown): value is number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;

const parseSpaceNewAssets = (payload: Payload): GalleryNotification | undefined => {
  const { spaceId, spaceName, actorNames, actorCount, count } = payload;
  if (
    !isString(spaceId) ||
    !isString(spaceName) ||
    !Array.isArray(actorNames) ||
    actorNames.length === 0 ||
    actorNames.some((name) => !isString(name)) ||
    !isCount(actorCount) ||
    !isCount(count)
  ) {
    return;
  }
  return { kind: 'spaceNewAssets', spaceId, spaceName, actorNames, actorCount, count };
};

const parseSpaceInvite = (payload: Payload): GalleryNotification | undefined => {
  const { spaceId, spaceName, inviterName } = payload;
  if (!isString(spaceId) || !isString(spaceName) || !isString(inviterName)) {
    return;
  }
  return { kind: 'spaceInvite', spaceId, spaceName, inviterName };
};

const parseMemory = (payload: Payload): GalleryNotification | undefined => {
  const { memoryId, memoryType, yearsAgo, assetCount } = payload;
  if (!isString(memoryId) || !isCount(assetCount)) {
    return;
  }
  return {
    kind: 'memory',
    memoryId,
    memoryType: isString(memoryType) ? memoryType : undefined,
    yearsAgo: isCount(yearsAgo) && yearsAgo > 0 ? yearsAgo : undefined,
    assetCount,
  };
};

const parseCleanup = (payload: Payload): GalleryNotification | undefined => {
  const { newCount } = payload;
  return isCount(newCount) ? { kind: 'cleanup', newCount } : undefined;
};

const parsers: Record<string, (payload: Payload) => GalleryNotification | undefined> = {
  spaceNewAssets: parseSpaceNewAssets,
  spaceInvite: parseSpaceInvite,
  memory: parseMemory,
  cleanup: parseCleanup,
};

const isPayload = (value: unknown): value is Payload =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

export const parseGalleryNotification = (notification: NotificationDto): GalleryNotification | undefined => {
  const payload: unknown = notification.data?.gallery;
  if (!isPayload(payload) || payload.v !== 1 || typeof payload.kind !== 'string') {
    return;
  }
  return Object.hasOwn(parsers, payload.kind) ? parsers[payload.kind](payload) : undefined;
};

type Translate = (id: string, options?: { values?: Record<string, string | number> }) => string;

const render = (notification: GalleryNotification, $t: Translate): string => {
  switch (notification.kind) {
    case 'spaceNewAssets': {
      const values = { actor: notification.actorNames[0], count: notification.count, space: notification.spaceName };
      return notification.actorCount > 1
        ? $t('notify_space_new_assets_many', { values: { ...values, others: notification.actorCount - 1 } })
        : $t('notify_space_new_assets', { values });
    }
    case 'spaceInvite': {
      return $t('notify_space_invite', {
        values: { inviter: notification.inviterName, space: notification.spaceName },
      });
    }
    case 'memory': {
      if (notification.memoryType === 'birthday') {
        return $t('notify_memory_birthday', { values: { count: notification.assetCount } });
      }
      if (notification.yearsAgo !== undefined) {
        return $t('notify_memory_years_ago', {
          values: { years: notification.yearsAgo, count: notification.assetCount },
        });
      }
      return $t('notify_memory_generic');
    }
    case 'cleanup': {
      return $t('notify_cleanup', { values: { count: notification.newCount } });
    }
  }
};

/**
What the bell shows for a row: a Gallery row's sentence in the user's language (its English
`description` is dropped, the sentence says it all), any other row its own title and description.
*/
export const galleryNotificationView = derived(t, ($t) => (notification: NotificationDto) => {
  const gallery = parseGalleryNotification(notification);
  if (!gallery) {
    return { title: notification.title, description: notification.description };
  }
  return { title: render(gallery, $t as Translate), description: undefined };
});

/** The page a Gallery row opens, or `undefined` for any other row. */
export const galleryNotificationRoute = (notification: NotificationDto): string | undefined => {
  const gallery = parseGalleryNotification(notification);
  switch (gallery?.kind) {
    case 'spaceNewAssets':
    case 'spaceInvite': {
      return Route.viewSpace({ id: gallery.spaceId });
    }
    case 'memory': {
      return Route.viewMemory({ id: gallery.memoryId });
    }
    case 'cleanup': {
      return CleanupRoute.utility();
    }
    default: {
      return;
    }
  }
};

/** The bell's click hook for rows upstream's handler does not know: opens a Gallery row's page. */
export const handleGalleryNotificationAction = async (notification: NotificationDto) => {
  const route = galleryNotificationRoute(notification);
  if (route) {
    await goto(route);
  }
};
