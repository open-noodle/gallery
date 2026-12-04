import { SystemConfig, defaults } from 'src/dtos/config.dto.js';
import { AssetFileType, AssetType, AssetVisibility, ImmichWorker, JobName, JobStatus } from 'src/enum.js';
import { SmartInfoService } from 'src/services/smart-info.service.js';
import type { VideoInfo } from 'src/types.js';
import { getCLIPModelInfo } from 'src/utils/misc.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { systemConfigStub } from 'test/fixtures/system-config.stub.js';
import { ServiceMocks, makeStream, newTestService } from 'test/utils.js';

const probeStub = (duration: number): VideoInfo => ({
  format: { formatName: 'mov,mp4', formatLongName: 'QuickTime / MOV', duration, bitrate: 0, isFragmented: false },
  videoStreams: [],
  audioStreams: [],
});

describe(SmartInfoService.name, () => {
  let sut: SmartInfoService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(SmartInfoService));

    mocks.asset.getByIds.mockResolvedValue([AssetFactory.create()]);
    mocks.config.getWorker.mockReturnValue(ImmichWorker.Microservices);
  });

  it('should work', () => {
    expect(sut).toBeDefined();
  });

  describe('onConfigValidateEvent', () => {
    it('should allow a valid model', () => {
      expect(() =>
        sut.onConfigValidate({
          newConfig: { machineLearning: { clip: { modelName: 'ViT-B-16__openai' } } } as SystemConfig,
          oldConfig: {} as SystemConfig,
        }),
      ).not.toThrow();
    });

    it('should allow including organization', () => {
      expect(() =>
        sut.onConfigValidate({
          newConfig: { machineLearning: { clip: { modelName: 'immich-app/ViT-B-16__openai' } } } as SystemConfig,
          oldConfig: {} as SystemConfig,
        }),
      ).not.toThrow();
    });

    it('should fail for an unsupported model', () => {
      expect(() =>
        sut.onConfigValidate({
          newConfig: { machineLearning: { clip: { modelName: 'test-model' } } } as SystemConfig,
          oldConfig: {} as SystemConfig,
        }),
      ).toThrow('Unknown CLIP model: test-model');
    });
  });

  describe('onConfigInit', () => {
    it('should return if machine learning is disabled', async () => {
      await sut.onConfigInit({ newConfig: systemConfigStub.machineLearningDisabled as SystemConfig });

      expect(mocks.database.getDimensionSize).not.toHaveBeenCalled();
      expect(mocks.database.setDimensionSize).not.toHaveBeenCalled();
      expect(mocks.database.deleteAllSearchEmbeddings).not.toHaveBeenCalled();
    });

    it('should return if model and DB dimension size are equal', async () => {
      mocks.database.getDimensionSize.mockResolvedValue(512);

      await sut.onConfigInit({ newConfig: systemConfigStub.machineLearningEnabled as SystemConfig });

      expect(mocks.database.getDimensionSize).toHaveBeenCalledTimes(1);
      expect(mocks.database.setDimensionSize).not.toHaveBeenCalled();
      expect(mocks.database.deleteAllSearchEmbeddings).not.toHaveBeenCalled();
    });

    it('should update DB dimension size if model and DB have different values', async () => {
      mocks.database.getDimensionSize.mockResolvedValue(768);

      await sut.onConfigInit({ newConfig: systemConfigStub.machineLearningEnabled as SystemConfig });

      expect(mocks.database.getDimensionSize).toHaveBeenCalledTimes(1);
      expect(mocks.database.setDimensionSize).toHaveBeenCalledWith(512);
    });
  });

  describe('onConfigUpdateEvent', () => {
    it('should return if machine learning is disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.machineLearningDisabled);

      await sut.onConfigUpdate({
        newConfig: systemConfigStub.machineLearningDisabled as SystemConfig,
        oldConfig: systemConfigStub.machineLearningDisabled as SystemConfig,
      });

      expect(mocks.systemMetadata.get).not.toHaveBeenCalled();
      expect(mocks.database.getDimensionSize).not.toHaveBeenCalled();
      expect(mocks.database.setDimensionSize).not.toHaveBeenCalled();
      expect(mocks.database.deleteAllSearchEmbeddings).not.toHaveBeenCalled();
    });

    it('should return if model and DB dimension size are equal', async () => {
      mocks.database.getDimensionSize.mockResolvedValue(512);

      await sut.onConfigUpdate({
        newConfig: {
          machineLearning: { clip: { modelName: 'ViT-B-16__openai', enabled: true }, enabled: true },
        } as SystemConfig,
        oldConfig: {
          machineLearning: { clip: { modelName: 'ViT-B-16__openai', enabled: true }, enabled: true },
        } as SystemConfig,
      });

      expect(mocks.database.getDimensionSize).toHaveBeenCalledTimes(1);
      expect(mocks.database.setDimensionSize).not.toHaveBeenCalled();
      expect(mocks.database.deleteAllSearchEmbeddings).not.toHaveBeenCalled();
    });

    it('should update DB dimension size if model and DB have different values', async () => {
      mocks.database.getDimensionSize.mockResolvedValue(512);

      await sut.onConfigUpdate({
        newConfig: {
          machineLearning: { clip: { modelName: 'ViT-L-14-quickgelu__dfn2b', enabled: true }, enabled: true },
        } as SystemConfig,
        oldConfig: {
          machineLearning: { clip: { modelName: 'ViT-B-16__openai', enabled: true }, enabled: true },
        } as SystemConfig,
      });

      expect(mocks.database.getDimensionSize).toHaveBeenCalledTimes(1);
      expect(mocks.database.setDimensionSize).toHaveBeenCalledWith(768);
    });

    it('should clear embeddings if old and new models are different', async () => {
      mocks.database.getDimensionSize.mockResolvedValue(512);

      await sut.onConfigUpdate({
        newConfig: {
          machineLearning: { clip: { modelName: 'ViT-B-32__openai', enabled: true }, enabled: true },
        } as SystemConfig,
        oldConfig: {
          machineLearning: { clip: { modelName: 'ViT-B-16__openai', enabled: true }, enabled: true },
        } as SystemConfig,
      });

      expect(mocks.database.deleteAllSearchEmbeddings).toHaveBeenCalled();
      expect(mocks.database.getDimensionSize).toHaveBeenCalledTimes(1);
      expect(mocks.database.setDimensionSize).not.toHaveBeenCalled();
    });
  });

  describe('handleQueueEncodeClip', () => {
    it('should do nothing if machine learning is disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.machineLearningDisabled);

      await sut.handleQueueEncodeClip({});

      expect(mocks.database.setDimensionSize).not.toHaveBeenCalled();
    });

    it('should queue the assets without clip embeddings', async () => {
      const asset = AssetFactory.create();
      mocks.assetJob.streamForEncodeClip.mockReturnValue(makeStream([asset]));

      await sut.handleQueueEncodeClip({ force: false });

      expect(mocks.job.queueAll).toHaveBeenCalledWith([{ name: JobName.SmartSearch, data: { id: asset.id } }]);
      expect(mocks.assetJob.streamForEncodeClip).toHaveBeenCalledWith(false);
      expect(mocks.database.setDimensionSize).not.toHaveBeenCalled();
    });

    it('should queue all the assets', async () => {
      const asset = AssetFactory.create();
      mocks.assetJob.streamForEncodeClip.mockReturnValue(makeStream([asset]));

      await sut.handleQueueEncodeClip({ force: true });

      expect(mocks.job.queueAll).toHaveBeenCalledWith([{ name: JobName.SmartSearch, data: { id: asset.id } }]);
      expect(mocks.assetJob.streamForEncodeClip).toHaveBeenCalledWith(true);
      expect(mocks.database.setDimensionSize).toHaveBeenCalledExactlyOnceWith(768);
    });
  });

  describe('handleEncodeClip', () => {
    it('should do nothing if machine learning is disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue(systemConfigStub.machineLearningDisabled);

      expect(await sut.handleEncodeClip({ id: '123' })).toEqual(JobStatus.Skipped);

      expect(mocks.asset.getByIds).not.toHaveBeenCalled();
      expect(mocks.machineLearning.encodeImage).not.toHaveBeenCalled();
    });

    it('should skip assets without a resize path', async () => {
      const asset = AssetFactory.create();
      mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);

      expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Failed);

      expect(mocks.search.upsert).not.toHaveBeenCalled();
      expect(mocks.machineLearning.encodeImage).not.toHaveBeenCalled();
    });

    it('should save the returned objects', async () => {
      const asset = AssetFactory.from().file({ type: AssetFileType.Preview }).build();
      mocks.machineLearning.encodeImage.mockResolvedValue('[0.01, 0.02, 0.03]');
      mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);

      expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Success);

      expect(mocks.machineLearning.encodeImage).toHaveBeenCalledWith(
        asset.files[0].path,
        expect.objectContaining({ modelName: 'ViT-B-16-SigLIP2__webli' }),
      );
      expect(mocks.search.upsert).toHaveBeenCalledWith(asset.id, '[0.01, 0.02, 0.03]');
    });

    it('should use the edited preview when both preview variants exist', async () => {
      const asset = AssetFactory.from()
        .file({ type: AssetFileType.Preview, isEdited: false, path: 'original-preview' })
        .file({ type: AssetFileType.Preview, isEdited: true, path: 'edited-preview' })
        .build();
      mocks.machineLearning.encodeImage.mockResolvedValue('[0.01, 0.02, 0.03]');
      mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);

      expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Success);
      expect(mocks.machineLearning.encodeImage).toHaveBeenCalledWith(
        'edited-preview',
        expect.objectContaining({ modelName: 'ViT-B-16-SigLIP2__webli' }),
      );
    });

    it('should select the edited preview regardless of file order', async () => {
      const asset = AssetFactory.from()
        .file({ type: AssetFileType.Preview, isEdited: true, path: 'edited-preview' })
        .file({ type: AssetFileType.Preview, isEdited: false, path: 'original-preview' })
        .build();
      mocks.machineLearning.encodeImage.mockResolvedValue('[0.01, 0.02, 0.03]');
      mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);

      expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Success);
      expect(mocks.machineLearning.encodeImage).toHaveBeenCalledWith(
        'edited-preview',
        expect.objectContaining({ modelName: 'ViT-B-16-SigLIP2__webli' }),
      );
    });

    it('should skip invisible assets', async () => {
      const asset = AssetFactory.from({ visibility: AssetVisibility.Hidden })
        .file({ type: AssetFileType.Preview })
        .build();
      mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);

      expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Skipped);

      expect(mocks.machineLearning.encodeImage).not.toHaveBeenCalled();
      expect(mocks.search.upsert).not.toHaveBeenCalled();
    });

    it('should fail if asset could not be found', async () => {
      mocks.assetJob.getForClipEncoding.mockResolvedValue(void 0);

      expect(await sut.handleEncodeClip({ id: 'non-existent' })).toEqual(JobStatus.Failed);

      expect(mocks.machineLearning.encodeImage).not.toHaveBeenCalled();
      expect(mocks.search.upsert).not.toHaveBeenCalled();
    });

    it('should wait for database', async () => {
      const asset = AssetFactory.from().file({ type: AssetFileType.Preview }).build();
      mocks.machineLearning.encodeImage.mockResolvedValue('[0.01, 0.02, 0.03]');
      mocks.database.isBusy.mockReturnValue(true);
      mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);

      expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Success);

      expect(mocks.database.wait).toHaveBeenCalledWith(512);
      expect(mocks.machineLearning.encodeImage).toHaveBeenCalledWith(
        asset.files[0].path,
        expect.objectContaining({ modelName: 'ViT-B-16-SigLIP2__webli' }),
      );
      expect(mocks.search.upsert).toHaveBeenCalledWith(asset.id, '[0.01, 0.02, 0.03]');
    });

    describe('video CLIP encoding', () => {
      it('should extract 8 frames for a normal video and average embeddings', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video }).file({ type: AssetFileType.Preview }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(10));
        const framePaths = Array.from({ length: 8 }, (_, i) => `/tmp/frame-${i}.jpg`);
        mocks.videoTrim.extractVideoFrames.mockResolvedValue(framePaths);
        mocks.machineLearning.encodeImage.mockResolvedValue('[1,0,0]');

        expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Success);

        expect(mocks.media.probe).toHaveBeenCalledWith(asset.originalPath);
        expect(mocks.videoTrim.extractVideoFrames).toHaveBeenCalledTimes(1);
        expect(mocks.machineLearning.encodeImage).toHaveBeenCalledTimes(8);
        expect(mocks.search.upsert).toHaveBeenCalledTimes(1);
      });

      it('should verify 8 timestamps are evenly spaced from 5% to 95%', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video }).file({ type: AssetFileType.Preview }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(100));
        mocks.videoTrim.extractVideoFrames.mockResolvedValue(['/tmp/f.jpg']);
        mocks.machineLearning.encodeImage.mockResolvedValue('[1,0,0]');

        await sut.handleEncodeClip({ id: asset.id });

        const timestamps = mocks.videoTrim.extractVideoFrames.mock.calls[0][1] as number[];
        expect(timestamps).toHaveLength(8);
        expect(timestamps[0]).toBeCloseTo(5, 0);
        expect(timestamps[7]).toBeCloseTo(95, 0);
        for (let i = 1; i < timestamps.length; i++) {
          expect(timestamps[i]).toBeGreaterThan(timestamps[i - 1]);
        }
      });

      it('should extract 1 frame for a short video (< 2s)', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video }).file({ type: AssetFileType.Preview }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(1.5));
        mocks.videoTrim.extractVideoFrames.mockResolvedValue(['/tmp/f.jpg']);
        mocks.machineLearning.encodeImage.mockResolvedValue('[1,0,0]');

        await sut.handleEncodeClip({ id: asset.id });

        const timestamps = mocks.videoTrim.extractVideoFrames.mock.calls[0][1] as number[];
        expect(timestamps).toEqual([0.75]);
        expect(mocks.machineLearning.encodeImage).toHaveBeenCalledTimes(1);
      });

      it('should extract 1 frame at t=0 when duration is zero', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video }).file({ type: AssetFileType.Preview }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(0));
        mocks.videoTrim.extractVideoFrames.mockResolvedValue(['/tmp/f.jpg']);
        mocks.machineLearning.encodeImage.mockResolvedValue('[1,0,0]');

        await sut.handleEncodeClip({ id: asset.id });

        const timestamps = mocks.videoTrim.extractVideoFrames.mock.calls[0][1] as number[];
        expect(timestamps).toEqual([0]);
      });

      it('should extract 1 frame at t=0 when duration is NaN', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video }).file({ type: AssetFileType.Preview }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(NaN));
        mocks.videoTrim.extractVideoFrames.mockResolvedValue(['/tmp/f.jpg']);
        mocks.machineLearning.encodeImage.mockResolvedValue('[1,0,0]');

        await sut.handleEncodeClip({ id: asset.id });

        const timestamps = mocks.videoTrim.extractVideoFrames.mock.calls[0][1] as number[];
        expect(timestamps).toEqual([0]);
      });

      it('should extract 1 frame at t=0 when duration is negative', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video }).file({ type: AssetFileType.Preview }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(-5));
        mocks.videoTrim.extractVideoFrames.mockResolvedValue(['/tmp/f.jpg']);
        mocks.machineLearning.encodeImage.mockResolvedValue('[1,0,0]');

        await sut.handleEncodeClip({ id: asset.id });

        const timestamps = mocks.videoTrim.extractVideoFrames.mock.calls[0][1] as number[];
        expect(timestamps).toEqual([0]);
      });

      it('should average embeddings from partial frame extraction', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video }).file({ type: AssetFileType.Preview }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(10));
        mocks.videoTrim.extractVideoFrames.mockResolvedValue(['/tmp/a.jpg', '/tmp/b.jpg', '/tmp/c.jpg']);
        mocks.machineLearning.encodeImage
          .mockResolvedValueOnce('[1,0,0]')
          .mockResolvedValueOnce('[0,1,0]')
          .mockResolvedValueOnce('[0,0,1]');

        await sut.handleEncodeClip({ id: asset.id });

        const storedEmbedding = mocks.search.upsert.mock.calls[0][1] as string;
        const parsed = JSON.parse(storedEmbedding);
        expect(parsed[0]).toBeCloseTo(1 / 3, 5);
        expect(parsed[1]).toBeCloseTo(1 / 3, 5);
        expect(parsed[2]).toBeCloseTo(1 / 3, 5);
      });

      it('should fail when probe fails', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video }).file({ type: AssetFileType.Preview }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockRejectedValue(new Error('probe error'));

        expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Failed);

        expect(mocks.machineLearning.encodeImage).not.toHaveBeenCalled();
        expect(mocks.search.upsert).not.toHaveBeenCalled();
      });

      it('should fail when ML encode throws', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video }).file({ type: AssetFileType.Preview }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(10));
        mocks.videoTrim.extractVideoFrames.mockResolvedValue(['/tmp/f1.jpg']);
        mocks.machineLearning.encodeImage.mockRejectedValue(new Error('ML service unavailable'));

        expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Failed);

        expect(mocks.search.upsert).not.toHaveBeenCalled();
      });

      it('should fail when all frames fail to extract', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video }).file({ type: AssetFileType.Preview }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(10));
        mocks.videoTrim.extractVideoFrames.mockRejectedValue(new Error('extraction failed'));

        expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Failed);

        expect(mocks.search.upsert).not.toHaveBeenCalled();
      });

      it('should skip hidden video assets', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video, visibility: AssetVisibility.Hidden })
          .file({ type: AssetFileType.Preview })
          .build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);

        expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Skipped);

        expect(mocks.media.probe).not.toHaveBeenCalled();
      });

      it('should fail for video without preview file', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);

        expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Failed);

        expect(mocks.media.probe).not.toHaveBeenCalled();
      });

      it('should still encode images via preview file (no regression)', async () => {
        const asset = AssetFactory.from({ type: AssetType.Image }).file({ type: AssetFileType.Preview }).build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.machineLearning.encodeImage.mockResolvedValue('[0.01, 0.02, 0.03]');

        expect(await sut.handleEncodeClip({ id: asset.id })).toEqual(JobStatus.Success);

        expect(mocks.media.probe).not.toHaveBeenCalled();
        expect(mocks.videoTrim.extractVideoFrames).not.toHaveBeenCalled();
        expect(mocks.machineLearning.encodeImage).toHaveBeenCalledWith(
          asset.files[0].path,
          expect.objectContaining({ modelName: defaults.machineLearning.clip.modelName }),
        );
      });
    });

    describe('handleEncodeClip — S3 video', () => {
      const tempPath = '/tmp/immich-xyz.mp4';
      let cleanupSpy: ReturnType<typeof vi.fn>;

      beforeEach(() => {
        cleanupSpy = vi.fn().mockResolvedValue(void 0);
        vi.spyOn((sut as any).backendMedia, 'ensureLocalFile').mockResolvedValue({
          localPath: tempPath,
          cleanup: cleanupSpy,
        });
      });

      it('passes the local temp path to probe and extractVideoFrames on success', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video, originalPath: 'upload/abc/foo.mp4' })
          .file({ type: AssetFileType.Preview })
          .build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(10));
        mocks.videoTrim.extractVideoFrames.mockResolvedValue(['/tmp/frame-0.jpg']);
        mocks.machineLearning.encodeImage.mockResolvedValue('[0.1, 0.2]');

        await sut.handleEncodeClip({ id: asset.id });

        expect(mocks.media.probe).toHaveBeenCalledWith(tempPath);
        expect(mocks.videoTrim.extractVideoFrames).toHaveBeenCalledWith(
          tempPath,
          expect.any(Array),
          expect.any(String),
        );
        expect(cleanupSpy).toHaveBeenCalledOnce();
      });

      it('calls cleanup when probe throws', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video, originalPath: 'upload/abc/foo.mp4' })
          .file({ type: AssetFileType.Preview })
          .build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockRejectedValue(new Error('ENOENT'));

        await sut.handleEncodeClip({ id: asset.id });

        expect(cleanupSpy).toHaveBeenCalledOnce();
      });

      it('calls cleanup when extractVideoFrames throws', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video, originalPath: 'upload/abc/foo.mp4' })
          .file({ type: AssetFileType.Preview })
          .build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(10));
        mocks.videoTrim.extractVideoFrames.mockRejectedValue(new Error('frame extraction failed'));

        await sut.handleEncodeClip({ id: asset.id });

        expect(cleanupSpy).toHaveBeenCalledOnce();
      });

      it('calls cleanup when encodeImage throws on a frame', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video, originalPath: 'upload/abc/foo.mp4' })
          .file({ type: AssetFileType.Preview })
          .build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(10));
        mocks.videoTrim.extractVideoFrames.mockResolvedValue(['/tmp/frame-0.jpg']);
        mocks.machineLearning.encodeImage.mockRejectedValue(new Error('ML down'));

        await sut.handleEncodeClip({ id: asset.id });

        expect(cleanupSpy).toHaveBeenCalledOnce();
      });
    });

    describe('handleEncodeClip — disk video regression', () => {
      it('still works when originalPath is absolute (no-op cleanup)', async () => {
        const asset = AssetFactory.from({ type: AssetType.Video, originalPath: '/usr/src/app/upload/abc/foo.mp4' })
          .file({ type: AssetFileType.Preview })
          .build();
        mocks.assetJob.getForClipEncoding.mockResolvedValue(asset);
        mocks.media.probe.mockResolvedValue(probeStub(10));
        mocks.videoTrim.extractVideoFrames.mockResolvedValue(['/tmp/frame-0.jpg']);
        mocks.machineLearning.encodeImage.mockResolvedValue('[0.1, 0.2]');

        await sut.handleEncodeClip({ id: asset.id });

        expect(mocks.media.probe).toHaveBeenCalledWith('/usr/src/app/upload/abc/foo.mp4');
      });
    });
  });

  describe('getCLIPModelInfo', () => {
    it('should return the model info', () => {
      expect(getCLIPModelInfo('ViT-B-32__openai')).toEqual({ dimSize: 512 });
      expect(getCLIPModelInfo('M-CLIP/XLM-Roberta-Large-Vit-L-14')).toEqual({ dimSize: 768 });
    });

    it('should clean the model name', () => {
      expect(getCLIPModelInfo('ViT-B-32::openai')).toEqual({ dimSize: 512 });
    });

    it('should throw an error if the model is not present', () => {
      expect(() => getCLIPModelInfo('test-model')).toThrow('Unknown CLIP model: test-model');
    });
  });
});
