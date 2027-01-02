import { GalleryViewService } from 'src/gallery/services/gallery-view.service.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { newUuid } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

describe(GalleryViewService.name, () => {
  let sut: GalleryViewService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(GalleryViewService));
  });

  it('reads the folder tree with the scope of the folder view', async () => {
    const hiddenScope = { hiddenSpaceIds: ['s'], hiddenAlbumIds: [], hiddenAlbumSpacePairs: [], hiddenLibraryIds: [] };
    vi.spyOn(sut, 'resolveViewerScope').mockResolvedValue({ hiddenScope, visibleSpaceIds: ['visible'] });
    const assets = [{ id: newUuid(), ownerId: authStub.admin.user.id }];
    mocks.view.getAssetIdsUnderPath.mockResolvedValue(assets);

    await expect(sut.getFolderAssetIds(authStub.admin, { path: '/photos' })).resolves.toEqual(assets);

    expect(sut.resolveViewerScope).toHaveBeenCalledWith(authStub.admin, 'folders');
    expect(mocks.view.getAssetIdsUnderPath).toHaveBeenCalledWith(authStub.admin.user.id, '/photos', hiddenScope, [
      'visible',
    ]);
  });
});
