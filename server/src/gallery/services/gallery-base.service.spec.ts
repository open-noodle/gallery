import { JobName, QueueName } from 'src/enum.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { QueueService } from 'src/services/queue.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { ServiceMocks, makeStream, newTestService } from 'test/utils.js';

// Where uploads go to S3, an upload is kept when its first job cannot be queued, and the client's next try is answered as
// a duplicate, which queues nothing. The query is tested in test/medium/specs/gallery/unprocessed-uploads.medium.spec.ts.
describe('QueueService.handleNightlyJobs and uploads that were never processed', () => {
  let sut: QueueService;
  let mocks: ServiceMocks;
  const previousType = storageBackends.writeBackendType;
  const idle = { active: 2, waiting: 0, delayed: 0, completed: 7, failed: 3 };

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'], now: new Date('2026-12-31T00:00:00.000Z') });
    clearConfigCache();
    ({ sut, mocks } = newTestService(QueueService));
    storageBackends.writeBackendType = 's3';
    mocks.job.getJobCounts.mockResolvedValue(idle);
    mocks.galleryAsset.streamUnprocessedUploads.mockReturnValue(makeStream([{ id: 'asset-1' }, { id: 'asset-2' }]));
  });

  afterEach(() => {
    storageBackends.writeBackendType = previousType;
    clearConfigCache();
    vi.useRealTimers();
  });

  const queued = () => mocks.job.queueAll.mock.calls.flatMap(([jobs]) => jobs);
  const metadataJobs = () => queued().filter(({ name }) => name === JobName.AssetExtractMetadata);

  it('should queue the job that the upload could not, for uploads between a day and a week old', async () => {
    await sut.handleNightlyJobs();

    // the source is what has the thumbnails, search, faces and text recognition follow
    expect(metadataJobs()).toEqual([
      { name: JobName.AssetExtractMetadata, data: { id: 'asset-1', source: 'upload' } },
      { name: JobName.AssetExtractMetadata, data: { id: 'asset-2', source: 'upload' } },
    ]);
    expect(mocks.galleryAsset.streamUnprocessedUploads).toHaveBeenCalledExactlyOnceWith({
      after: new Date('2026-12-24T00:00:00.000Z'),
      before: new Date('2026-12-30T00:00:00.000Z'),
    });
  });

  // the job would have the storage template move the file during the send, and the original would stay on disk
  it('should leave an upload of the evening before, whose file may still be on its way to S3', async () => {
    const createdAt = new Date('2026-12-30T22:50:00.000Z');
    mocks.galleryAsset.streamUnprocessedUploads.mockImplementation(({ after, before }) =>
      makeStream(createdAt >= after && createdAt < before ? [{ id: 'asset-1' }] : []),
    );

    await sut.handleNightlyJobs();

    expect(mocks.galleryAsset.streamUnprocessedUploads).toHaveBeenCalledOnce();
    expect(metadataJobs()).toEqual([]);
  });

  it.each(['waiting', 'delayed'])(
    'should leave them while there are %s metadata jobs, perhaps theirs',
    async (state) => {
      mocks.job.getJobCounts.mockResolvedValue({ ...idle, [state]: 1 });

      await sut.handleNightlyJobs();

      expect(mocks.job.getJobCounts).toHaveBeenCalledExactlyOnceWith(QueueName.MetadataExtraction);
      expect(metadataJobs()).toEqual([]);
    },
  );

  it('should not look for them where uploads stay on disk, because such an upload is removed there', async () => {
    storageBackends.writeBackendType = 'disk';

    await sut.handleNightlyJobs();

    expect(mocks.job.getJobCounts).not.toHaveBeenCalled();
    expect(mocks.galleryAsset.streamUnprocessedUploads).not.toHaveBeenCalled();
    expect(queued()).toContainEqual({ name: JobName.AssetGenerateThumbnailsQueueAll, data: { force: false } });
  });

  it('should leave them when the nightly task for missing thumbnails is off', async () => {
    mocks.systemMetadata.get.mockResolvedValue({ nightlyTasks: { missingThumbnails: false } });

    await sut.handleNightlyJobs();

    expect(mocks.galleryAsset.streamUnprocessedUploads).not.toHaveBeenCalled();
    expect(metadataJobs()).toEqual([]);
  });

  it('should still queue the other nightly jobs when this fails', async () => {
    const error = new Error('canceling statement due to statement timeout');
    mocks.galleryAsset.streamUnprocessedUploads.mockImplementation(() => {
      throw error;
    });

    await sut.handleNightlyJobs();

    expect(queued()).toContainEqual({ name: JobName.AssetGenerateThumbnailsQueueAll, data: { force: false } });
    expect(mocks.logger.error).toHaveBeenCalledWith(expect.stringContaining(String(error)));
  });
});
