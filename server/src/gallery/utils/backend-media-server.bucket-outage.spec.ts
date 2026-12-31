/**
The files Gallery makes for photos, videos and people while the S3 bucket refuses writes.

The real job handlers run against an in-memory disk and bucket. A job that fails is not retried, and the jobs that make
an uploaded photo searchable are queued only after a thumbnail job that succeeded, so a refused file has to stay on
disk, where its row names it. A file the bucket already has an earlier version of is different: that object is still
good, so the job fails and changes nothing.
*/
import { Readable } from 'node:stream';
import { DiskStorageBackend, isDiskPath } from 'src/backends/disk-storage.backend.js';
import { StorageCore } from 'src/cores/storage.core.js';
import { AssetFileType, AssetType, JobName, QueueName } from 'src/enum.js';
import { VideoTrimService } from 'src/gallery/services/video-trim.service.js';
import { toS3Key } from 'src/gallery/utils/s3-key.js';
import { storageBackends } from 'src/gallery/utils/storage-backends.js';
import { getEditedEncodedVideoPath } from 'src/gallery/utils/storage-keys.js';
import { JobService } from 'src/services/job.service.js';
import type { Bitmap, JobItem } from 'src/types.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { probeStub, videoInfoStub } from 'test/fixtures/media.stub.js';
import { personThumbnailStub } from 'test/fixtures/person.stub.js';
import { getForAsset, getForGenerateThumbnail } from 'test/mappers.js';
import { newUuid } from 'test/small.factory.js';
import { newTestService } from 'test/utils.js';

type FileRow = { type: AssetFileType; path: string; isEdited: boolean; isProgressive: boolean; isTransparent: boolean };

const mediaLocation = '/data';
const refusal = new Error('the bucket refuses writes');
const contentTypes: Record<string, string> = { jpeg: 'image/jpeg', webp: 'image/webp', mp4: 'video/mp4' };
const personGroupId = newUuid();

type Job = [string, AssetType, (id: string, ownerId: string) => JobItem];

const thumbnailJob = (id: string): JobItem => ({ name: JobName.AssetGenerateThumbnails, data: { id } });
const editJob = (id: string): JobItem => ({ name: JobName.AssetEditThumbnailGeneration, data: { id } });

const imageJobs: Job[] = [
  ['the thumbnails of a photo', AssetType.Image, thumbnailJob],
  ['the thumbnails of a video', AssetType.Video, thumbnailJob],
  ['the thumbnails of an edited photo', AssetType.Image, editJob],
];
/** the jobs that keep a refused file */
const jobs: Job[] = [
  ...imageJobs,
  ['a converted video', AssetType.Video, (id) => ({ name: JobName.AssetEncodeVideo, data: { id } })],
  [
    "a person's thumbnail",
    AssetType.Image,
    (_id, ownerId) => ({ name: JobName.PersonGenerateThumbnail, data: { ownerId, personGroupId } }),
  ],
];
const trimJob: Job = [
  'a trimmed video',
  AssetType.Video,
  (id) => ({ name: JobName.AssetVideoTrimGenerate, data: { id } }),
];

describe('files made while the bucket refuses writes', () => {
  /** what is stored at each disk path and at each S3 key */
  let disk: Map<string, string>;
  let bucket: Map<string, string>;
  let isBucketWritable: boolean;
  /** the content type each S3 key was sent with */
  let sentTypes: Map<string, string | undefined>;
  /** runs before each file is sent */
  let beforePut: (key: string) => Promise<void>;

  beforeEach(() => {
    disk = new Map();
    bucket = new Map();
    isBucketWritable = false;
    sentTypes = new Map();
    beforePut = () => Promise.resolve();

    vi.spyOn(StorageCore, 'getMediaLocation').mockReturnValue(mediaLocation);
    storageBackends.writeBackendType = 's3';
    storageBackends.s3Backend = {
      put: async (key: string, source: Readable, options?: { contentType?: string }) => {
        await beforePut(key);
        sentTypes.set(key, options?.contentType);
        const content = Buffer.concat(await source.toArray()).toString();
        if (!isBucketWritable) {
          throw refusal;
        }
        bucket.set(key, content);
      },
      delete: (key: string) => Promise.resolve(void bucket.delete(key)),
    } as never;
  });

  afterEach(() => {
    storageBackends.writeBackendType = 'disk';
    storageBackends.s3Backend = undefined;
    storageBackends.diskBackend = undefined as never;
    // vitest.config.mjs sets no restoreMocks, so a spy would leak into later tests
    vi.restoreAllMocks();
  });

  /** an asset whose original is on disk, with the services that process it */
  const setup = (type: AssetType) => {
    const factory = AssetFactory.from({ type }).exif({ exifImageWidth: 1000, exifImageHeight: 1000 });
    const asset = (type === AssetType.Image ? factory.edit() : factory).build();
    let rows: FileRow[] = [];
    let personThumbnail = '';
    let renders = 0;
    const queued: JobItem[] = [];

    // VideoTrimService is a MediaService, so it has the handler of every job above
    const { sut: media, mocks } = newTestService(VideoTrimService);
    const { sut: service } = newTestService(JobService, {
      asset: mocks.asset as never,
      assetEdit: mocks.assetEdit as never,
      job: mocks.job as never,
      logger: mocks.logger as never,
    });
    storageBackends.diskBackend = new DiskStorageBackend(mediaLocation, mocks.storage as never);

    disk.set(asset.originalPath, 'original');
    const render = (path: unknown) => Promise.resolve(void disk.set(path as string, `render ${++renders}`));
    mocks.media.decodeImage.mockResolvedValue({
      width: 1000,
      height: 1000,
      isTransparent: false,
      [Symbol.dispose]: () => {},
    } as Bitmap);
    mocks.media.generateThumbhash.mockResolvedValue(Buffer.from('thumbhash'));
    mocks.media.generateThumbnail.mockImplementation((_bitmap, _options, path) => render(path));
    mocks.media.transcode.mockImplementation((_input, path) => render(path));
    mocks.media.probe.mockResolvedValue(videoInfoStub.videoStreamH264);
    mocks.videoTrim.get.mockResolvedValue({ startTime: 5, endTime: 25 });
    mocks.videoTrim.trim.mockImplementation((_input, path) => render(path));

    mocks.storage.checkFileExists.mockImplementation((path) => Promise.resolve(disk.has(path)));
    mocks.storage.createPlainReadStream.mockImplementation((path) => {
      // opened when it is read, as a real one is
      const read = async function* () {
        await Promise.resolve();
        if (!disk.has(path)) {
          throw new Error(`ENOENT: no such file or directory, open '${path}'`);
        }
        yield Buffer.from(disk.get(path)!);
      };
      return Readable.from(read()) as never;
    });
    mocks.storage.unlink.mockImplementation((path) => Promise.resolve(void disk.delete(path)));
    mocks.storage.rename.mockImplementation((from, to) => {
      disk.set(to, disk.get(from)!);
      return Promise.resolve(void disk.delete(from));
    });

    mocks.person.getFaces.mockResolvedValue([]);
    mocks.ocr.getByAssetId.mockResolvedValue([]);
    mocks.asset.getById.mockResolvedValue(getForAsset(asset));
    mocks.assetEdit.getWithSyncInfo.mockResolvedValue([]);
    mocks.asset.getByIdsWithAllRelationsButStacks.mockResolvedValue([getForAsset(asset)] as never);
    mocks.assetJob.getForGenerateThumbnailJob.mockImplementation(() => {
      const streams = type === AssetType.Video ? probeStub.videoStreamH264 : {};
      // the query leaves converted and trimmed videos out
      const files = rows.filter((row) => row.type !== AssetFileType.EncodedVideo);
      return Promise.resolve({ ...getForGenerateThumbnail(asset), ...streams, files } as never);
    });
    mocks.assetJob.getForVideoConversion.mockImplementation(() =>
      Promise.resolve({ ...asset, ...probeStub.matroskaContainer, files: rows } as never),
    );
    const save = (file: FileRow) => {
      rows = [...rows.filter(({ type, isEdited }) => type !== file.type || isEdited !== file.isEdited), file];
    };
    mocks.asset.upsertFile.mockImplementation((file) => Promise.resolve(save(file as FileRow)));
    mocks.asset.upsertFiles.mockImplementation((files) => {
      for (const file of files) {
        save(file as FileRow);
      }
      return Promise.resolve();
    });
    mocks.person.getDataForThumbnailGenerationJob.mockImplementation(() =>
      Promise.resolve({
        ...personThumbnailStub.newThumbnailMiddle,
        originalPath: asset.originalPath,
        thumbnailPath: personThumbnail,
      }),
    );
    mocks.person.update.mockImplementation(({ thumbnailPath }) => {
      personThumbnail = thumbnailPath!;
      return Promise.resolve({} as never);
    });

    // a FileDelete runs at once, every other job is only collected
    mocks.job.queueAll.mockImplementation((items) => {
      for (const item of items) {
        if (item.name === JobName.FileDelete) {
          for (const path of item.data.files) {
            (isDiskPath(path!) ? disk : bucket).delete(path!);
          }
        }
        queued.push(item);
      }
      return Promise.resolve();
    });
    mocks.job.queue.mockImplementation((item) => mocks.job.queueAll([item]));
    mocks.job.run.mockImplementation((item) => {
      switch (item.name) {
        case JobName.AssetGenerateThumbnails: {
          return media.handleGenerateThumbnails(item.data);
        }
        case JobName.AssetEncodeVideo: {
          return media.handleVideoConversion(item.data);
        }
        case JobName.AssetEditThumbnailGeneration: {
          return media.handleAssetEditThumbnailGeneration(item.data);
        }
        case JobName.AssetVideoTrimGenerate: {
          return media.handleVideoTrimGenerate(item.data);
        }
        case JobName.PersonGenerateThumbnail: {
          return media.handleGeneratePersonThumbnail(item.data);
        }
        default: {
          throw new Error(`no handler for ${item.name}`);
        }
      }
    });

    return {
      asset,
      mocks,
      queued,
      run: (item: JobItem) => service.onJobRun(QueueName.ThumbnailGeneration, item),
      /** the path every row names */
      paths: () => [...rows.map(({ path }) => path), personThumbnail].filter(Boolean).toSorted(),
      types: () => rows.map(({ type }) => type),
    };
  };

  const stored = () => ({ disk: disk.keys().toArray().toSorted(), bucket: bucket.keys().toArray().toSorted() });
  const isStored = (path: string) => (isDiskPath(path) ? disk : bucket).has(path);

  describe('for an upload', () => {
    it('queues the jobs that make a photo searchable', async () => {
      const { asset, queued, run, types } = setup(AssetType.Image);
      const data = { id: asset.id, source: 'upload' as const };

      await run({ name: JobName.AssetGenerateThumbnails, data });

      expect(queued).toEqual([
        { name: JobName.SmartSearch, data },
        { name: JobName.AssetDetectFaces, data },
        { name: JobName.Ocr, data },
      ]);
      expect(types()).toEqual(expect.arrayContaining([AssetFileType.Preview, AssetFileType.Thumbnail]));
    });

    it('converts a video as well', async () => {
      const { asset, queued, run, types } = setup(AssetType.Video);
      const data = { id: asset.id, source: 'upload' as const };

      await run({ name: JobName.AssetGenerateThumbnails, data });
      expect(queued).toContainEqual({ name: JobName.AssetEncodeVideo, data });
      await run({ name: JobName.AssetEncodeVideo, data });

      expect(types()).toEqual([AssetFileType.Preview, AssetFileType.Thumbnail, AssetFileType.EncodedVideo]);
    });
  });

  it.each(jobs)('keeps %s on disk, at the path a storage migration to S3 maps to its key', async (...args) => {
    const [, type, job] = args;
    const { asset, mocks, paths, run } = setup(type);

    await run(job(asset.id, asset.ownerId));

    const kept = paths();
    expect(kept.length).toBeGreaterThan(0);
    expect(stored()).toEqual({ disk: [asset.originalPath, ...kept].toSorted(), bucket: [] });
    expect(mocks.logger.error.mock.calls.map(([message]) => String(message)).toSorted()).toEqual(
      kept.map((path) => `Failed to move ${path} to the storage backend, so it stays on disk: ${refusal}`),
    );

    // made again once the bucket works, each file gets the key its disk path maps to, and nothing is left on disk
    isBucketWritable = true;
    await run(job(asset.id, asset.ownerId));

    expect(paths()).toEqual(kept.map((path) => toS3Key(path, mediaLocation)));
    expect(stored()).toEqual({ disk: [asset.originalPath], bucket: paths() });
    expect(paths().map((path) => sentTypes.get(path))).toEqual(
      paths().map((path) => contentTypes[path.split('.').pop()!]),
    );
  });

  it.each([...jobs, trimJob])('leaves %s in the bucket alone when a new version is refused', async (...args) => {
    const [, type, job] = args;
    const { asset, paths, queued, run } = setup(type);
    isBucketWritable = true;
    await run(job(asset.id, asset.ownerId));
    const [before, objects] = [paths(), new Map(bucket)];
    expect(before.length).toBeGreaterThan(0);
    expect(stored()).toEqual({ disk: [asset.originalPath], bucket: before });

    isBucketWritable = false;
    await expect(run(job(asset.id, asset.ownerId))).rejects.toThrow(refusal);

    expect(paths()).toEqual(before);
    expect(bucket).toEqual(objects);
    expect(queued).toEqual([]);
  });

  it('keeps the files of a first edit on disk, beside the thumbnails in the bucket', async () => {
    const { asset, paths, run } = setup(AssetType.Image);
    const edits = asset.edits.splice(0);
    isBucketWritable = true;
    await run(thumbnailJob(asset.id));
    const [before, objects] = [paths(), new Map(bucket)];

    isBucketWritable = false;
    asset.edits.push(...edits);
    await run(editJob(asset.id));

    const edited = paths().filter((path) => !before.includes(path));
    expect(edited.length).toBeGreaterThan(0);
    expect(stored()).toEqual({ disk: [asset.originalPath, ...edited].toSorted(), bucket: before });
    expect(bucket).toEqual(objects);
  });

  it('names each file where it is when the bucket takes only one of them', async () => {
    const { asset, paths, run } = setup(AssetType.Image);
    beforePut = () => {
      isBucketWritable = bucket.size === 0;
      return Promise.resolve();
    };

    await run(thumbnailJob(asset.id));

    expect(bucket.size).toBe(1);
    expect(stored().disk.length).toBeGreaterThan(1);
    expect(paths()).toEqual(
      [...bucket.keys(), ...disk.keys()].filter((path) => path !== asset.originalPath).toSorted(),
    );
  });

  it('fails a trim, as before, and keeps no trimmed video that nothing names', async () => {
    const [, type, job] = trimJob;
    const { asset, mocks, paths, run } = setup(type);

    await expect(run(job(asset.id, asset.ownerId))).rejects.toThrow(refusal);

    expect(paths()).toEqual([]);
    expect(stored().bucket).toEqual([]);
    expect(stored().disk).not.toContain(getEditedEncodedVideoPath(asset));
    expect(mocks.videoTrim.setDuration).not.toHaveBeenCalled();
  });

  it.each(imageJobs)('keeps %s on disk until their rows name the bucket', async (...args) => {
    const [, type, job] = args;
    const { asset, mocks, paths, run } = setup(type);
    await run(job(asset.id, asset.ownerId));
    const kept = paths();

    isBucketWritable = true;
    mocks.asset.upsertFiles.mockRejectedValueOnce(new Error('the database is down'));
    await expect(run(job(asset.id, asset.ownerId))).rejects.toThrow('the database is down');

    expect(paths()).toEqual(kept);
    expect(kept.filter((path) => !isStored(path))).toEqual([]);
  });

  it.each([
    ['a new photo', false],
    ['a photo whose files were kept on disk', true],
  ])('names no missing file when two jobs make the files of %s at once', async (_name, isKept) => {
    const { asset, paths, run } = setup(AssetType.Image);
    if (isKept) {
      await run(thumbnailJob(asset.id));
    }

    // "All" queues both jobs for an edited photo, and both make its edited files
    isBucketWritable = true;
    beforePut = async (key) => {
      if (!key.includes('_edited')) {
        return;
      }
      beforePut = () => Promise.resolve();
      await run(editJob(asset.id));
    };
    // the first job can fail, because the second one has uploaded and deleted a file it still needs
    await run(thumbnailJob(asset.id)).catch(() => {});

    expect(paths().length).toBeGreaterThan(0);
    expect(paths().filter((path) => !isStored(path))).toEqual([]);
  });

  it.each([...jobs, trimJob])('writes %s to disk on a server that does not use S3', async (...args) => {
    const [, type, job] = args;
    storageBackends.writeBackendType = 'disk';
    storageBackends.s3Backend = undefined;
    const { asset, mocks, paths, queued, run } = setup(type);

    // twice: the second run makes the same files again
    await run(job(asset.id, asset.ownerId));
    const made = paths();
    await run(job(asset.id, asset.ownerId));

    expect(made.length).toBeGreaterThan(0);
    expect(paths()).toEqual(made);
    expect(stored().disk).toEqual([asset.originalPath, ...made].toSorted());
    expect(queued).toEqual([]);
    expect(mocks.storage.createPlainReadStream).not.toHaveBeenCalled();
    expect(mocks.storage.checkFileExists).not.toHaveBeenCalled();
    expect(mocks.logger.error).not.toHaveBeenCalled();
  });
});
