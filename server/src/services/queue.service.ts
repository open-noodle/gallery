import { BadRequestException, Injectable } from '@nestjs/common';
import { OnEvent } from 'src/decorators.js';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { SystemConfig } from 'src/dtos/config.dto.js';
import {
  QueueResponseLegacyDto,
  QueuesResponseLegacyDto,
  mapQueueLegacy,
  mapQueuesLegacy,
} from 'src/dtos/queue-legacy.dto.js';
import {
  QueueCommandDto,
  QueueDeleteDto,
  QueueJobResponseDto,
  QueueJobSearchDto,
  QueueResponseDto,
  QueueUpdateDto,
} from 'src/dtos/queue.dto.js';
import {
  BootstrapEventPriority,
  CronJob,
  DatabaseLock,
  ImmichWorker,
  JobName,
  QueueCleanType,
  QueueCommand,
  QueueName,
} from 'src/enum.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import type { ArgOf } from 'src/repositories/event.repository.js';
import { Resource } from 'src/resource-paths.js';
import { BaseService } from 'src/services/base.service.js';
import type { ConcurrentQueueName, JobItem } from 'src/types.js';
import { handlePromiseError } from 'src/utils/misc.js';

const asNightlyTasksCron = (config: SystemConfig) => {
  const [hours, minutes] = config.nightlyTasks.startTime.split(':').map(Number);
  return `${minutes} ${hours} * * *`;
};

@Injectable()
export class QueueService extends BaseService {
  private services: (new (...args: any[]) => unknown)[] = [];
  private nightlyJobsLock = false;

  @OnEvent({ name: 'ConfigInit' })
  async onConfigInit({ newConfig: config }: ArgOf<'ConfigInit'>) {
    if (this.worker === ImmichWorker.Microservices) {
      this.updateConcurrency(config);
      return;
    }

    this.nightlyJobsLock = await this.databaseRepository.tryLock(DatabaseLock.NightlyJobs);
    if (!this.nightlyJobsLock) {
      return;
    }

    const cronExpression = asNightlyTasksCron(config);
    this.logger.debug(`Scheduling nightly jobs for ${cronExpression}`);
    this.cronRepository.create({
      name: CronJob.NightlyJobs,
      expression: cronExpression,
      start: true,
      onTick: () => handlePromiseError(this.handleNightlyJobs(), this.logger),
    });
  }

  @OnEvent({ name: 'ConfigUpdate', server: true })
  onConfigUpdate({ newConfig: config }: ArgOf<'ConfigUpdate'>) {
    if (this.worker === ImmichWorker.Microservices) {
      this.updateConcurrency(config);
      return;
    }

    if (!this.nightlyJobsLock) {
      return;
    }

    const cronExpression = asNightlyTasksCron(config);
    this.logger.debug(`Scheduling nightly jobs for ${cronExpression}`);
    this.cronRepository.update({ name: CronJob.NightlyJobs, expression: cronExpression, start: true });
  }

  @OnEvent({ name: 'AppBootstrap', priority: BootstrapEventPriority.JobService })
  async onBootstrap() {
    this.jobRepository.setup(this.services);
    if (this.worker === ImmichWorker.Microservices) {
      // Best-effort: clear job ids orphaned in the BullMQ "active" list (no backing hash) before
      // workers start. Such orphans permanently wedge a concurrency-1 queue with no user-reachable
      // recovery. Never block worker startup on this maintenance step.
      try {
        await this.queueMaintenanceRepository.reconcileOrphanedActiveJobs();
      } catch (error) {
        this.logger.warn(`Failed to reconcile orphaned active jobs on bootstrap: ${error}`);
      }
      this.jobRepository.startWorkers();
    } else if (this.worker === ImmichWorker.Api) {
      this.jobRepository.watchWorkers();
    }
  }

  @OnEvent({ name: 'AppShutdown' })
  onShutdown() {
    this.jobRepository.teardown();
  }

  private updateConcurrency(config: SystemConfig) {
    this.logger.debug(`Updating queue concurrency settings`);
    for (const queueName of Object.values(QueueName)) {
      const concurrency = this.isConcurrentQueue(queueName) ? config.job[queueName].concurrency : 1;
      this.logger.debug(`Setting ${queueName} concurrency to ${concurrency}`);
      this.jobRepository.setConcurrency(queueName, concurrency);
    }
  }

  setServices(services: (new (...args: any[]) => unknown)[]) {
    this.services = services;
  }

  async runCommandLegacy(name: QueueName, dto: QueueCommandDto): Promise<QueueResponseLegacyDto> {
    this.logger.debug(`Handling command: queue=${name},command=${dto.command},force=${dto.force}`);

    switch (dto.command) {
      case QueueCommand.Start: {
        await this.start(name, dto);
        break;
      }

      case QueueCommand.Pause: {
        await this.jobRepository.pause(name);
        break;
      }

      case QueueCommand.Resume: {
        await this.jobRepository.resume(name);
        break;
      }

      case QueueCommand.Empty: {
        await this.jobRepository.empty(name);
        break;
      }

      case QueueCommand.ClearFailed: {
        const count = await this.jobRepository.clear(name, QueueCleanType.Failed);
        this.logger.debug(`Cleared ${count} failed jobs`);
        break;
      }
    }

    if (dto.command !== QueueCommand.Start) {
      await this.sendQueueUpdate(name);
    }

    const response = await this.getByName(name, { includeJobTypes: false });

    return mapQueueLegacy(response);
  }

  async getAll(_auth: AuthDto): Promise<QueueResponseDto[]> {
    return Promise.all(Object.values(QueueName).map((name) => this.getByName(name)));
  }

  async getAllLegacy(_auth: AuthDto): Promise<QueuesResponseLegacyDto> {
    const responses = await Promise.all(
      Object.values(QueueName).map((name) => this.getByName(name, { includeJobTypes: false })),
    );
    return mapQueuesLegacy(responses);
  }

  get(auth: AuthDto, name: QueueName): Promise<QueueResponseDto> {
    return this.getByName(name);
  }

  async update(auth: AuthDto, name: QueueName, dto: QueueUpdateDto): Promise<QueueResponseDto> {
    if (dto.isPaused === true) {
      if (name === QueueName.BackgroundTask) {
        throw new BadRequestException(`The BackgroundTask queue cannot be paused`);
      }
      await this.jobRepository.pause(name);
    } else if (dto.isPaused === false) {
      await this.jobRepository.resume(name);
    }

    if (dto.isPaused !== undefined) {
      await this.sendQueueUpdate(name);
    }

    return this.getByName(name);
  }

  searchJobs(auth: AuthDto, name: QueueName, dto: QueueJobSearchDto): Promise<QueueJobResponseDto[]> {
    return this.jobRepository.searchJobs(name, dto);
  }

  async emptyQueue(auth: AuthDto, name: QueueName, dto: QueueDeleteDto) {
    await this.jobRepository.empty(name);
    if (dto.failed) {
      await this.jobRepository.clear(name, QueueCleanType.Failed);
    }
    await this.sendQueueUpdate(name);
  }

  private async sendQueueUpdate(name: QueueName) {
    const userIds = await this.userRepository.getAdminIds();
    this.resourceRepository.send({ userIds, changed: [Resource.queue({ name }), Resource.jobs()] });
  }

  private async getByName(
    name: QueueName,
    { includeJobTypes = true }: { includeJobTypes?: boolean } = {},
  ): Promise<QueueResponseDto> {
    const [statistics, isPaused, jobTypes] = await Promise.all([
      this.jobRepository.getJobCounts(name),
      this.jobRepository.isPaused(name),
      includeJobTypes ? this.queueMaintenanceRepository.getJobTypes(name) : [],
    ]);
    return { name, isPaused, statistics: { ...statistics, paused: 0 }, ...(jobTypes.length > 0 && { jobTypes }) };
  }

  private async start(name: QueueName, { force }: QueueCommandDto): Promise<void> {
    const replacePendingFacialRecognition = name === QueueName.FacialRecognition && force === true;
    const isActive = await this.jobRepository.isActive(name);
    if (isActive && !replacePendingFacialRecognition) {
      throw new BadRequestException(`Job is already running`);
    }

    await this.eventRepository.emit('QueueStart', { name });

    switch (name) {
      case QueueName.VideoConversion: {
        return this.jobRepository.queue({ name: JobName.AssetEncodeVideoQueueAll, data: { force } });
      }

      case QueueName.StorageTemplateMigration: {
        return this.jobRepository.queue({ name: JobName.StorageTemplateMigration });
      }

      case QueueName.Migration: {
        return this.jobRepository.queue({ name: JobName.FileMigrationQueueAll });
      }

      case QueueName.SmartSearch: {
        return this.jobRepository.queue({ name: JobName.SmartSearchQueueAll, data: { force } });
      }

      case QueueName.DuplicateDetection: {
        return this.jobRepository.queue({ name: JobName.AssetDetectDuplicatesQueueAll, data: { force } });
      }

      case QueueName.MetadataExtraction: {
        return this.jobRepository.queue({ name: JobName.AssetExtractMetadataQueueAll, data: { force } });
      }

      case QueueName.Sidecar: {
        return this.jobRepository.queue({ name: JobName.SidecarQueueAll, data: { force } });
      }

      case QueueName.ThumbnailGeneration: {
        return this.jobRepository.queue({ name: JobName.AssetGenerateThumbnailsQueueAll, data: { force } });
      }

      case QueueName.FaceDetection: {
        return this.jobRepository.queue({ name: JobName.AssetDetectFacesQueueAll, data: { force } });
      }

      case QueueName.FacialRecognition: {
        return this.jobRepository.queue({ name: JobName.FacialRecognitionQueueAll, data: { force } });
      }

      case QueueName.Library: {
        return this.jobRepository.queue({ name: JobName.LibraryScanQueueAll, data: { force } });
      }

      case QueueName.BackupDatabase: {
        return this.jobRepository.queue({ name: JobName.DatabaseBackup, data: { force } });
      }

      case QueueName.Ocr: {
        return this.jobRepository.queue({ name: JobName.OcrQueueAll, data: { force } });
      }

      case QueueName.PetDetection: {
        return this.jobRepository.queue({ name: JobName.PetDetectionQueueAll, data: { force } });
      }

      case QueueName.PetRecognition: {
        return this.jobRepository.queue({ name: JobName.PetRecognitionQueueAll, data: { force } });
      }

      case QueueName.Classification: {
        return this.jobRepository.queue({ name: JobName.AssetClassifyQueueAll, data: { force } });
      }

      case QueueName.QualityAnalysis: {
        return this.jobRepository.queue({ name: JobName.AssetAnalyzeQualityQueueAll, data: { force } });
      }

      case QueueName.SpatialScene: {
        return this.jobRepository.queue({ name: JobName.SpatialSceneQueueAll, data: { force } });
      }

      case QueueName.PersonCover: {
        return this.jobRepository.queue({ name: JobName.PersonCoverQueueAll, data: { force } });
      }

      case QueueName.PeopleBackfill: {
        return this.jobRepository.queue({ name: JobName.FaceIdentityBackfill, data: {} });
      }

      case QueueName.StorageBackendMigration: {
        throw new BadRequestException('Use POST /storage-migration/start to begin a storage migration');
      }

      default: {
        throw new BadRequestException(`Invalid job name: ${name}`);
      }
    }
  }

  private isConcurrentQueue(name: QueueName): name is ConcurrentQueueName {
    return ![
      QueueName.FacialRecognition,
      QueueName.PetRecognition,
      QueueName.StorageTemplateMigration,
      QueueName.DuplicateDetection,
      QueueName.BackupDatabase,
      QueueName.StorageBackendMigration,
    ].includes(name);
  }

  async handleNightlyJobs() {
    const config = await this.getConfig({ withCache: false });
    const jobs: JobItem[] = [];

    if (config.nightlyTasks.databaseCleanup) {
      jobs.push(
        { name: JobName.AssetDeleteCheck },
        { name: JobName.UserDeleteCheck },
        { name: JobName.PersonCleanup },
        { name: JobName.MemoryCleanup },
        { name: JobName.SessionCleanup },
        { name: JobName.AuthChallengeCleanup },
        { name: JobName.HlsSessionCleanup },
        { name: JobName.AuditTableCleanup },
        // L8: low-frequency backstop for the album-grant reconcile mechanism — sweeps every
        // album with a live grant, independent of which code path created/removed it. Grouped
        // with the other cleanup/maintenance jobs so disabling nightlyTasks.databaseCleanup
        // opts out of this too, matching the existing all-maintenance-off admin contract.
        { name: JobName.SharedSpaceAlbumGrantReconcileSweep },
      );
    }

    if (config.nightlyTasks.generateMemories) {
      jobs.push({ name: JobName.MemoryGenerate });
    }

    if (config.nightlyTasks.syncQuotaUsage) {
      jobs.push({ name: JobName.UserSyncUsage });
    }

    if (config.nightlyTasks.removeStaleUploads) {
      jobs.push({ name: JobName.AssetUploadCleanupQueueAll });
    }

    if (config.nightlyTasks.missingThumbnails) {
      jobs.push({ name: JobName.AssetGenerateThumbnailsQueueAll, data: { force: false } });
    }

    if (config.nightlyTasks.clusterNewFaces) {
      jobs.push(
        { name: JobName.FacialRecognitionQueueAll, data: { force: false, nightly: true } },
        // Self-heal backstop: re-queue identity reconciliation for every face-enabled space so
        // pre-fix duplicate shared-space people (a member's local person left unlinked from the space
        // identity) collapse without any user action. Gated with face clustering — moot when off.
        { name: JobName.SharedSpaceIdentityReconciliationSweep },
      );
    }

    if (config.nightlyTasks.clusterNewPets) {
      jobs.push({ name: JobName.PetRecognitionQueueAll, data: { force: false, nightly: true } });
    }

    if (storageBackends.writeBackendType === 's3') {
      jobs.push({ name: JobName.S3UploadRetry });
    }

    await this.jobRepository.queueAll(jobs);
  }
}
