import type { NotificationDto } from '@immich/sdk';

/** The Account settings section listing what super-administrators changed on the account's items. */
export const SUPER_ADMINISTRATION_CHANGES_KEY = 'super-administration-changes';

export const superAdministrationChangesUrl = () => `/user-settings?isOpen=${SUPER_ADMINISTRATION_CHANGES_KEY}`;

/**
The link a notification opens, for the Custom notifications the server writes when a super-administrator changes an
owner's items (server/src/gallery/utils/super-administrator-notification.ts). Undefined for any other notification.
*/
export const galleryNotificationLink = (notification: NotificationDto): string | undefined => {
  if (typeof notification.data !== 'string') {
    return;
  }
  try {
    const data = JSON.parse(notification.data) as { superAdministration?: unknown } | null;
    return data?.superAdministration === 'changes' ? superAdministrationChangesUrl() : undefined;
  } catch {
    return;
  }
};
