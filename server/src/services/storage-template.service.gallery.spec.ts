import { defaults } from 'src/dtos/config.dto.js';
import { JobStatus } from 'src/enum.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { StorageTemplateService } from 'src/services/storage-template.service.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { UserFactory } from 'test/factories/user.factory.js';
import { getForStorageTemplate } from 'test/mappers.js';
import { newTestService } from 'test/utils.js';

describe('StorageTemplateService on an upload the S3 bucket refused', () => {
  const previous = { s3Backend: storageBackends.s3Backend, writeBackendType: storageBackends.writeBackendType };

  afterEach(() => {
    Object.assign(storageBackends, previous);
  });

  // Renamed without asking S3, it could take the name of a photo that is in the bucket. A storage migration would then
  // refuse it for good, or point it at the other photo's file.
  it('leaves it in place while S3 cannot be asked, and lets its other jobs go on', async () => {
    const { sut, mocks } = newTestService(StorageTemplateService);
    const s3 = { exists: vi.fn().mockRejectedValue(new Error('ServiceUnavailable')) };
    Object.assign(storageBackends, { s3Backend: s3, writeBackendType: 's3' });
    mocks.systemMetadata.get.mockResolvedValue({ storageTemplate: { enabled: true } });
    sut.onConfigInit({ newConfig: defaults });
    const user = UserFactory.create();
    const asset = AssetFactory.from({
      originalFileName: 'IMG_0001.jpg',
      originalPath: `/data/upload/${user.id}/ab/cd/file.jpg`,
    })
      .owner(user)
      .exif({ fileSizeInByte: 1000 })
      .build();
    mocks.user.get.mockResolvedValue(user);
    mocks.assetJob.getForStorageTemplateJob.mockResolvedValue(getForStorageTemplate(asset));
    mocks.move.create.mockImplementation((move) => Promise.resolve({ id: 'move-1', ...move }));

    // thumbnails, and every job after them, are queued only once this job has succeeded
    await expect(sut.handleMigrationSingle({ id: asset.id })).resolves.toBe(JobStatus.Success);

    expect(s3.exists).toHaveBeenCalledOnce();
    expect(mocks.storage.rename).not.toHaveBeenCalled();
    expect(mocks.asset.update).not.toHaveBeenCalled();
  });
});
