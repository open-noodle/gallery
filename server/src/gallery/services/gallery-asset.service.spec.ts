import { BadRequestException, NotFoundException, ServiceUnavailableException } from '@nestjs/common';
import { AssetType, CacheControl, JobName } from 'src/enum.js';
import { NEUTRAL_IMAGE_ADJUST } from 'src/gallery/dtos/image-adjust.dto.js';
import { GalleryAssetService } from 'src/gallery/services/gallery-asset.service.js';
import { Resource } from 'src/resource-paths.js';
import { ImmichStreamResponse, type ImmichMediaResponse } from 'src/utils/file.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { newUuid } from 'test/small.factory.js';
import { ServiceMocks, expectResourceEvents, newTestService } from 'test/utils.js';

const video = (overrides: Record<string, unknown> = {}) => ({
  type: AssetType.Video,
  livePhotoVideoId: null,
  originalPath: '/data/library/video.mp4',
  duration: 30_000,
  startTime: null,
  endTime: null,
  ...overrides,
});
const image = (overrides: Record<string, unknown> = {}) => ({
  type: AssetType.Image,
  livePhotoVideoId: null,
  originalPath: '/data/library/photo.jpg',
  originalFileName: 'photo.jpg',
  exifImageWidth: 1920,
  exifImageHeight: 1080,
  orientation: null,
  projectionType: null,
  ...overrides,
});
const videoStream = { videoStreams: [{}], audioStreams: [{}], format: {} } as any;

const editJob = (id: string) => ({ name: JobName.AssetEditThumbnailGeneration, data: { id } });

const picture = (id: string) => ({
  kind: 'picture' as const,
  color: '#000000',
  width: 200,
  opacity: 100,
  points: [0.5, 0.5],
  picture: id,
});

describe(GalleryAssetService.name, () => {
  let sut: GalleryAssetService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(GalleryAssetService));
    mocks.assetFavorite.addAll.mockResolvedValue(void 0);
    mocks.assetFavorite.removeAll.mockResolvedValue(void 0);
  });

  describe('updateFavorites', () => {
    it('rejects a shared-link session outright — no repository write happens (E6, §5.1)', async () => {
      const auth = AuthFactory.from().sharedLink().build();

      await expect(sut.updateFavorites(auth, { ids: ['asset-1'], isFavorite: true })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.access.asset.checkOwnerAccess).not.toHaveBeenCalled();
      expect(mocks.assetFavorite.addAll).not.toHaveBeenCalled();
      expect(mocks.assetFavorite.removeAll).not.toHaveBeenCalled();
    });

    it('requires read access to every id — denial creates no row', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

      await expect(sut.updateFavorites(auth, { ids: ['asset-1'], isFavorite: true })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      expect(mocks.assetFavorite.addAll).not.toHaveBeenCalled();
      expect(mocks.resource.send).not.toHaveBeenCalled();
    });

    it('calls addAll for the CALLER only when isFavorite is true', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1', 'asset-2']));

      await sut.updateFavorites(auth, { ids: ['asset-1', 'asset-2'], isFavorite: true });

      expect(mocks.assetFavorite.addAll).toHaveBeenCalledWith(auth.user.id, ['asset-1', 'asset-2']);
      expect(mocks.assetFavorite.removeAll).not.toHaveBeenCalled();
      expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.assets(), Resource.mapMarkers()] });
    });

    it('calls removeAll for the CALLER only when isFavorite is false', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateFavorites(auth, { ids: ['asset-1'], isFavorite: false });

      expect(mocks.assetFavorite.removeAll).toHaveBeenCalledWith(auth.user.id, ['asset-1']);
      expect(mocks.assetFavorite.addAll).not.toHaveBeenCalled();
    });

    it('favorites an asset the caller only has space-read (not owner/editor) access to (E3)', async () => {
      const auth = AuthFactory.create();
      mocks.access.spaceAsset.checkSpaceAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateFavorites(auth, { ids: ['asset-1'], isFavorite: true });

      expect(mocks.assetFavorite.addAll).toHaveBeenCalledWith(auth.user.id, ['asset-1']);
    });

    it('elevated session permission does not change WHO the write is attributed to (E7)', async () => {
      const auth = AuthFactory.from().session({ hasElevatedPermission: true }).build();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));

      await sut.updateFavorites(auth, { ids: ['asset-1'], isFavorite: true });

      // Still always the caller — elevated permission only ever widens the caller's OWN read
      // access (e.g. their own Locked assets), never lets them write on someone else's behalf.
      expect(mocks.assetFavorite.addAll).toHaveBeenCalledWith(auth.user.id, ['asset-1']);
    });
  });

  describe('getEditable (#734)', () => {
    it('S-33: returns only the editable subset', async () => {
      const auth = AuthFactory.create();
      const mine = newUuid();
      const editable = newUuid();
      const forbidden = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([mine]));
      mocks.access.spaceAsset.checkSpaceEditAccess.mockResolvedValue(new Set([editable]));

      const result = await sut.getEditable(auth, { assetIds: [mine, editable, forbidden] });

      expect(new Set(result.editableAssetIds)).toEqual(new Set([mine, editable]));
    });

    it('S-34: handles an empty request without error', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.spaceAsset.checkSpaceEditAccess.mockResolvedValue(new Set());

      await expect(sut.getEditable(auth, { assetIds: [] })).resolves.toEqual({ editableAssetIds: [] });
    });

    it('S-35: silently excludes an unknown id rather than 404ing', async () => {
      const auth = AuthFactory.create();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.access.spaceAsset.checkSpaceEditAccess.mockResolvedValue(new Set());

      await expect(sut.getEditable(auth, { assetIds: [newUuid()] })).resolves.toEqual({ editableAssetIds: [] });
    });
  });

  describe('getSpaces', () => {
    it("groups the caller's spaces by asset, keeping the assets it can read", async () => {
      const auth = AuthFactory.create();
      const [readable, unreadable, inNoSpace] = [newUuid(), newUuid(), newUuid()];
      const [family, trips] = [newUuid(), newUuid()];
      mocks.sharedSpace.getMemberSpaceIdsByAssetIds.mockResolvedValue([
        { assetId: readable, spaceId: family },
        { assetId: readable, spaceId: trips },
        { assetId: unreadable, spaceId: family },
      ]);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([readable]));

      const result = await sut.getSpaces(auth, { assetIds: [readable, unreadable, inNoSpace] });

      expect(mocks.sharedSpace.getMemberSpaceIdsByAssetIds).toHaveBeenCalledWith(auth.user.id, [
        readable,
        unreadable,
        inNoSpace,
      ]);
      expect(mocks.access.asset.checkOwnerAccess).toHaveBeenCalledWith(
        auth.user.id,
        new Set([readable, unreadable]),
        undefined,
      );
      expect(result).toEqual({ assets: [{ assetId: readable, spaceIds: [family, trips] }] });
    });

    it('checks no access when no asset is in a space', async () => {
      const auth = AuthFactory.create();
      mocks.sharedSpace.getMemberSpaceIdsByAssetIds.mockResolvedValue([]);

      await expect(sut.getSpaces(auth, { assetIds: [newUuid()] })).resolves.toEqual({ assets: [] });
      expect(mocks.access.asset.checkOwnerAccess).not.toHaveBeenCalled();
    });

    it("never lists a shared link owner's spaces", async () => {
      const auth = AuthFactory.from().sharedLink().build();

      await expect(sut.getSpaces(auth, { assetIds: [newUuid()] })).resolves.toEqual({ assets: [] });
      expect(mocks.sharedSpace.getMemberSpaceIdsByAssetIds).not.toHaveBeenCalled();
    });
  });

  describe('video trim', () => {
    let assetId: string;
    beforeEach(() => {
      assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
    });

    describe('setTrim', () => {
      it('stores the trim, marks the asset edited and queues the trim job', async () => {
        mocks.videoTrim.getForTrim.mockResolvedValue(video());
        mocks.media.probe.mockResolvedValue(videoStream);

        await expect(sut.setTrim(authStub.admin, assetId, { startTime: 5, endTime: 25 })).resolves.toEqual({
          startTime: 5,
          endTime: 25,
          originalDuration: 30,
        });

        expect(mocks.videoTrim.upsert).toHaveBeenCalledWith(assetId, 5, 25);
        expect(mocks.asset.update).toHaveBeenCalledWith({ id: assetId, isEdited: true });
        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.AssetVideoTrimGenerate,
          data: { id: assetId },
        });
      });

      it('requires edit access', async () => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

        await expect(sut.setTrim(authStub.admin, assetId, { startTime: 5, endTime: 25 })).rejects.toBeInstanceOf(
          BadRequestException,
        );
        expect(mocks.videoTrim.upsert).not.toHaveBeenCalled();
      });

      it('validates against the original duration, so a re-trim may widen an earlier trim', async () => {
        mocks.videoTrim.getForTrim.mockResolvedValue(video({ startTime: 10, endTime: 20 }));
        mocks.media.probe.mockResolvedValue(videoStream);

        await sut.setTrim(authStub.admin, assetId, { startTime: 5, endTime: 25 });

        expect(mocks.videoTrim.upsert).toHaveBeenCalledWith(assetId, 5, 25);
      });

      it('removes an existing trim when given the full range, like DELETE', async () => {
        mocks.videoTrim.getForTrim.mockResolvedValue(video({ startTime: 10, endTime: 20 }));
        mocks.videoTrim.delete.mockResolvedValue(true);

        await expect(sut.setTrim(authStub.admin, assetId, { startTime: 0, endTime: 30 })).resolves.toEqual({
          startTime: 0,
          endTime: 30,
          originalDuration: 30,
        });

        expect(mocks.media.probe).not.toHaveBeenCalled();
        expect(mocks.videoTrim.upsert).not.toHaveBeenCalled();
        expect(mocks.videoTrim.delete).toHaveBeenCalledWith(assetId);
        expect(mocks.asset.update).toHaveBeenCalledWith({ id: assetId, isEdited: false });
        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.AssetVideoTrimGenerate,
          data: { id: assetId },
        });
      });

      it.each([
        ['an image', video({ type: AssetType.Image }), 'Trim is only supported for video assets'],
        ['a live photo', video({ livePhotoVideoId: newUuid() }), 'Trimming live photos is not supported'],
        [
          'an external library video',
          video({ originalPath: '/mnt/external/video.mp4' }),
          'Video trimming is not available for external library videos',
        ],
        ['a video without a duration', video({ duration: null }), 'Video duration is not available'],
        ['a video under 2 seconds', video({ duration: 1500 }), 'Video is too short to trim (minimum 2 seconds)'],
      ])('rejects %s', async (_, asset, message) => {
        mocks.videoTrim.getForTrim.mockResolvedValue(asset);

        await expect(sut.setTrim(authStub.admin, assetId, { startTime: 0, endTime: 1 })).rejects.toThrow(message);
        expect(mocks.media.probe).not.toHaveBeenCalled();
        expect(mocks.videoTrim.upsert).not.toHaveBeenCalled();
      });

      it('rejects an end time past the original duration', async () => {
        mocks.videoTrim.getForTrim.mockResolvedValue(video());

        await expect(sut.setTrim(authStub.admin, assetId, { startTime: 0, endTime: 60 })).rejects.toThrow(
          'End time exceeds video duration',
        );
      });

      it('rejects a first trim that keeps the whole video', async () => {
        mocks.videoTrim.getForTrim.mockResolvedValue(video());

        await expect(sut.setTrim(authStub.admin, assetId, { startTime: 0, endTime: 30 })).rejects.toThrow(
          'Trim must actually remove content',
        );
      });

      it('rejects an audio-only file', async () => {
        mocks.videoTrim.getForTrim.mockResolvedValue(video({ duration: 180_000 }));
        mocks.media.probe.mockResolvedValue({ videoStreams: [], audioStreams: [{}], format: {} } as any);

        await expect(sut.setTrim(authStub.admin, assetId, { startTime: 10, endTime: 60 })).rejects.toThrow(
          'Cannot trim audio-only files',
        );
      });

      it('probes a disk video by its path, without presigning', async () => {
        mocks.videoTrim.getForTrim.mockResolvedValue(video());
        mocks.media.probe.mockResolvedValue(videoStream);

        await sut.setTrim(authStub.admin, assetId, { startTime: 5, endTime: 25 });

        expect(mocks.media.probe).toHaveBeenCalledWith('/data/library/video.mp4');
      });

      it('probes an S3 video through a presigned url', async () => {
        const getReadableUrl = vi.fn().mockResolvedValue('https://bucket.s3/key?X-Amz-Signature=abc');
        const { StorageService } = await import('src/services/storage.service.js');
        vi.spyOn(StorageService, 'backendFor').mockReturnValue({ getReadableUrl } as any);
        mocks.videoTrim.getForTrim.mockResolvedValue(video({ originalPath: 'upload/admin/ab/cd/video.mp4' }));
        mocks.media.probe.mockResolvedValue(videoStream);

        await sut.setTrim(authStub.admin, assetId, { startTime: 5, endTime: 25 });

        expect(getReadableUrl).toHaveBeenCalledWith('upload/admin/ab/cd/video.mp4');
        expect(mocks.media.probe).toHaveBeenCalledWith('https://bucket.s3/key?X-Amz-Signature=abc');
        vi.restoreAllMocks();
      });

      it('never surfaces the presigned url when the probe fails', async () => {
        const getReadableUrl = vi.fn().mockResolvedValue('https://bucket.s3/key?X-Amz-Signature=SECRET');
        const { StorageService } = await import('src/services/storage.service.js');
        vi.spyOn(StorageService, 'backendFor').mockReturnValue({ getReadableUrl } as any);
        mocks.videoTrim.getForTrim.mockResolvedValue(video({ originalPath: 'upload/admin/ab/cd/video.mp4' }));
        mocks.media.probe.mockRejectedValue(new Error('https://bucket.s3/key?X-Amz-Signature=SECRET: Invalid data'));

        const error = await sut
          .setTrim(authStub.admin, assetId, { startTime: 5, endTime: 25 })
          .catch((error_: unknown) => error_);

        expect(error).toBeInstanceOf(BadRequestException);
        expect((error as Error).message).not.toContain('X-Amz-Signature');
        expect(mocks.logger.error).not.toHaveBeenCalledWith(expect.stringContaining('X-Amz-Signature'));
        vi.restoreAllMocks();
      });

      it('logs a cross-owner trim as a space edit', async () => {
        const auth = AuthFactory.create();
        const spaceId = newUuid();
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
        mocks.access.spaceAsset.checkSpaceEditAccess.mockResolvedValue(new Set([assetId]));
        mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue({ spaceId } as any);
        mocks.videoTrim.getForTrim.mockResolvedValue(video());
        mocks.media.probe.mockResolvedValue(videoStream);

        await sut.setTrim(auth, assetId, { startTime: 5, endTime: 25 });

        expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
          expect.objectContaining({ spaceId, userId: auth.user.id, data: { count: 1, assetIds: [assetId] } }),
        );
      });
    });

    describe('getTrim', () => {
      it('returns the kept range and the original length in seconds', async () => {
        mocks.videoTrim.getForTrim.mockResolvedValue(video({ startTime: 5, endTime: 25 }));

        await expect(sut.getTrim(authStub.admin, assetId)).resolves.toEqual({
          startTime: 5,
          endTime: 25,
          originalDuration: 30,
        });
      });

      it('responds not found for an untrimmed video', async () => {
        mocks.videoTrim.getForTrim.mockResolvedValue(video());

        await expect(sut.getTrim(authStub.admin, assetId)).rejects.toBeInstanceOf(NotFoundException);
      });
    });

    describe('removeTrim', () => {
      it('deletes the trim, clears isEdited and queues the trim job', async () => {
        mocks.videoTrim.delete.mockResolvedValue(true);

        await sut.removeTrim(authStub.admin, assetId);

        expect(mocks.videoTrim.delete).toHaveBeenCalledWith(assetId);
        expect(mocks.asset.update).toHaveBeenCalledWith({ id: assetId, isEdited: false });
        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.AssetVideoTrimGenerate,
          data: { id: assetId },
        });
      });

      it('leaves isEdited alone when the video was not trimmed', async () => {
        mocks.videoTrim.delete.mockResolvedValue(false);

        await sut.removeTrim(authStub.admin, assetId);

        expect(mocks.asset.update).not.toHaveBeenCalled();
        expect(mocks.job.queue).toHaveBeenCalled();
      });

      it('requires edit-delete access', async () => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

        await expect(sut.removeTrim(authStub.admin, assetId)).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.videoTrim.delete).not.toHaveBeenCalled();
      });
    });
  });

  describe('image adjust', () => {
    let assetId: string;
    const adjust = { ...NEUTRAL_IMAGE_ADJUST, exposure: 20, contrast: -10, invert: true };

    beforeEach(() => {
      assetId = newUuid();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([assetId]));
    });

    describe('markup', () => {
      const PNG = 'iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAD0In+KAAAAD0lEQVR4nGP4z8AARAwMAAz8Af9c/RSVAAAAAElFTkSuQmCC';
      const marks = [
        { kind: 'arrow' as const, color: '#ff0000', width: 8, opacity: 100, points: [0.1, 0.2, 0.5, 0.6] },
      ];

      it('stores a drawing and queues the edit job, without touching the colours or asset_edit', async () => {
        mocks.asset.getForEdit.mockResolvedValue(image());

        await expect(sut.setMarkup(authStub.admin, assetId, { marks, ink: PNG })).resolves.toEqual({ marks });

        expect(mocks.imageAdjust.upsertMarkup).toHaveBeenCalledWith(
          assetId,
          { marks, highlight: null, ink: Buffer.from(PNG, 'base64') },
          {},
        );
        expect(mocks.imageAdjust.upsert).not.toHaveBeenCalled();
        expect(mocks.assetEdit.replaceAll).not.toHaveBeenCalled();
        expect(mocks.job.queue).toHaveBeenCalledExactlyOnceWith(editJob(assetId));
      });

      it('removes the drawing when there are no marks, like DELETE', async () => {
        mocks.imageAdjust.deleteMarkup.mockResolvedValue(true);

        await expect(sut.setMarkup(authStub.admin, assetId, { marks: [] })).resolves.toEqual({ marks: [] });

        expect(mocks.imageAdjust.upsertMarkup).not.toHaveBeenCalled();
        expect(mocks.imageAdjust.deleteMarkup).toHaveBeenCalledWith(assetId);
        expect(mocks.job.queue).toHaveBeenCalledExactlyOnceWith(editJob(assetId));
      });

      it('returns the marks without their pictures', async () => {
        mocks.imageAdjust.getMarks.mockResolvedValue({ marks, pictures: {} });

        await expect(sut.getMarkup(authStub.admin, assetId)).resolves.toEqual({ marks });
      });

      describe('stickers of your own', () => {
        const mine = newUuid();
        const kept = newUuid();

        beforeEach(() => {
          mocks.asset.getForEdit.mockResolvedValue(image());
        });

        it('keeps a copy with the photo', async () => {
          mocks.imageAdjust.getMarks.mockResolvedValue({ marks: [], pictures: {} });
          mocks.imageAdjust.getStickerPictures.mockResolvedValue([{ id: mine, picture: Buffer.from('mine') }]);

          await expect(
            sut.setMarkup(authStub.admin, assetId, { marks: [picture(mine), picture(mine)], ink: PNG }),
          ).resolves.toEqual({
            marks: [picture(mine), picture(mine)],
            pictures: [{ id: mine, data: Buffer.from('mine').toString('base64') }],
          });

          expect(mocks.imageAdjust.getStickerPictures).toHaveBeenCalledExactlyOnceWith(authStub.admin.user.id, [mine]);
          expect(mocks.imageAdjust.upsertMarkup).toHaveBeenCalledExactlyOnceWith(assetId, expect.anything(), {
            [mine]: Buffer.from('mine').toString('base64'),
          });
        });

        it('keeps those already on the photo, also after they were deleted, and drops those taken off', async () => {
          mocks.imageAdjust.getMarks.mockResolvedValue({
            marks: [],
            pictures: { [kept]: 'a2VwdA==', gone: 'Z29uZQ==' },
          });

          await sut.setMarkup(authStub.admin, assetId, { marks: [picture(kept)], ink: PNG });

          expect(mocks.imageAdjust.getStickerPictures).not.toHaveBeenCalled();
          expect(mocks.imageAdjust.upsertMarkup).toHaveBeenCalledExactlyOnceWith(assetId, expect.anything(), {
            [kept]: 'a2VwdA==',
          });
        });

        it("refuses someone else's, and stores nothing", async () => {
          mocks.imageAdjust.getMarks.mockResolvedValue({ marks: [], pictures: {} });
          mocks.imageAdjust.getStickerPictures.mockResolvedValue([]);

          await expect(sut.setMarkup(authStub.admin, assetId, { marks: [picture(mine)], ink: PNG })).rejects.toThrow(
            'Sticker not found',
          );
          expect(mocks.imageAdjust.upsertMarkup).not.toHaveBeenCalled();
          expect(mocks.job.queue).not.toHaveBeenCalled();
        });

        it('takes at most 20 different ones', async () => {
          const many = Array.from({ length: 21 }, () => picture(newUuid()));
          await expect(sut.setMarkup(authStub.admin, assetId, { marks: many, ink: PNG })).rejects.toThrow('at most 20');
        });
      });

      describe('getMarkupFaces', () => {
        const box = { x1: 100, y1: 100, x2: 300, y2: 300 };

        beforeEach(() => {
          mocks.asset.getForEdit.mockResolvedValue(image());
        });

        it('returns the eyes the machine learning server found, the largest face first', async () => {
          mocks.imageAdjust.getOriginalPreview.mockResolvedValue('/preview.jpg');
          mocks.machineLearning.detectFaces.mockResolvedValue({
            imageWidth: 1000,
            imageHeight: 500,
            faces: [
              { boundingBox: { x1: 0, y1: 0, x2: 50, y2: 50 }, embedding: '[]', score: 0.9 },
              {
                boundingBox: box,
                embedding: '[]',
                score: 0.8,
                landmarks: [
                  [150, 180],
                  [250, 190],
                  [0, 0],
                ],
              },
            ],
          } as never);

          const { faces } = await sut.getMarkupFaces(authStub.admin, assetId);

          expect(faces).toHaveLength(2);
          expect(faces[0].eyes).toEqual([0.15, 0.36, 0.25, 0.38]);
          // A server from before the lenses sends no landmarks: guessed from the box.
          expect(faces[1].eyes.map((value) => Number(value.toFixed(3)))).toEqual([0.015, 0.042, 0.035, 0.042]);
          expect(mocks.machineLearning.detectFaces).toHaveBeenCalledExactlyOnceWith('/preview.jpg', expect.anything());
        });

        it('finds nothing while facial recognition is off, and asks nobody', async () => {
          mocks.systemMetadata.get.mockResolvedValue({ machineLearning: { facialRecognition: { enabled: false } } });

          await expect(sut.getMarkupFaces(authStub.admin, assetId)).resolves.toEqual({ faces: [] });
          expect(mocks.machineLearning.detectFaces).not.toHaveBeenCalled();
        });

        it('finds nothing in a photo without a preview yet', async () => {
          mocks.imageAdjust.getOriginalPreview.mockResolvedValue(void 0);

          await expect(sut.getMarkupFaces(authStub.admin, assetId)).resolves.toEqual({ faces: [] });
        });

        it('says so when the machine learning server cannot be reached', async () => {
          mocks.imageAdjust.getOriginalPreview.mockResolvedValue('/preview.jpg');
          mocks.machineLearning.detectFaces.mockRejectedValue(new Error('down'));

          await expect(sut.getMarkupFaces(authStub.admin, assetId)).rejects.toThrow('Could not look for faces');
        });

        it('needs edit access, not only read', async () => {
          mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

          await expect(sut.getMarkupFaces(authStub.admin, assetId)).rejects.toThrow('asset.edit.create');
          expect(mocks.machineLearning.detectFaces).not.toHaveBeenCalled();
        });
      });

      it('refuses a video, as the editor does', async () => {
        mocks.asset.getForEdit.mockResolvedValue({ ...image(), type: AssetType.Video });

        await expect(sut.setMarkup(authStub.admin, assetId, { marks, ink: PNG })).rejects.toThrow('Only images');
        expect(mocks.imageAdjust.upsertMarkup).not.toHaveBeenCalled();
      });

      it('needs the same access as an adjustment', async () => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

        await expect(sut.getMarkup(authStub.admin, assetId)).rejects.toThrow('asset.read');
        await expect(sut.setMarkup(authStub.admin, assetId, { marks, ink: PNG })).rejects.toThrow('asset.edit.create');
        await expect(sut.removeMarkup(authStub.admin, assetId)).rejects.toThrow('asset.edit.delete');
        expect(mocks.imageAdjust.getMarks).not.toHaveBeenCalled();
        expect(mocks.imageAdjust.upsertMarkup).not.toHaveBeenCalled();
        expect(mocks.imageAdjust.deleteMarkup).not.toHaveBeenCalled();
      });
    });

    describe('getAdjust', () => {
      it('returns the stored adjustment', async () => {
        mocks.imageAdjust.get.mockResolvedValue(adjust);

        await expect(sut.getAdjust(authStub.admin, assetId)).resolves.toEqual(adjust);
      });

      it('returns neutral values for an unadjusted image', async () => {
        mocks.imageAdjust.get.mockResolvedValue(void 0);

        await expect(sut.getAdjust(authStub.admin, assetId)).resolves.toEqual(NEUTRAL_IMAGE_ADJUST);
      });

      it('requires read access', async () => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

        await expect(sut.getAdjust(authStub.admin, assetId)).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.imageAdjust.get).not.toHaveBeenCalled();
      });
    });

    describe('setAdjust', () => {
      it('stores the adjustment and queues the edit job, without touching asset_edit', async () => {
        mocks.asset.getForEdit.mockResolvedValue(image());

        await expect(sut.setAdjust(authStub.admin, assetId, adjust)).resolves.toEqual(adjust);

        expect(mocks.imageAdjust.upsert).toHaveBeenCalledWith(assetId, adjust);
        expect(mocks.assetEdit.replaceAll).not.toHaveBeenCalled();
        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.AssetEditThumbnailGeneration,
          data: { id: assetId },
        });
      });

      it('removes the adjustment when every value is neutral, like DELETE', async () => {
        mocks.imageAdjust.delete.mockResolvedValue(true);

        await expect(
          sut.setAdjust(authStub.admin, assetId, { exposure: 0, contrast: 0, saturation: 0, invert: false }),
        ).resolves.toEqual(NEUTRAL_IMAGE_ADJUST);

        expect(mocks.imageAdjust.upsert).not.toHaveBeenCalled();
        expect(mocks.imageAdjust.delete).toHaveBeenCalledWith(assetId);
        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.AssetEditThumbnailGeneration,
          data: { id: assetId },
        });
      });

      it('keeps the newer values an installed app does not know', async () => {
        mocks.asset.getForEdit.mockResolvedValue(image());
        mocks.imageAdjust.get.mockResolvedValue({ ...adjust, warmth: 30, vignette: 20 });
        const sent = { exposure: 5, contrast: 0, saturation: 0, invert: false };

        await sut.setAdjust(authStub.admin, assetId, sent);

        const stored = { ...NEUTRAL_IMAGE_ADJUST, ...sent, warmth: 30, vignette: 20 };
        expect(mocks.imageAdjust.upsert).toHaveBeenCalledWith(assetId, stored);
      });

      it('keeps a look when an installed app sets its own values back to zero', async () => {
        mocks.asset.getForEdit.mockResolvedValue(image());
        mocks.imageAdjust.get.mockResolvedValue({ ...adjust, fade: 40 });

        await sut.setAdjust(authStub.admin, assetId, { exposure: 0, contrast: 0, saturation: 0, invert: false });

        expect(mocks.imageAdjust.delete).not.toHaveBeenCalled();
        expect(mocks.imageAdjust.upsert).toHaveBeenCalledWith(assetId, { ...NEUTRAL_IMAGE_ADJUST, fade: 40 });
      });

      it('removes a look when the web editor sends every value as zero', async () => {
        mocks.imageAdjust.get.mockResolvedValue({ ...adjust, fade: 40 });
        mocks.imageAdjust.delete.mockResolvedValue(true);

        await sut.setAdjust(authStub.admin, assetId, { ...NEUTRAL_IMAGE_ADJUST });

        expect(mocks.imageAdjust.delete).toHaveBeenCalledWith(assetId);
        expect(mocks.imageAdjust.upsert).not.toHaveBeenCalled();
      });

      it('requires edit access', async () => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

        await expect(sut.setAdjust(authStub.admin, assetId, adjust)).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.imageAdjust.upsert).not.toHaveBeenCalled();
      });

      it.each([
        { label: 'a missing asset', asset: undefined, message: 'Asset not found' },
        { label: 'a video', asset: image({ type: AssetType.Video }), message: 'Only images can be adjusted' },
        { label: 'a live photo', asset: image({ livePhotoVideoId: newUuid() }), message: 'live photos' },
        { label: 'a panorama', asset: image({ projectionType: 'EQUIRECTANGULAR' }), message: 'panorama' },
        { label: 'a GIF', asset: image({ originalPath: '/data/a.GIF' }), message: 'GIF or SVG' },
        { label: 'an SVG', asset: image({ originalPath: '/data/a.svg' }), message: 'GIF or SVG' },
      ])('rejects $label, as Immich rejects editing it', async ({ asset, message }) => {
        mocks.asset.getForEdit.mockResolvedValue(asset as any);

        await expect(sut.setAdjust(authStub.admin, assetId, adjust)).rejects.toThrow(message);
        expect(mocks.imageAdjust.upsert).not.toHaveBeenCalled();
        expect(mocks.job.queue).not.toHaveBeenCalled();
      });

      it('logs a cross-owner adjustment as a space edit', async () => {
        const auth = AuthFactory.create();
        const spaceId = newUuid();
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
        mocks.access.spaceAsset.checkSpaceEditAccess.mockResolvedValue(new Set([assetId]));
        mocks.sharedSpace.findSpaceForAssetAndUser.mockResolvedValue({ spaceId } as any);
        mocks.asset.getForEdit.mockResolvedValue(image());

        await sut.setAdjust(auth, assetId, adjust);

        expect(mocks.sharedSpace.logActivity).toHaveBeenCalledWith(
          expect.objectContaining({ spaceId, userId: auth.user.id, data: { count: 1, assetIds: [assetId] } }),
        );
      });
    });

    describe('a portrait', () => {
      const map = Buffer.from('a depth map');
      const blurred = { ...NEUTRAL_IMAGE_ADJUST, blur: 60, focus: 88 };
      const enabled = {
        machineLearning: { enabled: true, spatialScene: { enabled: true, modelName: 'depth-model' } },
      };

      const read = async (response: ImmichMediaResponse) => {
        expect(response).toBeInstanceOf(ImmichStreamResponse);
        const { stream, length, contentType, cacheControl } = response as ImmichStreamResponse;
        const chunks = await Array.fromAsync<Buffer>(stream);
        return { body: Buffer.concat(chunks), length, contentType, cacheControl };
      };

      beforeEach(() => {
        mocks.asset.getForEdit.mockResolvedValue(image());
        mocks.systemMetadata.get.mockResolvedValue(enabled);
      });

      it('answers the kept depth map itself, also while Spatial Scene is off', async () => {
        mocks.systemMetadata.get.mockResolvedValue({ machineLearning: { enabled: false } });
        mocks.imageAdjust.getDepthMap.mockResolvedValue(map);

        await expect(sut.getAdjustDepth(authStub.admin, assetId).then(read)).resolves.toEqual({
          body: map,
          length: map.length,
          contentType: 'image/png',
          cacheControl: CacheControl.PrivateWithoutCache,
        });
        expect(mocks.machineLearning.estimateDepth).not.toHaveBeenCalled();
      });

      it('makes a map of the photo without its edits, once, and keeps it', async () => {
        mocks.imageAdjust.getOriginalPreview.mockResolvedValue('/data/preview.jpeg');
        mocks.machineLearning.estimateDepth.mockResolvedValue({ depth: map.toString('base64') } as any);

        const { body } = await read(await sut.getAdjustDepth(authStub.admin, assetId));

        expect(body).toEqual(map);
        expect(mocks.machineLearning.estimateDepth).toHaveBeenCalledWith('/data/preview.jpeg', {
          modelName: 'depth-model',
        });
        expect(mocks.imageAdjust.addDepthMap).toHaveBeenCalledWith(assetId, map);
      });

      it('needs the right to edit the photo, not only to see it', async () => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
        mocks.access.asset.checkAlbumAccess.mockResolvedValue(new Set([assetId]));
        mocks.access.asset.checkPartnerAccess.mockResolvedValue(new Set([assetId]));

        await expect(sut.getAdjustDepth(authStub.admin, assetId)).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.imageAdjust.getDepthMap).not.toHaveBeenCalled();
      });

      it('says so when a map cannot be made', async () => {
        mocks.imageAdjust.getOriginalPreview.mockResolvedValue(void 0);
        await expect(sut.getAdjustDepth(authStub.admin, assetId)).rejects.toBeInstanceOf(NotFoundException);

        mocks.imageAdjust.getOriginalPreview.mockResolvedValue('/data/preview.jpeg');
        mocks.machineLearning.estimateDepth.mockRejectedValue(new Error('no answer'));
        await expect(sut.getAdjustDepth(authStub.admin, assetId)).rejects.toBeInstanceOf(ServiceUnavailableException);

        mocks.asset.getForEdit.mockResolvedValue(image({ type: AssetType.Video }));
        await expect(sut.getAdjustDepth(authStub.admin, assetId)).rejects.toThrow('Only images can be adjusted');
        expect(mocks.imageAdjust.addDepthMap).not.toHaveBeenCalled();
      });

      it.each([{ enabled: false }, { enabled: true, spatialScene: { enabled: false } }])(
        'makes no map while Spatial Scene is off: %j',
        async (machineLearning) => {
          mocks.systemMetadata.get.mockResolvedValue({ machineLearning });
          mocks.imageAdjust.getOriginalPreview.mockResolvedValue('/data/preview.jpeg');

          await expect(sut.getAdjustDepth(authStub.admin, assetId)).rejects.toThrow('Spatial Scene is disabled');
          expect(mocks.machineLearning.estimateDepth).not.toHaveBeenCalled();
        },
      );

      it('is stored only for a photo with a depth map', async () => {
        await expect(sut.setAdjust(authStub.admin, assetId, blurred)).rejects.toThrow('needs the depth map');
        expect(mocks.imageAdjust.upsert).not.toHaveBeenCalled();
        expect(mocks.job.queue).not.toHaveBeenCalled();

        mocks.imageAdjust.getDepthMap.mockResolvedValue(map);
        await expect(sut.setAdjust(authStub.admin, assetId, blurred)).resolves.toEqual(blurred);
        expect(mocks.imageAdjust.upsert).toHaveBeenCalledWith(assetId, blurred);
      });

      it('stays when an app that does not know it changes the exposure', async () => {
        mocks.imageAdjust.get.mockResolvedValue(blurred);
        mocks.imageAdjust.getDepthMap.mockResolvedValue(map);

        await sut.setAdjust(authStub.admin, assetId, { exposure: 10, contrast: 0, saturation: 0, invert: false });

        expect(mocks.imageAdjust.upsert).toHaveBeenCalledWith(assetId, { ...blurred, exposure: 10 });
      });

      it('is no edit without a blur or a light', async () => {
        mocks.imageAdjust.delete.mockResolvedValue(true);

        await expect(
          sut.setAdjust(authStub.admin, assetId, { ...blurred, blur: 0, light: 'studio' as any, lightX: 0.2 }),
        ).resolves.toEqual(NEUTRAL_IMAGE_ADJUST);

        expect(mocks.imageAdjust.delete).toHaveBeenCalledWith(assetId);
        expect(mocks.imageAdjust.upsert).not.toHaveBeenCalled();
      });
    });

    describe('removeAdjust', () => {
      it('deletes the adjustment and queues the edit job', async () => {
        mocks.imageAdjust.delete.mockResolvedValue(true);

        await sut.removeAdjust(authStub.admin, assetId);

        expect(mocks.imageAdjust.delete).toHaveBeenCalledWith(assetId);
        expect(mocks.assetEdit.replaceAll).not.toHaveBeenCalled();
        expect(mocks.job.queue).toHaveBeenCalledWith({
          name: JobName.AssetEditThumbnailGeneration,
          data: { id: assetId },
        });
      });

      it('requires edit-delete access', async () => {
        mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

        await expect(sut.removeAdjust(authStub.admin, assetId)).rejects.toBeInstanceOf(BadRequestException);
        expect(mocks.imageAdjust.delete).not.toHaveBeenCalled();
      });
    });
  });
});
