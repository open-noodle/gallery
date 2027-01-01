import type { MigrationPlan } from '#lib/gallery/storage-migration/storage-migration.ts';
import type { StorageMigrationDirection } from '@immich/sdk';

type Status = { isActive: boolean; failed: number };

/** What the page knows about a migration. It has the batch ID and the plan only when it started the migration itself. */
export type SeenMigration = { direction: StorageMigrationDirection; batchId?: string; plan?: MigrationPlan };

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

  start(migration: Required<SeenMigration>) {
    this.#startedAt = Date.now();
    this.isRunning = true;
    this.last = migration;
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

  /** After a rollback the page is no longer about the migration that ended. One that runs is another one. */
  forget() {
    if (!this.isRunning) {
      this.last = undefined;
    }
  }
}
