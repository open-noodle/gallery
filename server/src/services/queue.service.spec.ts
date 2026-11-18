import { BadRequestException } from '@nestjs/common';
import { SystemConfig, defaults } from 'src/dtos/config.dto.js';
import { ImmichWorker, JobName, QueueCleanType, QueueCommand, QueueName } from 'src/enum.js';
import { Resource } from 'src/resource-paths.js';
import { QueueService } from 'src/services/queue.service.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { mockAdmins } from 'test/repositories/user.repository.mock.js';
import { factory } from 'test/small.factory.js';
import { ServiceMocks, expectResourceEvents, newTestService } from 'test/utils.js';

describe(QueueService.name, () => {
  let sut: QueueService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(QueueService));

    mocks.config.getWorker.mockReturnValue(ImmichWorker.Microservices);
    mocks.queueMaintenance.getJobTypes.mockResolvedValue([]);
    mocks.user.getAdminIds.mockResolvedValue([]);
  });

  it('should work', () => {
    expect(sut).toBeDefined();
  });

  describe('onConfigInit', () => {
    it('should update concurrency on microservices worker', async () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Microservices);

      await sut.onConfigInit({ newConfig: defaults });

      expect(mocks.job.setConcurrency).toHaveBeenCalled();
      expect(mocks.database.tryLock).not.toHaveBeenCalled();
    });

    it('should schedule nightly jobs on non-microservices worker when lock acquired', async () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Api);
      mocks.database.tryLock.mockResolvedValue(true);
      mocks.cron.create.mockImplementation(() => {});

      await sut.onConfigInit({ newConfig: defaults });

      expect(mocks.database.tryLock).toHaveBeenCalled();
      expect(mocks.cron.create).toHaveBeenCalledWith(
        expect.objectContaining({
          name: 'NightlyJobs',
          expression: '0 0 * * *',
          start: true,
        }),
      );
    });

    it('should not schedule nightly jobs when lock is not acquired', async () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Api);
      mocks.database.tryLock.mockResolvedValue(false);

      await sut.onConfigInit({ newConfig: defaults });

      expect(mocks.cron.create).not.toHaveBeenCalled();
    });

    it('should parse custom nightly task start time', async () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Api);
      mocks.database.tryLock.mockResolvedValue(true);
      mocks.cron.create.mockImplementation(() => {});

      const config = { ...defaults, nightlyTasks: { ...defaults.nightlyTasks, startTime: '03:30' } };
      await sut.onConfigInit({ newConfig: config });

      expect(mocks.cron.create).toHaveBeenCalledWith(
        expect.objectContaining({
          expression: '30 3 * * *',
        }),
      );
    });
  });

  describe('onConfigUpdate', () => {
    it('should update concurrency', () => {
      sut.onConfigUpdate({ newConfig: defaults, oldConfig: {} as SystemConfig });

      expect(mocks.job.setConcurrency).toHaveBeenCalledTimes(27);
      expect(mocks.job.setConcurrency).toHaveBeenNthCalledWith(5, QueueName.FacialRecognition, 1);
      expect(mocks.job.setConcurrency).toHaveBeenNthCalledWith(7, QueueName.DuplicateDetection, 1);
      expect(mocks.job.setConcurrency).toHaveBeenNthCalledWith(8, QueueName.BackgroundTask, 5);
      expect(mocks.job.setConcurrency).toHaveBeenNthCalledWith(9, QueueName.PeopleBackfill, 1);
      expect(mocks.job.setConcurrency).toHaveBeenNthCalledWith(10, QueueName.StorageTemplateMigration, 1);
      // Pet recognition clusters faces one at a time (search -> create person -> assign). Running it
      // concurrently races two faces of the same pet into two separate people, so it is pinned to 1
      // the same way facial recognition is.
      expect(mocks.job.setConcurrency).toHaveBeenCalledWith(QueueName.PetRecognition, 1);
    });

    it('should update cron expression on non-microservices worker when lock held', async () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Api);
      mocks.database.tryLock.mockResolvedValue(true);
      mocks.cron.create.mockImplementation(() => {});
      mocks.cron.update.mockImplementation(() => {});

      // First acquire the lock via onConfigInit
      await sut.onConfigInit({ newConfig: defaults });

      // Then trigger update
      sut.onConfigUpdate({ newConfig: defaults, oldConfig: {} as SystemConfig });

      expect(mocks.cron.update).toHaveBeenCalledWith(
        expect.objectContaining({
          name: 'NightlyJobs',
          expression: '0 0 * * *',
          start: true,
        }),
      );
    });

    it('should not update cron when lock is not held', () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Api);
      // nightlyJobsLock is false by default

      sut.onConfigUpdate({ newConfig: defaults, oldConfig: {} as SystemConfig });

      expect(mocks.cron.update).not.toHaveBeenCalled();
    });

    it('should update concurrency on microservices worker without touching cron', () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Microservices);

      sut.onConfigUpdate({ newConfig: defaults, oldConfig: {} as SystemConfig });

      expect(mocks.job.setConcurrency).toHaveBeenCalled();
      expect(mocks.cron.update).not.toHaveBeenCalled();
    });
  });

  describe('onBootstrap', () => {
    it('should setup job repository', async () => {
      sut.setServices([]);
      await sut.onBootstrap();

      expect(mocks.job.setup).toHaveBeenCalledWith([]);
    });

    it('should start workers on microservices', async () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Microservices);

      sut.setServices([]);
      await sut.onBootstrap();

      expect(mocks.job.setup).toHaveBeenCalled();
      expect(mocks.job.startWorkers).toHaveBeenCalled();
    });

    it('should not start workers on non-microservices', async () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Api);

      sut.setServices([]);
      await sut.onBootstrap();

      expect(mocks.job.setup).toHaveBeenCalled();
      expect(mocks.job.startWorkers).not.toHaveBeenCalled();
    });

    it('should reconcile orphaned active jobs before starting workers on microservices', async () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Microservices);
      mocks.queueMaintenance.reconcileOrphanedActiveJobs.mockResolvedValue();

      sut.setServices([]);
      await sut.onBootstrap();

      expect(mocks.queueMaintenance.reconcileOrphanedActiveJobs).toHaveBeenCalled();
      const reconcileOrder = mocks.queueMaintenance.reconcileOrphanedActiveJobs.mock.invocationCallOrder[0];
      const startOrder = mocks.job.startWorkers.mock.invocationCallOrder[0];
      expect(reconcileOrder).toBeLessThan(startOrder);
    });

    it('should not reconcile orphaned active jobs on non-microservices', async () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Api);

      sut.setServices([]);
      await sut.onBootstrap();

      expect(mocks.queueMaintenance.reconcileOrphanedActiveJobs).not.toHaveBeenCalled();
    });

    it('still starts workers when orphan reconciliation fails', async () => {
      mocks.config.getWorker.mockReturnValue(ImmichWorker.Microservices);
      mocks.queueMaintenance.reconcileOrphanedActiveJobs.mockRejectedValue(new Error('redis down'));

      sut.setServices([]);
      await sut.onBootstrap();

      expect(mocks.job.startWorkers).toHaveBeenCalled();
    });
  });

  describe('setServices', () => {
    it('should store service constructors', async () => {
      class TestService {}
      sut.setServices([TestService]);
      await sut.onBootstrap();

      expect(mocks.job.setup).toHaveBeenCalledWith([TestService]);
    });
  });

  describe('getAll', () => {
    it('should get all queue statuses', async () => {
      const stats = factory.queueStatistics();
      mocks.job.getJobCounts.mockResolvedValue(stats);
      mocks.job.isPaused.mockResolvedValue(false);

      const result = await sut.getAll(factory.auth());

      expect(result).toHaveLength(Object.values(QueueName).length);
      for (const item of result) {
        expect(item).toEqual({
          name: expect.any(String),
          isPaused: false,
          statistics: stats,
        });
      }
    });
  });

  describe('get', () => {
    it('should get a single queue status', async () => {
      const stats = factory.queueStatistics({ active: 3 });
      mocks.job.getJobCounts.mockResolvedValue(stats);
      mocks.job.isPaused.mockResolvedValue(true);

      const result = await sut.get(factory.auth(), QueueName.ThumbnailGeneration);

      expect(result).toEqual({
        name: QueueName.ThumbnailGeneration,
        isPaused: true,
        statistics: stats,
      });
    });

    it('should include active and waiting job type details for the queue', async () => {
      const stats = factory.queueStatistics({ active: 1, waiting: 1 });
      const jobTypes = [
        { name: JobName.SharedSpaceFaceMatchPage, active: 1, waiting: 1, delayed: 0, paused: 0 },
        { name: JobName.FacialRecognition, active: 0, waiting: 5, delayed: 0, paused: 0 },
      ];
      mocks.job.getJobCounts.mockResolvedValue(stats);
      mocks.queueMaintenance.getJobTypes.mockResolvedValue(jobTypes);
      mocks.job.isPaused.mockResolvedValue(false);

      const result = await sut.get(factory.auth(), QueueName.FacialRecognition);

      expect(result).toEqual({
        name: QueueName.FacialRecognition,
        isPaused: false,
        statistics: stats,
        jobTypes,
      });
    });
  });

  describe('update', () => {
    it('should pause a queue', async () => {
      const stats = factory.queueStatistics();
      mocks.job.getJobCounts.mockResolvedValue(stats);
      mocks.job.isPaused.mockResolvedValue(true);

      const result = await sut.update(factory.auth(), QueueName.MetadataExtraction, { isPaused: true });

      expect(mocks.job.pause).toHaveBeenCalledWith(QueueName.MetadataExtraction);
      expect(result).toEqual({
        name: QueueName.MetadataExtraction,
        isPaused: true,
        statistics: stats,
      });
    });

    it('should resume a queue', async () => {
      const stats = factory.queueStatistics();
      mocks.job.getJobCounts.mockResolvedValue(stats);
      mocks.job.isPaused.mockResolvedValue(false);

      const result = await sut.update(factory.auth(), QueueName.MetadataExtraction, { isPaused: false });

      expect(mocks.job.resume).toHaveBeenCalledWith(QueueName.MetadataExtraction);
      expect(result).toEqual({
        name: QueueName.MetadataExtraction,
        isPaused: false,
        statistics: stats,
      });
    });

    it('should throw when pausing BackgroundTask queue', async () => {
      await expect(sut.update(factory.auth(), QueueName.BackgroundTask, { isPaused: true })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.job.pause).not.toHaveBeenCalled();
    });

    it('should allow resuming BackgroundTask queue', async () => {
      const stats = factory.queueStatistics();
      mocks.job.getJobCounts.mockResolvedValue(stats);
      mocks.job.isPaused.mockResolvedValue(false);

      await sut.update(factory.auth(), QueueName.BackgroundTask, { isPaused: false });

      expect(mocks.job.resume).toHaveBeenCalledWith(QueueName.BackgroundTask);
    });

    it('should not pause or resume when isPaused is undefined', async () => {
      const stats = factory.queueStatistics();
      mocks.job.getJobCounts.mockResolvedValue(stats);
      mocks.job.isPaused.mockResolvedValue(false);

      await sut.update(factory.auth(), QueueName.MetadataExtraction, {});

      expect(mocks.job.pause).not.toHaveBeenCalled();
      expect(mocks.job.resume).not.toHaveBeenCalled();
    });
  });

  describe('searchJobs', () => {
    it('should search jobs in a queue', async () => {
      mocks.job.searchJobs.mockResolvedValue([]);

      const result = await sut.searchJobs(factory.auth(), QueueName.MetadataExtraction, {});

      expect(result).toEqual([]);
      expect(mocks.job.searchJobs).toHaveBeenCalledWith(QueueName.MetadataExtraction, {});
    });
  });

  describe('emptyQueue', () => {
    it('should empty a queue', async () => {
      await sut.emptyQueue(factory.auth(), QueueName.MetadataExtraction, {});

      expect(mocks.job.empty).toHaveBeenCalledWith(QueueName.MetadataExtraction);
      expect(mocks.job.clear).not.toHaveBeenCalled();
    });

    it('should also clear failed jobs when failed flag is true', async () => {
      await sut.emptyQueue(factory.auth(), QueueName.MetadataExtraction, { failed: true });

      expect(mocks.job.empty).toHaveBeenCalledWith(QueueName.MetadataExtraction);
      expect(mocks.job.clear).toHaveBeenCalledWith(QueueName.MetadataExtraction, QueueCleanType.Failed);
    });

    it('should not clear failed jobs when failed flag is false', async () => {
      await sut.emptyQueue(factory.auth(), QueueName.MetadataExtraction, { failed: false });

      expect(mocks.job.empty).toHaveBeenCalledWith(QueueName.MetadataExtraction);
      expect(mocks.job.clear).not.toHaveBeenCalled();
    });
  });

  describe('handleNightlyJobs', () => {
    it('should run the scheduled jobs', async () => {
      await sut.handleNightlyJobs();

      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.AssetDeleteCheck },
        { name: JobName.UserDeleteCheck },
        { name: JobName.PersonCleanup },
        { name: JobName.MemoryCleanup },
        { name: JobName.SessionCleanup },
        { name: JobName.AuthChallengeCleanup },
        { name: JobName.HlsSessionCleanup },
        { name: JobName.AuditTableCleanup },
        { name: JobName.SharedSpaceAlbumGrantReconcileSweep },
        { name: JobName.MemoryGenerate },
        { name: JobName.UserSyncUsage },
        { name: JobName.AssetUploadCleanupQueueAll },
        { name: JobName.AssetGenerateThumbnailsQueueAll, data: { force: false } },
        { name: JobName.FacialRecognitionQueueAll, data: { force: false, nightly: true } },
        { name: JobName.SharedSpaceIdentityReconciliationSweep },
        { name: JobName.PetRecognitionQueueAll, data: { force: false, nightly: true } },
      ]);
    });

    it('should run the shared-space album-grant reconcile sweep only when database cleanup is enabled (L8)', async () => {
      mocks.systemMetadata.get.mockResolvedValue({
        nightlyTasks: { ...defaults.nightlyTasks, databaseCleanup: true },
      });
      await sut.handleNightlyJobs();
      expect(mocks.job.queueAll.mock.calls[0][0]).toContainEqual({
        name: JobName.SharedSpaceAlbumGrantReconcileSweep,
      });

      mocks.job.queueAll.mockClear();
      mocks.systemMetadata.get.mockResolvedValue({
        nightlyTasks: { ...defaults.nightlyTasks, databaseCleanup: false },
      });
      await sut.handleNightlyJobs();
      expect(mocks.job.queueAll.mock.calls[0][0]).not.toContainEqual(
        expect.objectContaining({ name: JobName.SharedSpaceAlbumGrantReconcileSweep }),
      );
    });

    it('should queue nightly facial recognition without forcing recognition or face detection', async () => {
      await sut.handleNightlyJobs();

      const jobs = mocks.job.queueAll.mock.calls[0][0];
      expect(jobs).toContainEqual({
        name: JobName.FacialRecognitionQueueAll,
        data: { force: false, nightly: true },
      });
      expect(jobs).toContainEqual({ name: JobName.SharedSpaceIdentityReconciliationSweep });
      expect(jobs).not.toContainEqual(
        expect.objectContaining({
          name: JobName.FacialRecognitionQueueAll,
          data: expect.objectContaining({ force: true }),
        }),
      );
      expect(mocks.job.queueAll).toHaveBeenCalledTimes(1);
      expect(jobs).not.toContainEqual(expect.objectContaining({ name: JobName.AssetDetectFacesQueueAll }));
    });

    it('should keep missing thumbnails from directly queueing face detection or recognition roots', async () => {
      mocks.systemMetadata.get.mockResolvedValue({
        nightlyTasks: {
          startTime: '00:00',
          databaseCleanup: false,
          generateMemories: false,
          syncQuotaUsage: false,
          missingThumbnails: true,
          clusterNewFaces: false,
          clusterNewPets: false,
          removeStaleUploads: false,
        },
      });

      await sut.handleNightlyJobs();

      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.AssetGenerateThumbnailsQueueAll, data: { force: false } },
      ]);
      expect(mocks.job.queueAll).toHaveBeenCalledTimes(1);
      const jobs = mocks.job.queueAll.mock.calls[0][0];
      expect(jobs).not.toContainEqual(expect.objectContaining({ name: JobName.AssetDetectFacesQueueAll }));
      expect(jobs).not.toContainEqual(expect.objectContaining({ name: JobName.FacialRecognitionQueueAll }));
    });

    it.each([
      { databaseCleanup: true, expected: 'queues' },
      { databaseCleanup: false, expected: 'skips' },
    ])(
      'should explicitly $expected nightly person cleanup when database cleanup is $databaseCleanup',
      async ({ databaseCleanup }) => {
        mocks.systemMetadata.get.mockResolvedValue({
          nightlyTasks: {
            ...defaults.nightlyTasks,
            databaseCleanup,
          },
        });

        await sut.handleNightlyJobs();

        const jobs = mocks.job.queueAll.mock.calls[0][0];
        if (databaseCleanup) {
          expect(jobs).toContainEqual({ name: JobName.PersonCleanup });
        } else {
          expect(jobs).not.toContainEqual({ name: JobName.PersonCleanup });
        }
      },
    );

    it('should skip database cleanup when disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue({
        nightlyTasks: {
          ...defaults.nightlyTasks,
          databaseCleanup: false,
        },
      });

      await sut.handleNightlyJobs();

      const call = mocks.job.queueAll.mock.calls[0][0];
      expect(call).not.toContainEqual({ name: JobName.AssetDeleteCheck });
      expect(call).not.toContainEqual({ name: JobName.UserDeleteCheck });
      expect(call).not.toContainEqual({ name: JobName.PersonCleanup });
      expect(call).not.toContainEqual({ name: JobName.SessionCleanup });
    });

    it('should skip memory generation when disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue({
        nightlyTasks: {
          ...defaults.nightlyTasks,
          generateMemories: false,
        },
      });

      await sut.handleNightlyJobs();

      const call = mocks.job.queueAll.mock.calls[0][0];
      expect(call).not.toContainEqual({ name: JobName.MemoryGenerate });
    });

    it('should skip quota sync when disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue({
        nightlyTasks: {
          ...defaults.nightlyTasks,
          syncQuotaUsage: false,
        },
      });

      await sut.handleNightlyJobs();

      const call = mocks.job.queueAll.mock.calls[0][0];
      expect(call).not.toContainEqual({ name: JobName.UserSyncUsage });
    });

    it('should skip missing thumbnails when disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue({
        nightlyTasks: {
          ...defaults.nightlyTasks,
          missingThumbnails: false,
        },
      });

      await sut.handleNightlyJobs();

      const call = mocks.job.queueAll.mock.calls[0][0];
      expect(call).not.toContainEqual({ name: JobName.AssetGenerateThumbnailsQueueAll, data: { force: false } });
    });

    it('should skip clustering new faces when disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue({
        nightlyTasks: {
          ...defaults.nightlyTasks,
          clusterNewFaces: false,
        },
      });

      await sut.handleNightlyJobs();

      const call = mocks.job.queueAll.mock.calls[0][0];
      expect(call).not.toContainEqual({
        name: JobName.FacialRecognitionQueueAll,
        data: { force: false, nightly: true },
      });
    });

    it('should queue nightly pet recognition clustering when enabled (6.6)', async () => {
      await sut.handleNightlyJobs();

      const jobs = mocks.job.queueAll.mock.calls[0][0];
      expect(jobs).toContainEqual({
        name: JobName.PetRecognitionQueueAll,
        data: { force: false, nightly: true },
      });
      expect(jobs).not.toContainEqual(
        expect.objectContaining({
          name: JobName.PetRecognitionQueueAll,
          data: expect.objectContaining({ force: true }),
        }),
      );
    });

    it('should skip clustering new pets when disabled (6.6)', async () => {
      mocks.systemMetadata.get.mockResolvedValue({
        nightlyTasks: {
          ...defaults.nightlyTasks,
          clusterNewPets: false,
        },
      });

      await sut.handleNightlyJobs();

      const call = mocks.job.queueAll.mock.calls[0][0];
      expect(call).not.toContainEqual({
        name: JobName.PetRecognitionQueueAll,
        data: { force: false, nightly: true },
      });
    });

    it('should queue empty array when all nightly tasks are disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue({
        nightlyTasks: {
          startTime: '00:00',
          databaseCleanup: false,
          generateMemories: false,
          syncQuotaUsage: false,
          missingThumbnails: false,
          clusterNewFaces: false,
          clusterNewPets: false,
          removeStaleUploads: false,
        },
      });

      await sut.handleNightlyJobs();

      expect(mocks.job.queueAll).toHaveBeenCalledWith([]);
    });
  });

  describe('getAllJobStatus', () => {
    it('should get all job statuses', async () => {
      const stats = factory.queueStatistics({ active: 1 });
      const expected = { jobCounts: stats, queueStatus: { isActive: true, isPaused: true } };

      mocks.job.getJobCounts.mockResolvedValue(stats);
      mocks.job.isPaused.mockResolvedValue(true);

      await expect(sut.getAllLegacy(factory.auth())).resolves.toEqual({
        [QueueName.BackgroundTask]: expected,
        [QueueName.DuplicateDetection]: expected,
        [QueueName.SmartSearch]: expected,
        [QueueName.MetadataExtraction]: expected,
        [QueueName.Search]: expected,
        [QueueName.StorageTemplateMigration]: expected,
        [QueueName.Migration]: expected,
        [QueueName.ThumbnailGeneration]: expected,
        [QueueName.VideoConversion]: expected,
        [QueueName.FaceDetection]: expected,
        [QueueName.FacialRecognition]: expected,
        [QueueName.PeopleBackfill]: expected,
        [QueueName.Sidecar]: expected,
        [QueueName.Library]: expected,
        [QueueName.Notification]: expected,
        [QueueName.BackupDatabase]: expected,
        [QueueName.Ocr]: expected,
        [QueueName.PetDetection]: expected,
        [QueueName.PetRecognition]: expected,
        [QueueName.Workflow]: expected,
        [QueueName.IntegrityCheck]: expected,
        [QueueName.Editor]: expected,
        [QueueName.Classification]: expected,
        [QueueName.QualityAnalysis]: expected,
        [QueueName.SpatialScene]: expected,
        [QueueName.PersonCover]: expected,
        [QueueName.AssetVersions]: expected,
        [QueueName.StorageBackendMigration]: expected,
      });
    });

    it('should show isActive false when no active jobs', async () => {
      const stats = factory.queueStatistics({ active: 0 });
      mocks.job.getJobCounts.mockResolvedValue(stats);
      mocks.job.isPaused.mockResolvedValue(false);

      const result = await sut.getAllLegacy(factory.auth());

      for (const queueName of Object.values(QueueName)) {
        expect(result[queueName].queueStatus.isActive).toBe(false);
        expect(result[queueName].queueStatus.isPaused).toBe(false);
      }
    });

    it('should not sample job types for legacy queue status polling', async () => {
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());
      mocks.job.isPaused.mockResolvedValue(false);

      await sut.getAllLegacy(factory.auth());

      expect(mocks.queueMaintenance.getJobTypes).not.toHaveBeenCalled();
    });
  });

  describe('update', () => {
    it('should tell every admin when a queue is paused', async () => {
      const adminIds = mockAdmins(mocks.user);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.update(AuthFactory.create(), QueueName.MetadataExtraction, { isPaused: true });

      expectResourceEvents(mocks, {
        userIds: adminIds,
        changed: [Resource.queue({ name: QueueName.MetadataExtraction }), Resource.jobs()],
      });
    });

    it('should not tell anyone when nothing changes', async () => {
      mockAdmins(mocks.user);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.update(AuthFactory.create(), QueueName.MetadataExtraction, {});

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should not pause the background task queue', async () => {
      mockAdmins(mocks.user);

      await expect(
        sut.update(AuthFactory.create(), QueueName.BackgroundTask, { isPaused: true }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.job.pause).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });
  });

  describe('emptyQueue', () => {
    it('should tell every admin', async () => {
      const adminIds = mockAdmins(mocks.user);

      await sut.emptyQueue(AuthFactory.create(), QueueName.MetadataExtraction, { failed: true });

      expectResourceEvents(mocks, {
        userIds: adminIds,
        changed: [Resource.queue({ name: QueueName.MetadataExtraction }), Resource.jobs()],
      });
    });
  });

  describe('handleCommand', () => {
    const runStartCommand = async (name: QueueName, force = false) => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(name, { command: QueueCommand.Start, force });
    };

    it.each([QueueCommand.Pause, QueueCommand.Resume, QueueCommand.Empty, QueueCommand.ClearFailed])(
      'should tell every admin after a %s command',
      async (command) => {
        const adminIds = mockAdmins(mocks.user);
        mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

        await sut.runCommandLegacy(QueueName.MetadataExtraction, { command, force: false });

        expectResourceEvents(mocks, {
          userIds: adminIds,
          changed: [Resource.queue({ name: QueueName.MetadataExtraction }), Resource.jobs()],
        });
      },
    );

    it('should not tell anyone after a start command', async () => {
      mockAdmins(mocks.user);
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.MetadataExtraction, { command: QueueCommand.Start, force: false });

      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should handle a pause command', async () => {
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.MetadataExtraction, { command: QueueCommand.Pause, force: false });

      expect(mocks.job.pause).toHaveBeenCalledWith(QueueName.MetadataExtraction);
    });

    it('should handle a resume command', async () => {
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.MetadataExtraction, { command: QueueCommand.Resume, force: false });

      expect(mocks.job.resume).toHaveBeenCalledWith(QueueName.MetadataExtraction);
    });

    it('should handle an empty command', async () => {
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.MetadataExtraction, { command: QueueCommand.Empty, force: false });

      expect(mocks.job.empty).toHaveBeenCalledWith(QueueName.MetadataExtraction);
    });

    it('should handle a clear failed command', async () => {
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());
      mocks.job.clear.mockResolvedValue(0);

      await sut.runCommandLegacy(QueueName.MetadataExtraction, { command: QueueCommand.ClearFailed, force: false });

      expect(mocks.job.clear).toHaveBeenCalledWith(QueueName.MetadataExtraction, QueueCleanType.Failed);
    });

    it('should not start a job that is already running', async () => {
      mocks.job.isActive.mockResolvedValue(true);

      await expect(
        sut.runCommandLegacy(QueueName.VideoConversion, { command: QueueCommand.Start, force: false }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('force-starts facial recognition through the coordinator without pre-draining active work', async () => {
      mocks.job.isActive.mockResolvedValue(true);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.FacialRecognition, { command: QueueCommand.Start, force: true });

      expect(mocks.job.empty).not.toHaveBeenCalled();
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.FacialRecognitionQueueAll,
        data: { force: true },
      });
    });

    it('delegates inactive force-start pending replacement to the facial-recognition coordinator', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.FacialRecognition, { command: QueueCommand.Start, force: true });

      expect(mocks.job.empty).not.toHaveBeenCalled();
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.FacialRecognitionQueueAll,
        data: { force: true },
      });
    });

    it('still rejects non-force facial recognition starts while active', async () => {
      mocks.job.isActive.mockResolvedValue(true);

      await expect(
        sut.runCommandLegacy(QueueName.FacialRecognition, { command: QueueCommand.Start, force: false }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.job.empty).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('still rejects active force starts for queues other than facial recognition', async () => {
      mocks.job.isActive.mockResolvedValue(true);

      await expect(
        sut.runCommandLegacy(QueueName.VideoConversion, { command: QueueCommand.Start, force: true }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.job.empty).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it.each([
      { queue: QueueName.FaceDetection, force: true },
      { queue: QueueName.PeopleBackfill, force: false },
    ])('still rejects active destructive face-root starts for $queue with force=$force', async ({ queue, force }) => {
      mocks.job.isActive.mockResolvedValue(true);

      await expect(sut.runCommandLegacy(queue, { command: QueueCommand.Start, force })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.job.empty).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it.each([
      {
        queue: QueueName.FaceDetection,
        force: false,
        expected: { name: JobName.AssetDetectFacesQueueAll, data: { force: false } },
      },
      {
        queue: QueueName.FaceDetection,
        force: true,
        expected: { name: JobName.AssetDetectFacesQueueAll, data: { force: true } },
      },
      {
        queue: QueueName.FacialRecognition,
        force: false,
        expected: { name: JobName.FacialRecognitionQueueAll, data: { force: false } },
      },
      {
        queue: QueueName.FacialRecognition,
        force: true,
        expected: { name: JobName.FacialRecognitionQueueAll, data: { force: true } },
      },
      {
        queue: QueueName.PeopleBackfill,
        force: false,
        expected: { name: JobName.FaceIdentityBackfill, data: {} },
      },
    ])('should queue face identity root for $queue with force=$force', async ({ queue, force, expected }) => {
      await runStartCommand(queue, force);

      expect(mocks.job.queue).toHaveBeenCalledWith(expected);
      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it.each([
      QueueName.VideoConversion,
      QueueName.SmartSearch,
      QueueName.MetadataExtraction,
      QueueName.Sidecar,
      QueueName.ThumbnailGeneration,
      QueueName.Library,
    ])('should not enqueue face roots when starting %s', async (queue) => {
      await runStartCommand(queue, false);

      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.AssetDetectFacesQueueAll }),
      );
      expect(mocks.job.queue).not.toHaveBeenCalledWith(
        expect.objectContaining({ name: JobName.FacialRecognitionQueueAll }),
      );
      expect(mocks.job.queue).not.toHaveBeenCalledWith(expect.objectContaining({ name: JobName.FaceIdentityBackfill }));
    });

    it('should handle a start video conversion command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.VideoConversion, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.AssetEncodeVideoQueueAll, data: { force: false } });
    });

    it('should handle a start storage template migration command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.StorageTemplateMigration, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.StorageTemplateMigration });
    });

    it('should handle a start smart search command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.SmartSearch, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.SmartSearchQueueAll, data: { force: false } });
    });

    it('should handle a start metadata extraction command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.MetadataExtraction, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.AssetExtractMetadataQueueAll,
        data: { force: false },
      });
    });

    it('should handle a start sidecar command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.Sidecar, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.SidecarQueueAll, data: { force: false } });
    });

    it('should handle a start thumbnail generation command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.ThumbnailGeneration, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.AssetGenerateThumbnailsQueueAll,
        data: { force: false },
      });
    });

    it('should handle a start face detection command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.FaceDetection, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.AssetDetectFacesQueueAll, data: { force: false } });
    });

    it('should handle a start facial recognition command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.FacialRecognition, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.FacialRecognitionQueueAll, data: { force: false } });
    });

    it('should handle a start backup database command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.BackupDatabase, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.DatabaseBackup, data: { force: false } });
    });

    it('should handle a start migration command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.Migration, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.FileMigrationQueueAll });
    });

    it('should handle a start duplicate detection command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.DuplicateDetection, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.AssetDetectDuplicatesQueueAll,
        data: { force: false },
      });
    });

    it('should handle a start library command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.Library, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.LibraryScanQueueAll, data: { force: false } });
    });

    it('should handle a start OCR command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.Ocr, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.OcrQueueAll, data: { force: false } });
    });

    it('should handle a start pet recognition command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.PetRecognition, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.PetRecognitionQueueAll, data: { force: false } });
    });

    it('should handle a start quality analysis command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.QualityAnalysis, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.AssetAnalyzeQualityQueueAll,
        data: { force: false },
      });
    });

    it('should handle a start people backfill command', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.PeopleBackfill, { command: QueueCommand.Start, force: false });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.FaceIdentityBackfill, data: {} });
    });

    it('should throw a bad request when an invalid queue is used', async () => {
      mocks.job.isActive.mockResolvedValue(false);

      await expect(
        sut.runCommandLegacy(QueueName.BackgroundTask, { command: QueueCommand.Start, force: false }),
      ).rejects.toBeInstanceOf(BadRequestException);

      expect(mocks.job.queue).not.toHaveBeenCalled();
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('should emit QueueStart event on start', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.VideoConversion, { command: QueueCommand.Start, force: false });

      expect(mocks.event.emit).toHaveBeenCalledWith('QueueStart', { name: QueueName.VideoConversion });
    });

    it('should start with force flag', async () => {
      mocks.job.isActive.mockResolvedValue(false);
      mocks.job.getJobCounts.mockResolvedValue(factory.queueStatistics());

      await sut.runCommandLegacy(QueueName.VideoConversion, { command: QueueCommand.Start, force: true });

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.AssetEncodeVideoQueueAll, data: { force: true } });
    });

    it('should return queue status after command', async () => {
      const stats = factory.queueStatistics({ active: 2 });
      mocks.job.getJobCounts.mockResolvedValue(stats);
      mocks.job.isPaused.mockResolvedValue(false);

      const result = await sut.runCommandLegacy(QueueName.MetadataExtraction, {
        command: QueueCommand.Pause,
        force: false,
      });

      expect(result).toEqual({
        jobCounts: stats,
        queueStatus: {
          isActive: true,
          isPaused: false,
        },
      });
    });
  });
});
