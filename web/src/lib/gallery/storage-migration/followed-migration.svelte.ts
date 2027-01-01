import type { MigrationPlan } from '#lib/gallery/storage-migration/storage-migration.ts';
import type { StorageMigrationDirection } from '@immich/sdk';

type Status = { isActive: boolean; failed: number };

/** What the page knows about a migration. It has the batch ID and the plan only when it started the migration itself. */
export type SeenMigration = {
  direction: StorageMigrationDirection;
  /** Not there either when the old copies are deleted: a rollback would need them. */
  batchId?: string;
  plan?: MigrationPlan;
  /** Files were rolled back after it ended, or may have been. What is left no longer shows how it went. */
  endedBeforeRollback?: boolean;
};

/**
The migration the page is about. The server only says whether one is running, so the page remembers the rest: the batch
ID and the choices of a migration it started, and that it saw one end.
*/
export class FollowedMigration {
  isRunning = $state(false);
  /** The last migration since the page opened. */
  last = $state.raw<SeenMigration>();
  /** Jobs that stopped with an error while it ran. The server keeps those of earlier migrations in its count. */
  failedJobs = $state(0);

  #startedAt = 0;
  #failedBefore?: number;

  start(direction: StorageMigrationDirection, batchId: string, plan: MigrationPlan) {
    this.#startedAt = Date.now();
    this.isRunning = true;
    this.last = { direction, batchId: plan.deleteSource ? undefined : batchId, plan };
    this.failedJobs = 0;
  }

  /**
  Takes each answer about the status, also one that equals the last: a short migration ends between two of them.
  `direction` is the one the server accepts at the moment, which a migration started by someone else has too.
  */
  update({ isActive, failed }: Status, receivedAt: number, direction: StorageMigrationDirection) {
    // an answer from before the start would end the migration at once
    if (receivedAt <= this.#startedAt) {
      return;
    }

    const wasRunning = this.isRunning;
    if (isActive && !wasRunning) {
      this.last = { direction };
    }

    if (isActive || wasRunning) {
      this.#failedBefore ??= failed;
      this.failedJobs = Math.max(0, failed - this.#failedBefore);
    }
    if (!isActive) {
      this.#failedBefore = failed;
    }

    this.isRunning = isActive;
  }

  /**
  After a rollback the page is no longer about the migration that ended. It only keeps the batch ID, until all files of
  that very migration are rolled back: the server knows the rest of them by this ID. One that runs is another one.
  Without an `answer`, the server may have rolled back any of the files.
  */
  afterRollback(batchId: string, answer?: { total: number; failed: number }) {
    if (this.isRunning || !this.last) {
      return;
    }
    const isLast = this.last.batchId === batchId;
    // The server knows no file under this ID. For the last migration, it means that they were rolled back before.
    if (answer?.total === 0 && !isLast) {
      return;
    }
    const isUndone = isLast && !!answer?.total && answer.failed === 0;
    this.last = this.last.batchId && !isUndone ? { ...this.last, endedBeforeRollback: true } : undefined;
  }
}
