import { JobName } from 'src/enum.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { QueueService } from 'src/services/queue.service.js';
import { newTestService } from 'test/utils.js';

describe('QueueService.handleNightlyJobs and uploads that S3 refused', () => {
  const previousType = storageBackends.writeBackendType;

  afterEach(() => {
    storageBackends.writeBackendType = previousType;
  });

  it.each([
    { writeBackendType: 's3', isQueued: true },
    { writeBackendType: 'disk', isQueued: false },
  ] as const)('should queue their retry when uploads go to $writeBackendType: $isQueued', async (testCase) => {
    const { sut, mocks } = newTestService(QueueService);
    storageBackends.writeBackendType = testCase.writeBackendType;

    await sut.handleNightlyJobs();

    const names = mocks.job.queueAll.mock.calls[0][0].map(({ name }) => name);
    expect(names.includes(JobName.S3UploadRetry)).toBe(testCase.isQueued);
  });
});
