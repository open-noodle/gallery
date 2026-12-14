import { ModuleRef } from '@nestjs/core';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { JobName, QueueName } from 'src/enum.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import type { JobItem } from 'src/types.js';

const MINUTE = 60_000;
const NOW = Date.parse('2026-12-14T10:00:00.000Z');

// The debounced per-space new-photos job (specs/2026-12-14-mobile-notifications-design.md, "Producers"): one job per
// space, re-armed on each add, firing at most 30 minutes after the first add still pending.
const setup = () => {
  const jobs = new Map<string, any>();
  const queue = { getJob: vi.fn((id: string) => Promise.resolve(jobs.get(id))) };
  const moduleRef = { get: vi.fn().mockReturnValue(queue) } as unknown as ModuleRef;
  const logger = { setContext: vi.fn(), warn: vi.fn(), debug: vi.fn() } as unknown as LoggingRepository;
  const sut = new QueueMaintenanceRepository(moduleRef, logger);
  const existing = (id: string, state: string, createdAt: number) => {
    const job = {
      id,
      timestamp: createdAt,
      getState: vi.fn().mockResolvedValue(state),
      changeDelay: vi.fn().mockResolvedValue(void 0),
      remove: vi.fn().mockResolvedValue(void 0),
    };
    jobs.set(id, job);
    return job;
  };
  const item: JobItem = { name: JobName.SpaceNewAssetsNotify, data: { spaceId: 'space-1' } };
  const arm = () => sut.prepareStableJobAdd(QueueName.Notification, item, sut.getJobOptions(item)!);
  return { sut, existing, arm };
};

describe('space new-assets debounce', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it('adds one job per space, five minutes out, removed when done', async () => {
    vi.useFakeTimers({ now: NOW });
    const { arm } = setup();

    await expect(arm()).resolves.toEqual({
      jobId: 'space-new-assets/space-1',
      delay: 5 * MINUTE,
      removeOnComplete: true,
      removeOnFail: true,
    });
  });

  it('re-arms a pending job to five minutes from now instead of adding a second one', async () => {
    vi.useFakeTimers({ now: NOW });
    const { existing, arm } = setup();
    const pending = existing('space-new-assets/space-1', 'delayed', NOW - 3 * MINUTE);

    await expect(arm()).resolves.toBeUndefined();
    expect(pending.changeDelay).toHaveBeenCalledWith(5 * MINUTE);
  });

  it('caps the re-armed delay at thirty minutes after the first pending add', async () => {
    vi.useFakeTimers({ now: NOW });
    const { existing, arm } = setup();
    const pending = existing('space-new-assets/space-1', 'delayed', NOW - 28 * MINUTE);

    await expect(arm()).resolves.toBeUndefined();
    expect(pending.changeDelay).toHaveBeenCalledWith(2 * MINUTE);
  });

  it('leaves a job that is about to run alone: it has not counted yet and will see this add', async () => {
    vi.useFakeTimers({ now: NOW });
    const { existing, arm } = setup();
    const waiting = existing('space-new-assets/space-1', 'waiting', NOW - 6 * MINUTE);

    await expect(arm()).resolves.toBeUndefined();
    expect(waiting.changeDelay).not.toHaveBeenCalled();
  });

  it('treats a job that left the delayed state meanwhile as about to run', async () => {
    vi.useFakeTimers({ now: NOW });
    const { existing, arm } = setup();
    const pending = existing('space-new-assets/space-1', 'delayed', NOW - 3 * MINUTE);
    pending.changeDelay.mockRejectedValue(new Error('Job is not in the delayed state'));

    await expect(arm()).resolves.toBeUndefined();
  });

  it('arms the follow-up slot while the job runs, since the running pass may have counted already', async () => {
    vi.useFakeTimers({ now: NOW });
    const { existing, arm } = setup();
    existing('space-new-assets/space-1', 'active', NOW - 6 * MINUTE);

    await expect(arm()).resolves.toEqual({
      jobId: 'space-new-assets/space-1/next',
      delay: 5 * MINUTE,
      removeOnComplete: true,
      removeOnFail: true,
    });
  });

  it('re-arms a pending follow-up while the first job still runs', async () => {
    vi.useFakeTimers({ now: NOW });
    const { existing, arm } = setup();
    existing('space-new-assets/space-1', 'active', NOW - 6 * MINUTE);
    const next = existing('space-new-assets/space-1/next', 'delayed', NOW - MINUTE);

    await expect(arm()).resolves.toBeUndefined();
    expect(next.changeDelay).toHaveBeenCalledWith(5 * MINUTE);
  });

  it('replaces a finished job left in the queue', async () => {
    vi.useFakeTimers({ now: NOW });
    const { existing, arm } = setup();
    const failed = existing('space-new-assets/space-1', 'failed', NOW - 60 * MINUTE);

    await expect(arm()).resolves.toMatchObject({ jobId: 'space-new-assets/space-1', delay: 5 * MINUTE });
    expect(failed.remove).toHaveBeenCalled();
  });
});
