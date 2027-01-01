import { Reflector } from '@nestjs/core';
import AsyncLock from 'async-lock';
import { AssetFileType, AssetType, JobName, JobStatus, MetadataKey, QueueName } from 'src/enum.js';
import { VideoTrimService } from 'src/gallery/services/video-trim.service.js';
import {
  getEditedEncodedVideoPath,
  getRelativeEditedEncodedVideoPath,
  getRelativeEncodedVideoPath,
} from 'src/gallery/utils/storage-keys.js';
import type { Bitmap } from 'src/types.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { videoInfoStub } from 'test/fixtures/media.stub.js';
import { getForGenerateThumbnail } from 'test/mappers.js';
import { newUuid } from 'test/small.factory.js';
import { ServiceMocks, makeStream, newTestService } from 'test/utils.js';

const stubBitmap = (properties: Partial<Bitmap>) =>
  ({ width: 100, height: 100, isTransparent: false, [Symbol.dispose]: () => {}, ...properties }) as Bitmap;
const rawBitmap = stubBitmap({});
const embeddedBitmap = stubBitmap({});

/** LockRepository.lock without Redis: one holder per name, the others wait in line. */
const newLock = () => {
  const locks = new AsyncLock();
  return (name: string) =>
    new Promise<AsyncDisposable>((resolve) => {
      void locks.acquire(name, () => {
        const held = Promise.withResolvers<void>();
        resolve({ [Symbol.asyncDispose]: () => Promise.resolve(held.resolve()) });
        return held.promise;
      });
    });
};

describe(VideoTrimService.name, () => {
  let sut: VideoTrimService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(VideoTrimService));
    mocks.lock.lock.mockImplementation(newLock());
    mocks.person.getFaces.mockResolvedValue([]);
    mocks.ocr.getByAssetId.mockResolvedValue([]);
    mocks.media.decodeImage.mockImplementation((input) =>
      Promise.resolve(
        typeof input === 'string'
          ? rawBitmap // string implies original file
          : embeddedBitmap, // buffer implies embedded image extracted
      ),
    );
    mocks.media.getImageMetadata.mockResolvedValue({ width: 100, height: 100 });
  });

  it('should run as the AssetVideoTrimGenerate job on the editor queue', () => {
    const config = new Reflector().get(MetadataKey.JobConfig, sut.handleVideoTrimGenerate);

    expect(config).toEqual({ name: JobName.AssetVideoTrimGenerate, queue: QueueName.Editor });
  });

  it('should fail for an asset that is not found', async () => {
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(void 0);

    await expect(sut.handleVideoTrimGenerate({ id: 'missing' })).resolves.toBe(JobStatus.Failed);
    expect(mocks.videoTrim.trim).not.toHaveBeenCalled();
  });

  it('should trim a video that has a trim', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
    mocks.media.probe.mockResolvedValue({
      ...videoInfoStub.noAudioStreams,
      format: { ...videoInfoStub.noAudioStreams.format, duration: 20 },
    });
    mocks.media.decodeImage.mockResolvedValue(rawBitmap);
    mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

    await sut.handleVideoTrimGenerate({ id: asset.id });

    expect(mocks.videoTrim.trim).toHaveBeenCalledWith(expect.any(String), expect.any(String), 5, 20);
  });

  it('always trims the original, even if an encoded video row is present', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video })
      .exif()
      .files([{ type: AssetFileType.EncodedVideo, isEdited: false, path: 'encoded-video/owner/ab/cd/video.mp4' }])
      .build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
    mocks.media.probe.mockResolvedValue({
      ...videoInfoStub.noAudioStreams,
      format: { ...videoInfoStub.noAudioStreams.format, duration: 20 },
    });
    mocks.media.decodeImage.mockResolvedValue(rawBitmap);
    mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

    await sut.handleVideoTrimGenerate({ id: asset.id });

    // The encoded video is never a valid ffmpeg input: on S3 its path is a relative key.
    // The original is both readable and higher quality.
    expect(mocks.videoTrim.trim).toHaveBeenCalledWith(asset.originalPath, expect.any(String), 5, 20);
  });

  it('should record the trimmed duration after trimming', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
    mocks.media.probe.mockResolvedValue({
      ...videoInfoStub.noAudioStreams,
      format: { ...videoInfoStub.noAudioStreams.format, duration: 19.5 },
    });
    mocks.media.decodeImage.mockResolvedValue(rawBitmap);
    mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

    await sut.handleVideoTrimGenerate({ id: asset.id });

    expect(mocks.videoTrim.setDuration).toHaveBeenCalledWith(asset.id, 19_500);
  });

  it('should generate thumbnails from extracted frame after trim', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.videoTrim.get.mockResolvedValue({ startTime: 0, endTime: 10 });
    mocks.media.probe.mockResolvedValue({
      ...videoInfoStub.noAudioStreams,
      format: { ...videoInfoStub.noAudioStreams.format, duration: 10 },
    });
    mocks.media.decodeImage.mockResolvedValue(rawBitmap);
    mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

    await sut.handleVideoTrimGenerate({ id: asset.id });

    expect(mocks.videoTrim.extractFrame).toHaveBeenCalledWith(
      expect.any(String),
      expect.stringMatching(/\.frame-[\w-]+\.jpg$/),
      expect.any(Number),
    );
    expect(mocks.media.generateThumbnail).toHaveBeenCalled();
  });

  it('should return failed when trim ffmpeg errors', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
    mocks.videoTrim.trim.mockRejectedValue(new Error('FFmpeg error'));

    const result = await sut.handleVideoTrimGenerate({ id: asset.id });

    expect(result).toBe(JobStatus.Failed);
  });

  it('should serialize concurrent trim jobs for the same asset', async () => {
    // Rapid re-trims race: the second job overwrites `{id}_edited.mp4` while the
    // first may still read it, and the first job's temp-frame cleanup deletes the
    // frame the second just extracted (issue #743 item 2).
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.videoTrim.get.mockResolvedValue({ startTime: 1, endTime: 3 });
    mocks.media.probe.mockResolvedValue({
      ...videoInfoStub.noAudioStreams,
      format: { ...videoInfoStub.noAudioStreams.format, duration: 2 },
    });
    mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

    const order: string[] = [];
    let releaseFirstTrim!: () => void;
    mocks.videoTrim.trim
      .mockImplementationOnce(async () => {
        order.push('trim1:start');
        await new Promise<void>((resolve) => (releaseFirstTrim = resolve));
        order.push('trim1:end');
      })
      .mockImplementationOnce(() => {
        order.push('trim2:start');
        return Promise.resolve();
      });

    const first = sut.handleVideoTrimGenerate({ id: asset.id });
    await vi.waitFor(() => expect(order).toContain('trim1:start'));

    const second = sut.handleVideoTrimGenerate({ id: asset.id });
    // Give the second job time to (incorrectly) reach ffmpeg — it must block instead.
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(order).toEqual(['trim1:start']);

    releaseFirstTrim();
    await Promise.all([first, second]);
    expect(order).toEqual(['trim1:start', 'trim1:end', 'trim2:start']);
  });

  it('should trim two different videos at the same time', async () => {
    const assets = [1, 2].map(() => AssetFactory.from({ type: AssetType.Video }).exif().build());
    mocks.assetJob.getForGenerateThumbnailJob.mockImplementation((id) =>
      Promise.resolve(getForGenerateThumbnail(assets.find((asset) => asset.id === id)!)),
    );
    mocks.videoTrim.get.mockResolvedValue({ startTime: 1, endTime: 3 });
    mocks.media.probe.mockResolvedValue(videoInfoStub.noAudioStreams);
    const ffmpeg = Promise.withResolvers<void>();
    mocks.videoTrim.trim.mockReturnValue(ffmpeg.promise);

    const trims = assets.map(({ id }) => sut.handleVideoTrimGenerate({ id }));
    await vi.waitFor(() => expect(mocks.videoTrim.trim).toHaveBeenCalledTimes(2));

    ffmpeg.resolve();
    await expect(Promise.all(trims)).resolves.toEqual([JobStatus.Success, JobStatus.Success]);
  });

  it('should use a distinct temp frame path per trim invocation', async () => {
    // Two trims can still overlap when a worker cannot renew its lock in time. With
    // a fixed frame name, one job's temp-frame cleanup would then unlink the frame
    // another job is still reading (issue #743 item 2).
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.videoTrim.get.mockResolvedValue({ startTime: 1, endTime: 3 });
    mocks.media.probe.mockResolvedValue({
      ...videoInfoStub.noAudioStreams,
      format: { ...videoInfoStub.noAudioStreams.format, duration: 2 },
    });
    mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

    await sut.handleVideoTrimGenerate({ id: asset.id });
    await sut.handleVideoTrimGenerate({ id: asset.id });

    const framePaths = mocks.videoTrim.extractFrame.mock.calls.map(([, framePath]) => framePath);
    expect(framePaths).toHaveLength(2);
    expect(framePaths[0]).not.toBe(framePaths[1]);
  });

  it('should trim to a temporary path and rename into place', async () => {
    // ffmpeg writing `{id}_edited.mp4` in place lets a concurrent reader (probe /
    // frame extraction in another worker process) see a partial file; an atomic
    // rename means readers only ever open a complete video (issue #743 item 2).
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.videoTrim.get.mockResolvedValue({ startTime: 1, endTime: 3 });
    mocks.media.probe.mockResolvedValue({
      ...videoInfoStub.noAudioStreams,
      format: { ...videoInfoStub.noAudioStreams.format, duration: 2 },
    });
    mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

    await sut.handleVideoTrimGenerate({ id: asset.id });

    const [, trimOutputPath] = mocks.videoTrim.trim.mock.calls[0];
    const editedPath = getEditedEncodedVideoPath(asset as any);
    expect(trimOutputPath).not.toBe(editedPath);
    expect(mocks.storage.rename).toHaveBeenCalledExactlyOnceWith(trimOutputPath, editedPath);
    // until the rename, the trim before is at the final path
    expect(mocks.media.probe).toHaveBeenCalledExactlyOnceWith(trimOutputPath);
    expect(mocks.videoTrim.extractFrame).toHaveBeenCalledWith(trimOutputPath, expect.any(String), expect.any(Number));
    expect(mocks.asset.upsertFiles).toHaveBeenCalledWith(
      expect.arrayContaining([
        expect.objectContaining({ type: AssetFileType.EncodedVideo, isEdited: true, path: editedPath }),
      ]),
    );
  });

  it('keeps the new trim when it took the path of the one before', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    const editedPath = getEditedEncodedVideoPath(asset as any);
    mocks.galleryAsset.getEditedEncodedVideo.mockResolvedValue({ id: 'file-id-1', path: editedPath });
    mocks.storage.checkFileExists.mockResolvedValue(true);
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.videoTrim.get.mockResolvedValue({ startTime: 1, endTime: 3 });
    mocks.media.probe.mockResolvedValue(videoInfoStub.noAudioStreams);

    await sut.handleVideoTrimGenerate({ id: asset.id });

    expect(mocks.storage.rename).toHaveBeenCalledWith(expect.any(String), editedPath);
    expect(mocks.storage.unlink).not.toHaveBeenCalledWith(editedPath);
  });

  // On disk every trim of a video is stored at the same path, so `currentTrim` is where the trim that plays now is.
  const failTrim = async ({ isFirstTrim = false } = {}) => {
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    const currentTrim = getEditedEncodedVideoPath(asset as any);
    if (!isFirstTrim) {
      mocks.galleryAsset.getEditedEncodedVideo.mockResolvedValue({ id: 'file-id-1', path: currentTrim });
    }
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });

    await expect(sut.handleVideoTrimGenerate({ id: asset.id })).rejects.toThrow('broken');

    const [[, trimTempPath]] = mocks.videoTrim.trim.mock.calls;
    const framePaths = mocks.videoTrim.extractFrame.mock.calls.map(([, framePath]) => framePath);
    return { currentTrim, workFiles: [trimTempPath, ...framePaths] };
  };

  describe('a trim that fails after ffmpeg', () => {
    beforeEach(() => {
      mocks.media.probe.mockResolvedValue(videoInfoStub.noAudioStreams);
    });

    it.each([
      ['its length cannot be read', () => mocks.media.probe.mockRejectedValue(new Error('broken'))],
      ['no frame can be read', () => mocks.videoTrim.extractFrame.mockRejectedValue(new Error('broken'))],
      ['a picture cannot be made', () => mocks.media.generateThumbnail.mockRejectedValue(new Error('broken'))],
    ])('leaves the trim before in place when %s', async (_reason, breakStep) => {
      breakStep();

      const { currentTrim, workFiles } = await failTrim();

      expect(mocks.storage.rename).not.toHaveBeenCalled();
      expect(mocks.storage.unlink).not.toHaveBeenCalledWith(currentTrim);
      for (const workFile of workFiles) {
        expect(mocks.storage.unlink).toHaveBeenCalledWith(workFile);
      }
    });

    it.each([
      ['its files cannot be saved', () => mocks.asset.upsertFiles.mockRejectedValue(new Error('broken'))],
      ['its length cannot be saved', () => mocks.videoTrim.setDuration.mockRejectedValue(new Error('broken'))],
    ])('leaves a playable video in place when %s', async (_reason, breakStep) => {
      breakStep();

      const { currentTrim } = await failTrim();

      // the new trim has taken the place of the one before, and the row names it
      expect(mocks.storage.rename).toHaveBeenCalledWith(expect.any(String), currentTrim);
      expect(mocks.storage.unlink).not.toHaveBeenCalledWith(currentTrim);
    });

    it('deletes the video of a first trim whose files cannot be saved', async () => {
      // No row names it. After an undo, or when the video was deleted for good meanwhile, nothing would lead to it.
      mocks.asset.upsertFiles.mockRejectedValue(new Error('broken'));

      const { currentTrim } = await failTrim({ isFirstTrim: true });

      expect(mocks.storage.rename).toHaveBeenCalledWith(expect.any(String), currentTrim);
      expect(mocks.storage.unlink).toHaveBeenCalledWith(currentTrim);
    });

    it('keeps the video of a first trim once its row is saved', async () => {
      mocks.asset.upsertFiles.mockImplementation((files) => {
        const { path } = files.find(({ type }) => type === AssetFileType.EncodedVideo)!;
        mocks.galleryAsset.getEditedEncodedVideo.mockResolvedValue({ id: 'file-id-1', path });
        return Promise.resolve();
      });
      mocks.videoTrim.setDuration.mockRejectedValue(new Error('broken'));

      const { currentTrim } = await failTrim({ isFirstTrim: true });

      expect(mocks.storage.unlink).not.toHaveBeenCalledWith(currentTrim);
    });

    it('keeps the video while the database does not say whether a row names it', async () => {
      mocks.asset.upsertFiles.mockRejectedValue(new Error('broken'));
      mocks.galleryAsset.getEditedEncodedVideo
        .mockResolvedValueOnce(void 0)
        .mockRejectedValue(new Error('no connection'));

      // failTrim expects the first error, not the one of this question
      const { currentTrim } = await failTrim({ isFirstTrim: true });

      expect(mocks.storage.unlink).not.toHaveBeenCalledWith(currentTrim);
    });
  });

  it('should handle video undo by cleaning up edited files', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video })
      .exif()
      .files([
        { type: AssetFileType.EncodedVideo, isEdited: true, path: '/edited-video.mp4' },
        { type: AssetFileType.Preview, isEdited: true, path: '/edited-preview.jpg' },
      ])
      .build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));

    const result = await sut.handleVideoTrimGenerate({ id: asset.id });

    expect(result).toBe(JobStatus.Success);
    expect(mocks.job.queue).toHaveBeenCalledWith({
      name: JobName.AssetGenerateThumbnails,
      data: { id: asset.id },
    });
  });

  it('deletes the edited encoded video when the trim is undone', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video })
      .exif()
      .files([{ type: AssetFileType.Preview, isEdited: true, path: '/data/preview_edited.jpeg' }])
      .build();
    // no edits => the undo path
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue({
      ...getForGenerateThumbnail(asset),
      edits: [],
    } as any);
    mocks.galleryAsset.getEditedEncodedVideo.mockResolvedValue({
      id: 'file-id-1',
      path: '/data/encoded-video/video_edited.mp4',
    });

    await sut.handleVideoTrimGenerate({ id: asset.id });

    // Without this, getForVideo (isEdited DESC) keeps serving the TRIMMED video after an undo.
    expect(mocks.asset.deleteFiles).toHaveBeenCalledWith(
      expect.arrayContaining([expect.objectContaining({ id: 'file-id-1' })]),
    );
    expect(mocks.storage.unlink).toHaveBeenCalledWith('/data/encoded-video/video_edited.mp4');
  });

  it('deletes the edited thumbnails when the trim is undone', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video })
      .exif()
      .files([
        { type: AssetFileType.Preview, isEdited: false, path: '/data/preview.jpeg' },
        { type: AssetFileType.FullSize, isEdited: true, path: '/data/fullsize_edited.jpeg' },
        { type: AssetFileType.Preview, isEdited: true, path: '/data/preview_edited.jpeg' },
        { type: AssetFileType.Thumbnail, isEdited: true, path: '/data/thumbnail_edited.webp' },
      ])
      .build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));

    await sut.handleVideoTrimGenerate({ id: asset.id });

    const edited = asset.files.filter((file) => file.isEdited);
    expect(mocks.asset.deleteFiles).toHaveBeenCalledExactlyOnceWith(
      edited.map(({ id }) => expect.objectContaining({ id })),
    );
    expect(mocks.storage.unlink.mock.calls).toEqual(edited.map(({ path }) => [path]));
  });

  it('deletes the files of an undone trim itself, and leaves none of them to a job', async () => {
    // The next trim writes to the same paths. A FileDelete job could still be waiting then, and would delete its files.
    const asset = AssetFactory.from({ type: AssetType.Video })
      .exif()
      .files([{ type: AssetFileType.Preview, isEdited: true, path: '/data/preview_edited.jpeg' }])
      .build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));

    await sut.handleVideoTrimGenerate({ id: asset.id });

    expect(mocks.job.queue).toHaveBeenCalledExactlyOnceWith({
      name: JobName.AssetGenerateThumbnails,
      data: { id: asset.id },
    });
  });

  it('holds back the next trim until the files of the undone one are deleted', async () => {
    // Both are stored at the same paths, so a deletion that is late would hit the next trim's files.
    const asset = AssetFactory.from({ type: AssetType.Video })
      .exif()
      .files([{ type: AssetFileType.Preview, isEdited: true, path: '/data/preview_edited.jpeg' }])
      .build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.media.probe.mockResolvedValue(videoInfoStub.noAudioStreams);
    const deletion = Promise.withResolvers<void>();
    mocks.storage.unlink.mockReturnValueOnce(deletion.promise);

    const undo = sut.handleVideoTrimGenerate({ id: asset.id });
    await vi.waitFor(() => expect(mocks.storage.unlink).toHaveBeenCalledWith('/data/preview_edited.jpeg'));

    // the user trims the video again, and a second job starts
    mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
    const trim = sut.handleVideoTrimGenerate({ id: asset.id });
    // Give the trim time to (incorrectly) start while the file is still being deleted.
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(mocks.videoTrim.trim).not.toHaveBeenCalled();

    deletion.resolve();
    await expect(Promise.all([undo, trim])).resolves.toEqual([JobStatus.Success, JobStatus.Success]);
    expect(mocks.videoTrim.trim).toHaveBeenCalledOnce();
  });

  it('deletes a trimmed video that no row names when the trim is undone', async () => {
    // from a trim that failed after its video was stored and before its rows were saved
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    const leftover = getEditedEncodedVideoPath(asset as any);
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.storage.checkFileExists.mockImplementation((path) => Promise.resolve(path === leftover));

    await expect(sut.handleVideoTrimGenerate({ id: asset.id })).resolves.toBe(JobStatus.Success);

    expect(mocks.storage.unlink.mock.calls).toEqual([[leftover]]);
  });

  it('finishes the undo when a file cannot be deleted', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video })
      .exif()
      .files([
        { type: AssetFileType.Preview, isEdited: true, path: '/data/preview_edited.jpeg' },
        { type: AssetFileType.Thumbnail, isEdited: true, path: '/data/thumbnail_edited.webp' },
      ])
      .build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
    mocks.storage.unlink.mockRejectedValueOnce(new Error('EACCES'));

    await expect(sut.handleVideoTrimGenerate({ id: asset.id })).resolves.toBe(JobStatus.Success);

    expect(mocks.storage.unlink).toHaveBeenCalledWith('/data/thumbnail_edited.webp');
    expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.AssetGenerateThumbnails, data: { id: asset.id } });
  });

  it('undoes a trim that is still being made', async () => {
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    // the edited files the database has for the video
    let rows: { id: string; type: AssetFileType; path: string }[] = [];
    mocks.assetJob.getForGenerateThumbnailJob.mockImplementation(() =>
      // the query leaves out the trimmed video
      Promise.resolve({
        ...getForGenerateThumbnail(asset),
        files: rows.filter(({ type }) => type !== AssetFileType.EncodedVideo),
      } as any),
    );
    mocks.galleryAsset.getEditedEncodedVideo.mockImplementation(() =>
      Promise.resolve(rows.find(({ type }) => type === AssetFileType.EncodedVideo)),
    );
    mocks.asset.upsertFiles.mockImplementation((files) => {
      rows = files.map((file) => ({ ...file, id: newUuid() }));
      return Promise.resolve();
    });
    mocks.asset.deleteFiles.mockImplementation((files) => {
      rows = rows.filter(({ id }) => files.every((file) => file.id !== id));
      return Promise.resolve();
    });
    mocks.media.probe.mockResolvedValue(videoInfoStub.noAudioStreams);
    const ffmpeg = Promise.withResolvers<void>();
    mocks.videoTrim.trim.mockReturnValue(ffmpeg.promise);

    mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
    const trim = sut.handleVideoTrimGenerate({ id: asset.id });
    await vi.waitFor(() => expect(mocks.videoTrim.trim).toHaveBeenCalled());

    // the user undoes it: the trim is gone from the database, and a second job starts
    mocks.videoTrim.get.mockResolvedValue(void 0);
    const undo = sut.handleVideoTrimGenerate({ id: asset.id });
    // Give the undo time to (incorrectly) run before there is anything to remove.
    await new Promise((resolve) => setTimeout(resolve, 20));
    ffmpeg.resolve();
    await Promise.all([trim, undo]);

    expect(mocks.asset.upsertFiles).toHaveBeenCalled();
    expect(rows).toEqual([]);
  });

  it('undoes cleanly when there is no edited encoded video', async () => {
    // No edited files at all — unlike U1, this isolates the assertion to the
    // getEditedEncodedVideo guard: an unrelated edited Preview row would also
    // produce a deleteFiles call via syncFiles' own cleanup, which would make
    // the "no deleteFiles call" assertion below pass/fail for the wrong reason.
    const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue({
      ...getForGenerateThumbnail(asset),
      edits: [],
    } as any);
    mocks.galleryAsset.getEditedEncodedVideo.mockResolvedValue(void 0);

    const result = await sut.handleVideoTrimGenerate({ id: asset.id });

    expect(result).toBe(JobStatus.Success);
    expect(mocks.asset.deleteFiles).not.toHaveBeenCalled();
  });

  describe('trim video persistence (S3)', () => {
    afterEach(() => {
      // vitest.config.mjs sets no restoreMocks and there are no setupFiles, so a
      // getWriteBackend spy would leak into every later test in this file and
      // silently run the disk-mode tests against S3.
      vi.restoreAllMocks();
    });

    it('uploads the trimmed video under the _edited key and stores that key (S3)', async () => {
      const put = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('mp4')]) as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue({
        ...videoInfoStub.noAudioStreams,
        format: { ...videoInfoStub.noAudioStreams.format, duration: 20 },
      });
      mocks.media.decodeImage.mockResolvedValue(rawBitmap);
      mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

      await sut.handleVideoTrimGenerate({ id: asset.id });

      const editedKey = getRelativeEditedEncodedVideoPath(asset as any);
      expect(put).toHaveBeenCalledWith(editedKey, expect.anything(), { contentType: 'video/mp4' });
      expect(mocks.asset.upsertFiles).toHaveBeenCalledWith(
        expect.arrayContaining([
          expect.objectContaining({ type: AssetFileType.EncodedVideo, isEdited: true, path: editedKey }),
        ]),
      );
    });

    it('does not commit the trimmed duration when persisting the video fails (S3)', async () => {
      // Upload fails part-way. The new duration must NOT already be committed, or the DB would
      // report the trimmed length while getForVideo still serves the full-length original.
      const put = vi.fn().mockRejectedValue(new Error('s3 down'));
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('mp4')]) as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue({
        ...videoInfoStub.noAudioStreams,
        format: { ...videoInfoStub.noAudioStreams.format, duration: 20 },
      });
      mocks.media.decodeImage.mockResolvedValue(rawBitmap);
      mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

      await expect(sut.handleVideoTrimGenerate({ id: asset.id })).rejects.toThrow('s3 down');

      expect(mocks.asset.update).not.toHaveBeenCalledWith(expect.objectContaining({ duration: expect.anything() }));
    });

    it('leaves the trim before as it was when the bucket refuses the new one (S3)', async () => {
      const put = vi.fn().mockRejectedValue(new Error('503'));
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('mp4')]) as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      // the server was switched to S3 after the trim before, so that one is still on its disk
      const currentTrim = getEditedEncodedVideoPath(asset as any);
      mocks.galleryAsset.getEditedEncodedVideo.mockResolvedValue({ id: 'file-id-1', path: currentTrim });
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue(videoInfoStub.noAudioStreams);

      await expect(sut.handleVideoTrimGenerate({ id: asset.id })).rejects.toThrow('503');

      expect(mocks.storage.rename).not.toHaveBeenCalled();
      expect(mocks.storage.unlink).not.toHaveBeenCalledWith(currentTrim);
      // the video goes first, so the pictures in the bucket are still those of the trim before
      expect(put).toHaveBeenCalledExactlyOnceWith(getRelativeEditedEncodedVideoPath(asset as any), expect.anything(), {
        contentType: 'video/mp4',
      });
    });

    it('deletes a trim that was still on the disk once the new one is saved (S3)', async () => {
      const put = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('mp4')]) as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      const trimBefore = getEditedEncodedVideoPath(asset as any);
      mocks.galleryAsset.getEditedEncodedVideo.mockResolvedValue({ id: 'file-id-1', path: trimBefore });
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue(videoInfoStub.noAudioStreams);

      await sut.handleVideoTrimGenerate({ id: asset.id });

      const deleted = mocks.storage.unlink.mock.calls.findIndex(([path]) => path === trimBefore);
      expect(deleted).not.toBe(-1);
      expect(mocks.storage.unlink.mock.invocationCallOrder[deleted]).toBeGreaterThan(
        mocks.asset.upsertFiles.mock.invocationCallOrder[0],
      );
    });

    it('deletes the trim before that a migration to S3 left on the disk (S3)', async () => {
      const put = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('mp4')]) as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      // the migration kept its source, as it does by default, and the row names the copy in the bucket
      const source = getEditedEncodedVideoPath(asset as any);
      const path = getRelativeEditedEncodedVideoPath(asset as any);
      mocks.galleryAsset.getEditedEncodedVideo.mockResolvedValue({ id: 'file-id-1', path });
      mocks.storage.checkFileExists.mockImplementation((path) => Promise.resolve(path === source));
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue(videoInfoStub.noAudioStreams);

      await sut.handleVideoTrimGenerate({ id: asset.id });

      // A migration back to disk fails on a file of another size at this path.
      expect(mocks.storage.unlink).toHaveBeenCalledWith(source);
    });

    it('does not try to delete a trim from the disk when there is none (S3)', async () => {
      const put = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('mp4')]) as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      mocks.storage.checkFileExists.mockResolvedValue(false);
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue(videoInfoStub.noAudioStreams);

      await sut.handleVideoTrimGenerate({ id: asset.id });

      // the storage repository would log a warning for every trim
      expect(mocks.storage.unlink).not.toHaveBeenCalledWith(getEditedEncodedVideoPath(asset as any));
    });

    it('deletes the video of a first trim when the bucket refuses its pictures (S3)', async () => {
      const put = vi
        .fn()
        .mockResolvedValueOnce(void 0)
        .mockRejectedValue(new Error('503'));
      const remove = vi.fn().mockResolvedValue(void 0);
      const downloadToTemp = vi.fn().mockResolvedValue({ tempPath: '/tmp/original.mp4', cleanup: vi.fn() });
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      vi.spyOn(StorageService, 'backendFor').mockReturnValue({ delete: remove, downloadToTemp } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('mp4')]) as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue(videoInfoStub.noAudioStreams);

      await expect(sut.handleVideoTrimGenerate({ id: asset.id })).rejects.toThrow('503');

      expect(remove.mock.calls).toEqual([[getRelativeEditedEncodedVideoPath(asset as any)]]);
    });

    it('deletes a trimmed video from the bucket that no row names when the trim is undone (S3)', async () => {
      // the bucket was out of reach when the trim failed, so the trim could not delete the video itself
      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      const leftover = getRelativeEditedEncodedVideoPath(asset as any);
      const remove = vi.fn().mockResolvedValue(void 0);
      const exists = vi.fn().mockImplementation((path) => Promise.resolve(path === leftover));
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'backendFor').mockReturnValue({ delete: remove, exists } as any);
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));

      await sut.handleVideoTrimGenerate({ id: asset.id });

      expect(remove.mock.calls).toEqual([[leftover]]);
    });

    it('finishes the undo when the bucket does not answer (S3)', async () => {
      const exists = vi.fn().mockRejectedValue(new Error('503'));
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'backendFor').mockReturnValue({ exists } as any);
      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));

      await expect(sut.handleVideoTrimGenerate({ id: asset.id })).resolves.toBe(JobStatus.Success);

      expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.AssetGenerateThumbnails, data: { id: asset.id } });
    });

    it('deletes the objects of an undone trim from the bucket (S3)', async () => {
      const remove = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'backendFor').mockReturnValue({ delete: remove } as any);

      const asset = AssetFactory.from({ type: AssetType.Video })
        .exif()
        .files([{ type: AssetFileType.Preview, isEdited: true, path: 'thumbs/owner/ab/cd/preview_edited.jpeg' }])
        .build();
      const editedKey = getRelativeEditedEncodedVideoPath(asset as any);
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.galleryAsset.getEditedEncodedVideo.mockResolvedValue({ id: 'file-id-1', path: editedKey });

      await sut.handleVideoTrimGenerate({ id: asset.id });

      expect(remove.mock.calls).toEqual([['thumbs/owner/ab/cd/preview_edited.jpeg'], [editedKey]]);
    });

    it('never uploads the trimmed video over the transcoded original (S3)', async () => {
      const put = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('mp4')]) as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue({
        ...videoInfoStub.noAudioStreams,
        format: { ...videoInfoStub.noAudioStreams.format, duration: 20 },
      });
      mocks.media.decodeImage.mockResolvedValue(rawBitmap);
      mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

      await sut.handleVideoTrimGenerate({ id: asset.id });

      const nonEditedKey = getRelativeEncodedVideoPath(asset as any);
      const keys = put.mock.calls.map((call) => call[0]);
      expect(keys).not.toContain(nonEditedKey);
    });

    it('uploads the trimmed video only after the thumbnail frame is extracted (S3)', async () => {
      const put = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('mp4')]) as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue({
        ...videoInfoStub.noAudioStreams,
        format: { ...videoInfoStub.noAudioStreams.format, duration: 20 },
      });
      mocks.media.decodeImage.mockResolvedValue(rawBitmap);
      mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

      await sut.handleVideoTrimGenerate({ id: asset.id });

      // persistFile unlinks the local file after upload, so extractFrame MUST run first.
      const extractOrder = mocks.videoTrim.extractFrame.mock.invocationCallOrder[0];
      const putOrder = put.mock.invocationCallOrder[0];
      expect(extractOrder).toBeLessThan(putOrder);
    });

    it('does not delete the edited video it just re-uploaded when re-trimming (S3)', async () => {
      const put = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('mp4')]) as any);

      const remove = vi.fn().mockResolvedValue(void 0);
      const downloadToTemp = vi.fn().mockResolvedValue({ tempPath: '/tmp/original.mp4', cleanup: vi.fn() });
      vi.spyOn(StorageService, 'backendFor').mockReturnValue({ delete: remove, downloadToTemp } as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      const editedKey = getRelativeEditedEncodedVideoPath(asset as any);
      mocks.galleryAsset.getEditedEncodedVideo.mockResolvedValue({ id: 'file-id-1', path: editedKey });
      const withExistingEdit = {
        ...getForGenerateThumbnail(asset),
        files: [
          {
            type: AssetFileType.EncodedVideo,
            isEdited: true,
            path: editedKey,
            isProgressive: false,
            isTransparent: false,
          },
        ],
      };
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(withExistingEdit as any);
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue({
        ...videoInfoStub.noAudioStreams,
        format: { ...videoInfoStub.noAudioStreams.format, duration: 20 },
      });
      mocks.media.decodeImage.mockResolvedValue(rawBitmap);
      mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

      await sut.handleVideoTrimGenerate({ id: asset.id });

      // The key is deterministic, so the re-trim overwrote the same object. syncFiles must
      // NOT then queue a delete for it — that would erase what we just uploaded.
      const deletedFiles = mocks.job.queue.mock.calls
        .filter(([job]) => job.name === JobName.FileDelete)
        .flatMap(([job]) => (job as any).data.files as string[]);
      expect(deletedFiles).not.toContain(editedKey);
      expect(remove).not.toHaveBeenCalled();
    });

    it('uploads the trim thumbnails under _edited keys and stores those keys (S3)', async () => {
      const put = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('data')]) as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue({
        ...videoInfoStub.noAudioStreams,
        format: { ...videoInfoStub.noAudioStreams.format, duration: 20 },
      });
      mocks.media.decodeImage.mockResolvedValue(rawBitmap);
      mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

      await sut.handleVideoTrimGenerate({ id: asset.id });

      const putKeys = put.mock.calls.map((call) => call[0] as string);
      const thumbnailKeys = putKeys.filter((key) => key.startsWith('thumbs/'));

      // preview + thumbnail at minimum (fullsize too, when the config generates one)
      expect(thumbnailKeys.length).toBeGreaterThanOrEqual(2);
      for (const key of thumbnailKeys) {
        expect(key).toContain('_edited');
      }

      // and the keys — not local paths — are what get written to the DB
      const upserted = mocks.asset.upsertFiles.mock.calls.flatMap(([files]) => files as any[]);
      const upsertedThumbs = upserted.filter((file) => file.type !== AssetFileType.EncodedVideo);
      expect(upsertedThumbs.length).toBeGreaterThanOrEqual(2);
      for (const file of upsertedThumbs) {
        expect(file.path.startsWith('/')).toBe(false);
        expect(file.path).toContain('_edited');
      }
    });

    it('never overwrites the non-edited preview or thumbnail objects (S3)', async () => {
      const put = vi.fn().mockResolvedValue(void 0);
      const { StorageService } = await import('src/services/storage.service.js');
      vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({ put } as any);
      mocks.storage.createPlainReadStream.mockReturnValue(makeStream([Buffer.from('data')]) as any);

      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue({
        ...videoInfoStub.noAudioStreams,
        format: { ...videoInfoStub.noAudioStreams.format, duration: 20 },
      });
      mocks.media.decodeImage.mockResolvedValue(rawBitmap);
      mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

      await sut.handleVideoTrimGenerate({ id: asset.id });

      // A trim must not clobber the asset's normal preview/thumbnail objects: every
      // image key it writes carries the _edited marker.
      //
      // Asserted without a bare for-of over a filtered array: with zero thumbnail uploads
      // such a loop never executes and the test passes with no assertions at all.
      const putKeys = put.mock.calls.map((call) => call[0] as string);
      const thumbnailKeys = putKeys.filter((key) => key.startsWith('thumbs/'));

      expect(thumbnailKeys.length).toBeGreaterThanOrEqual(2);
      expect(thumbnailKeys.every((key) => key.includes('_edited'))).toBe(true);

      // and specifically not the non-edited keys, which belong to the untrimmed asset.
      // Derived from the edited keys themselves, so this cannot pass by comparing against
      // a key string that was never a real target.
      for (const editedKey of thumbnailKeys) {
        expect(putKeys).not.toContain(editedKey.replace('_edited', ''));
      }
    });

    it('keeps disk-mode trim paths absolute and uploads nothing (regression guard)', async () => {
      // No getWriteBackend spy: storageBackends.diskBackend is undefined in this spec file,
      // so persistFile takes its disk branch. Nothing here may become a relative key.
      const asset = AssetFactory.from({ type: AssetType.Video }).exif().build();
      mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset));
      mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
      mocks.media.probe.mockResolvedValue({
        ...videoInfoStub.noAudioStreams,
        format: { ...videoInfoStub.noAudioStreams.format, duration: 20 },
      });
      mocks.media.decodeImage.mockResolvedValue(rawBitmap);
      mocks.media.getImageMetadata.mockResolvedValue({ width: 1920, height: 1080 });

      await sut.handleVideoTrimGenerate({ id: asset.id });

      const upserted = mocks.asset.upsertFiles.mock.calls.flatMap(([files]) => files);
      expect(upserted.length).toBeGreaterThanOrEqual(3); // edited video + preview + thumbnail
      for (const file of upserted) {
        expect(file.path.startsWith('/')).toBe(true);
      }
      expect(mocks.storage.createPlainReadStream).not.toHaveBeenCalled();
    });
  });
});
