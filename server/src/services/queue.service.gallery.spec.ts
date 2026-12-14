import { defaults } from 'src/dtos/config.dto.js';
import { ImmichWorker, JobName } from 'src/enum.js';
import { QueueService } from 'src/services/queue.service.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// specs/2026-12-14-mobile-notifications-design.md, "Producers": the daily notification jobs ride the nightly run.
describe('Gallery nightly notification jobs', () => {
  let sut: QueueService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(QueueService));
    mocks.config.getWorker.mockReturnValue(ImmichWorker.Microservices);
  });

  it('queues the memory and cleanup producers and retention every night', async () => {
    await sut.handleNightlyJobs();

    const queued = mocks.job.queue.mock.calls.map(([item]) => item.name);
    expect(queued).toEqual([JobName.MemoryNotify, JobName.CleanupNotify, JobName.NotificationRetention]);
  });

  it('queues them even with every nightly task turned off: users choose these per kind', async () => {
    mocks.systemMetadata.get.mockResolvedValue({
      nightlyTasks: {
        ...defaults.nightlyTasks,
        databaseCleanup: false,
        generateMemories: false,
        syncQuotaUsage: false,
        missingThumbnails: false,
        clusterNewFaces: false,
        clusterNewPets: false,
      },
    });

    await sut.handleNightlyJobs();

    expect(mocks.job.queue.mock.calls.map(([item]) => item.name)).toEqual([
      JobName.MemoryNotify,
      JobName.CleanupNotify,
      JobName.NotificationRetention,
    ]);
  });
});
