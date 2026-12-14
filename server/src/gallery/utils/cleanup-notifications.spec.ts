import { NotificationLevel, NotificationType } from 'src/enum.js';
import {
  CLEANUP_NOTIFICATION_QUEUES,
  cleanupNotification,
  planCleanupReminder,
} from 'src/gallery/utils/cleanup-notifications.js';

// specs/2026-12-14-mobile-notifications-design.md, "Producers" (Cleanup reminder) and "API contract".
const counts = (values: Partial<Record<(typeof CLEANUP_NOTIFICATION_QUEUES)[number], number>>) => ({
  space_hogs: 0,
  bursts: 0,
  screenshots: 0,
  blurry: 0,
  duplicates: 0,
  ...values,
});

const now = new Date('2026-12-14T03:00:00.000Z');

describe('cleanup notifications', () => {
  it('counts the five queues of the cleanup screen', () => {
    expect([...CLEANUP_NOTIFICATION_QUEUES].sort()).toEqual(
      ['blurry', 'bursts', 'duplicates', 'screenshots', 'space_hogs'].sort(),
    );
  });

  describe('planCleanupReminder', () => {
    it('only records a baseline on the first run', () => {
      const current = counts({ screenshots: 40, blurry: 3 });
      expect(planCleanupReminder({ previous: null, current, lastRemindedAt: null, now })).toEqual({
        action: 'baseline',
        counts: current,
      });
    });

    it('reminds when queues grew, with the growth per queue that grew', () => {
      const plan = planCleanupReminder({
        previous: counts({ screenshots: 40, blurry: 3, duplicates: 5 }),
        current: counts({ screenshots: 50, blurry: 5, duplicates: 2 }),
        lastRemindedAt: null,
        now,
      });
      expect(plan).toEqual({
        action: 'remind',
        newCount: 12,
        queues: { screenshots: 10, blurry: 2 },
        counts: counts({ screenshots: 50, blurry: 5, duplicates: 2 }),
      });
    });

    it('says nothing when no queue grew, and lowers the baseline where a queue shrank', () => {
      expect(
        planCleanupReminder({
          previous: counts({ screenshots: 40, blurry: 3 }),
          current: counts({ screenshots: 30, blurry: 3 }),
          lastRemindedAt: null,
          now,
        }),
      ).toEqual({ action: 'none', counts: counts({ screenshots: 30, blurry: 3 }) });
    });

    it('counts growth after tidying from the tidied level', () => {
      const tidied = planCleanupReminder({
        previous: counts({ screenshots: 40 }),
        current: counts({ screenshots: 0 }),
        lastRemindedAt: null,
        now,
      });
      expect(tidied.action).toBe('none');
      const plan = planCleanupReminder({
        previous: tidied.action === 'none' ? tidied.counts : null,
        current: counts({ screenshots: 4 }),
        lastRemindedAt: null,
        now,
      });
      expect(plan).toMatchObject({ action: 'remind', newCount: 4, queues: { screenshots: 4 } });
    });

    it('waits for the next day after a reminder today, keeping the stored counts', () => {
      expect(
        planCleanupReminder({
          previous: counts({ screenshots: 40 }),
          current: counts({ screenshots: 60 }),
          lastRemindedAt: new Date('2026-12-14T00:30:00.000Z'),
          now,
        }),
      ).toEqual({ action: 'wait' });
      expect(
        planCleanupReminder({
          previous: counts({ screenshots: 40 }),
          current: counts({ screenshots: 60 }),
          lastRemindedAt: new Date('2026-12-13T23:30:00.000Z'),
          now,
        }),
      ).toMatchObject({ action: 'remind', newCount: 20 });
    });

    it('takes a queue the stored counts do not know as its baseline, not as growth', () => {
      const { duplicates: _, ...withoutDuplicates } = counts({ screenshots: 1 });
      expect(
        planCleanupReminder({
          previous: withoutDuplicates,
          current: counts({ screenshots: 1, duplicates: 9 }),
          lastRemindedAt: null,
          now,
        }),
      ).toEqual({ action: 'none', counts: counts({ screenshots: 1, duplicates: 9 }) });
    });
  });

  describe('cleanupNotification', () => {
    it('writes "N new photos to tidy up" with newCount and the queues', () => {
      expect(cleanupNotification({ userId: 'user-1', newCount: 12, queues: { blurry: 12 } })).toEqual({
        userId: 'user-1',
        type: NotificationType.Custom,
        level: NotificationLevel.Info,
        title: '12 new photos to tidy up',
        description: null,
        data: { gallery: { v: 1, kind: 'cleanup', newCount: 12, queues: { blurry: 12 } } },
      });
      expect(cleanupNotification({ userId: 'user-1', newCount: 1, queues: { bursts: 1 } }).title).toBe(
        '1 new photo to tidy up',
      );
    });
  });
});
