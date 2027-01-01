import { FollowedMigration } from '#lib/gallery/storage-migration/followed-migration.svelte.ts';
import { getDefaultPlan } from '#lib/gallery/storage-migration/storage-migration.ts';
import { StorageMigrationDirection } from '@immich/sdk';

const { ToS3, ToDisk } = StorageMigrationDirection;
const own = { direction: ToS3, batchId: 'batch', plan: getDefaultPlan() };

const active = (failed = 0) => ({ isActive: true, failed });
const idle = (failed = 0) => ({ isActive: false, failed });

describe('FollowedMigration', () => {
  let migration: FollowedMigration;

  /** Starts at 1000, so an answer from before that says nothing about it. */
  const start = () => {
    vi.setSystemTime(1000);
    migration.start(own.direction, own.batchId, own.plan);
  };

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] });
    migration = new FollowedMigration();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('follows a migration from its start to its end', () => {
    migration.update(idle(), 500, ToS3);
    expect(migration.isRunning).toBe(false);
    expect(migration.last).toBeUndefined();

    start();
    expect(migration.isRunning).toBe(true);

    migration.update(active(), 2000, ToS3);
    expect(migration.isRunning).toBe(true);

    migration.update(idle(), 3000, ToS3);
    expect(migration.isRunning).toBe(false);
    expect(migration.last).toEqual(own);
  });

  it('does not take an answer from before the start for the end', () => {
    start();

    migration.update(idle(), 999, ToS3);
    expect(migration.isRunning).toBe(true);

    migration.update(idle(), 1001, ToS3);
    expect(migration.isRunning).toBe(false);
  });

  it('knows nothing but the end of a migration that something else started', () => {
    migration.update(active(), 2000, ToS3);
    expect(migration.isRunning).toBe(true);

    migration.update(idle(), 3000, ToS3);
    expect(migration.isRunning).toBe(false);
    expect(migration.last).toEqual({ direction: ToS3 });
  });

  it('counts only the jobs that failed while it ran', () => {
    migration.update(idle(4), 500, ToS3);
    start();
    migration.update(active(5), 2000, ToS3);
    migration.update(idle(6), 3000, ToS3);
    expect(migration.failedJobs).toBe(2);

    // the next one starts before the server was asked again
    vi.setSystemTime(3500);
    migration.start(ToS3, 'next', own.plan);
    expect(migration.failedJobs).toBe(0);
    migration.update(idle(6), 4000, ToS3);
    expect(migration.failedJobs).toBe(0);
  });

  it('does not count jobs that failed before the page was opened', () => {
    migration.update(active(4), 2000, ToS3);
    migration.update(idle(5), 3000, ToS3);

    expect(migration.failedJobs).toBe(1);
  });

  it('keeps the direction of a migration when the server switches to the other storage', () => {
    start();

    migration.update(active(), 2000, ToDisk);
    migration.update(idle(), 3000, ToDisk);

    expect(migration.last).toEqual(own);
  });

  it('has no batch ID of a migration that deletes the old copies', () => {
    const plan = { ...own.plan, deleteSource: true };
    migration.start(ToS3, 'batch', plan);

    expect(migration.last).toEqual({ direction: ToS3, plan });
  });

  describe('after a rollback', () => {
    it('forgets the migration that was rolled back', () => {
      start();
      migration.update(idle(), 2000, ToS3);

      migration.afterRollback('batch', 0);

      expect(migration.last).toBeUndefined();
    });

    it.each([
      { reason: 'some of its files were not rolled back', batchId: 'batch', failed: 2 },
      { reason: 'another migration was rolled back', batchId: 'older', failed: 0 },
      { reason: 'some files of another migration were rolled back', batchId: 'older', failed: 2 },
    ])('keeps the batch ID when $reason', ({ batchId, failed }) => {
      start();
      migration.update(idle(), 2000, ToS3);

      migration.afterRollback(batchId, failed);

      expect(migration.last).toEqual({ ...own, endedBeforeRollback: true });
    });

    it('forgets a migration that has no batch ID to keep', () => {
      migration.update(active(), 2000, ToS3);
      migration.update(idle(), 3000, ToS3);

      migration.afterRollback('older', 0);

      expect(migration.last).toBeUndefined();
    });

    it('still follows a migration that runs', () => {
      start();

      migration.afterRollback('older', 0);

      expect(migration.last).toEqual(own);
    });
  });
});
