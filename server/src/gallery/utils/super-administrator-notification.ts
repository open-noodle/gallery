import type { Kysely } from 'kysely';
import { NotificationLevel, NotificationType, Permission } from 'src/enum.js';
import type { DB } from 'src/schema/index.js';

// The bell notification an owner gets when a super-administrator changes their photos, albums or Spaces
// (specs/2026-11-22-super-administrator-design.md, "Owners"). One per action and owner, so a bulk edit of fifty photos
// is one notification. The text is English like the server's other notifications; the web app opens the owner's full
// list of changes when it is clicked, and stock clients show it as an ordinary Custom notification.

export const SUPER_ADMINISTRATION_NOTIFICATION_TITLE = 'Changed by a super-administrator';

/** Marks the notification in its data, so the Gallery web app can open the owner's list of changes. */
export const SUPER_ADMINISTRATION_NOTIFICATION_DATA = JSON.stringify({ superAdministration: 'changes' });

const photos = (count: number) => (count === 1 ? 'a photo' : `${count} photos`);

export const describeSuperAdministratorChange = (actorName: string, operation: string, count: number): string => {
  const what = (() => {
    switch (operation) {
      case Permission.AssetUpdate:
      case Permission.AssetEditCreate: {
        return `edited ${photos(count)} of yours`;
      }
      case Permission.AssetEditDelete: {
        return `reverted the edits to ${photos(count)} of yours`;
      }
      case Permission.AssetShare: {
        return `added ${photos(count)} of yours to an album`;
      }
      case 'asset.trash': {
        return `moved ${photos(count)} of yours to the trash`;
      }
      case 'asset.restore': {
        return `restored ${photos(count)} of yours from the trash`;
      }
      case 'role.grant':
      case 'role.grant.operator': {
        return 'made you a super-administrator';
      }
      case 'role.revoke':
      case 'role.revoke.operator': {
        return 'removed your super-administrator role';
      }
      case Permission.AlbumDelete: {
        return 'deleted one of your albums';
      }
    }
    if (operation.startsWith('Album')) {
      return 'changed one of your albums';
    }
    if (operation.startsWith('sharedSpace.')) {
      return 'changed one of your Spaces';
    }
    return 'changed something of yours';
  })();
  return `${actorName} ${what}.`;
};

/**
Writes one notification for each owner the action reached, with the number of their items. The actor's own items and
entries with no owner get none.
*/
export const notifyOwnersOfSuperAdministratorChange = async (
  db: Kysely<DB>,
  actorId: string,
  operation: string,
  owners: Iterable<string | null>,
) => {
  const counts = new Map<string, number>();
  for (const ownerId of owners) {
    if (ownerId && ownerId !== actorId) {
      counts.set(ownerId, (counts.get(ownerId) ?? 0) + 1);
    }
  }
  if (counts.size === 0) {
    return;
  }
  const actor = await db.selectFrom('user').select('name').where('id', '=', actorId).executeTakeFirst();
  const actorName = actor?.name || 'A super-administrator';
  await db
    .insertInto('notification')
    .values(
      [...counts].map(([userId, count]) => ({
        userId,
        type: NotificationType.Custom,
        level: NotificationLevel.Info,
        title: SUPER_ADMINISTRATION_NOTIFICATION_TITLE,
        description: describeSuperAdministratorChange(actorName, operation, count),
        data: SUPER_ADMINISTRATION_NOTIFICATION_DATA,
      })),
    )
    .execute();
};
