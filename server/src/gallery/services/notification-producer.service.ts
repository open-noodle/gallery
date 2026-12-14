import { Injectable } from '@nestjs/common';
import type { Insertable } from 'kysely';
import { DateTime } from 'luxon';
import { OnJob } from 'src/decorators.js';
import { mapNotification } from 'src/dtos/notification.dto.js';
import { JobName, JobStatus, QueueName } from 'src/enum.js';
import {
  getAdminAvailableMemoryTypeKeys,
  isMemoryTypeVisible,
} from 'src/gallery/services/memory-rules/memory-type.metadata.js';
import {
  CLEANUP_NOTIFICATION_QUEUES,
  cleanupNotification,
  planCleanupReminder,
  type CleanupCounts,
  type CleanupNotificationQueue,
} from 'src/gallery/utils/cleanup-notifications.js';
import { CLEANUP_BLURRY_DEFAULTS, CLEANUP_SPACE_HOG_DEFAULT_MIN_SIZE } from 'src/gallery/utils/cleanup.js';
import {
  isMemoryNotificationDue,
  memoryNotification,
  newMemoriesSince,
  pickRichestMemory,
} from 'src/gallery/utils/memory-notifications.js';
import { NOTIFICATION_ELIGIBILITY_DAYS, NotificationKind } from 'src/gallery/utils/notification-kinds.js';
import { getEffectiveNotificationPreference } from 'src/gallery/utils/notification-recipients.js';
import type { NotificationTable } from 'src/schema/tables/notification.table.js';
import { BaseService } from 'src/services/base.service.js';
import { asLocalTime } from 'src/utils/date.js';
import { getPreferences } from 'src/utils/preferences.js';

const DAY_MS = 24 * 60 * 60 * 1000;

/** Retention of Gallery rows: read ones go after this many days ... */
export const NOTIFICATION_READ_RETENTION_DAYS = 7;
/** ... and unread ones after this many (or when past their `expiresAt`). */
export const NOTIFICATION_UNREAD_RETENTION_DAYS = 30;

/** The filters the apps' cleanup screen starts with (CleanupFilters on iOS, CleanupFilterChoice on Android). */
const APP_SPACE_HOG_DEFAULTS = { minSize: CLEANUP_SPACE_HOG_DEFAULT_MIN_SIZE, type: 'video' } as const;

/**
The daily notification producers of specs/2026-12-14-mobile-notifications-design.md ("Producers"): new memory,
cleanup reminder, and retention of Gallery rows. QueueService's nightly run queues the three jobs
(queueNotificationNightlyJobs). Each producer writes rows only for the user whose memories or library it read.
*/
@Injectable()
export class NotificationProducerService extends BaseService {
  @OnJob({ name: JobName.MemoryNotify, queue: QueueName.Notification })
  async handleMemoryNotify(): Promise<JobStatus> {
    const now = new Date();
    // showAt holds a calendar date as UTC midnight; "today" is the wall clock read as UTC, as the memory lane reads it.
    const today = DateTime.fromJSDate(asLocalTime(DateTime.now()), { zone: 'UTC' }).startOf('day');
    const day = { start: today.toJSDate(), end: today.endOf('day').toJSDate() };
    const config = await this.getConfig({ withCache: true });
    const availableTypes = getAdminAvailableMemoryTypeKeys(config.memories);

    return this.forEachEligibleUser(now, 'memory', async (userId) => {
      const frequency = await getEffectiveNotificationPreference(
        this.notificationSettingsRepository,
        userId,
        NotificationKind.Memory,
      );
      if (frequency === 'off') {
        return;
      }
      const state = await this.notificationProducerRepository.getState(userId, NotificationKind.Memory);
      const watermark = state?.watermark ?? null;
      if (!isMemoryNotificationDue(frequency, day.start, watermark)) {
        return;
      }

      const preferences = getPreferences((await this.userRepository.getMetadata(userId)) ?? []);
      if (!preferences.memories.enabled) {
        return;
      }
      const showing = await this.notificationProducerRepository.getMemoriesShowingOn(userId, day.start, day.end);
      const visible = showing.filter((memory) =>
        isMemoryTypeVisible(memory, availableTypes, preferences.memories.types),
      );
      const memory = pickRichestMemory(newMemoriesSince(visible, watermark), day.start);
      if (!memory) {
        return;
      }

      const claimed = await this.notificationProducerRepository.saveState(userId, NotificationKind.Memory, watermark, {
        watermark: day.start,
        data: state?.data ?? null,
      });
      if (claimed) {
        await this.writeRow(memoryNotification({ userId, memory, day: day.start }));
      }
    });
  }

  @OnJob({ name: JobName.CleanupNotify, queue: QueueName.Notification })
  async handleCleanupNotify(): Promise<JobStatus> {
    const now = new Date();
    return this.forEachEligibleUser(now, 'cleanup', async (userId) => {
      const value = await getEffectiveNotificationPreference(
        this.notificationSettingsRepository,
        userId,
        NotificationKind.Cleanup,
      );
      if (value !== 'on') {
        return;
      }
      const state = await this.notificationProducerRepository.getState(userId, NotificationKind.Cleanup);
      const watermark = state?.watermark ?? null;
      const previous = (state?.data?.counts as CleanupCounts | undefined) ?? null;
      const plan = planCleanupReminder({
        previous,
        current: await this.countCleanupQueues(userId),
        lastRemindedAt: watermark,
        now,
      });

      switch (plan.action) {
        case 'wait': {
          return;
        }
        case 'baseline':
        case 'none': {
          await this.notificationProducerRepository.saveState(userId, NotificationKind.Cleanup, watermark, {
            watermark,
            data: { counts: plan.counts },
          });
          return;
        }
        case 'remind': {
          const claimed = await this.notificationProducerRepository.saveState(
            userId,
            NotificationKind.Cleanup,
            watermark,
            { watermark: now, data: { counts: plan.counts } },
          );
          if (!claimed) {
            return;
          }
          // The new reminder says what is new; the old one is stale.
          await this.notificationProducerRepository.markKindRead(userId, NotificationKind.Cleanup);
          await this.writeRow(cleanupNotification({ userId, newCount: plan.newCount, queues: plan.queues }));
        }
      }
    });
  }

  @OnJob({ name: JobName.NotificationRetention, queue: QueueName.Notification })
  async handleNotificationRetention(): Promise<JobStatus> {
    const deleted = await this.notificationProducerRepository.deleteExpiredGalleryRows(
      new Date(),
      NOTIFICATION_READ_RETENTION_DAYS,
      NOTIFICATION_UNREAD_RETENTION_DAYS,
    );
    if (deleted > 0) {
      this.logger.log(`Deleted ${deleted} old Gallery notification rows`);
    }
    return JobStatus.Success;
  }

  /** The counts of the cleanup screen's queues, with the filters the apps start with. */
  private async countCleanupQueues(userId: string): Promise<CleanupCounts> {
    const count = (queue: CleanupNotificationQueue) => {
      switch (queue) {
        case 'duplicates': {
          return this.cleanupRepository.countDuplicates(userId);
        }
        case 'bursts': {
          return this.cleanupRepository.countBursts(userId);
        }
        case 'space_hogs': {
          return this.cleanupRepository.countQueue(userId, 'space_hogs', APP_SPACE_HOG_DEFAULTS);
        }
        case 'screenshots': {
          return this.cleanupRepository.countQueue(userId, 'screenshots');
        }
        case 'blurry': {
          return this.cleanupRepository.countQueue(userId, 'blurry', CLEANUP_BLURRY_DEFAULTS);
        }
      }
    };
    const counts: CleanupCounts = {};
    for (const queue of CLEANUP_NOTIFICATION_QUEUES) {
      const { count: queueCount } = await count(queue);
      counts[queue] = queueCount;
    }
    return counts;
  }

  private async writeRow(insert: Insertable<NotificationTable>) {
    const row = await this.notificationRepository.create(insert);
    this.websocketRepository.clientSend('on_notification', insert.userId, mapNotification(row));
  }

  /** Runs `produce` for each user with an eligible phone; one user's failure does not stop the others. */
  private async forEachEligibleUser(
    now: Date,
    label: string,
    produce: (userId: string) => Promise<void>,
  ): Promise<JobStatus> {
    const since = new Date(now.getTime() - NOTIFICATION_ELIGIBILITY_DAYS * DAY_MS);
    const userIds = await this.notificationProducerRepository.getEligibleUserIds(since);
    let failed = false;
    for (const userId of userIds) {
      try {
        await produce(userId);
      } catch (error) {
        failed = true;
        this.logger.error(`Failed to produce the ${label} notification for ${userId}: ${error}`);
      }
    }
    return failed ? JobStatus.Failed : JobStatus.Success;
  }
}
