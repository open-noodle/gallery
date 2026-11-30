import { ModuleRef } from '@nestjs/core';
import { JobName, QueueName } from 'src/enum.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { JobItem } from 'src/types.js';

const data = {
  id: 'id',
  spaceId: 'space',
  userId: 'user',
  assetId: 'asset',
  albumIds: ['album'],
  identityId: 'identity',
};
const variants = [data, { ...data, cursor: 'cursor' }, { ...data, continuationId: 'next' }, { ...data, pass: 2 }];

const failedJob = { getState: vi.fn(), remove: vi.fn() };
const queue = { getJob: vi.fn(), isPaused: vi.fn(), drain: vi.fn() };
const sut = new QueueMaintenanceRepository(
  { get: () => queue } as unknown as ModuleRef,
  { setContext: vi.fn() } as unknown as LoggingRepository,
);

const stableJobs = Object.values(JobName).flatMap((name) =>
  variants
    .map((data) => ({ name, data }) as unknown as JobItem)
    .map((item) => ({ name, item, options: sut.getJobOptions(item) }))
    .filter(({ options }) => options?.jobId)
    .map(({ name, item, options }) => ({ name, item, options: options!, jobId: options!.jobId! })),
);

// Parked visibly when they fail, by decision (SharedSpaceService.onBootstrap); everything else must free its id.
const parked = new Set<JobName>([
  JobName.SharedSpaceFaceMatch,
  JobName.SharedSpaceFaceMatchFromBackfill,
  JobName.SharedSpaceFaceMatchPage,
  JobName.SharedSpaceIdentityReconciliation,
]);

describe('Gallery jobs with a fixed id', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    failedJob.getState.mockResolvedValue('failed');
    queue.getJob.mockResolvedValue(failedJob);
    queue.isPaused.mockResolvedValue(false);
  });

  it('are found', () => {
    expect(stableJobs.length).toBeGreaterThan(10);
  });

  // A kept failed job holds its id, and BullMQ silently ignores every later add of it.
  it.each(stableJobs)(
    '$name ($jobId) frees its id after a failure, unless it is parked',
    async ({ name, item, options }) => {
      const added = await sut.prepareStableJobAdd(QueueName.BackgroundTask, item, options);

      expect(added).toBeDefined();
      expect(options.removeOnFail === true || failedJob.remove.mock.calls.length > 0).toBe(!parked.has(name));
    },
  );
});
