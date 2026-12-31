import { ModuleRef } from '@nestjs/core';
import { setTimeout } from 'node:timers/promises';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { JobName, QueueJobStatus, QueueName } from 'src/enum.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { JobCounts, JobItem, JobSource } from 'src/types.js';

vi.mock('node:timers/promises', () => ({
  setTimeout: vi.fn().mockResolvedValue(void 0),
}));

const setTimeoutMock = vi.mocked(setTimeout);

const emptyCounts = (): JobCounts => ({
  active: 0,
  completed: 0,
  failed: 0,
  delayed: 0,
  waiting: 0,
});

const setup = (counts: JobCounts[] = []) => {
  const client = {
    exists: vi.fn().mockResolvedValue(0),
    lrange: vi.fn().mockResolvedValue([]),
    lrem: vi.fn().mockResolvedValue(0),
    srem: vi.fn().mockResolvedValue(0),
  };
  const queue = {
    add: vi.fn().mockResolvedValue({}),
    addBulk: vi.fn().mockResolvedValue([]),
    clean: vi.fn().mockResolvedValue([]),
    getBackend: () => ({ client: Promise.resolve(client) }),
    drain: vi.fn().mockResolvedValue(void 0),
    getJob: vi.fn().mockResolvedValue(void 0),
    getJobCounts: vi.fn().mockResolvedValue(emptyCounts()),
    getJobs: vi.fn().mockResolvedValue([]),
    isPaused: vi.fn().mockResolvedValue(false),
    toKey: vi.fn((key: string) => `queue:${key}`),
  };

  for (const value of counts) {
    queue.getJobCounts.mockResolvedValueOnce(value);
  }

  const moduleRef = { get: vi.fn().mockReturnValue(queue) } as unknown as ModuleRef;
  const logger = {
    setContext: vi.fn(),
    error: vi.fn(),
    verbose: vi.fn(),
    warn: vi.fn(),
  } as unknown as LoggingRepository;

  const sut = new JobRepository(
    moduleRef,
    {} as ConfigRepository,
    {} as EventRepository,
    logger,
    new QueueMaintenanceRepository(moduleRef, logger),
  );

  return { sut, queue, client, logger };
};

const setHandlers = (sut: JobRepository, jobs: JobName[]) => {
  (sut as unknown as { handlers: Record<JobName, { queueName: QueueName }> }).handlers = Object.fromEntries(
    jobs.map((name) => [name, { queueName: QueueName.BackgroundTask }]),
  ) as Record<JobName, { queueName: QueueName }>;
};

const templateJob = (source?: JobSource): JobItem => ({
  name: JobName.StorageTemplateMigrationSingle,
  data: { id: 'asset-1', source },
});

/** Queues the jobs like BullMQ does: a job whose id is taken is ignored without an error. */
const queueTemplateJobs = async (...jobs: JobItem[]) => {
  const { sut, queue } = setup();
  setHandlers(sut, [JobName.StorageTemplateMigrationSingle]);
  const added = new Map<string, JobItem['data']>();
  queue.add.mockImplementation((_name: string, data: JobItem['data'], { jobId }: { jobId: string }) => {
    if (!added.has(jobId)) {
      added.set(jobId, data);
    }
    return Promise.resolve({});
  });
  for (const item of jobs) {
    await sut.queue(item);
  }
  return added.values().toArray();
};

describe(JobRepository.name, () => {
  describe('StorageTemplateMigrationSingle', () => {
    // The job queues the thumbnails when it is done, but only for these two sources (JobService.onDone).
    it.each(['upload', 'copy'] as const)('keeps the %s job when a metadata save queued one first', async (source) => {
      const first = templateJob('sidecar-write');
      const second = templateJob(source);

      await expect(queueTemplateJobs(first, second)).resolves.toEqual([first.data, second.data]);
    });

    it('still queues repeated metadata saves of an asset once', async () => {
      const added = await queueTemplateJobs(templateJob('sidecar-write'), templateJob(), templateJob('sidecar-write'));

      expect(added).toHaveLength(1);
    });

    it('still queues a repeated upload job once', async () => {
      await expect(queueTemplateJobs(templateJob('upload'), templateJob('upload'))).resolves.toHaveLength(1);
    });
  });

  beforeEach(() => {
    setTimeoutMock.mockClear();
  });

  afterEach(() => {
    vi.clearAllMocks();
  });

  it('should return immediately when queues have no active waiting or delayed jobs', async () => {
    const { sut, queue } = setup([emptyCounts()]);

    await sut.waitForQueueCompletion(QueueName.FaceDetection);

    expect(queue.getJobCounts).toHaveBeenCalledTimes(1);
    expect(setTimeoutMock).not.toHaveBeenCalled();
  });

  it('should wait while a queue has waiting jobs', async () => {
    const { sut, queue } = setup([{ ...emptyCounts(), waiting: 1 }, emptyCounts()]);

    await sut.waitForQueueCompletion(QueueName.FaceDetection);

    expect(queue.getJobCounts).toHaveBeenCalledTimes(2);
    expect(setTimeoutMock).toHaveBeenCalledTimes(1);
    expect(setTimeoutMock).toHaveBeenCalledWith(1000);
  });

  it('should wait while a queue has delayed jobs', async () => {
    const { sut, queue } = setup([{ ...emptyCounts(), delayed: 1 }, emptyCounts()]);

    await sut.waitForQueueCompletion(QueueName.FacialRecognition);

    expect(queue.getJobCounts).toHaveBeenCalledTimes(2);
    expect(setTimeoutMock).toHaveBeenCalledTimes(1);
    expect(setTimeoutMock).toHaveBeenCalledWith(1000);
  });

  it('should wait and warn while a paused queue has waiting jobs', async () => {
    // bullmq 6 reports a paused queue's jobs as waiting
    const { sut, queue, logger } = setup([{ ...emptyCounts(), waiting: 1 }, emptyCounts()]);
    queue.isPaused.mockResolvedValueOnce(true);

    await sut.waitForQueueCompletion(QueueName.FaceDetection);

    expect(queue.getJobCounts).toHaveBeenCalledTimes(2);
    expect(setTimeoutMock).toHaveBeenCalledTimes(1);
    expect(setTimeoutMock).toHaveBeenCalledWith(1000);
    expect(logger.warn).toHaveBeenCalledWith(
      `Waiting for ${QueueName.FaceDetection} queue to finish (0 active, 1 waiting, 0 delayed); queue is paused`,
    );
  });

  it('S9.9 supplementary (job.repository): gives up waiting after the configured timeout and logs a warning naming the queue', async () => {
    const { sut, queue, logger } = setup();
    // never drains — always reports a waiting job
    queue.getJobCounts.mockResolvedValue({ ...emptyCounts(), waiting: 1 });

    // a short injected timeout (not a production-length interval) — setTimeout is mocked to resolve
    // instantly (see the file-level `vi.mock('node:timers/promises', ...)` above), so the loop spins
    // until this many real milliseconds have actually elapsed, not 20 real seconds.
    await sut.waitForQueueCompletion(QueueName.PeopleBackfill, { timeoutMs: 20 });

    expect(logger.warn).toHaveBeenCalledWith(expect.stringContaining(QueueName.PeopleBackfill));
    expect(logger.warn).toHaveBeenCalledWith(expect.stringContaining('20ms'));

    // positive control, same test body: a queue that drains before the timeout does not warn at all
    vi.mocked(logger.warn).mockClear();
    queue.getJobCounts.mockReset();
    queue.getJobCounts.mockResolvedValueOnce({ ...emptyCounts(), waiting: 1 }).mockResolvedValueOnce(emptyCounts());

    // A deadline this control cannot reach: with 20 real milliseconds a loaded test runner sometimes passed it
    // between the two polls and logged the timeout warning.
    await sut.waitForQueueCompletion(QueueName.PeopleBackfill, { timeoutMs: 60_000 });

    expect(logger.warn).not.toHaveBeenCalled();
  });

  it('S9.9 supplementary (pin): waitForQueueCompletion without a timeout option behaves exactly as before (no deadline check)', async () => {
    const { sut, queue } = setup([{ ...emptyCounts(), waiting: 1 }, emptyCounts()]);

    await sut.waitForQueueCompletion(QueueName.PeopleBackfill);

    // control: still resolves once the queue drains, and polls exactly once via the normal path
    expect(queue.getJobCounts).toHaveBeenCalledTimes(2);
    expect(setTimeoutMock).toHaveBeenCalledTimes(1);
  });

  it('drains delayed jobs when requested', async () => {
    const { sut, queue } = setup();

    await sut.empty(QueueName.FacialRecognition, true);

    expect(queue.drain).toHaveBeenCalledWith(true);
  });

  it('keeps the manual empty default drain behavior', async () => {
    const { sut, queue } = setup();

    await sut.empty(QueueName.FacialRecognition);

    expect(queue.drain).toHaveBeenCalledWith(false);
  });

  it('does not clean active completed or failed jobs when draining delayed jobs', async () => {
    const { sut, queue } = setup();

    await sut.empty(QueueName.FacialRecognition, true);

    expect(queue.drain).toHaveBeenCalledWith(true);
    expect(queue.clean).not.toHaveBeenCalled();
  });

  // Slice 14 (fork isolation): getJobCounts is upstream's pure delegate — every read-only caller (the
  // admin queue poll, media.service.ts, person.service.ts's recognition-queue checks,
  // storage-migration.service.ts, and this repository's own getTelemetryMetrics) must never see a read
  // mutate Redis. The dangling-active repair runs only in waitForQueueCompletion (through
  // QueueMaintenanceRepository.getJobCountsWithRepair) and searchJobs.
  it('getJobCounts performs no Redis writes, even with a dangling active entry present', async () => {
    const { sut, client, queue } = setup([emptyCounts()]);
    client.lrange.mockResolvedValue(['face-identity-backfill/space-person/orphan']);
    client.lrem.mockResolvedValue(1);

    await sut.getJobCounts(QueueName.PeopleBackfill);

    expect(client.lrange).not.toHaveBeenCalled();
    expect(client.exists).not.toHaveBeenCalled();
    expect(client.lrem).not.toHaveBeenCalled();
    expect(client.srem).not.toHaveBeenCalled();
    expect(queue.getJobCounts).toHaveBeenCalledWith('active', 'completed', 'failed', 'delayed', 'waiting');
  });

  it('waitForQueueCompletion removes active queue ids whose job hash and lock are both gone before counting jobs', async () => {
    const { sut, client, queue, logger } = setup([emptyCounts()]);
    client.lrange.mockResolvedValue(['face-identity-backfill/space-person/orphan']);
    client.lrem.mockResolvedValue(1);

    await sut.waitForQueueCompletion(QueueName.PeopleBackfill);

    expect(client.lrange).toHaveBeenCalledWith('queue:active', 0, -1);
    expect(client.exists).toHaveBeenCalledWith('queue:face-identity-backfill/space-person/orphan');
    expect(client.exists).toHaveBeenCalledWith('queue:face-identity-backfill/space-person/orphan:lock');
    expect(client.lrem).toHaveBeenCalledWith('queue:active', 0, 'face-identity-backfill/space-person/orphan');
    expect(client.srem).toHaveBeenCalledWith('queue:stalled', 'face-identity-backfill/space-person/orphan');
    expect(queue.getJobCounts).toHaveBeenCalledWith('active', 'completed', 'failed', 'delayed', 'waiting');
    expect(logger.warn).toHaveBeenCalledWith(
      'Removed 1 dangling active job id from peopleBackfill: face-identity-backfill/space-person/orphan',
    );
  });

  it('removes dangling active ids and ignores missing job hashes when searching jobs', async () => {
    const { sut, client, queue } = setup();
    client.lrange.mockResolvedValue(['face-identity-backfill/space-person/orphan']);
    client.lrem.mockResolvedValue(1);
    queue.getJobs.mockResolvedValue([
      undefined,
      { id: 'face-identity-backfill/root', name: JobName.FaceIdentityBackfill, timestamp: 123, data: {} },
    ]);

    await expect(
      sut.searchJobs(QueueName.PeopleBackfill, {
        status: [QueueJobStatus.Active, QueueJobStatus.Waiting],
      }),
    ).resolves.toEqual([
      { id: 'face-identity-backfill/root', name: JobName.FaceIdentityBackfill, timestamp: 123, data: {} },
    ]);

    expect(client.lrem).toHaveBeenCalledWith('queue:active', 0, 'face-identity-backfill/space-person/orphan');
    expect(queue.getJobs).toHaveBeenCalledWith([QueueJobStatus.Active, QueueJobStatus.Waiting], 0, 1000);
  });

  it('gives the one-time metadata restore its own job ids (#1472)', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.SharedSpacePersonMetadataBackfill]);

    await sut.queueAll([
      { name: JobName.SharedSpacePersonMetadataBackfill, data: { restore: true } },
      { name: JobName.SharedSpacePersonMetadataBackfill, data: { restore: true, cursor: 'cursor-1' } },
    ]);

    expect(queue.add.mock.calls.map((call) => call[2]?.jobId)).toEqual([
      'shared-space-person-metadata-backfill/restore',
      'shared-space-person-metadata-backfill/restore/cursor-1',
    ]);
  });

  it('uses stable job ids for root backfills and unique ids for cursor chunks', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.FaceIdentityBackfill, JobName.SharedSpacePersonMetadataBackfill]);

    await sut.queueAll([
      { name: JobName.FaceIdentityBackfill, data: {} },
      { name: JobName.FaceIdentityBackfill, data: {} },
      { name: JobName.FaceIdentityBackfill, data: { continuationId: 'continuation-1' } },
      { name: JobName.FaceIdentityBackfill, data: { continuationId: 'continuation-2' } },
      { name: JobName.FaceIdentityBackfill, data: { stage: 'person', cursor: 'person-cursor' } },
      { name: JobName.FaceIdentityBackfill, data: { stage: 'space-person', cursor: 'space-cursor' } },
      { name: JobName.SharedSpacePersonMetadataBackfill, data: {} },
      { name: JobName.SharedSpacePersonMetadataBackfill, data: {} },
      { name: JobName.SharedSpacePersonMetadataBackfill, data: { identityId: 'identity-1' } },
      { name: JobName.SharedSpacePersonMetadataBackfill, data: { identityId: 'identity-1' } },
      {
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: { identityId: 'identity-1', cursor: 'cursor-1', limit: 1000 },
      },
      {
        name: JobName.SharedSpacePersonMetadataBackfill,
        data: { identityId: 'identity-1', cursor: 'cursor-2', limit: 1000 },
      },
    ]);

    expect(queue.addBulk).not.toHaveBeenCalled();
    for (const call of queue.add.mock.calls) {
      const options = call[2];
      expect(options?.jobId).not.toContain(':');
    }
    expect(queue.add).toHaveBeenCalledWith(
      JobName.FaceIdentityBackfill,
      {},
      {
        jobId: 'face-identity-backfill/root',
        removeOnFail: true,
        removeOnComplete: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.FaceIdentityBackfill,
      {},
      {
        jobId: 'face-identity-backfill/root',
        removeOnFail: true,
        removeOnComplete: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.FaceIdentityBackfill,
      { continuationId: 'continuation-1' },
      { jobId: 'face-identity-backfill/continuation/continuation-1', removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.FaceIdentityBackfill,
      { continuationId: 'continuation-2' },
      { jobId: 'face-identity-backfill/continuation/continuation-2', removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.FaceIdentityBackfill,
      { stage: 'person', cursor: 'person-cursor' },
      { jobId: 'face-identity-backfill/person/person-cursor', removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.FaceIdentityBackfill,
      { stage: 'space-person', cursor: 'space-cursor' },
      { jobId: 'face-identity-backfill/space-person/space-cursor', removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpacePersonMetadataBackfill,
      {},
      { jobId: 'shared-space-person-metadata-backfill/all', removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpacePersonMetadataBackfill,
      {},
      { jobId: 'shared-space-person-metadata-backfill/all', removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpacePersonMetadataBackfill,
      { identityId: 'identity-1' },
      { jobId: 'shared-space-person-metadata-backfill/identity/identity-1', removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpacePersonMetadataBackfill,
      { identityId: 'identity-1' },
      { jobId: 'shared-space-person-metadata-backfill/identity/identity-1', removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpacePersonMetadataBackfill,
      { identityId: 'identity-1', cursor: 'cursor-1', limit: 1000 },
      { jobId: 'shared-space-person-metadata-backfill/identity/identity-1/cursor-1', removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpacePersonMetadataBackfill,
      { identityId: 'identity-1', cursor: 'cursor-2', limit: 1000 },
      { jobId: 'shared-space-person-metadata-backfill/identity/identity-1/cursor-2', removeOnFail: true },
    );
  });

  it('sets removeOnComplete on the root backfill so it can be re-triggered after recognition drains', async () => {
    // BullMQ deduplicates by jobId: a completed job whose hash is still in Redis
    // makes a same-jobId add a no-op (handleDuplicatedJob). Without removeOnComplete,
    // the onBootstrap pass leaves face-identity-backfill/root behind and the
    // FaceIdentityMaintenanceAfterRecognition marker can never queue a fresh backfill.
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.FaceIdentityBackfill]);

    await sut.queue({ name: JobName.FaceIdentityBackfill, data: {} });

    expect(queue.add).toHaveBeenCalledWith(
      JobName.FaceIdentityBackfill,
      {},
      {
        jobId: 'face-identity-backfill/root',
        removeOnFail: true,
        removeOnComplete: true,
      },
    );
  });

  it('sets removeOnFail on the shared-space album-grant reconcile job (M6)', async () => {
    // A hard failure must not leave a permanently-failed job occupying the dedup jobId key —
    // that would silently block every future reconcile for the same album set (fire-and-forget
    // durability hole). Mirrors FaceIdentityBackfill's removeOnFail precedent.
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.SharedSpaceAlbumGrantReconcile]);

    await sut.queue({ name: JobName.SharedSpaceAlbumGrantReconcile, data: { albumIds: ['album-1'] } });

    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceAlbumGrantReconcile,
      { albumIds: ['album-1'] },
      { jobId: 'space-album-grant-reconcile-album-1', removeOnComplete: true, removeOnFail: true },
    );
  });

  it('sets removeOnFail on the shared-space face-match-all job (M6)', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.SharedSpaceFaceMatchAll]);

    await sut.queue({ name: JobName.SharedSpaceFaceMatchAll, data: { spaceId: 'space-1' } });

    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatchAll,
      { spaceId: 'space-1' },
      { jobId: 'shared-space-face-match-all/space-1', removeOnComplete: true, removeOnFail: true },
    );
  });

  it('uses stable job ids for global face suggestion maintenance and queue-all fanout jobs', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [
      JobName.FaceSuggestionMaintenance,
      JobName.PersonSuggestionScanQueueAll,
      JobName.SpacePersonSuggestionScanQueueAll,
    ]);

    await sut.queueAll([
      { name: JobName.FaceSuggestionMaintenance, data: {} },
      { name: JobName.FaceSuggestionMaintenance, data: {} },
      { name: JobName.PersonSuggestionScanQueueAll, data: {} },
      { name: JobName.PersonSuggestionScanQueueAll, data: {} },
      { name: JobName.SpacePersonSuggestionScanQueueAll, data: {} },
      { name: JobName.SpacePersonSuggestionScanQueueAll, data: {} },
    ]);

    expect(queue.addBulk).not.toHaveBeenCalled();
    expect(queue.add).toHaveBeenCalledWith(
      JobName.FaceSuggestionMaintenance,
      {},
      {
        jobId: 'face-suggestion-maintenance',
        removeOnComplete: true,
        removeOnFail: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.PersonSuggestionScanQueueAll,
      {},
      {
        jobId: 'person-suggestion-scan/all',
        removeOnComplete: true,
        removeOnFail: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SpacePersonSuggestionScanQueueAll,
      {},
      {
        jobId: 'space-person-suggestion-scan/all',
        removeOnComplete: true,
        removeOnFail: true,
      },
    );
  });

  it('S9.8: coalesces per-person suggestion-scan jobs onto a stable per-id jobId', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.PersonSuggestionScan, JobName.SpacePersonSuggestionScan]);

    await sut.queueAll([
      { name: JobName.PersonSuggestionScan, data: { id: 'person-1' } },
      { name: JobName.PersonSuggestionScan, data: { id: 'person-1' } }, // same id → same jobId (coalesces)
      { name: JobName.PersonSuggestionScan, data: { id: 'person-2' } }, // different id → different jobId
      { name: JobName.SpacePersonSuggestionScan, data: { id: 'space-person-1' } },
      { name: JobName.SpacePersonSuggestionScan, data: { id: 'space-person-1' } },
      { name: JobName.SpacePersonSuggestionScan, data: { id: 'space-person-2' } },
    ]);

    expect(queue.addBulk).not.toHaveBeenCalled();
    expect(queue.add).toHaveBeenCalledWith(
      JobName.PersonSuggestionScan,
      { id: 'person-1' },
      { jobId: 'person-suggestion-scan/person-1', removeOnComplete: true, removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.PersonSuggestionScan,
      { id: 'person-2' },
      { jobId: 'person-suggestion-scan/person-2', removeOnComplete: true, removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SpacePersonSuggestionScan,
      { id: 'space-person-1' },
      { jobId: 'space-person-suggestion-scan/space-person-1', removeOnComplete: true, removeOnFail: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SpacePersonSuggestionScan,
      { id: 'space-person-2' },
      { jobId: 'space-person-suggestion-scan/space-person-2', removeOnComplete: true, removeOnFail: true },
    );

    const personJobIds = queue.add.mock.calls
      .filter((call) => call[0] === JobName.PersonSuggestionScan)
      .map((call) => (call[2] as { jobId?: string })?.jobId);
    // two calls for person-1 produced the identical jobId (the coalescing contract); person-2's differs
    expect(personJobIds.filter((jobId) => jobId === 'person-suggestion-scan/person-1')).toHaveLength(2);
    expect(new Set(personJobIds).size).toBe(2);
  });

  // H8: PersonSuggestionScan and SpacePersonSuggestionScan set removeOnComplete but not removeOnFail, unlike
  // every sibling job option in this switch. A job that fails while removeOnFail is unset permanently
  // occupies its stable dedup jobId (see removeFailedJobsByJobIdPrefix's doc comment above) — BullMQ
  // silently ignores every later add() with the same id, so that person's suggestion queue never refills,
  // with no log and no admin-visible symptom.
  //
  // GIVEN a per-person suggestion scan is enqueued
  // WHEN BullMQ receives it
  // THEN it must carry removeOnFail, or a single failure occupies the stable dedup jobId forever.
  it.each([
    [JobName.PersonSuggestionScan, 'person-suggestion-scan/person-1'],
    [JobName.SpacePersonSuggestionScan, 'space-person-suggestion-scan/person-1'],
  ])('%s is enqueued with removeOnFail', async (name, expectedJobId) => {
    const { sut, queue } = setup();
    setHandlers(sut, [name]);

    await sut.queue({ name, data: { id: 'person-1' } } as never);

    expect(queue.add).toHaveBeenCalledWith(
      name,
      { id: 'person-1' },
      expect.objectContaining({ jobId: expectedJobId, removeOnFail: true }),
    );
  });

  it('removes a failed stable facial-recognition coordinator before requeueing it', async () => {
    const { sut, queue } = setup();
    const failedJob = {
      getState: vi.fn().mockResolvedValue('failed'),
      remove: vi.fn().mockResolvedValue(void 0),
    };
    queue.getJob.mockResolvedValue(failedJob);
    setHandlers(sut, [JobName.FacialRecognitionQueueAll]);

    await sut.queue({ name: JobName.FacialRecognitionQueueAll, data: { force: true } });

    expect(queue.getJob).toHaveBeenCalledWith(JobName.FacialRecognitionQueueAll);
    expect(failedJob.getState).toHaveBeenCalled();
    expect(failedJob.remove).toHaveBeenCalled();
    expect(queue.add).toHaveBeenCalledWith(
      JobName.FacialRecognitionQueueAll,
      { force: true },
      {
        jobId: JobName.FacialRecognitionQueueAll,
        removeOnComplete: true,
      },
    );
  });

  it.each(['active', 'waiting', 'delayed'] as const)(
    'does not remove a %s stable facial-recognition coordinator when queueing non-force work',
    async (state) => {
      const { sut, queue } = setup();
      const existingJob = {
        data: { force: true },
        getState: vi.fn().mockResolvedValue(state),
        remove: vi.fn().mockResolvedValue(void 0),
        updateData: vi.fn().mockResolvedValue(void 0),
      };
      queue.getJob.mockResolvedValue(existingJob);
      setHandlers(sut, [JobName.FacialRecognitionQueueAll]);

      await sut.queue({ name: JobName.FacialRecognitionQueueAll, data: { force: false } });

      expect(queue.getJob).toHaveBeenCalledWith(JobName.FacialRecognitionQueueAll);
      expect(existingJob.getState).toHaveBeenCalled();
      expect(existingJob.remove).not.toHaveBeenCalled();
      expect(existingJob.updateData).not.toHaveBeenCalled();
      expect(queue.add).toHaveBeenCalledWith(
        JobName.FacialRecognitionQueueAll,
        { force: false },
        {
          jobId: JobName.FacialRecognitionQueueAll,
          removeOnComplete: true,
        },
      );
    },
  );

  it.each(['waiting', 'delayed'] as const)(
    'replaces a pending %s non-force facial-recognition coordinator when force is requested',
    async (state) => {
      const { sut, queue } = setup();
      const existingJob = {
        data: { force: false, nightly: true },
        getState: vi.fn().mockResolvedValue(state),
        remove: vi.fn().mockResolvedValue(void 0),
        updateData: vi.fn().mockResolvedValue(void 0),
      };
      queue.getJob.mockResolvedValue(existingJob);
      setHandlers(sut, [JobName.FacialRecognitionQueueAll]);

      await sut.queue({ name: JobName.FacialRecognitionQueueAll, data: { force: true } });

      expect(queue.getJob).toHaveBeenCalledWith(JobName.FacialRecognitionQueueAll);
      expect(existingJob.getState).toHaveBeenCalled();
      expect(existingJob.remove).toHaveBeenCalled();
      expect(existingJob.updateData).not.toHaveBeenCalled();
      expect(queue.drain).toHaveBeenCalledWith(true);
      expect(queue.add).toHaveBeenCalledWith(
        JobName.FacialRecognitionQueueAll,
        { force: true },
        {
          jobId: JobName.FacialRecognitionQueueAll,
          removeOnComplete: true,
        },
      );
    },
  );

  it('drains pending facial-recognition work before queueing a new force coordinator', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.FacialRecognitionQueueAll]);

    await sut.queue({ name: JobName.FacialRecognitionQueueAll, data: { force: true } });

    expect(queue.getJob).toHaveBeenCalledWith(JobName.FacialRecognitionQueueAll);
    expect(queue.drain).toHaveBeenCalledWith(true);
    expect(queue.add).toHaveBeenCalledWith(
      JobName.FacialRecognitionQueueAll,
      { force: true },
      {
        jobId: JobName.FacialRecognitionQueueAll,
        removeOnComplete: true,
      },
    );
    expect(queue.drain.mock.invocationCallOrder[0]).toBeLessThan(queue.add.mock.invocationCallOrder[0]);
  });

  it('queues a force follow-up coordinator when a non-force coordinator is active', async () => {
    const { sut, queue } = setup();
    const existingJob = {
      data: { force: false },
      getState: vi.fn().mockResolvedValue('active'),
      remove: vi.fn().mockResolvedValue(void 0),
      updateData: vi.fn().mockResolvedValue(void 0),
    };
    queue.getJob.mockResolvedValue(existingJob);
    setHandlers(sut, [JobName.FacialRecognitionQueueAll]);

    await sut.queue({ name: JobName.FacialRecognitionQueueAll, data: { force: true } });

    expect(queue.getJob).toHaveBeenCalledWith(JobName.FacialRecognitionQueueAll);
    expect(existingJob.getState).toHaveBeenCalled();
    expect(existingJob.remove).not.toHaveBeenCalled();
    expect(existingJob.updateData).not.toHaveBeenCalled();
    expect(queue.drain).toHaveBeenCalledWith(true);
    expect(queue.add).toHaveBeenCalledWith(
      JobName.FacialRecognitionQueueAll,
      { force: true },
      {
        jobId: 'FacialRecognitionQueueAll/force',
        removeOnComplete: true,
      },
    );
  });

  it('removes a failed force follow-up coordinator before queueing a replacement follow-up', async () => {
    const { sut, queue } = setup();
    const activeNonForceCoordinator = {
      data: { force: false },
      getState: vi.fn().mockResolvedValue('active'),
      remove: vi.fn().mockResolvedValue(void 0),
      updateData: vi.fn().mockResolvedValue(void 0),
    };
    const failedForceFollowUp = {
      data: { force: true },
      getState: vi.fn().mockResolvedValue('failed'),
      remove: vi.fn().mockResolvedValue(void 0),
    };
    queue.getJob.mockImplementation((jobId: string) =>
      Promise.resolve(
        jobId === JobName.FacialRecognitionQueueAll
          ? activeNonForceCoordinator
          : jobId === 'FacialRecognitionQueueAll/force'
            ? failedForceFollowUp
            : void 0,
      ),
    );
    setHandlers(sut, [JobName.FacialRecognitionQueueAll]);

    await sut.queue({ name: JobName.FacialRecognitionQueueAll, data: { force: true } });

    expect(queue.getJob).toHaveBeenCalledWith(JobName.FacialRecognitionQueueAll);
    expect(queue.getJob).toHaveBeenCalledWith('FacialRecognitionQueueAll/force');
    expect(activeNonForceCoordinator.getState).toHaveBeenCalled();
    expect(activeNonForceCoordinator.remove).not.toHaveBeenCalled();
    expect(activeNonForceCoordinator.updateData).not.toHaveBeenCalled();
    expect(failedForceFollowUp.getState).toHaveBeenCalled();
    expect(failedForceFollowUp.remove).toHaveBeenCalled();
    expect(queue.drain).toHaveBeenCalledWith(true);
    expect(failedForceFollowUp.remove.mock.invocationCallOrder[0]).toBeLessThan(queue.add.mock.invocationCallOrder[0]);
    expect(queue.add).toHaveBeenCalledWith(
      JobName.FacialRecognitionQueueAll,
      { force: true },
      {
        jobId: 'FacialRecognitionQueueAll/force',
        removeOnComplete: true,
      },
    );
  });

  it('does not queue another coordinator when force recognition is already active', async () => {
    const { sut, queue } = setup();
    const existingJob = {
      data: { force: true },
      getState: vi.fn().mockResolvedValue('active'),
      remove: vi.fn().mockResolvedValue(void 0),
      updateData: vi.fn().mockResolvedValue(void 0),
    };
    queue.getJob.mockResolvedValue(existingJob);
    setHandlers(sut, [JobName.FacialRecognitionQueueAll]);

    await sut.queue({ name: JobName.FacialRecognitionQueueAll, data: { force: true } });

    expect(queue.getJob).toHaveBeenCalledWith(JobName.FacialRecognitionQueueAll);
    expect(existingJob.getState).toHaveBeenCalled();
    expect(existingJob.remove).not.toHaveBeenCalled();
    expect(existingJob.updateData).not.toHaveBeenCalled();
    expect(queue.add).not.toHaveBeenCalled();
  });

  it('does not queue another coordinator when the force follow-up coordinator is already active', async () => {
    const { sut, queue } = setup();
    const activeForceFollowUp = {
      data: { force: true },
      getState: vi.fn().mockResolvedValue('active'),
      remove: vi.fn().mockResolvedValue(void 0),
    };
    queue.getJob.mockImplementation((jobId: string) =>
      Promise.resolve(jobId === 'FacialRecognitionQueueAll/force' ? activeForceFollowUp : void 0),
    );
    setHandlers(sut, [JobName.FacialRecognitionQueueAll]);

    await sut.queue({ name: JobName.FacialRecognitionQueueAll, data: { force: true } });

    expect(queue.getJob).toHaveBeenCalledWith(JobName.FacialRecognitionQueueAll);
    expect(queue.getJob).toHaveBeenCalledWith('FacialRecognitionQueueAll/force');
    expect(activeForceFollowUp.getState).toHaveBeenCalled();
    expect(activeForceFollowUp.remove).not.toHaveBeenCalled();
    expect(queue.drain).not.toHaveBeenCalled();
    expect(queue.add).not.toHaveBeenCalled();
  });

  it('removes a failed stable shared-space job when the same work is queued again', async () => {
    const { sut, queue } = setup();
    const failedJob = {
      getState: vi.fn().mockResolvedValue('failed'),
      remove: vi.fn().mockResolvedValue(void 0),
    };
    queue.getJob.mockResolvedValue(failedJob);
    setHandlers(sut, [JobName.SharedSpaceFaceMatchPage]);

    await sut.queue({ name: JobName.SharedSpaceFaceMatchPage, data: { spaceId: 'space-1' } });

    expect(queue.getJob).toHaveBeenCalledWith('shared-space-face-match-page/space-1/start');
    expect(failedJob.getState).toHaveBeenCalled();
    expect(failedJob.remove).toHaveBeenCalledOnce();
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatchPage,
      { spaceId: 'space-1' },
      {
        jobId: 'shared-space-face-match-page/space-1/start',
        removeOnComplete: true,
      },
    );
  });

  it('delays a space face match that asks for it, so one job reads several quick face edits (#1227)', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.SharedSpaceFaceMatch]);
    const data = { spaceId: 'space-1', assetId: 'asset-1', delay: 5000 };

    await sut.queueAll([{ name: JobName.SharedSpaceFaceMatch, data }]);

    expect(queue.add).toHaveBeenCalledWith(JobName.SharedSpaceFaceMatch, data, {
      jobId: 'shared-space-face-match/space-1/asset-1',
      delay: 5000,
      removeOnComplete: true,
    });
  });

  // BullMQ ignores an add whose id exists, whatever the job's state. A match that waits reads the edit when it starts; one
  // that runs has read the faces already.
  it.each([
    ['waiting', 'shared-space-face-match/space-1/asset-1'],
    ['delayed', 'shared-space-face-match/space-1/asset-1'],
    ['active', 'shared-space-face-match/space-1/asset-1/next'],
  ])('queues a space face match again when the one of the same photo is %s (#1227)', async (state, jobId) => {
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.SharedSpaceFaceMatch]);
    queue.getJob.mockImplementation((id: string) =>
      Promise.resolve(
        id === 'shared-space-face-match/space-1/asset-1' ? { getState: () => Promise.resolve(state) } : undefined,
      ),
    );

    await sut.queue({ name: JobName.SharedSpaceFaceMatch, data: { spaceId: 'space-1', assetId: 'asset-1' } });

    expect(queue.add).toHaveBeenCalledExactlyOnceWith(
      JobName.SharedSpaceFaceMatch,
      { spaceId: 'space-1', assetId: 'asset-1' },
      expect.objectContaining({ jobId, removeOnComplete: true }),
    );
  });

  it('removes a failed second space face match before queueing it again (#1227)', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.SharedSpaceFaceMatch]);
    const failed = { getState: () => Promise.resolve('failed'), remove: vi.fn().mockResolvedValue(void 0) };
    queue.getJob.mockImplementation((id: string) =>
      Promise.resolve(id.endsWith('/next') ? failed : { getState: () => Promise.resolve('active') }),
    );

    await sut.queue({ name: JobName.SharedSpaceFaceMatch, data: { spaceId: 'space-1', assetId: 'asset-1' } });

    expect(failed.remove).toHaveBeenCalledOnce();
    expect(queue.add).toHaveBeenCalledOnce();
  });

  it('uses stable visible-failure job ids for shared-space face pipeline jobs', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [
      JobName.SharedSpaceFaceMatch,
      JobName.SharedSpaceFaceMatchFromBackfill,
      JobName.SharedSpaceFaceMatchAll,
      JobName.SharedSpaceFaceMatchPage,
      JobName.SharedSpacePersonDedup,
      JobName.SharedSpaceIdentityReconciliation,
    ]);

    await sut.queueAll([
      { name: JobName.SharedSpaceFaceMatch, data: { spaceId: 'space-1', assetId: 'asset-1' } },
      { name: JobName.SharedSpaceFaceMatch, data: { spaceId: 'space-1', assetId: 'asset-1' } },
      { name: JobName.SharedSpaceFaceMatch, data: { spaceId: 'space-2', assetId: 'asset-1' } },
      { name: JobName.SharedSpaceFaceMatchFromBackfill, data: { spaceId: 'space-1', assetId: 'asset-1' } },
      { name: JobName.SharedSpaceFaceMatchAll, data: { spaceId: 'space-1' } },
      { name: JobName.SharedSpaceFaceMatchPage, data: { spaceId: 'space-1' } },
      { name: JobName.SharedSpaceFaceMatchPage, data: { spaceId: 'space-1', afterAssetId: 'asset-9' } },
      { name: JobName.SharedSpacePersonDedup, data: { spaceId: 'space-1' } },
      { name: JobName.SharedSpaceIdentityReconciliation, data: { spaceId: 'space-1' } },
    ]);

    expect(queue.addBulk).not.toHaveBeenCalled();
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatch,
      { spaceId: 'space-1', assetId: 'asset-1' },
      {
        jobId: 'shared-space-face-match/space-1/asset-1',
        removeOnComplete: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatch,
      { spaceId: 'space-2', assetId: 'asset-1' },
      {
        jobId: 'shared-space-face-match/space-2/asset-1',
        removeOnComplete: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatchFromBackfill,
      { spaceId: 'space-1', assetId: 'asset-1' },
      {
        jobId: 'shared-space-face-match/from-backfill/space-1/asset-1',
        removeOnComplete: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatchAll,
      { spaceId: 'space-1' },
      {
        jobId: 'shared-space-face-match-all/space-1',
        removeOnComplete: true,
        removeOnFail: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatchPage,
      { spaceId: 'space-1' },
      {
        jobId: 'shared-space-face-match-page/space-1/start',
        removeOnComplete: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatchPage,
      { spaceId: 'space-1', afterAssetId: 'asset-9' },
      {
        jobId: 'shared-space-face-match-page/space-1/after/asset-9',
        removeOnComplete: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpacePersonDedup,
      { spaceId: 'space-1' },
      {
        jobId: 'space-dedup-space-1',
        removeOnComplete: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceIdentityReconciliation,
      { spaceId: 'space-1' },
      {
        jobId: 'space-identity-reconcile-space-1-all-members-all-people',
        removeOnComplete: true,
      },
    );
    for (const call of queue.add.mock.calls) {
      if (call[0] === JobName.SharedSpaceFaceMatchAll) {
        // M6: this one intentionally clears on failure (removeOnFail) so a hard failure can't
        // permanently occupy its dedup jobId and block a later re-projection — see the
        // dedicated M6 tests above. The rest of the shared-space face pipeline is unchanged.
        continue;
      }
      expect(call[2]).not.toHaveProperty('removeOnFail', true);
    }
  });

  it('uses a pass-scoped job id for follow-up dedup passes so they enqueue while the base job is active', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.SharedSpacePersonDedup]);

    await sut.queueAll([
      { name: JobName.SharedSpacePersonDedup, data: { spaceId: 'space-1', pass: 1 } },
      { name: JobName.SharedSpacePersonDedup, data: { spaceId: 'space-1', pass: 2 } },
      { name: JobName.SharedSpacePersonDedup, data: { spaceId: 'space-1', pass: 3 } },
    ]);

    // pass 1 (and the no-pass initial trigger) keep the bare jobId so external triggers dedupe.
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpacePersonDedup,
      { spaceId: 'space-1', pass: 1 },
      { jobId: 'space-dedup-space-1', removeOnComplete: true },
    );
    // Follow-up passes are pass-scoped so they don't collide with the still-active current job.
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpacePersonDedup,
      { spaceId: 'space-1', pass: 2 },
      { jobId: 'space-dedup-space-1-pass-2', removeOnComplete: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpacePersonDedup,
      { spaceId: 'space-1', pass: 3 },
      { jobId: 'space-dedup-space-1-pass-3', removeOnComplete: true },
    );
  });

  it('removes a failed from-backfill shared-space job when the same work is queued again', async () => {
    const { sut, queue } = setup();
    const failedJob = {
      getState: vi.fn().mockResolvedValue('failed'),
      remove: vi.fn().mockResolvedValue(void 0),
    };
    queue.getJob.mockResolvedValue(failedJob);
    setHandlers(sut, [JobName.SharedSpaceFaceMatchFromBackfill]);

    await sut.queue({
      name: JobName.SharedSpaceFaceMatchFromBackfill,
      data: { spaceId: 'space-1', assetId: 'asset-1' },
    });

    expect(queue.getJob).toHaveBeenCalledWith('shared-space-face-match/from-backfill/space-1/asset-1');
    expect(failedJob.getState).toHaveBeenCalled();
    expect(failedJob.remove).toHaveBeenCalledOnce();
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatchFromBackfill,
      { spaceId: 'space-1', assetId: 'asset-1' },
      {
        jobId: 'shared-space-face-match/from-backfill/space-1/asset-1',
        removeOnComplete: true,
      },
    );
  });

  it('uses distinct stable job ids for identity-backfill shared-space face matches', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.SharedSpaceFaceMatch]);

    await sut.queueAll([
      { name: JobName.SharedSpaceFaceMatch, data: { spaceId: 'space-1', assetId: 'asset-1' } },
      {
        name: JobName.SharedSpaceFaceMatch,
        data: { spaceId: 'space-1', assetId: 'asset-1', source: 'identity-backfill' },
      },
    ]);

    expect(queue.addBulk).not.toHaveBeenCalled();
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatch,
      { spaceId: 'space-1', assetId: 'asset-1' },
      {
        jobId: 'shared-space-face-match/space-1/asset-1',
        removeOnComplete: true,
      },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatch,
      { spaceId: 'space-1', assetId: 'asset-1', source: 'identity-backfill' },
      {
        jobId: 'shared-space-face-match/identity-backfill/space-1/asset-1',
        removeOnComplete: true,
      },
    );
  });

  it('uses stable job ids for shared-space face matches queued from identity backfill', async () => {
    const { sut, queue } = setup();
    setHandlers(sut, [JobName.SharedSpaceFaceMatch, JobName.SharedSpaceFaceMatchFromBackfill]);

    await sut.queueAll([
      { name: JobName.SharedSpaceFaceMatch, data: { spaceId: 'space-1', assetId: 'asset-1' } },
      { name: JobName.SharedSpaceFaceMatchFromBackfill, data: { spaceId: 'space-1', assetId: 'asset-1' } },
    ]);

    expect(queue.addBulk).not.toHaveBeenCalled();
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatch,
      { spaceId: 'space-1', assetId: 'asset-1' },
      { jobId: 'shared-space-face-match/space-1/asset-1', removeOnComplete: true },
    );
    expect(queue.add).toHaveBeenCalledWith(
      JobName.SharedSpaceFaceMatchFromBackfill,
      { spaceId: 'space-1', assetId: 'asset-1' },
      { jobId: 'shared-space-face-match/from-backfill/space-1/asset-1', removeOnComplete: true },
    );
  });

  it.each([
    [
      JobName.SharedSpaceFaceMatchFromBackfill,
      { spaceId: 'space-1', assetId: 'asset-1' },
      'shared-space-face-match/from-backfill/space-1/asset-1',
      {},
    ],
    [
      JobName.SharedSpaceFaceMatch,
      { spaceId: 'space-1', assetId: 'asset-1', source: 'identity-backfill' },
      'shared-space-face-match/identity-backfill/space-1/asset-1',
      {},
    ],
    [
      JobName.SharedSpaceFaceMatchFromBackfill,
      { spaceId: 'space-1', assetId: 'asset-1' },
      'shared-space-face-match/from-backfill/space-1/asset-1',
      {},
    ],
    // M6: SharedSpaceFaceMatchAll now also sets removeOnFail (see the dedicated M6 tests above).
    [
      JobName.SharedSpaceFaceMatchAll,
      { spaceId: 'space-1' },
      'shared-space-face-match-all/space-1',
      { removeOnFail: true },
    ],
    [
      JobName.SharedSpaceFaceMatchPage,
      { spaceId: 'space-1', afterAssetId: 'asset-9' },
      'shared-space-face-match-page/space-1/after/asset-9',
      {},
    ],
  ])('replaces paused stable %s jobs before requeueing them', async (name, data, jobId, extraOptions) => {
    const { sut, queue } = setup();
    // bullmq 6: a job in a paused queue reports 'waiting'
    const pausedJob = {
      getState: vi.fn().mockResolvedValue('waiting'),
      remove: vi.fn().mockResolvedValue(void 0),
    };
    queue.getJob.mockResolvedValue(pausedJob);
    queue.isPaused.mockResolvedValue(true);
    setHandlers(sut, [name]);

    await sut.queue({ name, data } as any);

    expect(queue.getJob).toHaveBeenCalledWith(jobId);
    expect(pausedJob.getState).toHaveBeenCalled();
    expect(pausedJob.remove).toHaveBeenCalled();
    expect(queue.add).toHaveBeenCalledWith(name, data, {
      jobId,
      removeOnComplete: true,
      ...extraOptions,
    });
  });
});
