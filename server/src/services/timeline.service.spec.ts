import { BadRequestException, UnauthorizedException } from '@nestjs/common';
import { AssetType, AssetVisibility, SharedSpaceRole, TimeBucketSize } from 'src/enum.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { factory, newUuid } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

describe(TimelineService.name, () => {
  let sut: TimelineService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(TimelineService));
    vi.spyOn(sut, 'resolveViewerScope').mockResolvedValue({});
  });

  describe('getTimeBuckets', () => {
    it("should return buckets if userId and albumId aren't set", async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await expect(sut.getTimeBuckets(authStub.admin, {})).resolves.toEqual(
        expect.arrayContaining([{ timeBucket: '2024-01-01', count: 1 }]),
      );
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({
          bucketSize: TimeBucketSize.Month,
          userIds: [authStub.admin.user.id],
        }),
        authStub.admin,
      );
    });

    it('passes bucketSize through to the repository', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);

      await sut.getTimeBuckets(authStub.admin, { bucketSize: TimeBucketSize.Year });

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ bucketSize: TimeBucketSize.Year }),
        authStub.admin,
      );
    });

    it('defaults bucketSize to month before calling the repository', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);

      await sut.getTimeBuckets(authStub.admin, {});

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ bucketSize: TimeBucketSize.Month }),
        authStub.admin,
      );
    });

    it('should pass bbox options to repository when all bbox fields are provided', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await sut.getTimeBuckets(authStub.admin, {
        bbox: {
          west: -70,
          south: -30,
          east: 120,
          north: 55,
        },
      });

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({
          userIds: [authStub.admin.user.id],
          bbox: { west: -70, south: -30, east: 120, north: 55 },
          bucketSize: TimeBucketSize.Month,
        }),
        authStub.admin,
      );
    });

    it('should forward description, filename, and ocr text filters to the repository', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await sut.getTimeBuckets(authStub.admin, {
        originalFileName: 'vacation',
        description: 'birthday',
        ocr: 'invoice',
      });

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({
          originalFileName: 'vacation',
          description: 'birthday',
          ocr: 'invoice',
        }),
        authStub.admin,
      );
    });

    describe('shared space access (spaceId)', () => {
      it('should check shared space member access when spaceId is provided', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

        await sut.getTimeBuckets(authStub.admin, { spaceId: 'space-id' });

        expect(mocks.access.sharedSpace.checkMemberAccess).toHaveBeenCalledWith(
          authStub.admin.user.id,
          new Set(['space-id']),
        );
      });

      it('should not set userIds when spaceId is provided', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

        await sut.getTimeBuckets(authStub.admin, { spaceId: 'space-id' });

        expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
          expect.objectContaining({ spaceId: 'space-id' }),
          authStub.admin,
        );
        const calledWith = mocks.asset.getTimeBuckets.mock.calls[0][0];
        expect(calledWith.userIds).toBeUndefined();
      });

      it('should throw when user is not a space member', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set());

        await expect(sut.getTimeBuckets(authStub.admin, { spaceId: 'space-id' })).rejects.toThrow(BadRequestException);
      });

      it('rejects Hidden/Locked visibility on a spaceId browse (Fix A defense-in-depth)', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));

        await expect(
          sut.getTimeBuckets(authStub.adminWithElevatedPermission, {
            spaceId: 'space-id',
            visibility: AssetVisibility.Hidden,
          }),
        ).rejects.toThrow(BadRequestException);
        await expect(
          sut.getTimeBuckets(authStub.adminWithElevatedPermission, {
            spaceId: 'space-id',
            visibility: AssetVisibility.Locked,
          }),
        ).rejects.toThrow(BadRequestException);

        expect(mocks.asset.getTimeBuckets).not.toHaveBeenCalled();
      });

      it('rejects Hidden/Locked visibility on a spacePersonId browse (Fix A defense-in-depth)', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));

        await expect(
          sut.getTimeBuckets(authStub.adminWithElevatedPermission, {
            spaceId: 'space-id',
            spacePersonId: 'person-id',
            visibility: AssetVisibility.Hidden,
          }),
        ).rejects.toThrow(BadRequestException);

        expect(mocks.asset.getTimeBuckets).not.toHaveBeenCalled();
      });

      it('should pass spaceId to asset repository', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

        await sut.getTimeBuckets(authStub.admin, { spaceId: 'space-id' });

        expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
          expect.objectContaining({ spaceId: 'space-id' }),
          authStub.admin,
        );
      });

      it('should not check timeline read access when spaceId is provided', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

        await sut.getTimeBuckets(authStub.admin, { spaceId: 'space-id' });

        expect(mocks.access.timeline.checkPartnerAccess).not.toHaveBeenCalled();
      });

      it('should not set userId to auth user when spaceId is provided', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

        await sut.getTimeBuckets(authStub.user1, { spaceId: 'space-id' });

        const calledWith = mocks.asset.getTimeBuckets.mock.calls[0][0];
        expect(calledWith.userIds).toBeUndefined();
      });

      it('should return the time buckets when user is a space member', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        mocks.asset.getTimeBuckets.mockResolvedValue([
          { timeBucket: '2024-01-01', count: 5 },
          { timeBucket: '2024-02-01', count: 3 },
        ]);

        const result = await sut.getTimeBuckets(authStub.admin, { spaceId: 'space-id' });

        expect(result).toEqual([
          { timeBucket: '2024-01-01', count: 5 },
          { timeBucket: '2024-02-01', count: 3 },
        ]);
      });

      it('should work with non-admin users', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

        await expect(sut.getTimeBuckets(authStub.user1, { spaceId: 'space-id' })).resolves.toEqual([
          { timeBucket: '2024-01-01', count: 1 },
        ]);

        expect(mocks.access.sharedSpace.checkMemberAccess).toHaveBeenCalledWith(
          authStub.user1.user.id,
          new Set(['space-id']),
        );
      });

      it('should pass withStacked to asset repository when spaceId is provided', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

        await sut.getTimeBuckets(authStub.admin, { spaceId: 'space-id', withStacked: true });

        expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
          expect.objectContaining({ spaceId: 'space-id', withStacked: true }),
          authStub.admin,
        );
      });

      it('should not include withStacked when it is not provided with spaceId', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

        await sut.getTimeBuckets(authStub.admin, { spaceId: 'space-id' });

        const calledWith = mocks.asset.getTimeBuckets.mock.calls[0][0];
        expect(calledWith.withStacked).toBeUndefined();
      });
    });

    describe('withSharedSpaces', () => {
      it('should pass the viewer’s timeline scope through to the asset repository', async () => {
        const scope = {
          timelineSpaceIds: ['space-1'],
          hiddenScope: {
            hiddenSpaceIds: ['space-2'],
            hiddenAlbumIds: [],
            hiddenAlbumSpacePairs: [],
            hiddenLibraryIds: [],
          },
          visibleSpaceIds: ['space-1'],
          personIds: ['person-1'],
          identityIds: ['identity-1'],
          spacePersonIds: ['space-person-1'],
          forceEmptyResult: false,
        };
        vi.mocked(sut.resolveViewerScope).mockResolvedValue(scope);
        mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

        await sut.getTimeBuckets(authStub.admin, {
          personId: 'space-person:space-person-1',
          withSharedSpaces: true,
          withStacked: true,
          visibility: AssetVisibility.Timeline,
        });

        expect(sut.resolveViewerScope).toHaveBeenCalledWith(
          authStub.admin,
          'timeline',
          expect.objectContaining({
            userId: authStub.admin.user.id,
            withSharedSpaces: true,
            personIds: ['space-person:space-person-1'],
          }),
        );
        expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
          expect.objectContaining({
            ...scope,
            userIds: [authStub.admin.user.id],
            callerId: authStub.admin.user.id,
            withStacked: true,
          }),
          authStub.admin,
        );
      });

      it('should throw when combined with archive visibility', async () => {
        await expect(
          sut.getTimeBuckets(authStub.admin, {
            withSharedSpaces: true,
            visibility: AssetVisibility.Archive,
            bucketSize: TimeBucketSize.Year,
          }),
        ).rejects.toThrow(BadRequestException);
      });

      it('should accept visibility unset and pass it through unchanged (#1530)', async () => {
        mocks.asset.getTimeBuckets.mockResolvedValue([]);

        for (const dto of [{ withSharedSpaces: true }, { withSharedSpaces: true, isFavorite: false }]) {
          mocks.asset.getTimeBuckets.mockClear();
          await sut.getTimeBuckets(authStub.admin, dto);

          // Unset reaches the query, where withOwnArchiveOnly admits an archived photo only when the caller owns it.
          expect(mocks.asset.getTimeBuckets.mock.calls[0][0].visibility).toBeUndefined();
          expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
            expect.objectContaining({ withSharedSpaces: true, authUserId: authStub.admin.user.id }),
            authStub.admin,
          );
        }
      });

      it('should accept the Favorites screen: favourites with partners and shared spaces, visibility unset', async () => {
        mocks.asset.getTimeBuckets.mockResolvedValue([]);
        mocks.partner.getAll.mockResolvedValue([]);

        await sut.getTimeBuckets(authStub.admin, { isFavorite: true, withSharedSpaces: true, withPartners: true });

        expect(mocks.asset.getTimeBuckets.mock.calls[0][0].visibility).toBeUndefined();
        expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
          expect.objectContaining({
            isFavorite: true,
            withSharedSpaces: true,
            withPartners: true,
            authUserId: authStub.admin.user.id,
          }),
          authStub.admin,
        );
      });

      it('should keep upstream’s timeline default when partners are added, visibility unset', async () => {
        mocks.asset.getTimeBuckets.mockResolvedValue([]);
        mocks.partner.getAll.mockResolvedValue([]);

        await sut.getTimeBuckets(authStub.admin, { withSharedSpaces: true, withPartners: true });

        expect(mocks.asset.getTimeBuckets.mock.calls[0][0].visibility).toBe(AssetVisibility.Timeline);
      });

      // #763: the favourite-filtered browse resolves its space scope from EVERY membership, not
      // just the timeline-visible ones — a favourite placed inside a space the caller hid from
      // their home timeline must still reach /favorites. Asserting which resolver is called (and
      // that the timeline-filtered one is not) is the whole point: both return `{ spaceId }[]`, so
      // a test that only checked `timelineSpaceIds` would pass against either.
      it('resolves ALL member spaces — not just timeline-visible ones — when isFavorite is set (#763)', async () => {
        // Through the real viewer scope: this is the service-level pin on the favourites space source.
        vi.mocked(sut.resolveViewerScope).mockRestore();
        mocks.sharedSpace.getAllMemberSpaceIds.mockResolvedValue([{ spaceId: 'space-1' }]);
        mocks.asset.getTimeBuckets.mockResolvedValue([]);

        await expect(
          sut.getTimeBuckets(authStub.admin, {
            withSharedSpaces: true,
            visibility: AssetVisibility.Timeline,
            isFavorite: true,
          }),
        ).resolves.toEqual([]);

        expect(mocks.sharedSpace.getAllMemberSpaceIds).toHaveBeenCalledWith(authStub.admin.user.id, undefined);
        expect(mocks.sharedSpace.getSpaceIdsForTimeline).not.toHaveBeenCalled();
        expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
          expect.objectContaining({
            isFavorite: true,
            timelineSpaceIds: ['space-1'],
            authUserId: authStub.admin.user.id,
          }),
          authStub.admin,
        );
      });

      // The other direction, and the reason the widening above is scoped to `isFavorite: true`:
      // an ordinary browse must keep honouring "don't show this space in my timeline".
      it('keeps the timeline-visible-only scope for a browse that is not favourite-filtered (#763)', async () => {
        vi.mocked(sut.resolveViewerScope).mockRestore();
        mocks.sharedSpace.getTimelineHiddenScope.mockResolvedValue({
          hiddenSpaceIds: [],
          hiddenAlbumIds: [],
          hiddenAlbumSpacePairs: [],
          hiddenLibraryIds: [],
        });
        mocks.sharedSpace.getSpaceIdsForTimeline.mockResolvedValue([{ spaceId: 'space-visible' }]);
        mocks.asset.getTimeBuckets.mockResolvedValue([]);

        await expect(
          sut.getTimeBuckets(authStub.admin, {
            withSharedSpaces: true,
            visibility: AssetVisibility.Timeline,
          }),
        ).resolves.toEqual([]);

        expect(mocks.sharedSpace.getSpaceIdsForTimeline).toHaveBeenCalledWith(authStub.admin.user.id, undefined);
        expect(mocks.sharedSpace.getAllMemberSpaceIds).not.toHaveBeenCalled();
        expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
          expect.objectContaining({ timelineSpaceIds: ['space-visible'] }),
          authStub.admin,
        );
      });

      it('should throw when combined with isTrashed', async () => {
        await expect(
          sut.getTimeBuckets(authStub.admin, {
            withSharedSpaces: true,
            isTrashed: true,
          }),
        ).rejects.toThrow(BadRequestException);
      });
    });
  });

  // #1018: a share link made from inside a space carries that space, and the album grid behind it
  // must show what the space shows — including cross-owner contributions. Without a space on the
  // link (every pre-#1018 link, and every album_user share) the contributed arm stays off.
  describe('getTimeBuckets — album link from a space', () => {
    const spaceId = newUuid();
    const albumId = newUuid();

    const sharedLinkAuth = (linkSpaceId: string | null) =>
      factory.auth({ sharedLink: { albumId, spaceId: linkSpaceId } });

    beforeEach(() => {
      mocks.access.album.checkSharedLinkAccess.mockResolvedValue(new Set([albumId]));
    });

    // #763: auth.user is the link owner, so a favorite filter would list THEIR favorites.
    it.each([true, false])('rejects isFavorite=%s for a shared link session (#763)', async (isFavorite) => {
      await expect(sut.getTimeBuckets(sharedLinkAuth(spaceId), { albumId, isFavorite })).rejects.toBeInstanceOf(
        BadRequestException,
      );
      await expect(
        sut.getTimeBucket(sharedLinkAuth(spaceId), { albumId, isFavorite, timeBucket: '2024-01-01' }),
      ).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.asset.getTimeBuckets).not.toHaveBeenCalled();
      expect(mocks.asset.getTimeBucket).not.toHaveBeenCalled();
    });

    it('resolves the contributed arm from the space the link was made from', async () => {
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([spaceId]);
      mocks.asset.getTimeBuckets.mockResolvedValue([]);

      const auth = sharedLinkAuth(spaceId);
      await sut.getTimeBuckets(auth, { albumId });

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ albumSpaceIds: [spaceId] }),
        auth,
      );
    });

    it('leaves the contributed arm off when the link carries no space', async () => {
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([spaceId]);
      mocks.asset.getTimeBuckets.mockResolvedValue([]);

      const auth = sharedLinkAuth(null);
      await sut.getTimeBuckets(auth, { albumId });

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ albumSpaceIds: undefined }),
        auth,
      );
    });

    it('resolves only spaces where the creator still holds a write role', async () => {
      // The role, not just membership, is what authorised publishing another member's photo. The
      // service must ask for write-capable spaces so a demoted creator resolves none.
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([]);
      mocks.asset.getTimeBuckets.mockResolvedValue([]);

      await sut.getTimeBuckets(sharedLinkAuth(spaceId), { albumId });

      expect(mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum).toHaveBeenCalledWith(albumId, expect.any(String), {
        roles: [SharedSpaceRole.Owner, SharedSpaceRole.Editor],
      });
    });

    it('leaves the contributed arm off when the album is no longer linked to that space', async () => {
      // The link creator's membership resolves other spaces, but not the one on the link.
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([newUuid()]);
      mocks.asset.getTimeBuckets.mockResolvedValue([]);

      const auth = sharedLinkAuth(spaceId);
      await sut.getTimeBuckets(auth, { albumId });

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ albumSpaceIds: undefined }),
        auth,
      );
    });
  });

  describe('getTimeBucket', () => {
    it('should return the assets for a album time bucket if user has album.read', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([]);
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

      await expect(
        sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', albumId: 'album-id' }),
      ).resolves.toEqual(json);

      expect(mocks.access.album.checkOwnerAccess).toHaveBeenCalledWith(authStub.admin.user.id, new Set(['album-id']));
      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2024-01-01',
        expect.objectContaining({
          bucketSize: TimeBucketSize.Month,
          timeBucket: '2024-01-01',
          albumId: 'album-id',
        }),
        authStub.admin,
      );
    });

    it('should return the assets for a archive time bucket if user has archive.read', async () => {
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

      await expect(
        sut.getTimeBucket(authStub.admin, {
          timeBucket: '2024-01-01',
          visibility: AssetVisibility.Archive,
          userId: authStub.admin.user.id,
        }),
      ).resolves.toEqual(json);
      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2024-01-01',
        expect.objectContaining({
          timeBucket: '2024-01-01',
          visibility: AssetVisibility.Archive,
          userIds: [authStub.admin.user.id],
        }),
        authStub.admin,
      );
    });

    it('should include partner shared assets', async () => {
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });
      mocks.partner.getAll.mockResolvedValue([]);

      await expect(
        sut.getTimeBucket(authStub.admin, {
          timeBucket: '2024-01-01',
          visibility: AssetVisibility.Timeline,
          userId: authStub.admin.user.id,
          withPartners: true,
        }),
      ).resolves.toEqual(json);
      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2024-01-01',
        expect.objectContaining({
          bucketSize: TimeBucketSize.Month,
          timeBucket: '2024-01-01',
          visibility: AssetVisibility.Timeline,
          withPartners: true,
          userIds: [authStub.admin.user.id],
        }),
        authStub.admin,
      );
    });

    it('should pass tagId through to the query', async () => {
      mocks.access.tag.checkOwnerAccess.mockResolvedValue(new Set(['tag-123']));
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

      await expect(
        sut.getTimeBucket(authStub.admin, {
          timeBucket: '2024-01-01',
          userId: authStub.admin.user.id,
          tagId: 'tag-123',
        }),
      ).resolves.toEqual(json);
      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2024-01-01',
        expect.objectContaining({
          bucketSize: TimeBucketSize.Month,
          tagIds: ['tag-123'],
          timeBucket: '2024-01-01',
          userIds: [authStub.admin.user.id],
        }),
        authStub.admin,
      );
    });

    it('should return the assets for a library time bucket if user has library.read', async () => {
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

      await expect(
        sut.getTimeBucket(authStub.admin, {
          timeBucket: '2024-01-01',
          userId: authStub.admin.user.id,
        }),
      ).resolves.toEqual(json);
      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2024-01-01',
        expect.objectContaining({
          timeBucket: '2024-01-01',
          userIds: [authStub.admin.user.id],
        }),
        authStub.admin,
      );
    });

    it('passes bucketSize through to getTimeBucket', async () => {
      const json = `{"id":[]}`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

      await sut.getTimeBucket(authStub.admin, { bucketSize: TimeBucketSize.Day, timeBucket: '2024-02-29' });

      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2024-02-29',
        expect.objectContaining({ bucketSize: TimeBucketSize.Day }),
        authStub.admin,
      );
    });

    it('rejects a mismatched bucket start date before querying assets', async () => {
      await expect(
        sut.getTimeBucket(authStub.admin, { bucketSize: TimeBucketSize.Year, timeBucket: '2024-02-01' }),
      ).rejects.toThrow(BadRequestException);

      expect(mocks.asset.getTimeBucket).not.toHaveBeenCalled();
    });

    it('should throw an error if withParners is true and visibility is archive or hidden', async () => {
      await expect(
        sut.getTimeBucket(authStub.admin, {
          timeBucket: '2024-01-01',
          visibility: AssetVisibility.Archive,
          bucketSize: TimeBucketSize.Year,
          withPartners: true,
          userId: authStub.admin.user.id,
        }),
      ).rejects.toThrow(BadRequestException);

      await expect(
        sut.getTimeBucket(authStub.admin, {
          timeBucket: '2024-01-01',
          visibility: AssetVisibility.Hidden,
          bucketSize: TimeBucketSize.Year,
          withPartners: true,
          userId: authStub.admin.user.id,
        }),
      ).rejects.toThrow(BadRequestException);
    });

    it('should default to timeline visibility if withPartners is true and visibility is undefined', async () => {
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });
      mocks.partner.getAll.mockResolvedValue([]);

      await expect(
        sut.getTimeBucket(authStub.admin, {
          timeBucket: '2024-01-01',
          withPartners: true,
          userId: authStub.admin.user.id,
        }),
      ).resolves.toEqual(json);
      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2024-01-01',
        expect.objectContaining({ visibility: AssetVisibility.Timeline, userIds: [authStub.admin.user.id] }),
        authStub.admin,
      );
    });

    it("should default to timeline visibility for another user's timeline", async () => {
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });
      mocks.access.timeline.checkPartnerAccess.mockResolvedValue(new Set(['partner-id']));

      await expect(
        sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', userId: 'partner-id' }),
      ).resolves.toEqual(json);
      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2024-01-01',
        expect.objectContaining({
          timeBucket: '2024-01-01',
          visibility: AssetVisibility.Timeline,
          userIds: ['partner-id'],
        }),
        authStub.admin,
      );
    });

    it("should throw an error for another user's archived, hidden, trashed or favorite assets", async () => {
      mocks.access.timeline.checkPartnerAccess.mockResolvedValue(new Set(['partner-id']));

      for (const dto of [
        { visibility: AssetVisibility.Archive },
        { visibility: AssetVisibility.Hidden },
        { isTrashed: true },
        // Gallery (#763): favorites are a per-user overlay resolved for the caller, so isFavorite is
        // allowed on another user's timeline (see the withPartners favorite case above).
      ]) {
        await expect(
          sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', userId: 'partner-id', ...dto }),
        ).rejects.toThrow(BadRequestException);
      }

      expect(mocks.asset.getTimeBucket).not.toHaveBeenCalled();
    });

    it("should throw an error for another user's locked assets even with an elevated session", async () => {
      mocks.access.timeline.checkPartnerAccess.mockResolvedValue(new Set(['partner-id']));

      await expect(
        sut.getTimeBucket(authStub.adminWithElevatedPermission, {
          timeBucket: '2024-01-01',
          userId: 'partner-id',
          visibility: AssetVisibility.Locked,
        }),
      ).rejects.toThrow(BadRequestException);
      expect(mocks.asset.getTimeBucket).not.toHaveBeenCalled();
    });

    it('passes isFavorite (true and false) through when combined with withPartners (#763 slice 4)', async () => {
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: '[]' });
      mocks.partner.getAll.mockResolvedValue([]);

      for (const isFavorite of [true, false]) {
        await expect(
          sut.getTimeBucket(authStub.admin, {
            timeBucket: '2024-01-01',
            visibility: AssetVisibility.Timeline,
            bucketSize: TimeBucketSize.Day,
            withPartners: true,
            userId: authStub.admin.user.id,
            isFavorite,
          }),
        ).resolves.toBeDefined();
      }

      expect(mocks.asset.getTimeBucket).toHaveBeenLastCalledWith(
        '2024-01-01',
        expect.objectContaining({ isFavorite: false, authUserId: authStub.admin.user.id }),
        authStub.admin,
      );
    });

    it('should throw an error if withParners is true and isTrash is true', async () => {
      await expect(
        sut.getTimeBucket(authStub.admin, {
          timeBucket: '2024-01-01',
          isTrashed: true,
          withPartners: true,
          userId: authStub.admin.user.id,
        }),
      ).rejects.toThrow(BadRequestException);
    });

    it('should throw an error if withPartners is true and visibility is locked', async () => {
      await expect(
        sut.getTimeBucket(authStub.adminWithElevatedPermission, {
          timeBucket: '2024-01-01',
          visibility: AssetVisibility.Locked,
          withPartners: true,
          userId: authStub.adminWithElevatedPermission.user.id,
        }),
      ).rejects.toThrow(BadRequestException);
    });

    it('should throw UnauthorizedException when visibility is Locked and no elevated permission', async () => {
      await expect(
        sut.getTimeBucket(authStub.admin, {
          timeBucket: '2024-01-01',
          visibility: AssetVisibility.Locked,
          bucketSize: TimeBucketSize.Day,
          userId: authStub.admin.user.id,
        }),
      ).rejects.toThrow(UnauthorizedException);
    });

    it('should throw UnauthorizedException for getTimeBuckets when visibility is Locked and no elevated permission', async () => {
      await expect(
        sut.getTimeBuckets(authStub.admin, {
          visibility: AssetVisibility.Locked,
          bucketSize: TimeBucketSize.Day,
          userId: authStub.admin.user.id,
        }),
      ).rejects.toThrow(UnauthorizedException);
    });

    describe('shared space access (spaceId)', () => {
      it('should check shared space member access when spaceId is provided', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        const json = `[{ id: ['asset-id'] }]`;
        mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

        await sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', spaceId: 'space-id' });

        expect(mocks.access.sharedSpace.checkMemberAccess).toHaveBeenCalledWith(
          authStub.admin.user.id,
          new Set(['space-id']),
        );
      });

      it('should not set userIds when spaceId is provided', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        const json = `[{ id: ['asset-id'] }]`;
        mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

        await sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', spaceId: 'space-id' });

        const calledWith = mocks.asset.getTimeBucket.mock.calls[0][1];
        expect(calledWith.userIds).toBeUndefined();
      });

      it('should throw when user is not a space member', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set());

        await expect(
          sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', spaceId: 'space-id' }),
        ).rejects.toThrow(BadRequestException);
      });

      it('should pass spaceId to asset repository', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        const json = `[{ id: ['asset-id'] }]`;
        mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

        await sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', spaceId: 'space-id' });

        expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
          '2024-01-01',
          expect.objectContaining({ spaceId: 'space-id' }),
          authStub.admin,
        );
      });

      it('should not check timeline read access when spaceId is provided', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        const json = `[{ id: ['asset-id'] }]`;
        mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

        await sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', spaceId: 'space-id' });

        expect(mocks.access.timeline.checkPartnerAccess).not.toHaveBeenCalled();
      });

      it('should return the assets json when user is a space member', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        const json = `[{ id: ['asset-id'] }]`;
        mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

        const result = await sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', spaceId: 'space-id' });

        expect(result).toEqual(json);
      });

      it('should not set userId to auth user when spaceId is provided', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        const json = `[{ id: ['asset-id'] }]`;
        mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

        await sut.getTimeBucket(authStub.user1, { timeBucket: '2024-01-01', spaceId: 'space-id' });

        const calledWith = mocks.asset.getTimeBucket.mock.calls[0][1];
        expect(calledWith.userIds).toBeUndefined();
      });

      it('should work with non-admin users', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        const json = `[{ id: ['asset-id'] }]`;
        mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

        await expect(
          sut.getTimeBucket(authStub.user1, { timeBucket: '2024-01-01', spaceId: 'space-id' }),
        ).resolves.toEqual(json);

        expect(mocks.access.sharedSpace.checkMemberAccess).toHaveBeenCalledWith(
          authStub.user1.user.id,
          new Set(['space-id']),
        );
      });

      it('should pass the correct timeBucket string to the repository', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        const json = `[{ id: ['asset-id'] }]`;
        mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

        await sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', spaceId: 'space-id' });

        expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
          '2024-01-01',
          expect.objectContaining({ spaceId: 'space-id', timeBucket: '2024-01-01' }),
          authStub.admin,
        );
      });

      it('should not check album access when spaceId is provided', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        const json = `[{ id: ['asset-id'] }]`;
        mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

        await sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', spaceId: 'space-id' });

        expect(mocks.access.album.checkOwnerAccess).not.toHaveBeenCalled();
        expect(mocks.access.album.checkSharedAlbumAccess).not.toHaveBeenCalled();
      });

      it('should pass withStacked to asset repository when spaceId is provided', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        const json = `[{ id: ['asset-id'] }]`;
        mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

        await sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', spaceId: 'space-id', withStacked: true });

        expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
          '2024-01-01',
          expect.objectContaining({ spaceId: 'space-id', withStacked: true }),
          authStub.admin,
        );
      });

      it('should not include withStacked when it is not provided with spaceId', async () => {
        mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
        const json = `[{ id: ['asset-id'] }]`;
        mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

        await sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', spaceId: 'space-id' });

        const calledWith = mocks.asset.getTimeBucket.mock.calls[0][1];
        expect(calledWith.withStacked).toBeUndefined();
      });
    });
  });

  describe('spacePersonId filtering', () => {
    it('should normalize spacePersonId to spacePersonIds for getTimeBuckets', async () => {
      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await sut.getTimeBuckets(authStub.admin, { spaceId: 'space-id', spacePersonId: 'person-id' });

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ spaceId: 'space-id', spacePersonIds: ['person-id'] }),
        authStub.admin,
      );
    });

    it('should normalize spacePersonId to spacePersonIds for getTimeBucket', async () => {
      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

      await sut.getTimeBucket(authStub.admin, {
        timeBucket: '2024-01-01',
        spaceId: 'space-id',
        spacePersonId: 'person-id',
      });

      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2024-01-01',
        expect.objectContaining({ spaceId: 'space-id', spacePersonIds: ['person-id'] }),
        authStub.admin,
      );
    });
  });

  describe('multi-select filter passthrough', () => {
    it('should pass city filter to time bucket options', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { city: 'Munich' });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ city: 'Munich' }),
        authStub.admin,
      );
    });

    it('should pass rating filter to time bucket options', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { rating: 3 });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(expect.objectContaining({ rating: 3 }), authStub.admin);
    });

    it('should accept deprecated personId and normalize to personIds', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { personId: 'person-1' });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ personIds: ['person-1'] }),
        authStub.admin,
      );
    });

    it('should pass personIds array to time bucket options', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { personIds: ['person-1', 'person-2'] });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ personIds: ['person-1', 'person-2'] }),
        authStub.admin,
      );
    });

    it('should pass type as assetType to time bucket options', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { type: AssetType.Image });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ assetType: AssetType.Image }),
        authStub.admin,
      );
    });

    it('should pass spacePersonIds array through to asset repository for getTimeBuckets', async () => {
      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { spaceId: 'space-id', spacePersonIds: ['sp-1', 'sp-2'] });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ spacePersonIds: ['sp-1', 'sp-2'] }),
        authStub.admin,
      );
    });

    it('should pass tagIds array through to asset repository for getTimeBuckets', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { tagIds: ['tag-1', 'tag-2'] });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ tagIds: ['tag-1', 'tag-2'] }),
        authStub.admin,
      );
    });

    it('should pass has-no-album through to asset repository for getTimeBuckets', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { isNotInAlbum: true });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ isNotInAlbum: true }),
        authStub.admin,
      );
    });

    it('should pass false has-no-album through for getTimeBuckets without enabling the filter', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { isNotInAlbum: false });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ isNotInAlbum: false }),
        authStub.admin,
      );
    });

    it('should pass has-album through to asset repository for getTimeBuckets', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { isInAlbum: true });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ isInAlbum: true }),
        authStub.admin,
      );
    });

    it('should not require tag ownership to filter by tagIds', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 5 }]);
      // user1 filters by tags they do not own — should succeed without TagRead check
      await expect(sut.getTimeBuckets(authStub.user1, { tagIds: ['other-user-tag'] })).resolves.toEqual([
        { timeBucket: '2024-01-01', count: 5 },
      ]);
      expect(mocks.access.tag.checkOwnerAccess).not.toHaveBeenCalled();
    });

    it('should not require tag ownership to filter by tagIds in a space', async () => {
      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 3 }]);
      await expect(
        sut.getTimeBuckets(authStub.user1, { spaceId: 'space-id', tagIds: ['space-owner-tag'] }),
      ).resolves.toEqual([{ timeBucket: '2024-01-01', count: 3 }]);
      expect(mocks.access.tag.checkOwnerAccess).not.toHaveBeenCalled();
    });

    it('should accept deprecated spacePersonId and normalize to spacePersonIds', async () => {
      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { spaceId: 'space-id', spacePersonId: 'sp-1' });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ spacePersonIds: ['sp-1'] }),
        authStub.admin,
      );
    });

    it('should accept deprecated tagId and normalize to tagIds', async () => {
      mocks.access.tag.checkOwnerAccess.mockResolvedValue(new Set(['tag-1']));
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { tagId: 'tag-1' });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ tagIds: ['tag-1'] }),
        authStub.admin,
      );
    });

    // Upstream's TagRead check on the tag page's tagId, widened to the tags the tag explorer lists. The filter
    // panel's tagIds stay unchecked: they carry partner and album tags, and the query confines them to visible assets.
    it('should require read access to a tagId', async () => {
      await expect(sut.getTimeBuckets(authStub.user1, { tagId: 'other-user-tag' })).rejects.toBeInstanceOf(
        BadRequestException,
      );
      expect(mocks.asset.getTimeBuckets).not.toHaveBeenCalled();
    });

    it('should accept a tagId the caller reaches through a shared space', async () => {
      mocks.access.sharedSpace.checkTagAccess.mockResolvedValue(new Set(['space-tag']));
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.user1, { tagId: 'space-tag' });
      expect(mocks.access.sharedSpace.checkTagAccess).toHaveBeenCalledWith(
        authStub.user1.user.id,
        new Set(['space-tag']),
      );
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ tagIds: ['space-tag'] }),
        authStub.user1,
      );
    });
  });

  describe('edge cases', () => {
    it('should not interfere when albumId is provided instead of spaceId', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([]);
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await sut.getTimeBuckets(authStub.admin, { albumId: 'album-id' });

      expect(mocks.access.album.checkOwnerAccess).toHaveBeenCalledWith(authStub.admin.user.id, new Set(['album-id']));
      expect(mocks.access.sharedSpace.checkMemberAccess).not.toHaveBeenCalled();
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ albumId: 'album-id' }),
        authStub.admin,
      );
    });

    it('should use default userId when neither albumId nor spaceId is provided', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await sut.getTimeBuckets(authStub.admin, {});

      expect(mocks.access.sharedSpace.checkMemberAccess).not.toHaveBeenCalled();
      expect(mocks.access.album.checkOwnerAccess).not.toHaveBeenCalled();
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({
          bucketSize: TimeBucketSize.Month,
          userIds: [authStub.admin.user.id],
        }),
        authStub.admin,
      );
    });

    it('should use default userId for getTimeBucket when neither albumId nor spaceId is provided', async () => {
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

      await sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01' });

      expect(mocks.access.sharedSpace.checkMemberAccess).not.toHaveBeenCalled();
      expect(mocks.access.album.checkOwnerAccess).not.toHaveBeenCalled();
      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2024-01-01',
        expect.objectContaining({
          userIds: [authStub.admin.user.id],
        }),
        authStub.admin,
      );
    });

    it('should not interfere when albumId is provided for getTimeBucket', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([]);
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

      await sut.getTimeBucket(authStub.admin, { timeBucket: '2024-01-01', albumId: 'album-id' });

      expect(mocks.access.album.checkOwnerAccess).toHaveBeenCalledWith(authStub.admin.user.id, new Set(['album-id']));
      expect(mocks.access.sharedSpace.checkMemberAccess).not.toHaveBeenCalled();
    });

    it('should not set userIds when albumId is provided for getTimeBuckets', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([]);
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await sut.getTimeBuckets(authStub.admin, { albumId: 'album-id' });

      const calledWith = mocks.asset.getTimeBuckets.mock.calls[0][0];
      expect(calledWith.userIds).toBeUndefined();
    });
  });

  describe('album browse visibility (Slice 1 / security-3)', () => {
    // The rejection is flat — even the album owner (here: an elevated admin, mocked to hold
    // album access) is refused Hidden/Locked via the album path, matching the album grid.
    it('rejects Hidden visibility on an albumId browse for getTimeBuckets', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await expect(
        sut.getTimeBuckets(authStub.adminWithElevatedPermission, {
          albumId: 'album-id',
          visibility: AssetVisibility.Hidden,
        }),
      ).rejects.toThrow(BadRequestException);

      expect(mocks.asset.getTimeBuckets).not.toHaveBeenCalled();
    });

    it('rejects Locked visibility on an albumId browse for getTimeBuckets', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await expect(
        sut.getTimeBuckets(authStub.adminWithElevatedPermission, {
          albumId: 'album-id',
          visibility: AssetVisibility.Locked,
        }),
      ).rejects.toThrow(BadRequestException);

      expect(mocks.asset.getTimeBuckets).not.toHaveBeenCalled();
    });

    it('rejects Hidden visibility on an albumId browse for getTimeBucket', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: `[{ id: ['asset-id'] }]` });

      await expect(
        sut.getTimeBucket(authStub.adminWithElevatedPermission, {
          timeBucket: '2024-01-01',
          albumId: 'album-id',
          visibility: AssetVisibility.Hidden,
        }),
      ).rejects.toThrow(BadRequestException);

      expect(mocks.asset.getTimeBucket).not.toHaveBeenCalled();
    });

    it('allows Archive visibility on an albumId browse (Archive is shareable)', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([]);
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await expect(
        sut.getTimeBuckets(authStub.admin, { albumId: 'album-id', visibility: AssetVisibility.Archive }),
      ).resolves.toEqual([{ timeBucket: '2024-01-01', count: 1 }]);

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ albumId: 'album-id' }),
        authStub.admin,
      );
    });

    it('allows default (undefined) visibility on an albumId browse', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([]);
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await expect(sut.getTimeBuckets(authStub.admin, { albumId: 'album-id' })).resolves.toEqual([
        { timeBucket: '2024-01-01', count: 1 },
      ]);

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ albumId: 'album-id' }),
        authStub.admin,
      );
    });
  });

  describe('album/space browse trash rejection (Slice 1 / H1)', () => {
    // Trash is an owner-private state; an album/space browse must never enumerate trashed
    // assets. The rejection is flat — even an elevated caller with resolved album access is
    // refused, matching the album-browse visibility guard above.
    it('rejects isTrashed=true on an albumId browse for getTimeBuckets', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await expect(
        sut.getTimeBuckets(authStub.adminWithElevatedPermission, { albumId: 'album-id', isTrashed: true }),
      ).rejects.toThrow(BadRequestException);

      expect(mocks.asset.getTimeBuckets).not.toHaveBeenCalled();
    });

    it('rejects isTrashed=true on an albumId browse for getTimeBucket', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: `[{ id: ['asset-id'] }]` });

      await expect(
        sut.getTimeBucket(authStub.adminWithElevatedPermission, {
          timeBucket: '2024-01-01',
          albumId: 'album-id',
          isTrashed: true,
        }),
      ).rejects.toThrow(BadRequestException);

      expect(mocks.asset.getTimeBucket).not.toHaveBeenCalled();
    });

    it('rejects isTrashed=true on a spaceId browse for getTimeBuckets', async () => {
      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await expect(
        sut.getTimeBuckets(authStub.adminWithElevatedPermission, { spaceId: 'space-id', isTrashed: true }),
      ).rejects.toThrow(BadRequestException);

      expect(mocks.asset.getTimeBuckets).not.toHaveBeenCalled();
    });

    it('allows isTrashed=false on an albumId browse (no over-block)', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([]);
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await expect(sut.getTimeBuckets(authStub.admin, { albumId: 'album-id', isTrashed: false })).resolves.toEqual([
        { timeBucket: '2024-01-01', count: 1 },
      ]);

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ albumId: 'album-id' }),
        authStub.admin,
      );
    });

    it('allows default (undefined) isTrashed on an albumId browse (no over-block)', async () => {
      mocks.access.album.checkOwnerAccess.mockResolvedValue(new Set(['album-id']));
      mocks.sharedSpace.getMemberSpaceIdsLinkingAlbum.mockResolvedValue([]);
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await expect(sut.getTimeBuckets(authStub.admin, { albumId: 'album-id' })).resolves.toEqual([
        { timeBucket: '2024-01-01', count: 1 },
      ]);

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ albumId: 'album-id' }),
        authStub.admin,
      );
    });

    it('still allows isTrashed=true on a plain per-user timeline browse (untouched)', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([{ timeBucket: '2024-01-01', count: 1 }]);

      await expect(sut.getTimeBuckets(authStub.admin, { isTrashed: true })).resolves.toEqual([
        { timeBucket: '2024-01-01', count: 1 },
      ]);

      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ isTrashed: true }),
        authStub.admin,
      );
    });
  });

  describe('getTimeBucketCovers', () => {
    it('runs access checks and forwards resolved options + buckets to the repository', async () => {
      mocks.galleryAsset.getTimeBucketCovers.mockResolvedValue([]);

      await sut.getTimeBucketCovers(authStub.user1, {
        userId: 'user-id',
        bucketSize: TimeBucketSize.Year,
        timeBuckets: ['2024-01-01'],
      });

      expect(mocks.galleryAsset.getTimeBucketCovers).toHaveBeenCalledWith(
        expect.objectContaining({
          timeBuckets: ['2024-01-01'],
          bucketSize: TimeBucketSize.Year,
          userIds: ['user-id'],
        }),
      );
    });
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

  describe('takenAfter / takenBefore date range filtering', () => {
    it('should pass takenAfter to time bucket options for getTimeBuckets', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { takenAfter: '2023-01-01T00:00:00.000Z' });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ takenAfter: '2023-01-01T00:00:00.000Z' }),
        authStub.admin,
      );
    });

    it('should pass takenBefore to time bucket options for getTimeBuckets', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, { takenBefore: '2023-12-31T23:59:59.999Z' });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({ takenBefore: '2023-12-31T23:59:59.999Z' }),
        authStub.admin,
      );
    });

    it('should pass both takenAfter and takenBefore for getTimeBuckets', async () => {
      mocks.asset.getTimeBuckets.mockResolvedValue([]);
      await sut.getTimeBuckets(authStub.admin, {
        takenAfter: '2023-08-01T00:00:00.000Z',
        takenBefore: '2023-08-31T23:59:59.999Z',
      });
      expect(mocks.asset.getTimeBuckets).toHaveBeenCalledWith(
        expect.objectContaining({
          takenAfter: '2023-08-01T00:00:00.000Z',
          takenBefore: '2023-08-31T23:59:59.999Z',
        }),
        authStub.admin,
      );
    });

    it('should pass takenAfter and takenBefore through for getTimeBucket', async () => {
      mocks.access.sharedSpace.checkMemberAccess.mockResolvedValue(new Set(['space-id']));
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

      await sut.getTimeBucket(authStub.admin, {
        timeBucket: '2023-08-01',
        spaceId: 'space-id',
        takenAfter: '2023-08-01T00:00:00.000Z',
        takenBefore: '2023-08-31T23:59:59.999Z',
      });

      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2023-08-01',
        expect.objectContaining({
          takenAfter: '2023-08-01T00:00:00.000Z',
          takenBefore: '2023-08-31T23:59:59.999Z',
        }),
        authStub.admin,
      );
    });

    it('should pass has-no-album through for getTimeBucket', async () => {
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

      await sut.getTimeBucket(authStub.admin, { timeBucket: '2023-08-01', isNotInAlbum: true });

      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2023-08-01',
        expect.objectContaining({ isNotInAlbum: true }),
        authStub.admin,
      );
    });

    it('should pass has-album through for getTimeBucket', async () => {
      const json = `[{ id: ['asset-id'] }]`;
      mocks.asset.getTimeBucket.mockResolvedValue({ assets: json });

      await sut.getTimeBucket(authStub.admin, { timeBucket: '2023-08-01', isInAlbum: true });

      expect(mocks.asset.getTimeBucket).toHaveBeenCalledWith(
        '2023-08-01',
        expect.objectContaining({ isInAlbum: true }),
        authStub.admin,
      );
    });
  });
});
