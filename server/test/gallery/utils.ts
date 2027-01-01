import { Mocked } from 'vitest';
import { AssetFileType } from 'src/enum.js';
import { CleanupRepository } from 'src/gallery/repositories/cleanup.repository.js';
import { DataSaverVideoRepository } from 'src/gallery/repositories/data-saver-video.repository.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryDuplicateRepository } from 'src/gallery/repositories/gallery-duplicate.repository.js';
import { GalleryMachineLearningRepository } from 'src/gallery/repositories/gallery-machine-learning.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { GallerySyncRepository } from 'src/gallery/repositories/gallery-sync.repository.js';
import { ImageAdjustRepository } from 'src/gallery/repositories/image-adjust.repository.js';
import { GalleryRepositories } from 'src/gallery/repositories/index.js';
import { MemoryRuleAssetRepository } from 'src/gallery/repositories/memory-rule-asset.repository.js';
import { PersonCoverRepository } from 'src/gallery/repositories/person-cover.repository.js';
import { PetFaceRepository } from 'src/gallery/repositories/pet-face.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { SpacePersonDeliveryRepository } from 'src/gallery/repositories/space-person-delivery.repository.js';
import { SpacePersonRuleRepository } from 'src/gallery/repositories/space-person-rule.repository.js';
import { SpatialSceneRepository } from 'src/gallery/repositories/spatial-scene.repository.js';
import { StorageUsageRepository } from 'src/gallery/repositories/storage-usage.repository.js';
import { VideoFaceRepository } from 'src/gallery/repositories/video-face.repository.js';
import { VideoTrimRepository } from 'src/gallery/repositories/video-trim.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ClassificationRepository } from 'src/repositories/classification.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { FaceRepairDeclineRepository } from 'src/repositories/face-repair-decline.repository.js';
import { FaceRepairScanRepository } from 'src/repositories/face-repair-scan.repository.js';
import { FaceRepairRepository } from 'src/repositories/face-repair.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageMigrationRepository } from 'src/repositories/storage-migration.repository.js';
import { UserGroupRepository } from 'src/repositories/user-group.repository.js';
import type { RepositoryInterface } from 'src/types.js';
import { automock } from 'test/utils.js';

// The fork half of test/utils.ts: mocks for every repository in GalleryRepositories, and the aggregate
// newTestService passes as BaseService's last constructor argument, built from those same mocks.

type As<T> = T extends RepositoryInterface<infer U> ? U : never;

export type GalleryServiceOverrides = {
  assetFavorite: AssetFavoriteRepository;
  classification: ClassificationRepository;
  faceIdentity: FaceIdentityRepository;
  faceRepair: FaceRepairRepository;
  faceRepairScan: FaceRepairScanRepository;
  faceRepairDecline: FaceRepairDeclineRepository;
  facePersonVerdict: FacePersonVerdictRepository;
  sharedSpace: SharedSpaceRepository;
  storageMigration: StorageMigrationRepository;
  userGroup: UserGroupRepository;
  filterSuggestion: FilterSuggestionRepository;
  memoryRuleAsset: MemoryRuleAssetRepository;
  queueMaintenance: QueueMaintenanceRepository;
  smartFacet: SmartFacetRepository;
  spaceAlbum: SpaceAlbumRepository;
  petFace: PetFaceRepository;
  faceSearch: FaceSearchRepository;
  gallerySync: GallerySyncRepository;
  videoTrim: VideoTrimRepository;
  storageUsage: StorageUsageRepository;
  galleryDuplicate: GalleryDuplicateRepository;
  galleryAsset: GalleryAssetRepository;
  galleryPerson: GalleryPersonRepository;
  // narrows upstream's `machineLearning` entry: the mock is the GalleryMachineLearningRepository instance
  machineLearning: GalleryMachineLearningRepository;
  imageAdjust: ImageAdjustRepository;
  cleanup: CleanupRepository;
  spatialScene: SpatialSceneRepository;
  dataSaverVideo: DataSaverVideoRepository;
  videoFace: VideoFaceRepository;
  personCover: PersonCoverRepository;
  spacePersonDelivery: SpacePersonDeliveryRepository;
  spacePersonRule: SpacePersonRuleRepository;
};

export const getGalleryMocks = (loggerMock: { setContext: () => void }) => {
  const mocks = {
    assetFavorite: automock(AssetFavoriteRepository),
    // eslint-disable-next-line no-sparse-arrays
    classification: automock(ClassificationRepository, { args: [, loggerMock], strict: false }),
    faceIdentity: automock(FaceIdentityRepository, { strict: false }),
    faceRepair: automock(FaceRepairRepository, { strict: false }),
    faceRepairScan: automock(FaceRepairScanRepository, { strict: false }),
    faceRepairDecline: automock(FaceRepairDeclineRepository, { strict: false }),
    facePersonVerdict: automock(FacePersonVerdictRepository, { strict: false }),
    sharedSpace: automock(SharedSpaceRepository),
    storageMigration: automock(StorageMigrationRepository),
    userGroup: automock(UserGroupRepository),
    filterSuggestion: automock(FilterSuggestionRepository, { strict: false }),
    memoryRuleAsset: automock(MemoryRuleAssetRepository, { strict: false }),
    // eslint-disable-next-line no-sparse-arrays
    queueMaintenance: automock(QueueMaintenanceRepository, { args: [, loggerMock], strict: false }),
    smartFacet: automock(SmartFacetRepository, { strict: false }),
    spaceAlbum: automock(SpaceAlbumRepository, { strict: false }),
    petFace: automock(PetFaceRepository, { strict: false }),
    faceSearch: automock(FaceSearchRepository, { strict: false }),
    gallerySync: automock(GallerySyncRepository),
    videoTrim: automock(VideoTrimRepository, { args: [undefined, loggerMock], strict: false }),
    imageAdjust: automock(ImageAdjustRepository, { strict: false }),
    storageUsage: automock(StorageUsageRepository, { strict: false }),
    galleryDuplicate: automock(GalleryDuplicateRepository, { strict: false }),
    galleryAsset: automock(GalleryAssetRepository, { strict: false }),
    galleryPerson: automock(GalleryPersonRepository, { strict: false }),
    // eslint-disable-next-line no-sparse-arrays
    cleanup: automock(CleanupRepository, { args: [, loggerMock], strict: false }),
    spatialScene: automock(SpatialSceneRepository, { strict: false }),
    dataSaverVideo: automock(DataSaverVideoRepository, { strict: false }),
    videoFace: automock(VideoFaceRepository, { strict: false }),
    personCover: automock(PersonCoverRepository, { strict: false }),
    spacePersonDelivery: automock(SpacePersonDeliveryRepository, { strict: false }),
    spacePersonRule: automock(SpacePersonRuleRepository, { strict: false }),
  };

  mocks.sharedSpace.withAssetWrite.mockImplementation((_spaceId, _userId, write) => write(mocks.sharedSpace));
  mocks.galleryAsset.getOwnedManifestAssets.mockResolvedValue([]);
  mocks.galleryAsset.getExternalAssetIds.mockResolvedValue(new Set<string>());
  // Every space person read looks up the viewer's favorites.
  mocks.galleryPerson.getFavoriteIdentityIds.mockResolvedValue(new Set<string>());
  // IntegrityService.handleUntrackedFiles reads it on every scan batch.
  mocks.spatialScene.getPathsByPaths.mockResolvedValue([]);
  mocks.dataSaverVideo.getPathsByPaths.mockResolvedValue([]);
  mocks.videoFace.getPathsByPaths.mockResolvedValue([]);
  // Every pet purge reads the frame files it is about to orphan (specs/2026-11-16-video-pet-detection-design.md).
  mocks.petFace.getPetFramePaths.mockResolvedValue([]);
  // FaceAssignmentService asks which spaces to match again after every placement (#1227).
  mocks.sharedSpace.getFaceMatchTargets.mockResolvedValue([]);
  // PersonService.getAll adds photo counts to the owner-only list (#1232).
  mocks.galleryPerson.getOwnedPersonAssetCounts.mockResolvedValue(new Map());

  return mocks;
};

export const newGalleryRepositories = (
  mocks: { [K in keyof GalleryServiceOverrides]: Mocked<RepositoryInterface<GalleryServiceOverrides[K]>> } & {
    asset: Mocked<Pick<AssetRepository, 'deleteFile' | 'upsertFile'>>;
  },
  overrides: Partial<GalleryServiceOverrides>,
) => {
  // The sidecar check saves through this fork method; upstream's metadata.service.spec.ts asserts the save on
  // upstream's deleteFile / upsertFile, so by default the mock passes it on to those.
  mocks.galleryAsset.saveSidecarCheck.mockImplementation(async ({ assetId, foundPath }) => {
    await (foundPath === null
      ? mocks.asset.deleteFile({ assetId, type: AssetFileType.Sidecar })
      : mocks.asset.upsertFile({ assetId, type: AssetFileType.Sidecar, path: foundPath }));
    return true;
  });

  return new GalleryRepositories(
    overrides.assetFavorite || (mocks.assetFavorite as As<AssetFavoriteRepository>),
    overrides.classification || (mocks.classification as As<ClassificationRepository>),
    overrides.faceIdentity || (mocks.faceIdentity as As<FaceIdentityRepository>),
    overrides.faceRepair || (mocks.faceRepair as As<FaceRepairRepository>),
    overrides.faceRepairScan || (mocks.faceRepairScan as As<FaceRepairScanRepository>),
    overrides.faceRepairDecline || (mocks.faceRepairDecline as As<FaceRepairDeclineRepository>),
    overrides.facePersonVerdict || (mocks.facePersonVerdict as As<FacePersonVerdictRepository>),
    overrides.sharedSpace || (mocks.sharedSpace as As<SharedSpaceRepository>),
    overrides.storageMigration || (mocks.storageMigration as As<StorageMigrationRepository>),
    overrides.userGroup || (mocks.userGroup as As<UserGroupRepository>),
    overrides.filterSuggestion || (mocks.filterSuggestion as As<FilterSuggestionRepository>),
    overrides.memoryRuleAsset || (mocks.memoryRuleAsset as As<MemoryRuleAssetRepository>),
    overrides.queueMaintenance || (mocks.queueMaintenance as As<QueueMaintenanceRepository>),
    overrides.smartFacet || (mocks.smartFacet as As<SmartFacetRepository>),
    overrides.spaceAlbum || (mocks.spaceAlbum as As<SpaceAlbumRepository>),
    overrides.petFace || (mocks.petFace as As<PetFaceRepository>),
    overrides.faceSearch || (mocks.faceSearch as As<FaceSearchRepository>),
    overrides.gallerySync || (mocks.gallerySync as As<GallerySyncRepository>),
    overrides.videoTrim || (mocks.videoTrim as As<VideoTrimRepository>),
    overrides.storageUsage || (mocks.storageUsage as As<StorageUsageRepository>),
    overrides.galleryDuplicate || (mocks.galleryDuplicate as As<GalleryDuplicateRepository>),
    overrides.galleryAsset || (mocks.galleryAsset as As<GalleryAssetRepository>),
    overrides.galleryPerson || (mocks.galleryPerson as As<GalleryPersonRepository>),
    overrides.machineLearning || (mocks.machineLearning as As<GalleryMachineLearningRepository>),
    overrides.imageAdjust || (mocks.imageAdjust as As<ImageAdjustRepository>),
    overrides.cleanup || (mocks.cleanup as As<CleanupRepository>),
    overrides.spatialScene || (mocks.spatialScene as As<SpatialSceneRepository>),
    overrides.dataSaverVideo || (mocks.dataSaverVideo as As<DataSaverVideoRepository>),
    overrides.videoFace || (mocks.videoFace as As<VideoFaceRepository>),
    overrides.personCover || (mocks.personCover as As<PersonCoverRepository>),
    overrides.spacePersonDelivery || (mocks.spacePersonDelivery as As<SpacePersonDeliveryRepository>),
    overrides.spacePersonRule || (mocks.spacePersonRule as As<SpacePersonRuleRepository>),
  );
};
