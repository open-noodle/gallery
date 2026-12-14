import { JobName } from 'src/enum.js';
import type { JobRepository } from 'src/repositories/job.repository.js';

/**
The daily notification jobs (specs/2026-12-14-mobile-notifications-design.md, "Producers"), queued by QueueService's
nightly run after its own batch. They are not behind an admin nightly-task switch: each user chooses per kind, and
retention only ever removes Gallery rows.
*/
export const NOTIFICATION_NIGHTLY_JOBS = [
  JobName.MemoryNotify,
  JobName.CleanupNotify,
  JobName.NotificationRetention,
] as const;

export const queueNotificationNightlyJobs = async (job: JobRepository) => {
  for (const name of NOTIFICATION_NIGHTLY_JOBS) {
    await job.queue({ name });
  }
};
