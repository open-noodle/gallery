import { BadRequestException, NotFoundException } from '@nestjs/common';
import { writeFile } from 'node:fs/promises';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { CacheControl } from 'src/enum.js';
import { VideoFaceService } from 'src/gallery/services/video-face.service.js';
import { VIDEO_PET_SAMPLER_VERSION } from 'src/gallery/utils/video-pets.js';
import type { VideoFaceSighting } from 'src/schema/tables/asset-face-video-frame.table.js';
import { StorageService } from 'src/services/storage.service.js';
import { ImmichStreamResponse } from 'src/utils/file.js';
import { AssetFaceFactory } from 'test/factories/asset-face.factory.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// Sightings in a 1000 x 500 frame, for removing and restoring: a box from x1 to x2, 100 to 200 px down.
const fraction = (x1: number, x2: number) => ({
  x1: x1 / 1000,
  y1: 100 / 500,
  x2: x2 / 1000,
  y2: 200 / 500,
});

const storedWith = (sightings: VideoFaceSighting[], timeSeconds = 4) => ({
  sightings,
  timeSeconds,
  imageWidth: 1000,
  imageHeight: 500,
  assetId: 'asset-1',
  originalPath: 'upload/owner/video.mp4',
  framePath: 'thumbs/owner/fa/ce/face-1.jpeg',
  trimStart: null,
  trimEnd: null,
  isPet: false,
  petSpecies: null as string | null,
});

// Two faces of one video, for moving sightings between them.
const faceA = (sightings: VideoFaceSighting[], timeSeconds = 4) => ({
  ...storedWith(sightings, timeSeconds),
  framePath: 'thumbs/owner/fa/ce/face-a.jpeg',
});

const faceB = (sightings: VideoFaceSighting[]) => ({
  ...storedWith(sightings, 9),
  framePath: 'thumbs/owner/fa/ce/face-b.jpeg',
});

describe(VideoFaceService.name, () => {
  let sut: VideoFaceService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    vi.restoreAllMocks();
    ({ sut, mocks } = newTestService(VideoFaceService));
    mocks.sharedSpace.getPersonIdsHoldingFaces.mockResolvedValue([]);
    mocks.sharedSpace.recountPersons.mockResolvedValue();
  });

  describe('onAssetDelete', () => {
    it("deletes the video's frame folder, found by its deterministic path", async () => {
      const deletePrefix = vi.fn().mockResolvedValue(undefined);
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ deletePrefix } as any);

      await sut.onAssetDelete({ assetId: 'asset-1', userId: 'owner-1' });

      expect(deletePrefix).toHaveBeenCalledWith('thumbs/owner-1/as/se/asset-1_faces/');
    });

    it('does not fail the delete when the folder cannot be removed', async () => {
      const deletePrefix = vi.fn().mockRejectedValue(new Error('denied'));
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ deletePrefix } as any);

      await expect(sut.onAssetDelete({ assetId: 'asset-1', userId: 'owner-1' })).resolves.toBeUndefined();
    });
  });

  describe('getFaceThumbnail', () => {
    const auth = AuthFactory.create();
    const face = AssetFaceFactory.create({ id: 'face-1', assetId: 'asset-1', personGroupId: null });

    const expectCropFrom = async (sourcePath: string) => {
      const ensureLocalFile = vi
        .spyOn((sut as any).backendMedia, 'ensureLocalFile')
        .mockResolvedValue({ localPath: sourcePath, cleanup: vi.fn() });
      mocks.media.decodeImage.mockResolvedValue({ width: 1920, height: 1080, [Symbol.dispose]: () => {} } as any);
      mocks.media.generateThumbnail.mockImplementation(async (_input, _options, output) => {
        await writeFile(output, Buffer.from('crop'));
      });

      const result = await sut.getFaceThumbnail(auth, 'face-1');

      expect(ensureLocalFile).toHaveBeenCalledWith(sourcePath);
      if (result instanceof ImmichStreamResponse) {
        result.stream.destroy();
      }
    };

    it('crops a sampled video face from its best frame', async () => {
      mocks.galleryPerson.getFaceByIdOnLiveAsset.mockResolvedValue(face as any);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.videoFace.getFramePath.mockResolvedValue('/data/thumbs/owner/as/se/asset-1_faces/face-1.jpeg');

      await expectCropFrom('/data/thumbs/owner/as/se/asset-1_faces/face-1.jpeg');
      expect(mocks.videoFace.getFramePath).toHaveBeenCalledWith('face-1');
    });

    it('crops a small sampled video face with its surroundings', async () => {
      const small = {
        ...face,
        imageWidth: 1920,
        imageHeight: 1080,
        boundingBoxX1: 500,
        boundingBoxY1: 300,
        boundingBoxX2: 526,
        boundingBoxY2: 330,
      };
      mocks.galleryPerson.getFaceByIdOnLiveAsset.mockResolvedValue(small as any);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.videoFace.getFramePath.mockResolvedValue('/data/thumbs/owner/as/se/asset-1_faces/face-1.jpeg');

      await expectCropFrom('/data/thumbs/owner/as/se/asset-1_faces/face-1.jpeg');

      // The 26 x 30 px face is cropped from a 65 x 75 px region around it.
      const [, options] = mocks.media.generateThumbnail.mock.calls[0];
      const crop = (options.edits as { parameters: { width: number } }[])[0].parameters;
      expect(crop.width).toBeGreaterThanOrEqual(75);
    });

    it('crops any other face from the preview, as the person-keyed crops do', async () => {
      mocks.galleryPerson.getFaceByIdOnLiveAsset.mockResolvedValue(face as any);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.videoFace.getFramePath.mockResolvedValue(undefined);
      mocks.asset.getForThumbnail.mockResolvedValue({ path: '/data/thumbs/preview.jpeg' } as any);

      await expectCropFrom('/data/thumbs/preview.jpeg');
    });

    it('requires read access to the asset', async () => {
      mocks.galleryPerson.getFaceByIdOnLiveAsset.mockResolvedValue(face as any);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

      await expect(sut.getFaceThumbnail(auth, 'face-1')).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.media.generateThumbnail).not.toHaveBeenCalled();
    });

    it('is not found for an unknown face, or one on a trashed asset', async () => {
      mocks.galleryPerson.getFaceByIdOnLiveAsset.mockRejectedValue(new Error('no result'));

      await expect(sut.getFaceThumbnail(auth, 'face-1')).rejects.toBeInstanceOf(NotFoundException);
    });
  });

  // #1363: the face suggestion review draws the face's box on this frame.
  describe('getFaceFrame', () => {
    const auth = AuthFactory.create();
    const face = AssetFaceFactory.create({ id: 'face-1', assetId: 'asset-1', personGroupId: null });
    const stored = storedWith([{ t: 4, x1: 100, y1: 100, x2: 200, y2: 200, score: 0.9 }]);
    const served = { served: true };
    let serve: ReturnType<typeof vi.spyOn>;

    beforeEach(() => {
      serve = vi.spyOn((sut as any).backendMedia, 'serveFromBackend').mockResolvedValue(served as never);
      mocks.galleryPerson.getFaceByIdOnLiveAsset.mockResolvedValue(face as any);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
    });

    it('serves the whole best frame of a sampled video face', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(stored);

      await expect(sut.getFaceFrame(auth, 'face-1')).resolves.toBe(served);
      expect(serve).toHaveBeenCalledWith(stored.framePath, 'image/jpeg', CacheControl.PrivateWithCache);
    });

    it('serves a frame inside the current trim', async () => {
      mocks.videoFace.getSightings.mockResolvedValue({ ...stored, trimStart: 2, trimEnd: 6 });

      await expect(sut.getFaceFrame(auth, 'face-1')).resolves.toBe(served);
    });

    it.each([
      { trimStart: 5, trimEnd: null },
      { trimStart: null, trimEnd: 3 },
    ])('is not found when the best frame is outside the current trim ($trimStart, $trimEnd)', async (trim) => {
      mocks.videoFace.getSightings.mockResolvedValue({ ...stored, ...trim });

      await expect(sut.getFaceFrame(auth, 'face-1')).rejects.toBeInstanceOf(NotFoundException);
      expect(serve).not.toHaveBeenCalled();
    });

    it('is not found for a face with no frame of its own', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(undefined);

      await expect(sut.getFaceFrame(auth, 'face-1')).rejects.toBeInstanceOf(NotFoundException);
    });

    it('requires view access to the asset', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      mocks.videoFace.getSightings.mockResolvedValue(stored);

      await expect(sut.getFaceFrame(auth, 'face-1')).rejects.toBeInstanceOf(BadRequestException);
      expect(serve).not.toHaveBeenCalled();
    });

    it('is not found for an unknown face, or one on a trashed asset', async () => {
      mocks.galleryPerson.getFaceByIdOnLiveAsset.mockRejectedValue(new Error('no result'));

      await expect(sut.getFaceFrame(auth, 'face-1')).rejects.toBeInstanceOf(NotFoundException);
    });
  });

  describe('getSightings', () => {
    const auth = AuthFactory.create();
    const face = AssetFaceFactory.create({ id: 'face-1', assetId: 'asset-1' });
    const box = { x1: 10, y1: 10, x2: 50, y2: 50 };

    beforeEach(() => {
      mocks.galleryPerson.getFaceByIdOnLiveAsset.mockResolvedValue(face as any);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
    });

    it("returns the face's sightings on the player timeline", async () => {
      mocks.videoFace.getSightings.mockResolvedValue({
        sightings: [
          { t: 8, score: 0.9, ...box },
          { t: 3, score: 0.6, ...box },
        ],
        timeSeconds: 8,
        imageWidth: 100,
        imageHeight: 200,
        assetId: 'asset-1',
        originalPath: '/data/library/video.mp4',
        framePath: 'thumbs/owner/fa/ce/face-1.jpeg',
        trimStart: 2,
        trimEnd: null,
        isPet: false,
        petSpecies: null,
      });

      const fraction = { x1: 0.1, y1: 0.05, x2: 0.5, y2: 0.25 };
      await expect(sut.getSightings(auth, 'face-1')).resolves.toEqual({
        sightings: [
          { time: 1, score: 0.6, isBest: false, box: fraction },
          { time: 6, score: 0.9, isBest: true, box: fraction },
        ],
      });
      expect(mocks.videoFace.getSightings).toHaveBeenCalledWith('face-1');
    });

    it('returns no sightings for a face not sampled from a video', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(undefined);

      await expect(sut.getSightings(auth, 'face-1')).resolves.toEqual({ sightings: [] });
    });

    it('requires read access to the asset', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

      await expect(sut.getSightings(auth, 'face-1')).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.videoFace.getSightings).not.toHaveBeenCalled();
    });

    it('is not found for an unknown face, or one on a trashed asset', async () => {
      mocks.galleryPerson.getFaceByIdOnLiveAsset.mockRejectedValue(new Error('no result'));

      await expect(sut.getSightings(auth, 'face-1')).rejects.toBeInstanceOf(NotFoundException);
    });
  });

  describe('getSightingThumbnail', () => {
    const auth = AuthFactory.create();
    const face = AssetFaceFactory.create({
      id: 'face-1',
      assetId: 'asset-1',
      imageWidth: 2560,
      imageHeight: 1440,
      boundingBoxX1: 1000,
      boundingBoxY1: 500,
      boundingBoxX2: 1200,
      boundingBoxY2: 700,
    });
    const stored = {
      sightings: [
        { t: 4, score: 0.9, x1: 1000, y1: 500, x2: 1200, y2: 700 },
        { t: 9.5, score: 0.7, x1: 200, y1: 100, x2: 400, y2: 300 },
      ],
      timeSeconds: 4,
      imageWidth: 2560,
      imageHeight: 1440,
      assetId: 'asset-1',
      originalPath: 'upload/owner/video.mp4',
      framePath: 'thumbs/owner/fa/ce/face-1.jpeg',
      trimStart: 1.5,
      trimEnd: null,
      isPet: false,
      petSpecies: null,
    };
    let extractFrame: ReturnType<typeof vi.fn>;

    beforeEach(() => {
      mocks.galleryPerson.getFaceByIdOnLiveAsset.mockResolvedValue(face as any);
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set(['asset-1']));
      mocks.videoFace.getSightings.mockResolvedValue(stored);
      mocks.media.probe.mockResolvedValue({ videoStreams: [{ index: 0 }] } as any);
      vi.spyOn((sut as any).backendMedia, 'getProbeInput').mockResolvedValue('https://s3.example/video.mp4?sig');
      extractFrame = vi.fn(async (_input: string, output: string) => {
        await writeFile(output, Buffer.from('frame'));
      });
      (sut as any).frames = { extractFrame };
      mocks.media.decodeImage.mockResolvedValue({ width: 2560, height: 1440, [Symbol.dispose]: () => {} } as any);
      mocks.media.generateThumbnail.mockImplementation(async (_input, _options, output) => {
        await writeFile(output, Buffer.from('crop'));
      });
    });

    it('crops the sighting from a frame extracted from the original at its stored time, read in place', async () => {
      const result = await sut.getSightingThumbnail(auth, 'face-1', 8);
      if (result instanceof ImmichStreamResponse) {
        result.stream.destroy();
      }

      expect(mocks.media.probe).toHaveBeenCalledWith('https://s3.example/video.mp4?sig');
      // 8 s on the player is 9.5 s in the original, under a trim from 1.5 s.
      expect(extractFrame).toHaveBeenCalledWith(
        'https://s3.example/video.mp4?sig',
        expect.stringMatching(/frame\.jpeg$/),
        9.5,
        expect.objectContaining({ videoStream: { index: 0 } }),
      );
      const [, options] = mocks.media.generateThumbnail.mock.calls[0];
      const crop = (options.edits as { parameters: { x: number; y: number; width: number } }[])[0].parameters;
      // The crop is around the sighting's box (200-400 x 100-300), not the face's best box.
      expect(crop.x).toBeLessThanOrEqual(200);
      expect(crop.x + crop.width).toBeGreaterThanOrEqual(400);
      expect(crop.x).toBeLessThan(1000);
    });

    it('is not found at a time with no sighting', async () => {
      await expect(sut.getSightingThumbnail(auth, 'face-1', 9.5)).rejects.toBeInstanceOf(NotFoundException);
      expect(extractFrame).not.toHaveBeenCalled();
    });

    it('is not found for a face not sampled from a video', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(undefined);

      await expect(sut.getSightingThumbnail(auth, 'face-1', 0)).rejects.toBeInstanceOf(NotFoundException);
    });

    it('requires read access to the asset', async () => {
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());

      await expect(sut.getSightingThumbnail(auth, 'face-1', 8)).rejects.toBeInstanceOf(BadRequestException);
      expect(extractFrame).not.toHaveBeenCalled();
    });
  });

  describe('removeSighting and restoreSighting', () => {
    const auth = AuthFactory.create();
    const best = { t: 4, score: 0.9, x1: 100, y1: 100, x2: 200, y2: 200 };
    const other = { t: 6, score: 0.5, x1: 300, y1: 100, x2: 400, y2: 200 };
    const nextBest = { t: 9, score: 0.8, x1: 500, y1: 100, x2: 600, y2: 200 };
    let extractFrame: ReturnType<typeof vi.fn>;
    let put: ReturnType<typeof vi.fn>;

    beforeEach(() => {
      mocks.access.person.checkFaceOwnerAccess.mockResolvedValue(new Set(['face-1']));
      mocks.videoFace.getPeopleRepresentedBy.mockResolvedValue([]);
      mocks.media.probe.mockResolvedValue({ videoStreams: [{ index: 0 }] } as any);
      vi.spyOn((sut as any).backendMedia, 'getProbeInput').mockResolvedValue('/data/upload/owner/video.mp4');
      put = vi.fn().mockResolvedValue(undefined);
      vi.spyOn((sut as any).backendMedia, 'backendFor').mockResolvedValue({ put });
      extractFrame = vi.fn(async (_input: string, output: string) => {
        await writeFile(output, Buffer.from('frame at the new best'));
      });
      (sut as any).frames = { extractFrame };
    });

    it('takes a sighting out, keeping it marked removed, and leaves the best frame alone', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(storedWith([best, other, nextBest]));

      await expect(sut.removeSighting(auth, 'face-1', 6)).resolves.toEqual({
        sightings: [
          { time: 4, score: 0.9, isBest: true, box: fraction(100, 200) },
          { time: 9, score: 0.8, isBest: false, box: fraction(500, 600) },
        ],
      });
      expect(mocks.videoFace.setSightings).toHaveBeenCalledWith(
        'face-1',
        [best, { ...other, removed: true }, nextBest],
        undefined,
      );
      expect(extractFrame).not.toHaveBeenCalled();
      expect(put).not.toHaveBeenCalled();
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('makes the highest scoring sighting left the best view when the best one goes', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(storedWith([best, other, nextBest]));
      mocks.videoFace.getPeopleRepresentedBy.mockResolvedValue([{ ownerId: 'owner-1', personGroupId: 'group-1' }]);

      const response = await sut.removeSighting(auth, 'face-1', 4);

      expect(response.sightings.map(({ time, isBest }) => [time, isBest])).toEqual([
        [6, false],
        [9, true],
      ]);
      expect(extractFrame).toHaveBeenCalledWith(
        '/data/upload/owner/video.mp4',
        expect.stringMatching(/frame\.jpeg$/),
        9,
        expect.objectContaining({ videoStream: { index: 0 } }),
      );
      expect(put).toHaveBeenCalledWith('thumbs/owner/fa/ce/face-1.jpeg', Buffer.from('frame at the new best'), {
        contentType: 'image/jpeg',
      });
      expect(mocks.videoFace.setSightings).toHaveBeenCalledWith(
        'face-1',
        [{ ...best, removed: true, wasBest: true }, other, nextBest],
        { timeSeconds: 9, box: { boundingBoxX1: 500, boundingBoxY1: 100, boundingBoxX2: 600, boundingBoxY2: 200 } },
      );
      expect(put.mock.invocationCallOrder[0]).toBeLessThan(mocks.videoFace.setSightings.mock.invocationCallOrder[0]);
      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: 'PersonGenerateThumbnail', data: { ownerId: 'owner-1', personGroupId: 'group-1' } },
      ]);
    });

    it('keeps the last sighting of a face', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(storedWith([best, { ...other, removed: true }]));

      await expect(sut.removeSighting(auth, 'face-1', 4)).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.videoFace.setSightings).not.toHaveBeenCalled();
    });

    it('is not found at a time with no sighting shown, or for a face not sampled from a video', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(storedWith([best, { ...other, removed: true }, nextBest]));
      await expect(sut.removeSighting(auth, 'face-1', 6)).rejects.toBeInstanceOf(NotFoundException);
      await expect(sut.removeSighting(auth, 'face-1', 5)).rejects.toBeInstanceOf(NotFoundException);

      mocks.videoFace.getSightings.mockResolvedValue(undefined);
      await expect(sut.removeSighting(auth, 'face-1', 4)).rejects.toBeInstanceOf(NotFoundException);
      expect(mocks.videoFace.setSightings).not.toHaveBeenCalled();
    });

    it('needs face delete access, for removing and restoring alike', async () => {
      mocks.access.person.checkFaceOwnerAccess.mockResolvedValue(new Set());

      await expect(sut.removeSighting(auth, 'face-1', 4)).rejects.toBeInstanceOf(BadRequestException);
      await expect(sut.restoreSighting(auth, 'face-1', 4)).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.videoFace.getSightings).not.toHaveBeenCalled();
    });

    it('brings a removed sighting back without touching the best view', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(storedWith([best, { ...other, removed: true }, nextBest]));

      const response = await sut.restoreSighting(auth, 'face-1', 6);

      expect(response.sightings.map(({ time }) => time)).toEqual([4, 6, 9]);
      expect(mocks.videoFace.setSightings).toHaveBeenCalledWith('face-1', [best, other, nextBest], undefined);
      expect(put).not.toHaveBeenCalled();
    });

    it('brings back a removed best view as the best view again', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(
        storedWith([{ ...best, removed: true, wasBest: true }, other, nextBest], 9),
      );

      const response = await sut.restoreSighting(auth, 'face-1', 4);

      expect(response.sightings.find(({ isBest }) => isBest)?.time).toBe(4);
      expect(extractFrame).toHaveBeenCalledWith(expect.anything(), expect.anything(), 4, expect.anything());
      expect(mocks.videoFace.setSightings).toHaveBeenCalledWith('face-1', [best, other, nextBest], {
        timeSeconds: 4,
        box: { boundingBoxX1: 100, boundingBoxY1: 100, boundingBoxX2: 200, boundingBoxY2: 200 },
      });
    });

    it('is not found when restoring a sighting that was not removed', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(storedWith([best, other]));

      await expect(sut.restoreSighting(auth, 'face-1', 6)).rejects.toBeInstanceOf(NotFoundException);
    });
  });

  describe('splitSighting', () => {
    const auth = AuthFactory.create();
    const best = { t: 4, score: 0.9, x1: 100, y1: 100, x2: 200, y2: 200 };
    const other = { t: 6, score: 0.5, x1: 300, y1: 100, x2: 400, y2: 200 };
    const nextBest = { t: 9, score: 0.8, x1: 500, y1: 100, x2: 600, y2: 200 };
    const petStored = (petSpecies: string | null) => ({
      ...storedWith([best, other, nextBest]),
      isPet: true,
      petSpecies,
    });
    let extractFrame: ReturnType<typeof vi.fn>;
    let put: ReturnType<typeof vi.fn>;

    beforeEach(() => {
      mocks.access.person.checkFaceOwnerAccess.mockResolvedValue(new Set(['face-1']));
      mocks.videoFace.getPeopleRepresentedBy.mockResolvedValue([]);
      mocks.crypto.randomUUID.mockReturnValue('new-face');
      mocks.media.probe.mockResolvedValue({ videoStreams: [{ index: 0 }] } as any);
      mocks.systemMetadata.get.mockResolvedValue({});
      vi.spyOn((sut as any).backendMedia, 'getProbeInput').mockResolvedValue('/data/upload/owner/video.mp4');
      put = vi.fn().mockResolvedValue(undefined);
      vi.spyOn((sut as any).backendMedia, 'backendFor').mockResolvedValue({ put });
      extractFrame = vi.fn(async (_input: string, output: string, t: number) => {
        await writeFile(output, Buffer.from(`frame at ${t}`));
      });
      (sut as any).frames = { extractFrame };
      mocks.machineLearning.detectFaces.mockResolvedValue({
        imageWidth: 1000,
        imageHeight: 500,
        faces: [
          { boundingBox: { x1: 700, y1: 100, x2: 800, y2: 200 }, embedding: '[0,1]', score: 0.9 },
          { boundingBox: { x1: 302, y1: 98, x2: 398, y2: 202 }, embedding: '[1,0]', score: 0.7 },
        ],
      });
    });

    it('moves the sighting into a new unassigned face with its own frame and the embedding found there', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(storedWith([best, other, nextBest]));

      const response = await sut.splitSighting(auth, 'face-1', 6);

      expect(response.faceId).toBe('new-face');
      expect(response.sightings.map(({ time }) => time)).toEqual([4, 9]);
      expect(extractFrame).toHaveBeenCalledTimes(1);
      expect(mocks.machineLearning.detectFaces).toHaveBeenCalledWith(
        expect.stringMatching(/frame\.jpeg$/),
        expect.anything(),
      );
      expect(put).toHaveBeenCalledWith('thumbs/owner/fa/ce/new-face.jpeg', Buffer.from('frame at 6'), {
        contentType: 'image/jpeg',
      });
      expect(mocks.videoFace.splitSighting).toHaveBeenCalledWith({
        faceId: 'face-1',
        sightings: [best, { ...other, removed: true }, nextBest],
        best: undefined,
        face: {
          id: 'new-face',
          assetId: 'asset-1',
          imageWidth: 1000,
          imageHeight: 500,
          boundingBoxX1: 300,
          boundingBoxY1: 100,
          boundingBoxX2: 400,
          boundingBoxY2: 200,
        },
        frame: {
          faceId: 'new-face',
          path: 'thumbs/owner/fa/ce/new-face.jpeg',
          timeSeconds: 6,
          quality: 0,
          sightings: [other],
          version: expect.any(Number),
        },
        embedding: '[1,0]',
      });
      expect(mocks.job.queueAll).not.toHaveBeenCalled();
    });

    it('promotes the next best view when the best one moves, and regenerates its person thumbnail', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(storedWith([best, other, nextBest]));
      mocks.videoFace.getPeopleRepresentedBy.mockResolvedValue([{ ownerId: 'owner-1', personGroupId: 'group-1' }]);

      const response = await sut.splitSighting(auth, 'face-1', 4);

      expect(response.sightings.find(({ isBest }) => isBest)?.time).toBe(9);
      expect(put).toHaveBeenCalledWith('thumbs/owner/fa/ce/new-face.jpeg', Buffer.from('frame at 4'), {
        contentType: 'image/jpeg',
      });
      expect(put).toHaveBeenCalledWith('thumbs/owner/fa/ce/face-1.jpeg', Buffer.from('frame at 9'), {
        contentType: 'image/jpeg',
      });
      expect(mocks.videoFace.splitSighting).toHaveBeenCalledWith(
        expect.objectContaining({
          best: {
            timeSeconds: 9,
            box: { boundingBoxX1: 500, boundingBoxY1: 100, boundingBoxX2: 600, boundingBoxY2: 200 },
          },
        }),
      );
      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: 'PersonGenerateThumbnail', data: { ownerId: 'owner-1', personGroupId: 'group-1' } },
      ]);
    });

    it('makes the face without an embedding when the detector does not find it again, or fails', async () => {
      mocks.videoFace.getSightings.mockResolvedValue(storedWith([best, other, nextBest]));
      mocks.machineLearning.detectFaces.mockResolvedValue({ imageWidth: 1000, imageHeight: 500, faces: [] });
      await sut.splitSighting(auth, 'face-1', 6);
      expect(mocks.videoFace.splitSighting).toHaveBeenLastCalledWith(expect.objectContaining({ embedding: undefined }));

      mocks.machineLearning.detectFaces.mockRejectedValue(new Error('ML down'));
      await sut.splitSighting(auth, 'face-1', 6);
      expect(mocks.videoFace.splitSighting).toHaveBeenLastCalledWith(expect.objectContaining({ embedding: undefined }));
    });

    describe('of a pet', () => {
      const petsInFrame = {
        imageWidth: 1000,
        imageHeight: 500,
        pets: [
          { boundingBox: { x1: 302, y1: 98, x2: 398, y2: 202 }, score: 0.8, label: 'cat', embedding: '[9,9]' },
          { boundingBox: { x1: 298, y1: 101, x2: 401, y2: 199 }, score: 0.8, label: 'dog', embedding: '[2,2]' },
        ],
      };

      beforeEach(() => {
        mocks.systemMetadata.get.mockResolvedValue({
          machineLearning: {
            petDetection: { enabled: true },
            petRecognition: { enabled: true, modelName: 'pet-recognition-base' },
          },
        });
        mocks.machineLearning.detectPets.mockResolvedValue(petsInFrame);
      });

      it('gives the new face a pet embedding of its species found there, never a face embedding', async () => {
        mocks.videoFace.getSightings.mockResolvedValue(petStored('dog'));

        await sut.splitSighting(auth, 'face-1', 6);

        expect(mocks.machineLearning.detectFaces).not.toHaveBeenCalled();
        expect(mocks.machineLearning.detectPets.mock.calls[0][2]).toEqual({ modelName: 'pet-recognition-base' });
        expect(mocks.videoFace.splitSighting).toHaveBeenCalledWith(
          expect.objectContaining({
            embedding: undefined,
            petEmbedding: { embedding: '[2,2]', species: 'dog' },
            frame: expect.objectContaining({ version: VIDEO_PET_SAMPLER_VERSION }),
          }),
        );
      });

      it('refuses, writing nothing, when the pet is not found again or recognition is off', async () => {
        mocks.videoFace.getSightings.mockResolvedValue(petStored('dog'));
        mocks.machineLearning.detectPets.mockResolvedValue({ ...petsInFrame, pets: [petsInFrame.pets[0]] });
        await expect(sut.splitSighting(auth, 'face-1', 6)).rejects.toBeInstanceOf(BadRequestException);

        mocks.systemMetadata.get.mockResolvedValue({ machineLearning: { petRecognition: { enabled: false } } });
        await expect(sut.splitSighting(auth, 'face-1', 6)).rejects.toBeInstanceOf(BadRequestException);

        expect(put).not.toHaveBeenCalled();
        expect(mocks.videoFace.splitSighting).not.toHaveBeenCalled();
      });

      it('refuses to split a pet grouped by species, before extracting anything', async () => {
        mocks.videoFace.getSightings.mockResolvedValue(petStored(null));

        await expect(sut.splitSighting(auth, 'face-1', 6)).rejects.toBeInstanceOf(BadRequestException);

        expect(extractFrame).not.toHaveBeenCalled();
        expect(mocks.videoFace.splitSighting).not.toHaveBeenCalled();
      });
    });

    it("keeps a face's last sighting, and is not found at a time with no sighting shown", async () => {
      mocks.videoFace.getSightings.mockResolvedValue(storedWith([best]));
      await expect(sut.splitSighting(auth, 'face-1', 4)).rejects.toBeInstanceOf(BadRequestException);

      mocks.videoFace.getSightings.mockResolvedValue(storedWith([best, other]));
      await expect(sut.splitSighting(auth, 'face-1', 5)).rejects.toBeInstanceOf(NotFoundException);
      expect(mocks.videoFace.splitSighting).not.toHaveBeenCalled();
      expect(put).not.toHaveBeenCalled();
    });

    it('needs face delete access', async () => {
      mocks.access.person.checkFaceOwnerAccess.mockResolvedValue(new Set());

      await expect(sut.splitSighting(auth, 'face-1', 6)).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.videoFace.getSightings).not.toHaveBeenCalled();
    });
  });

  describe('moveSighting and mergeFaces', () => {
    const auth = AuthFactory.create();
    const a1 = { t: 4, score: 0.9, x1: 100, y1: 100, x2: 200, y2: 200 };
    const a2 = { t: 6, score: 0.5, x1: 300, y1: 100, x2: 400, y2: 200 };
    const b1 = { t: 9, score: 0.8, x1: 500, y1: 100, x2: 600, y2: 200 };
    let put: ReturnType<typeof vi.fn>;
    let remove: ReturnType<typeof vi.fn>;

    beforeEach(() => {
      mocks.access.person.checkFaceOwnerAccess.mockImplementation((_userId, ids) => Promise.resolve(new Set(ids)));
      mocks.videoFace.getPeopleRepresentedBy.mockResolvedValue([]);
      mocks.videoFace.moveSightings.mockResolvedValue([]);
      mocks.media.probe.mockResolvedValue({ videoStreams: [{ index: 0 }] } as any);
      vi.spyOn((sut as any).backendMedia, 'getProbeInput').mockResolvedValue('/data/upload/owner/video.mp4');
      put = vi.fn().mockResolvedValue(undefined);
      remove = vi.fn().mockResolvedValue(undefined);
      vi.spyOn((sut as any).backendMedia, 'backendFor').mockResolvedValue({ put, delete: remove });
      (sut as any).frames = {
        extractFrame: vi.fn(async (_input: string, output: string, t: number) => {
          await writeFile(output, Buffer.from(`frame at ${t}`));
        }),
      };
    });

    const storedBy = (faces: Record<string, ReturnType<typeof faceA> | undefined>) =>
      mocks.videoFace.getSightings.mockImplementation((id: string) => Promise.resolve(faces[id]));

    it('moves a sighting into another face of the video, keeping both best views', async () => {
      storedBy({ 'face-a': faceA([a1, a2]), 'face-b': faceB([b1]) });

      const response = await sut.moveSighting(auth, 'face-a', { time: 6, toFaceId: 'face-b' });

      expect(response.sightings.map(({ time }) => time)).toEqual([4]);
      expect(response.targetSightings.map(({ time, isBest }) => [time, isBest])).toEqual([
        [6, false],
        [9, true],
      ]);
      expect(mocks.videoFace.moveSightings).toHaveBeenCalledWith({
        faces: [
          { faceId: 'face-b', sightings: [b1, a2], best: undefined },
          { faceId: 'face-a', sightings: [a1, { ...a2, removed: true }], best: undefined },
        ],
        faceId: 'face-b',
        deleteFaceIds: [],
      });
      expect(put).not.toHaveBeenCalled();
      expect(mocks.faceIdentity.unlinkFaces).not.toHaveBeenCalled();
    });

    it('deletes the source face when its last sighting moves, and repoints the person it showed', async () => {
      storedBy({ 'face-a': faceA([a1]), 'face-b': faceB([b1]) });
      mocks.videoFace.moveSightings.mockResolvedValue([{ ownerId: 'owner-1', personGroupId: 'group-a' }]);

      const response = await sut.moveSighting(auth, 'face-a', { time: 4, toFaceId: 'face-b' });

      expect(response.sightings).toEqual([]);
      expect(mocks.videoFace.moveSightings).toHaveBeenCalledWith({
        faces: [{ faceId: 'face-b', sightings: [b1, a1], best: undefined }],
        faceId: 'face-b',
        deleteFaceIds: ['face-a'],
      });
      expect(mocks.faceIdentity.unlinkFaces).toHaveBeenCalledWith(['face-a']);
      expect(remove).toHaveBeenCalledWith('thumbs/owner/fa/ce/face-a.jpeg');
      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: 'PersonGenerateThumbnail', data: { ownerId: 'owner-1', personGroupId: 'group-a' } },
      ]);
    });

    it('brings a moved moment back in place when it moves back, as the best view if it was that', async () => {
      storedBy({
        'face-a': faceA([{ ...a1, removed: true, wasBest: true }, a2], 6),
        'face-b': faceB([b1, a1]),
      });

      const response = await sut.moveSighting(auth, 'face-b', { time: 4, toFaceId: 'face-a' });

      expect(response.targetSightings.find(({ isBest }) => isBest)?.time).toBe(4);
      expect(put).toHaveBeenCalledWith('thumbs/owner/fa/ce/face-a.jpeg', Buffer.from('frame at 4'), {
        contentType: 'image/jpeg',
      });
      expect(mocks.videoFace.moveSightings).toHaveBeenCalledWith(
        expect.objectContaining({
          faces: [
            {
              faceId: 'face-a',
              sightings: [a1, a2],
              best: {
                timeSeconds: 4,
                box: { boundingBoxX1: 100, boundingBoxY1: 100, boundingBoxX2: 200, boundingBoxY2: 200 },
              },
            },
            { faceId: 'face-b', sightings: [b1, { ...a1, removed: true }], best: undefined },
          ],
        }),
      );
    });

    it('moves only between faces of the same video at the same frame size, with access to both', async () => {
      storedBy({ 'face-a': faceA([a1, a2]), 'face-b': { ...faceB([b1]), assetId: 'asset-2' } });
      await expect(sut.moveSighting(auth, 'face-a', { time: 6, toFaceId: 'face-b' })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      storedBy({ 'face-a': faceA([a1, a2]), 'face-b': { ...faceB([b1]), imageWidth: 640 } });
      await expect(sut.moveSighting(auth, 'face-a', { time: 6, toFaceId: 'face-b' })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      await expect(sut.moveSighting(auth, 'face-a', { time: 6, toFaceId: 'face-a' })).rejects.toBeInstanceOf(
        BadRequestException,
      );

      storedBy({ 'face-a': faceA([a1, a2]), 'face-b': undefined });
      await expect(sut.moveSighting(auth, 'face-a', { time: 6, toFaceId: 'face-b' })).rejects.toBeInstanceOf(
        NotFoundException,
      );

      mocks.access.person.checkFaceOwnerAccess.mockResolvedValue(new Set(['face-a']));
      await expect(sut.moveSighting(auth, 'face-a', { time: 6, toFaceId: 'face-b' })).rejects.toBeInstanceOf(
        BadRequestException,
      );
      expect(mocks.videoFace.moveSightings).not.toHaveBeenCalled();
    });

    it("never moves or combines a pet's moments with a person's", async () => {
      storedBy({ 'face-a': faceA([a1, a2]), 'face-b': { ...faceB([b1]), isPet: true, petSpecies: 'dog' } });

      await expect(sut.moveSighting(auth, 'face-a', { time: 6, toFaceId: 'face-b' })).rejects.toBeInstanceOf(
        BadRequestException,
      );
      await expect(sut.mergeFaces(auth, ['face-a', 'face-b'])).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.videoFace.moveSightings).not.toHaveBeenCalled();
    });

    it("moves a pet's moment to another pet of the video", async () => {
      storedBy({
        'face-a': { ...faceA([a1, a2]), isPet: true, petSpecies: 'dog' },
        'face-b': { ...faceB([b1]), isPet: true, petSpecies: null },
      });

      await sut.moveSighting(auth, 'face-a', { time: 6, toFaceId: 'face-b' });

      expect(mocks.videoFace.moveSightings).toHaveBeenCalled();
    });

    it('combines faces into the one with the most sightings, deleting the others', async () => {
      storedBy({ 'face-a': faceA([a1]), 'face-b': faceB([b1, { ...a2, t: 11 }]), 'face-c': undefined });

      const response = await sut.mergeFaces(auth, ['face-a', 'face-b', 'face-c']);

      expect(response.faceId).toBe('face-b');
      expect(response.sightings.map(({ time }) => time)).toEqual([4, 9, 11]);
      expect(mocks.videoFace.moveSightings).toHaveBeenCalledWith({
        faces: [{ faceId: 'face-b', sightings: [b1, { ...a2, t: 11 }, a1], best: undefined }],
        faceId: 'face-b',
        deleteFaceIds: ['face-a'],
      });
      expect(mocks.faceIdentity.unlinkFaces).toHaveBeenCalledWith(['face-a']);
      expect(remove).toHaveBeenCalledWith('thumbs/owner/fa/ce/face-a.jpeg');
    });

    it('needs two sampled faces of one video to combine, with access to all of them', async () => {
      storedBy({ 'face-a': faceA([a1]), 'face-b': undefined });
      await expect(sut.mergeFaces(auth, ['face-a', 'face-b'])).rejects.toBeInstanceOf(BadRequestException);
      await expect(sut.mergeFaces(auth, ['face-a', 'face-a'])).rejects.toBeInstanceOf(BadRequestException);

      storedBy({ 'face-a': faceA([a1]), 'face-b': { ...faceB([b1]), assetId: 'asset-2' } });
      await expect(sut.mergeFaces(auth, ['face-a', 'face-b'])).rejects.toBeInstanceOf(BadRequestException);

      mocks.access.person.checkFaceOwnerAccess.mockResolvedValue(new Set(['face-a']));
      await expect(sut.mergeFaces(auth, ['face-a', 'face-b'])).rejects.toBeInstanceOf(BadRequestException);
      expect(mocks.videoFace.moveSightings).not.toHaveBeenCalled();
    });
  });
});
