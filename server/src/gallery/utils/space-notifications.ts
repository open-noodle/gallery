import type { Insertable } from 'kysely';
import { mapNotification } from 'src/dtos/notification.dto.js';
import { JobName, NotificationLevel, NotificationType } from 'src/enum.js';
import type { NotificationSettingsRepository } from 'src/gallery/repositories/notification-settings.repository.js';
import { NotificationKind } from 'src/gallery/utils/notification-kinds.js';
import {
  getEffectiveNotificationPreference,
  isUserEligibleForNotifications,
} from 'src/gallery/utils/notification-recipients.js';
import type { JobRepository } from 'src/repositories/job.repository.js';
import type { NotificationRepository } from 'src/repositories/notification.repository.js';
import type { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import type { NotificationTable } from 'src/schema/tables/notification.table.js';

/**
The space producers of specs/2026-12-14-mobile-notifications-design.md ("Producers", "Row format", "API contract"):
the debounce timing, who wants a space's new-photo notifications, and the rows they write. The rows are upstream's
`notification` rows of type Custom; `data.gallery` carries what the apps and the web bell render.
*/

/** The new-photos job waits this long after the latest add, so a burst of adds becomes one notification. */
export const SPACE_NEW_ASSETS_DEBOUNCE_MS = 5 * 60 * 1000;
/** ... but never longer than this after the first add still pending, so a steady trickle still notifies. */
export const SPACE_NEW_ASSETS_MAX_WAIT_MS = 30 * 60 * 1000;
/** `actorNames` (and the matching `actorIds`) carry at most this many people, newest first. */
export const SPACE_NEW_ASSETS_MAX_ACTOR_NAMES = 3;

/**
The two queue slots of a space's new-photos job: the debounced one, and a follow-up armed while the first one runs
(a pass that is already counting may miss an add that lands during it).
*/
export const spaceNewAssetsJobIds = (spaceId: string) =>
  [`space-new-assets/${spaceId}`, `space-new-assets/${spaceId}/next`] as const;

/** Milliseconds from `now` until the job fires, for a job first armed at `firstPendingAt` and re-armed at `now`. */
export const spaceNewAssetsDelay = (now: number, firstPendingAt: number): number =>
  Math.max(0, Math.min(SPACE_NEW_ASSETS_DEBOUNCE_MS, firstPendingAt + SPACE_NEW_ASSETS_MAX_WAIT_MS - now));

/** Queues (or re-arms) the debounced new-photos pass of each space. Only adds with a human actor call this. */
export const queueSpaceNewAssetsNotifications = async (job: JobRepository, spaceIds: Iterable<string>) => {
  const items = [...new Set(spaceIds)].map((spaceId) => ({
    name: JobName.SpaceNewAssetsNotify as const,
    data: { spaceId },
  }));
  if (items.length === 1) {
    await job.queue(items[0]);
  } else if (items.length > 1) {
    await job.queueAll(items);
  }
};

/** The member's own per-space switch: on, and not muted at `now`. */
export const wantsSpaceNewAssets = (
  member: { notifyNewAssets: boolean; notifyMutedUntil: Date | string | null },
  now: Date,
): boolean => {
  if (!member.notifyNewAssets) {
    return false;
  }
  return !member.notifyMutedUntil || new Date(member.notifyMutedUntil).getTime() <= now.getTime();
};

const plural = (count: number, one: string, other: string) => `${count} ${count === 1 ? one : other}`;

type Person = { id: string; name: string };

/** A Gallery row: upstream's Custom type, an English title, and `data.gallery` (v1) for the apps and the web bell. */
export const galleryRow = (
  userId: string,
  title: string,
  gallery: Record<string, unknown>,
): Insertable<NotificationTable> => ({
  userId,
  type: NotificationType.Custom,
  level: NotificationLevel.Info,
  title,
  description: null,
  // An object, not upstream's JSON.stringify: a string would be stored as a jsonb string, and `data.gallery` must be
  // an object for the apps, the bell and the read-marking queries.
  data: { gallery: { v: 1, ...gallery } },
});

/**
"Anna added 23 photos to Family" / "Anna and 2 others added 40 photos to Family". `actors` are newest first; the
English text is the fallback the phones and the web bell replace with their own language.
*/
export const spaceNewAssetsNotification = ({
  userId,
  space,
  count,
  actors,
  actorCount,
}: {
  userId: string;
  space: { id: string; name: string };
  count: number;
  actors: Person[];
  actorCount: number;
}): Insertable<NotificationTable> => {
  const named = actors.slice(0, SPACE_NEW_ASSETS_MAX_ACTOR_NAMES);
  const lead = named[0]?.name ?? 'Someone';
  const others = Math.max(0, actorCount - 1);
  const who = others > 0 ? `${lead} and ${plural(others, 'other', 'others')}` : lead;
  return galleryRow(userId, `${who} added ${plural(count, 'photo', 'photos')} to ${space.name}`, {
    kind: NotificationKind.SpaceNewAssets,
    spaceId: space.id,
    spaceName: space.name,
    actorIds: named.map(({ id }) => id),
    actorNames: named.map(({ name }) => name),
    actorCount,
    count,
  });
};

/** "Anna invited you to Family". */
export const spaceInviteNotification = ({
  userId,
  space,
  inviter,
}: {
  userId: string;
  space: { id: string; name: string };
  inviter: Person;
}): Insertable<NotificationTable> =>
  galleryRow(userId, `${inviter.name} invited you to ${space.name}`, {
    kind: NotificationKind.SpaceInvite,
    spaceId: space.id,
    spaceName: space.name,
    inviterId: inviter.id,
    inviterName: inviter.name,
  });

type SpaceInviteDependencies = {
  notification: NotificationRepository;
  notificationSettings: NotificationSettingsRepository;
  websocket: WebsocketRepository;
};

/**
Invited to a space: one row for the new member, if they have an eligible phone and the kind on. The per-space switch
does not apply: it is theirs to set only once they are in.
*/
export const notifySpaceInvite = async (
  deps: SpaceInviteDependencies,
  { space, inviter, inviteeId }: { space: { id: string; name: string }; inviter: Person; inviteeId: string },
): Promise<void> => {
  if (!(await isUserEligibleForNotifications(deps.notificationSettings, inviteeId))) {
    return;
  }
  const value = await getEffectiveNotificationPreference(
    deps.notificationSettings,
    inviteeId,
    NotificationKind.SpaceInvite,
  );
  if (value !== 'on') {
    return;
  }
  const row = await deps.notification.create(spaceInviteNotification({ userId: inviteeId, space, inviter }));
  deps.websocket.clientSend('on_notification', inviteeId, mapNotification(row));
};

/** Opening a space is seeing it: its new-photo and invite rows go read everywhere. */
export const SPACE_SEEN_KINDS: string[] = [NotificationKind.SpaceNewAssets, NotificationKind.SpaceInvite];
