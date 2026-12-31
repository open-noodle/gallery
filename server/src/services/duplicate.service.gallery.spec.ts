import { beforeEach, describe, expect, it } from 'vitest';
import { BulkIdErrorReason } from 'src/dtos/asset-ids.response.dto.js';
import { MapAsset } from 'src/dtos/asset-response.dto.js';
import { DuplicateService } from 'src/services/duplicate.service.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// specs/2026-12-29-duplicate-resolve-retry-design.md
describe(`${DuplicateService.name} (gallery)`, () => {
  let sut: DuplicateService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(DuplicateService));
    mocks.sharedSpace.getEditableByAssetIds.mockResolvedValue(new Set());
    mocks.access.asset.checkOwnerAccess.mockImplementation((_userId, ids) => Promise.resolve(new Set(ids)));
  });

  it('resolves the other groups when one is already resolved or belongs to someone else', async () => {
    const auth = AuthFactory.create();
    const asset = AssetFactory.create();
    mocks.access.duplicate.checkOwnerAccess.mockResolvedValue(new Set(['group-2']));
    mocks.duplicateRepository.get.mockResolvedValue({
      duplicateId: 'group-2',
      assets: [asset as unknown as MapAsset],
    });

    await expect(
      sut.resolve(auth, {
        groups: [
          { duplicateId: 'group-1', keepAssetIds: [], trashAssetIds: ['asset-1'] },
          { duplicateId: 'group-2', keepAssetIds: [asset.id], trashAssetIds: [] },
        ],
      }),
    ).resolves.toEqual([
      { id: 'group-1', success: false, error: BulkIdErrorReason.NOT_FOUND },
      { id: 'group-2', success: true },
    ]);
    expect(mocks.duplicateRepository.get).toHaveBeenCalledTimes(1);
    expect(mocks.duplicateRepository.get).toHaveBeenCalledWith(auth.user.id, 'group-2');
  });

  it('reads and writes nothing for a group the user cannot access', async () => {
    mocks.access.duplicate.checkOwnerAccess.mockResolvedValue(new Set());

    await expect(
      sut.resolve(AuthFactory.create(), {
        groups: [{ duplicateId: 'group-1', keepAssetIds: ['asset-1'], trashAssetIds: ['asset-2'] }],
      }),
    ).resolves.toEqual([{ id: 'group-1', success: false, error: BulkIdErrorReason.NOT_FOUND }]);
    expect(mocks.duplicateRepository.get).not.toHaveBeenCalled();
    expect(mocks.asset.updateAll).not.toHaveBeenCalled();
    expect(mocks.resource.send).not.toHaveBeenCalled();
  });
});
