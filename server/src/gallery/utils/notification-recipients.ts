import type { NotificationSettingsRepository } from 'src/gallery/repositories/notification-settings.repository.js';
import {
  NOTIFICATION_ELIGIBILITY_DAYS,
  effectiveNotificationValue,
  notificationKind,
} from 'src/gallery/utils/notification-kinds.js';

const DAY_MS = 24 * 60 * 60 * 1000;

/**
The two questions every producer asks before writing a notification row for a user
(specs/2026-12-14-mobile-notifications-design.md, "Server storage"). NotificationSettingsService answers them the
same way; producers that are not that service call these.
*/

/**
Whether a producer may write notification rows for this user: one of their sessions has a phone that allows
notifications (or delivers them quietly) and checked in within the last 30 days.
*/
export const isUserEligibleForNotifications = (
  repository: NotificationSettingsRepository,
  userId: string,
  now = new Date(),
): Promise<boolean> =>
  repository.hasEligibleDevice(userId, new Date(now.getTime() - NOTIFICATION_ELIGIBILITY_DAYS * DAY_MS));

/** The user's value for a registered kind: the stored one, or the kind's default. */
export const getEffectiveNotificationPreference = async (
  repository: NotificationSettingsRepository,
  userId: string,
  kind: string,
): Promise<string> => {
  const entry = notificationKind(kind);
  if (!entry) {
    throw new Error(`Unknown notification kind: ${kind}`);
  }
  const stored = await repository.getPreference(userId, kind);
  return effectiveNotificationValue(entry, stored);
};
