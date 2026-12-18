import type { Insertable } from 'kysely';
import { NotificationKind } from 'src/gallery/utils/notification-kinds.js';
import { galleryRow } from 'src/gallery/utils/space-notifications.js';
import type { NotificationTable } from 'src/schema/tables/notification.table.js';

/**
The cleanup reminder of specs/2026-12-14-mobile-notifications-design.md ("Producers", "API contract"). The queues are
standing backlogs, so a reminder says only what is new: it is written when a queue grew since the last reminder, at
most once a UTC day.
*/

/** The queues of the apps' cleanup screen, as `GET /cleanup/queues/{queue}/count` names them. */
export const CLEANUP_NOTIFICATION_QUEUES = ['space_hogs', 'bursts', 'screenshots', 'blurry', 'duplicates'] as const;
export type CleanupNotificationQueue = (typeof CLEANUP_NOTIFICATION_QUEUES)[number];

export type CleanupCounts = Partial<Record<string, number>>;

export type CleanupReminderPlan =
  /** First run for the user: store the counts, say nothing. */
  | { action: 'baseline'; counts: CleanupCounts }
  /** Nothing grew: store the counts (lowered where the user tidied), say nothing. */
  | { action: 'none'; counts: CleanupCounts }
  /** Already reminded today: change nothing. */
  | { action: 'wait' }
  | { action: 'remind'; newCount: number; queues: Record<string, number>; counts: CleanupCounts };

const utcDay = (date: Date) => date.toISOString().slice(0, 10);

/**
`previous` are the counts stored at the last reminder (or the baseline), lowered on each later run to where the user
tidied, so photos that arrive after tidying count as new. A queue the stored counts do not know yet (one added in a
later version) starts at its current count.
*/
export const planCleanupReminder = ({
  previous,
  current,
  lastRemindedAt,
  now,
}: {
  previous: CleanupCounts | null;
  current: CleanupCounts;
  lastRemindedAt: Date | null;
  now: Date;
}): CleanupReminderPlan => {
  if (!previous) {
    return { action: 'baseline', counts: current };
  }
  if (lastRemindedAt && utcDay(lastRemindedAt) === utcDay(now)) {
    return { action: 'wait' };
  }

  const queues: Record<string, number> = {};
  const lowered: CleanupCounts = {};
  for (const [queue, count = 0] of Object.entries(current)) {
    const before = previous[queue];
    if (before === undefined) {
      lowered[queue] = count;
      continue;
    }
    if (count > before) {
      queues[queue] = count - before;
    }
    lowered[queue] = Math.min(before, count);
  }

  const newCount = Object.values(queues).reduce((sum, count) => sum + count, 0);
  if (newCount === 0) {
    return { action: 'none', counts: lowered };
  }
  return { action: 'remind', newCount, queues, counts: current };
};

/** "12 new photos to tidy up". */
export const cleanupNotification = ({
  userId,
  newCount,
  queues,
}: {
  userId: string;
  newCount: number;
  queues: Record<string, number>;
}): Insertable<NotificationTable> =>
  galleryRow(userId, `${newCount} new ${newCount === 1 ? 'photo' : 'photos'} to tidy up`, {
    kind: NotificationKind.Cleanup,
    newCount,
    queues,
  });
