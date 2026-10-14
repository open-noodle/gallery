import { BadRequestException, HttpException, HttpStatus, Injectable } from '@nestjs/common';
import { Insertable } from 'kysely';
import { createReadStream } from 'node:fs';
import { mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { isAbsolute, join } from 'node:path';
import sanitize from 'sanitize-filename';
import type { ClassConstructor, GenerateThumbnailOptions, ImageDimensions } from 'src/types.js';
import type { LoginDetails } from 'src/services/auth.service.js';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { FACE_THUMBNAIL_SIZE, SALT_ROUNDS } from 'src/constants.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { AssetFace, UserAdmin } from 'src/database.js';
import { mapLoginResponse } from 'src/dtos/auth.dto.js';
import { SystemConfig } from 'src/dtos/config.dto.js';
import { AssetEditAction, type CropParameters } from 'src/dtos/editing.dto.js';
import { AssetFileType, CacheControl, ImageFormat } from 'src/enum.js';
import { FaceSearchRepository } from 'src/gallery/face-search.repository.js';
import { FilterSuggestionRepository } from 'src/gallery/filter-suggestion.repository.js';
import { MemoryRuleAssetRepository } from 'src/gallery/memory-rule-asset.repository.js';
import { PetFaceRepository } from 'src/gallery/pet-face.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/queue-maintenance.repository.js';
import { SmartFacetRepository } from 'src/gallery/smart-facet.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/space-album.repository.js';
import { computePhysicalUsage } from 'src/gallery/storage-usage.js';
import { RangeNotSatisfiableError, ServeStrategy, StorageBackend } from 'src/interfaces/storage-backend.interface.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { ActivityRepository } from 'src/repositories/activity.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { ApiKeyRepository } from 'src/repositories/api-key.repository.js';
import { AppRepository } from 'src/repositories/app.repository.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetFileRepository } from 'src/repositories/asset-file.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetUploadRepository } from 'src/repositories/asset-upload.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { AuthChallengeRepository } from 'src/repositories/auth-challenge.repository.js';
import { ClassificationRepository } from 'src/repositories/classification.repository.js';
import { ClusterGroupRepository } from 'src/repositories/cluster-group.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CronRepository } from 'src/repositories/cron.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { DownloadRepository } from 'src/repositories/download.repository.js';
import { DuplicateRepository } from 'src/repositories/duplicate.repository.js';
import { EmailRepository } from 'src/repositories/email.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { FaceRepairDeclineRepository } from 'src/repositories/face-repair-decline.repository.js';
import { FaceRepairScanRepository } from 'src/repositories/face-repair-scan.repository.js';
import { FaceRepairRepository } from 'src/repositories/face-repair.repository.js';
import { IntegrityRepository } from 'src/repositories/integrity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LibraryRepository } from 'src/repositories/library.repository.js';
import { LockRepository } from 'src/repositories/lock.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MachineLearningRepository } from 'src/repositories/machine-learning.repository.js';
import { MapRepository } from 'src/repositories/map.repository.js';
import { MediaRepository } from 'src/repositories/media.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
import { MetadataRepository } from 'src/repositories/metadata.repository.js';
import { MoveRepository } from 'src/repositories/move.repository.js';
import { NotificationRepository } from 'src/repositories/notification.repository.js';
import { OAuthRepository } from 'src/repositories/oauth.repository.js';
import { OcrRepository } from 'src/repositories/ocr.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PasskeyRepository } from 'src/repositories/passkey.repository.js';
import { PersonUserRepository } from 'src/repositories/person-user.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { PluginRepository } from 'src/repositories/plugin.repository.js';
import { ProcessRepository } from 'src/repositories/process.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { ServerInfoRepository } from 'src/repositories/server-info.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedLinkAssetRepository } from 'src/repositories/shared-link-asset.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StackRepository } from 'src/repositories/stack.repository.js';
import { StorageMigrationRepository } from 'src/repositories/storage-migration.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SyncCheckpointRepository } from 'src/repositories/sync-checkpoint.repository.js';
import { SyncRepository } from 'src/repositories/sync.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { TelemetryRepository } from 'src/repositories/telemetry.repository.js';
import { TrashRepository } from 'src/repositories/trash.repository.js';
import { UserGroupRepository } from 'src/repositories/user-group.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { VersionHistoryRepository } from 'src/repositories/version-history.repository.js';
import { VideoStreamRepository } from 'src/repositories/video-stream.repository.js';
import { ViewRepository } from 'src/repositories/view-repository.js';
import { WebAuthnRepository } from 'src/repositories/webauthn.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { WorkflowRepository } from 'src/repositories/workflow.repository.js';
import { UserTable } from 'src/schema/tables/user.table.js';
import { FaceAssignmentService } from 'src/services/face-assignment.service.js';
import { IdentityMergePropagationService } from 'src/services/identity-merge-propagation.service.js';
import {
  AccessPersonRequest,
  AccessRequest,
  checkAccess,
  checkPersonAccess,
  requireAccess,
  requirePersonAccess,
} from 'src/utils/access.js';
import { getConfig, updateConfig } from 'src/utils/config.js';
import {
  ContentDisposition,
  ImmichFileResponse,
  ImmichMediaResponse,
  ImmichRedirectResponse,
  ImmichStreamResponse,
  getResponseSignal,
} from 'src/utils/file.js';
import { clamp } from 'src/utils/misc.js';
import { ViewerScopeArgs, ViewerSurface, resolveViewerScope } from 'src/utils/viewer-scope.js';

type FaceThumbnailBounds = {
  x1: number;
  y1: number;
  x2: number;
  y2: number;
};

export const BASE_SERVICE_DEPENDENCIES = [
  LoggingRepository,
  AccessRepository,
  ActivityRepository,
  AlbumRepository,
  AlbumUserRepository,
  ApiKeyRepository,
  AppRepository,
  AssetRepository,
  AssetEditRepository,
  AssetFileRepository,
  AssetJobRepository,
  AssetUploadRepository,
  AuthChallengeRepository,
  ClusterGroupRepository,
  ConfigRepository,
  CronRepository,
  CryptoRepository,
  DatabaseRepository,
  DownloadRepository,
  DuplicateRepository,
  EmailRepository,
  EventRepository,
  IntegrityRepository,
  JobRepository,
  LibraryRepository,
  LockRepository,
  MachineLearningRepository,
  MapRepository,
  MediaRepository,
  MemoryRepository,
  MetadataRepository,
  MoveRepository,
  NotificationRepository,
  OAuthRepository,
  OcrRepository,
  PartnerRepository,
  PasskeyRepository,
  PersonRepository,
  PersonUserRepository,
  PluginRepository,
  ProcessRepository,
  ResourceRepository,
  SearchRepository,
  ServerInfoRepository,
  SessionRepository,
  SharedLinkRepository,
  SharedLinkAssetRepository,
  StackRepository,
  StorageRepository,
  SyncRepository,
  SyncCheckpointRepository,
  SystemMetadataRepository,
  TagRepository,
  TelemetryRepository,
  TrashRepository,
  UserRepository,
  VersionHistoryRepository,
  VideoStreamRepository,
  ViewRepository,
  WebAuthnRepository,
  WebsocketRepository,
  WorkflowRepository,
  // Gallery fork repositories: keep last, in the same order in every positional list
  AssetFavoriteRepository,
  ClassificationRepository,
  FaceIdentityRepository,
  FaceRepairRepository,
  FaceRepairScanRepository,
  FaceRepairDeclineRepository,
  FacePersonVerdictRepository,
  SharedSpaceRepository,
  StorageMigrationRepository,
  UserGroupRepository,
  FilterSuggestionRepository,
  MemoryRuleAssetRepository,
  QueueMaintenanceRepository,
  SmartFacetRepository,
  SpaceAlbumRepository,
  PetFaceRepository,
  FaceSearchRepository,
] as const;

@Injectable()
export class BaseService {
  protected storageCore: StorageCore;
  protected identityMergePropagationService: IdentityMergePropagationService;
  protected faceAssignmentService: FaceAssignmentService;

  constructor(
    protected logger: LoggingRepository,
    protected accessRepository: AccessRepository,
    protected activityRepository: ActivityRepository,
    protected albumRepository: AlbumRepository,
    protected albumUserRepository: AlbumUserRepository,
    protected apiKeyRepository: ApiKeyRepository,
    protected appRepository: AppRepository,
    protected assetRepository: AssetRepository,
    protected assetEditRepository: AssetEditRepository,
    protected assetFileRepository: AssetFileRepository,
    protected assetJobRepository: AssetJobRepository,
    protected assetUploadRepository: AssetUploadRepository,
    protected authChallengeRepository: AuthChallengeRepository,
    protected clusterGroupRepository: ClusterGroupRepository,
    protected configRepository: ConfigRepository,
    protected cronRepository: CronRepository,
    protected cryptoRepository: CryptoRepository,
    protected databaseRepository: DatabaseRepository,
    protected downloadRepository: DownloadRepository,
    protected duplicateRepository: DuplicateRepository,
    protected emailRepository: EmailRepository,
    protected eventRepository: EventRepository,
    protected integrityRepository: IntegrityRepository,
    protected jobRepository: JobRepository,
    protected libraryRepository: LibraryRepository,
    protected lockRepository: LockRepository,
    protected machineLearningRepository: MachineLearningRepository,
    protected mapRepository: MapRepository,
    protected mediaRepository: MediaRepository,
    protected memoryRepository: MemoryRepository,
    protected metadataRepository: MetadataRepository,
    protected moveRepository: MoveRepository,
    protected notificationRepository: NotificationRepository,
    protected oauthRepository: OAuthRepository,
    protected ocrRepository: OcrRepository,
    protected partnerRepository: PartnerRepository,
    protected passkeyRepository: PasskeyRepository,
    protected personRepository: PersonRepository,
    protected personUserRepository: PersonUserRepository,
    protected pluginRepository: PluginRepository,
    protected processRepository: ProcessRepository,
    protected resourceRepository: ResourceRepository,
    protected searchRepository: SearchRepository,
    protected serverInfoRepository: ServerInfoRepository,
    protected sessionRepository: SessionRepository,
    protected sharedLinkRepository: SharedLinkRepository,
    protected sharedLinkAssetRepository: SharedLinkAssetRepository,
    protected stackRepository: StackRepository,
    protected storageRepository: StorageRepository,
    protected syncRepository: SyncRepository,
    protected syncCheckpointRepository: SyncCheckpointRepository,
    protected systemMetadataRepository: SystemMetadataRepository,
    protected tagRepository: TagRepository,
    protected telemetryRepository: TelemetryRepository,
    protected trashRepository: TrashRepository,
    protected userRepository: UserRepository,
    protected versionRepository: VersionHistoryRepository,
    protected videoStreamRepository: VideoStreamRepository,
    protected viewRepository: ViewRepository,
    protected webAuthnRepository: WebAuthnRepository,
    protected websocketRepository: WebsocketRepository,
    protected workflowRepository: WorkflowRepository,
    // Gallery fork repositories: keep last, in the same order in every positional list
    protected assetFavoriteRepository: AssetFavoriteRepository,
    protected classificationRepository: ClassificationRepository,
    protected faceIdentityRepository: FaceIdentityRepository,
    protected faceRepairRepository: FaceRepairRepository,
    protected faceRepairScanRepository: FaceRepairScanRepository,
    protected faceRepairDeclineRepository: FaceRepairDeclineRepository,
    protected facePersonVerdictRepository: FacePersonVerdictRepository,
    protected sharedSpaceRepository: SharedSpaceRepository,
    protected storageMigrationRepository: StorageMigrationRepository,
    protected userGroupRepository: UserGroupRepository,
    protected filterSuggestionRepository: FilterSuggestionRepository,
    protected memoryRuleAssetRepository: MemoryRuleAssetRepository,
    protected queueMaintenanceRepository: QueueMaintenanceRepository,
    protected smartFacetRepository: SmartFacetRepository,
    protected spaceAlbumRepository: SpaceAlbumRepository,
    protected petFaceRepository: PetFaceRepository,
    protected faceSearchRepository: FaceSearchRepository,
  ) {
    this.logger.setContext(this.constructor.name);
    this.storageCore = StorageCore.create(
      assetRepository,
      configRepository,
      cryptoRepository,
      moveRepository,
      personRepository,
      storageRepository,
      systemMetadataRepository,
      this.logger,
    );
    this.identityMergePropagationService = new IdentityMergePropagationService({
      databaseRepository,
      faceIdentityRepository,
      jobRepository,
      logger: this.logger,
      personRepository,
      sharedSpaceRepository,
    });
    this.faceAssignmentService = new FaceAssignmentService({
      databaseRepository,
      faceIdentityRepository,
      facePersonVerdictRepository,
      faceRepairDeclineRepository,
      faceRepairRepository,
      personRepository,
    });
  }

  static create<T extends ClassConstructor<typeof BaseService>>(Service: T, ctx: BaseService) {
    const service = new Service(
      LoggingRepository.create(),
      ctx.accessRepository,
      ctx.activityRepository,
      ctx.albumRepository,
      ctx.albumUserRepository,
      ctx.apiKeyRepository,
      ctx.appRepository,
      ctx.assetRepository,
      ctx.assetEditRepository,
      ctx.assetFileRepository,
      ctx.assetJobRepository,
      ctx.assetUploadRepository,
      ctx.authChallengeRepository,
      ctx.clusterGroupRepository,
      ctx.configRepository,
      ctx.cronRepository,
      ctx.cryptoRepository,
      ctx.databaseRepository,
      ctx.downloadRepository,
      ctx.duplicateRepository,
      ctx.emailRepository,
      ctx.eventRepository,
      ctx.integrityRepository,
      ctx.jobRepository,
      ctx.libraryRepository,
      ctx.lockRepository,
      ctx.machineLearningRepository,
      ctx.mapRepository,
      ctx.mediaRepository,
      ctx.memoryRepository,
      ctx.metadataRepository,
      ctx.moveRepository,
      ctx.notificationRepository,
      ctx.oauthRepository,
      ctx.ocrRepository,
      ctx.partnerRepository,
      ctx.passkeyRepository,
      ctx.personRepository,
      ctx.personUserRepository,
      ctx.pluginRepository,
      ctx.processRepository,
      ctx.resourceRepository,
      ctx.searchRepository,
      ctx.serverInfoRepository,
      ctx.sessionRepository,
      ctx.sharedLinkRepository,
      ctx.sharedLinkAssetRepository,
      ctx.stackRepository,
      ctx.storageRepository,
      ctx.syncRepository,
      ctx.syncCheckpointRepository,
      ctx.systemMetadataRepository,
      ctx.tagRepository,
      ctx.telemetryRepository,
      ctx.trashRepository,
      ctx.userRepository,
      ctx.versionRepository,
      ctx.videoStreamRepository,
      ctx.viewRepository,
      ctx.webAuthnRepository,
      ctx.websocketRepository,
      ctx.workflowRepository,
      // Gallery fork repositories: keep last, in the same order in every positional list
      ctx.assetFavoriteRepository,
      ctx.classificationRepository,
      ctx.faceIdentityRepository,
      ctx.faceRepairRepository,
      ctx.faceRepairScanRepository,
      ctx.faceRepairDeclineRepository,
      ctx.facePersonVerdictRepository,
      ctx.sharedSpaceRepository,
      ctx.storageMigrationRepository,
      ctx.userGroupRepository,
      ctx.filterSuggestionRepository,
      ctx.memoryRuleAssetRepository,
      ctx.queueMaintenanceRepository,
      ctx.smartFacetRepository,
      ctx.spaceAlbumRepository,
      ctx.petFaceRepository,
      ctx.faceSearchRepository,
    );

    service.logger.setContext(BaseService.name);

    return service as InstanceType<T>;
  }

  get worker() {
    return this.configRepository.getWorker();
  }

  private get configRepos() {
    return {
      configRepo: this.configRepository,
      metadataRepo: this.systemMetadataRepository,
      logger: this.logger,
    };
  }

  getConfig(options: { withCache: boolean }) {
    return getConfig(this.configRepos, options);
  }

  updateConfig(newConfig: SystemConfig) {
    return updateConfig(this.configRepos, newConfig);
  }

  requireAccess(request: AccessRequest) {
    return requireAccess(this.accessRepository, request);
  }

  checkAccess(request: AccessRequest) {
    return checkAccess(this.accessRepository, request);
  }

  requirePersonAccess(request: AccessPersonRequest) {
    return requirePersonAccess(this.accessRepository, request);
  }

  checkPersonAccess(request: AccessPersonRequest) {
    return checkPersonAccess(this.accessRepository, request);
  }

  /** Fork: what this viewer may see on a surface — see src/utils/viewer-scope.ts. */
  resolveViewerScope<S extends ViewerSurface>(...args: ViewerScopeArgs<S>) {
    const { sharedSpaceRepository, faceIdentityRepository } = this;
    return resolveViewerScope({ sharedSpaceRepository, faceIdentityRepository }, ...args);
  }

  async isSetupAvailable(): Promise<boolean> {
    const { setup } = this.configRepository.getEnv();
    if (!setup.allow) {
      return false;
    }

    const state = await this.systemMetadataRepository.get(SystemMetadataKey.Setup);
    return !state?.isComplete;
  }

  async requireSetupAvailable(): Promise<void> {
    if (!(await this.isSetupAvailable())) {
      throw new BadRequestException('Admin setup is not available');
    }
  }

  /**
   * @param options.acceptsRanges set by callers whose route forwards the client's `Range`
   *        header, so the response may advertise `Accept-Ranges: bytes`.
   * @param options.range the client's raw `Range` header, when the route forwards one.
   *        The backend decides whether to honor it: disk serves ranges through express,
   *        and S3 in redirect mode leaves them to S3 — so it only changes the S3 proxy
   *        stream path, which previously ignored ranges entirely.
   */
  protected async serveFromBackend(
    filePath: string,
    contentType: string,
    cacheControl: CacheControl,
    fileName?: string,
    disposition: ContentDisposition = 'inline',
    options: { range?: string; acceptsRanges?: boolean } = {},
  ): Promise<ImmichMediaResponse> {
    const backend = await this.backendFor(filePath);
    let strategy: ServeStrategy;
    try {
      strategy = await backend.getServeStrategy(filePath, {
        contentType,
        cacheControl,
        fileName,
        disposition,
        range: options.range,
        signal: getResponseSignal(),
      });
    } catch (error) {
      if (error instanceof RangeNotSatisfiableError) {
        throw new HttpException('Requested range not satisfiable', HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE);
      }
      throw error;
    }
    const responseDisposition = disposition === 'inline' ? undefined : disposition;

    switch (strategy.type) {
      case 'file': {
        return new ImmichFileResponse({
          path: strategy.path,
          contentType,
          cacheControl,
          fileName,
          disposition: responseDisposition,
        });
      }
      case 'redirect': {
        return new ImmichRedirectResponse({
          url: strategy.url,
          cacheControl: CacheControl.PrivateWithoutCache,
        });
      }
      case 'stream': {
        return new ImmichStreamResponse({
          stream: strategy.stream,
          contentType,
          length: strategy.length,
          contentRange: strategy.contentRange,
          acceptsRanges: options.acceptsRanges,
          cacheControl,
          fileName,
          disposition: responseDisposition,
        });
      }
    }
  }

  /**
   * For assets on S3 backends, download to a local temp file for processing by
   * tools that require a filesystem path (ffmpeg, exiftool, sharp). Caller is
   * responsible for catching `downloadToTemp` errors or letting them propagate.
   *
   * @param filePath absolute disk path OR S3 relative key (anything that might
   *                 come from a DB column such as `asset.originalPath`).
   * @returns { localPath, cleanup } — cleanup is a no-op for disk paths and
   *          removes the temp file for S3-sourced paths. Declare the result with
   *          `await using` (disposal runs cleanup), or call cleanup in a `finally` block.
   */
  protected async ensureLocalFile(
    filePath: string,
  ): Promise<{ localPath: string; cleanup: () => Promise<void> } & AsyncDisposable> {
    const backend = await this.backendFor(filePath);
    const { tempPath, cleanup } = await backend.downloadToTemp(filePath);
    return { localPath: tempPath, cleanup, [Symbol.asyncDispose]: cleanup };
  }

  /**
   * Returns something ffmpeg/ffprobe can read directly: an absolute path as-is,
   * or a presigned URL for a storage-backend key. Unlike ensureLocalFile this
   * does NOT download the object, so it is safe to call inside a request handler.
   */
  protected async getProbeInput(filePath: string): Promise<string> {
    const backend = await this.backendFor(filePath);
    return backend.getReadableUrl(filePath);
  }

  /**
   * The storage backend that owns `key`: disk for an absolute path, built over this service's
   * StorageRepository so disk I/O goes where upstream code (and its specs) expect it; otherwise
   * whatever StorageService resolves for a relative key.
   */
  protected async backendFor(key: string): Promise<StorageBackend> {
    if (isAbsolute(key)) {
      // the media location only resolves relative keys, and this backend is only given absolute ones
      return new DiskStorageBackend('', this.storageRepository);
    }
    // lazy import to avoid circular dependency (StorageService extends BaseService)
    const { StorageService } = await import('./storage.service.js');
    return StorageService.resolveBackendForKey(key);
  }

  protected async getFaceThumbnailSource(assetId: string): Promise<string | null> {
    const preview = await this.assetRepository.getForThumbnail(assetId, AssetFileType.Preview, false);
    if (preview.path) {
      return preview.path;
    }

    const thumbnail = await this.assetRepository.getForThumbnail(assetId, AssetFileType.Thumbnail, false);
    return thumbnail.path ?? null;
  }

  protected async generateFaceThumbnailResponse(face: AssetFace, sourcePath: string): Promise<ImmichMediaResponse> {
    const { image } = await this.getConfig({ withCache: true });
    const source = await this.ensureLocalFile(sourcePath);
    const tempDir = await mkdtemp(join(tmpdir(), 'gallery-face-thumbnail-'));
    const outputPath = join(tempDir, 'thumbnail.jpeg');

    try {
      const decoded = await this.mediaRepository.decodeImage(source.localPath, {
        colorspace: image.colorspace,
        processInvalidImages: process.env.IMMICH_PROCESS_INVALID_IMAGES === 'true',
      });

      const thumbnailOptions: GenerateThumbnailOptions = {
        colorspace: image.colorspace,
        format: ImageFormat.Jpeg,
        quality: image.thumbnail.quality,
        progressive: false,
        processInvalidImages: false,
        size: FACE_THUMBNAIL_SIZE,
        edits: [
          {
            action: AssetEditAction.Crop,
            parameters: this.getFaceThumbnailCrop(
              {
                old: { width: face.imageWidth, height: face.imageHeight },
                new: { width: decoded.info.width, height: decoded.info.height },
              },
              {
                x1: face.boundingBoxX1,
                y1: face.boundingBoxY1,
                x2: face.boundingBoxX2,
                y2: face.boundingBoxY2,
              },
            ),
          },
        ],
      };

      await this.mediaRepository.generateThumbnail(decoded, thumbnailOptions, outputPath);
    } catch (error) {
      await rm(tempDir, { recursive: true, force: true });
      throw error;
    } finally {
      await source.cleanup();
    }

    const cleanup = () => {
      void rm(tempDir, { recursive: true, force: true }).catch(() => {});
    };
    const stream = createReadStream(outputPath);
    stream.once('close', cleanup);
    stream.once('error', cleanup);

    return new ImmichStreamResponse({
      stream,
      contentType: 'image/jpeg',
      // A face crop is immutable for a given faceId (the bounding box and source preview don't change), so let
      // the browser cache it (B5). Without this the review grid re-fetched — and the server re-decoded, cropped
      // and re-encoded — every visible tile on every visit.
      cacheControl: CacheControl.PrivateWithCache,
    });
  }

  private getFaceThumbnailCrop(
    dims: { old: ImageDimensions; new: ImageDimensions },
    { x1, y1, x2, y2 }: FaceThumbnailBounds,
  ): CropParameters {
    if (
      !this.hasPositiveDimensions(dims.old) ||
      !this.hasPositiveDimensions(dims.new) ||
      [x1, y1, x2, y2].some((value) => !Number.isFinite(value)) ||
      x2 <= x1 ||
      y2 <= y1
    ) {
      return this.getCenteredFaceThumbnailCrop(dims.new);
    }

    const clampedX1 = clamp(x1, 0, dims.old.width);
    const clampedY1 = clamp(y1, 0, dims.old.height);
    const clampedX2 = clamp(x2, 0, dims.old.width);
    const clampedY2 = clamp(y2, 0, dims.old.height);

    const widthScale = dims.new.width / dims.old.width;
    const heightScale = dims.new.height / dims.old.height;

    const halfWidth = (widthScale * (clampedX2 - clampedX1)) / 2;
    const halfHeight = (heightScale * (clampedY2 - clampedY1)) / 2;

    const middleX = Math.round(widthScale * clampedX1 + halfWidth);
    const middleY = Math.round(heightScale * clampedY1 + halfHeight);
    const targetHalfSize = Math.floor(Math.max(halfWidth, halfHeight) * 1.1);
    const newHalfSize = Math.min(
      middleX - Math.max(0, middleX - targetHalfSize),
      middleY - Math.max(0, middleY - targetHalfSize),
      Math.min(dims.new.width - 1, middleX + targetHalfSize) - middleX,
      Math.min(dims.new.height - 1, middleY + targetHalfSize) - middleY,
    );

    const crop = {
      x: middleX - newHalfSize,
      y: middleY - newHalfSize,
      width: newHalfSize * 2,
      height: newHalfSize * 2,
    };

    return this.hasValidCrop(crop) ? crop : this.getCenteredFaceThumbnailCrop(dims.new);
  }

  private hasPositiveDimensions(dimensions: ImageDimensions) {
    return (
      Number.isFinite(dimensions.width) &&
      dimensions.width > 0 &&
      Number.isFinite(dimensions.height) &&
      dimensions.height > 0
    );
  }

  private hasValidCrop(crop: CropParameters) {
    return (
      Number.isFinite(crop.x) &&
      crop.x >= 0 &&
      Number.isFinite(crop.y) &&
      crop.y >= 0 &&
      Number.isFinite(crop.width) &&
      crop.width > 0 &&
      Number.isFinite(crop.height) &&
      crop.height > 0
    );
  }

  private getCenteredFaceThumbnailCrop(dimensions: ImageDimensions): CropParameters {
    const width = this.toPositiveInteger(dimensions.width, FACE_THUMBNAIL_SIZE);
    const height = this.toPositiveInteger(dimensions.height, FACE_THUMBNAIL_SIZE);
    const size = Math.min(width, height);

    return {
      x: Math.floor((width - size) / 2),
      y: Math.floor((height - size) / 2),
      width: size,
      height: size,
    };
  }

  private toPositiveInteger(value: number, fallback: number) {
    const rounded = Math.floor(value);
    return Number.isFinite(rounded) && rounded > 0 ? rounded : fallback;
  }

  // Gallery-fork: upstream calls userRepository.syncUsage() directly from its two call sites
  // (user.service.ts handleUserSyncUsage and user-admin.service.ts). The fork routes both through
  // here so a single admin toggle can decide what quotaUsageInBytes means: upstream's originals-only
  // sum, or a physical walk that also counts thumbnails and transcodes. Either way the column holds
  // the figure the admin asked for, so display and quota enforcement need no knowledge of the
  // setting. The walk's own logic lives in src/gallery/storage-usage.ts.
  protected async syncUsage(id?: string): Promise<void> {
    // The walk is expensive — hundreds of thousands of stat calls on a large install — so the
    // default path stays exactly as cheap as upstream's single statement.
    const { storageUsage } = await this.getConfig({ withCache: false });
    if (!storageUsage.includeDerivatives) {
      await this.userRepository.syncUsage(id);
      return;
    }

    // Deliberately either/or: running upstream's statement here too would immediately overwrite
    // the physical figure with the originals-only one.
    // lazy import to avoid circular dependency (StorageService extends BaseService)
    const { StorageService } = await import('./storage.service.js');
    const s3 = StorageService.getS3Backend();
    const users = id
      ? [await this.userRepository.get(id, { withDeleted: false })].filter((user): user is UserAdmin => !!user)
      : await this.userRepository.getList({ withDeleted: false });

    for (const user of users) {
      const usage = await computePhysicalUsage({
        user,
        assetRepository: this.assetRepository,
        storageRepository: this.storageRepository,
        s3,
      });
      await this.userRepository.setUsage(user.id, usage);
    }
  }

  async createUser(dto: Omit<Insertable<UserTable>, 'clusterGroupId'> & { email: string }): Promise<UserAdmin> {
    const exists = await this.userRepository.getByEmail(dto.email);
    if (exists) {
      this.logger.debug('User creation rejected: user already exists');
      throw new BadRequestException('Email is not available');
    }

    if (!dto.isAdmin) {
      const localAdmin = await this.userRepository.getAdmin();
      if (!localAdmin) {
        throw new BadRequestException('The first registered account must the administrator.');
      }
    }

    const payload: Omit<Insertable<UserTable>, 'clusterGroupId'> = { ...dto };
    if (payload.password) {
      payload.password = await this.cryptoRepository.hashBcrypt(payload.password, SALT_ROUNDS);
    }
    if (payload.storageLabel) {
      payload.storageLabel = sanitize(payload.storageLabel);
    }

    const clusterGroup = await this.clusterGroupRepository.create();
    const user = await this.userRepository.create({ ...payload, clusterGroupId: clusterGroup.id });

    if (dto.isAdmin) {
      await this.systemMetadataRepository.set(SystemMetadataKey.Setup, { isComplete: true });
    }

    await this.eventRepository.emit('UserCreate', user);

    return user;
  }

  protected async createLoginResponse(
    user: UserAdmin,
    loginDetails: LoginDetails,
    oauthSid?: string,
    oauthBearerToken?: string,
  ) {
    const token = this.cryptoRepository.randomBytesAsText(32);
    const hashed = this.cryptoRepository.hashSha256(token);

    await this.sessionRepository.create({
      token: hashed,
      deviceOS: loginDetails.deviceOS,
      deviceType: loginDetails.deviceType,
      appVersion: loginDetails.appVersion,
      userId: user.id,
      oauthSid: oauthSid ?? null,
      oauthBearerToken: oauthBearerToken ?? null,
    });

    this.logger.debug(
      `Successful login with device: ${JSON.stringify({
        userName: user.name,
        deviceOS: loginDetails.deviceOS,
        deviceType: loginDetails.deviceType,
        appVersion: loginDetails.appVersion,
      })}`,
    );

    return mapLoginResponse(user, token);
  }

  protected async addToSharedLink(sharedLink: AuthSharedLink, assetId: string) {
    if (!sharedLink.albumId) {
      await this.sharedLinkRepository.addAssets(sharedLink.id, [assetId]);
      return;
    }

    const album = await this.albumRepository.getById(sharedLink.albumId);
    if (!album) {
      return;
    }

    await this.albumRepository.addAssetIds(album.id, [assetId]);
    const userIds = album.albumUsers.map(({ user }) => user.id);
    await this.eventRepository.emit('AlbumUpdate', {
      id: album.id,
      userIds,
      recipientIds: userIds,
    });
  }
}
