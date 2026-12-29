import { TimeBucketSize } from 'src/enum.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

describe(TimelineService.name, () => {
  let sut: TimelineService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(TimelineService));
    vi.spyOn(sut, 'resolveViewerScope').mockResolvedValue({});
  });

  describe('getTimeBucketHighlights', () => {
    it('runs access checks and forwards resolved options, buckets and limit to the repository', async () => {
      mocks.galleryAsset.getTimeBucketHighlights.mockResolvedValue([]);

      await sut.getTimeBucketHighlights(authStub.user1, {
        userId: 'user-id',
        bucketSize: TimeBucketSize.Month,
        timeBuckets: ['2024-01-01'],
        limit: 60,
      });

      expect(mocks.galleryAsset.getTimeBucketHighlights).toHaveBeenCalledWith(
        expect.objectContaining({ timeBuckets: ['2024-01-01'], userIds: ['user-id'] }),
        { limit: 60, withPlaces: true, viewerId: authStub.user1.user.id },
      );
    });

    it('leaves the places out when they are not wanted', async () => {
      mocks.galleryAsset.getTimeBucketHighlights.mockResolvedValue([]);

      await sut.getTimeBucketHighlights(authStub.user1, {
        bucketSize: TimeBucketSize.Month,
        timeBuckets: ['2024-01-01'],
        limit: 3,
        withPlaces: false,
      });

      expect(mocks.galleryAsset.getTimeBucketHighlights).toHaveBeenCalledWith(
        expect.not.objectContaining({ withPlaces: expect.anything() }),
        expect.objectContaining({ withPlaces: false }),
      );
    });

    it('does not let a request turn the places back on for a shared link that hides metadata', async () => {
      mocks.access.album.checkSharedLinkAccess.mockResolvedValue(new Set(['album-id']));
      mocks.galleryAsset.getTimeBucketHighlights.mockResolvedValue([]);

      await sut.getTimeBucketHighlights(
        { ...authStub.adminSharedLink, sharedLink: { ...authStub.adminSharedLink.sharedLink, showExif: false } },
        {
          albumId: 'album-id',
          bucketSize: TimeBucketSize.Month,
          timeBuckets: ['2024-01-01'],
          limit: 12,
          withPlaces: true,
        },
      );

      expect(mocks.galleryAsset.getTimeBucketHighlights).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ withPlaces: false }),
      );
    });

    it('leaves the places out for a shared link that hides metadata', async () => {
      mocks.access.album.checkSharedLinkAccess.mockResolvedValue(new Set(['album-id']));
      mocks.galleryAsset.getTimeBucketHighlights.mockResolvedValue([]);

      await sut.getTimeBucketHighlights(
        { ...authStub.adminSharedLink, sharedLink: { ...authStub.adminSharedLink.sharedLink, showExif: false } },
        {
          albumId: 'album-id',
          bucketSize: TimeBucketSize.Month,
          timeBuckets: ['2024-01-01'],
          limit: 12,
        },
      );

      expect(mocks.galleryAsset.getTimeBucketHighlights).toHaveBeenCalledWith(
        expect.anything(),
        expect.objectContaining({ withPlaces: false }),
      );
    });
  });
});
