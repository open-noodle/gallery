import { AssetMediaStatus } from 'src/dtos/asset-media-response.dto.js';
import { AssetUploadService } from 'src/services/asset-upload.service.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { factory } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// Gallery: a finished resumable upload goes to the storage backend (S3) like a multipart one.
describe(`${AssetUploadService.name} (gallery)`, () => {
  let sut: AssetUploadService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(AssetUploadService));
  });

  it('moves a completed upload to the storage backend before announcing the asset', async () => {
    const assetId = factory.uuid();
    const checksum = Buffer.from('checksum');
    const auth = AuthFactory.create();
    const path = `/upload/${assetId}.jpg`;
    mocks.assetUpload.complete.mockResolvedValue({ duplicateId: null, motionId: null, albumUserIds: undefined });
    const move = vi.spyOn((sut as any).backendMedia, 'moveResumableUploadToBackend').mockResolvedValue(void 0);
    mocks.event.emit.mockImplementation(() => {
      expect(move).toHaveResolved();
      return Promise.resolve();
    });

    await expect(sut.onComplete(auth, assetId, path, checksum, checksum, new Date())).resolves.toEqual({
      id: assetId,
      status: AssetMediaStatus.CREATED,
    });

    expect(move).toHaveBeenCalledWith({ id: assetId, ownerId: auth.user.id }, path);
  });

  it('does not move a duplicate', async () => {
    const assetId = factory.uuid();
    const checksum = Buffer.from('checksum');
    mocks.assetUpload.complete.mockResolvedValue({
      duplicateId: factory.uuid(),
      motionId: null,
      albumUserIds: undefined,
    });
    vi.spyOn(sut, 'onCancel').mockResolvedValue();
    const move = vi.spyOn((sut as any).backendMedia, 'moveResumableUploadToBackend');

    await sut.onComplete(AuthFactory.create(), assetId, `/upload/${assetId}.jpg`, checksum, checksum, new Date());

    expect(move).not.toHaveBeenCalled();
  });
});
