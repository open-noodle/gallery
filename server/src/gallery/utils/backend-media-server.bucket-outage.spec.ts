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

/** one holder at a time for each name, as the real lock */
const newLock = () => {
  const last = new Map<string, Promise<void>>();
  return async (name: string): Promise<AsyncDisposable> => {
    const previous = last.get(name);
    const { promise, resolve } = Promise.withResolvers<void>();
    last.set(name, promise);
    await previous;
    return { [Symbol.asyncDispose]: () => Promise.resolve(resolve()) };
  };
};

type Job = [string, AssetType, (id: string, ownerId: string) => JobItem];

const thumbnailJob = (id: string): JobItem => ({ name: JobName.AssetGenerateThumbnails, data: { id } });
const editJob = (id: string): JobItem => ({ name: JobName.AssetEditThumbnailGeneration, data: { id } });

const imageJobs: Job[] = [
  ['the thumbnails of a photo', AssetType.Image, thumbnailJob],
  ['the thumbnails of a video', AssetType.Video, thumbnailJob],
  ['the thumbnails of an edited photo', AssetType.Image, editJob],
];
/** the jobs that make one file and save its path themselves */
const oneFileJobs: Job[] = [
  ['a converted video', AssetType.Video, (id) => ({ name: JobName.AssetEncodeVideo, data: { id } })],
  [
    "a person's thumbnail",
    AssetType.Image,
    (_id, ownerId) => ({ name: JobName.PersonGenerateThumbnail, data: { ownerId, personGroupId } }),
  ],
];
/** the jobs that keep a refused file */
const jobs: Job[] = [...imageJobs, ...oneFileJobs];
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
    /** how often the person was saved, which moves the `updatedAt` that tells clients to fetch the picture again */
    let personSaves = 0;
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
    mocks.lock.lock.mockImplementation(newLock());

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
    mocks.galleryAsset.saveFileIfUnchanged.mockImplementation(({ type, readPath, path }) => {
      const row = rows.find((row) => row.type === type && !row.isEdited);
      const isUnchanged = (row?.path ?? null) === readPath;
      if (isUnchanged) {
        save({ type, path, isEdited: false } as FileRow);
      }
      return Promise.resolve(isUnchanged);
    });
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
    const savePerson = (thumbnailPath: string) => {
      personThumbnail = thumbnailPath;
      personSaves++;
    };
    mocks.person.update.mockImplementation(({ thumbnailPath }) => {
      savePerson(thumbnailPath!);
      return Promise.resolve({} as never);
    });
    mocks.storageMigration.updatePersonThumbnailPath.mockImplementation((id, oldPath, newPath) => {
      const isUnchanged = id === personGroupId && personThumbnail === oldPath;
      if (isUnchanged) {
        savePerson(newPath);
      }
      return Promise.resolve(isUnchanged);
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
      personSaves: () => personSaves,
      /** moves a converted video or a person's thumbnail on disk, and its row with it, to another path or an S3 key */
      move: (from: string, to: string) => {
        (isDiskPath(to) ? disk : bucket).set(to, disk.get(from)!);
        if (type === AssetType.Video) {
          save({ type: AssetFileType.EncodedVideo, path: to, isEdited: false } as FileRow);
        } else {
          savePerson(to);
        }
        disk.delete(from);
      },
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

  it.each(jobs)('replaces %s in the bucket without queueing the deletion of the new one', async (...args) => {
    const [, type, job] = args;
    const { asset, paths, queued, run } = setup(type);
    isBucketWritable = true;
    await run(job(asset.id, asset.ownerId));
    const [before, objects] = [paths(), new Map(bucket)];

    await run(job(asset.id, asset.ownerId));

    expect(paths()).toEqual(before);
    expect(before.filter((path) => bucket.get(path) === objects.get(path))).toEqual([]);
    expect(stored()).toEqual({ disk: [asset.originalPath], bucket: before });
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

  it.each([
    ['everything', () => true],
    ['only an image', (key: string) => !key.endsWith('.mp4')],
    ['only the video', (key: string) => key.endsWith('.mp4')],
  ])('fails a trim, as before, when the bucket refuses %s of it', async (_name, isRefused) => {
    const [, type, job] = trimJob;
    const { asset, mocks, paths, run } = setup(type);
    beforePut = (key) => {
      isBucketWritable = !isRefused(key);
      return Promise.resolve();
    };

    await expect(run(job(asset.id, asset.ownerId))).rejects.toThrow(refusal);

    expect(paths()).toEqual([]);
    expect(stored().disk).not.toContain(getEditedEncodedVideoPath(asset));
    expect(mocks.videoTrim.setDuration).not.toHaveBeenCalled();
  });

  it.each(jobs)('keeps %s on disk until the database names the bucket', async (...args) => {
    const [, type, job] = args;
    const { asset, mocks, paths, run } = setup(type);
    await run(job(asset.id, asset.ownerId));
    const kept = paths();

    isBucketWritable = true;
    const outage = new Error('the database is down');
    mocks.asset.upsertFile.mockRejectedValueOnce(outage);
    mocks.asset.upsertFiles.mockRejectedValueOnce(outage);
    mocks.person.update.mockRejectedValueOnce(outage);
    await run(job(asset.id, asset.ownerId)).catch((error) => expect(error).toBe(outage));

    expect(kept.length).toBeGreaterThan(0);
    expect(paths()).toEqual(kept);
    expect(kept.filter((path) => !isStored(path))).toEqual([]);
  });

  it.each(oneFileJobs)('deletes %s on disk itself once it is in the bucket', async (...args) => {
    const [, type, job] = args;
    const { asset, paths, queued, run } = setup(type);
    await run(job(asset.id, asset.ownerId));

    isBucketWritable = true;
    await run(job(asset.id, asset.ownerId));

    expect(stored()).toEqual({ disk: [asset.originalPath], bucket: paths() });
    // a queued deletion could run after the next job has made its file at the same path
    expect(queued).toEqual([]);
  });

  it.each(
    oneFileJobs.flatMap(([name, type, job]) => [
      [`${name} that was kept on disk`, type, job, true] as const,
      [`${name} made for the first time`, type, job, false] as const,
    ]),
  )('leaves %s in the bucket when it got there while a new version was refused', async (_name, type, job, isKept) => {
    const { asset, mocks, move, paths, run } = setup(type);
    if (isKept) {
      await run(job(asset.id, asset.ownerId));
      expect(paths().filter((path) => isDiskPath(path))).toHaveLength(1);
    }

    // a storage migration, or another job that makes it, takes it there right after this job has looked whether its own
    // file is still on disk
    let key: string | undefined;
    mocks.storage.checkFileExists.mockImplementationOnce((path) => {
      key = toS3Key(path, mediaLocation)!;
      move(path, key);
      return Promise.resolve(true);
    });
    const result = await run(job(asset.id, asset.ownerId)).catch((error) => error);

    expect(paths()).toEqual([key]);
    expect(stored()).toEqual({ disk: [asset.originalPath], bucket: [key] });
    expect(result).toBe(refusal);
  });

  it.each(oneFileJobs)('keeps %s once when two jobs make it at the same time', async (...args) => {
    const [, type, job] = args;
    const { asset, mocks, paths, run } = setup(type);

    // the second job starts and ends after the first one has read that there is no file yet
    mocks.storage.checkFileExists.mockImplementationOnce(async (path) => {
      await run(job(asset.id, asset.ownerId));
      return disk.has(path);
    });
    await run(job(asset.id, asset.ownerId));

    expect(paths()).toHaveLength(1);
    expect(stored()).toEqual({ disk: [asset.originalPath, ...paths()].toSorted(), bucket: [] });
  });

  it.each(oneFileJobs)('keeps %s in place of an earlier version at another path on disk', async (...args) => {
    const [, type, job] = args;
    const { asset, move, paths, run } = setup(type);
    await run(job(asset.id, asset.ownerId));
    const [kept] = paths();
    // such as a person's thumbnail from before the image format was changed
    move(kept, `${kept}.old`);

    await run(job(asset.id, asset.ownerId));

    expect(paths()).toEqual([kept]);
    expect(isStored(kept)).toBe(true);
  });

  it.each(jobs)('keeps a new version of %s at the same path while the bucket still refuses', async (...args) => {
    const [, type, job] = args;
    const { asset, paths, run } = setup(type);
    await run(job(asset.id, asset.ownerId));
    const kept = paths();
    const contents = kept.map((path) => disk.get(path));

    await run(job(asset.id, asset.ownerId));

    expect(paths()).toEqual(kept);
    for (const [i, path] of kept.entries()) {
      expect(disk.get(path)).toEqual(expect.stringContaining('render'));
      expect(disk.get(path)).not.toBe(contents[i]);
    }
  });

  it('saves a person again when a new thumbnail stays at the same path, so that clients fetch it', async () => {
    const [, type, job] = oneFileJobs[1];
    const { asset, paths, personSaves, run } = setup(type);
    await run(job(asset.id, asset.ownerId));
    const [kept, before] = [paths(), personSaves()];

    await run(job(asset.id, asset.ownerId));

    expect(paths()).toEqual(kept);
    expect(personSaves()).toBe(before + 1);
  });

  it.each(
    [
      // such as an upload's own job, and "Missing" pressed meanwhile
      ['two thumbnail jobs', thumbnailJob, thumbnailJob, ''] as const,
      // such as an edit right after the upload, or "All" on an edited photo: both make the edited files
      ['a thumbnail job and an edit job', thumbnailJob, editJob, '_edited'] as const,
    ].flatMap(([name, first, second, shared]) => [
      [`${name} make the files of a new photo`, first, second, shared, false] as const,
      [`${name} make files that were kept on disk again`, first, second, shared, true] as const,
    ]),
  )('ends with every file in the bucket when %s at once', async (_name, first, second, shared, isKept) => {
    // the second job starts while the first one sends a file that both make, and the bucket refuses the nth upload from then
    for (let n = 1; n <= 10; n++) {
      disk.clear();
      bucket.clear();
      isBucketWritable = false;
      const { asset, paths, run } = setup(AssetType.Image);
      if (isKept) {
        await run(first(asset.id));
      }

      isBucketWritable = true;
      const errors = new Set<unknown>();
      let uploads = 0;
      let other: Promise<unknown> | undefined;
      beforePut = (key) => {
        if (key.includes(shared)) {
          other ??= run(second(asset.id)).catch((error) => errors.add(error));
        }
        return other && ++uploads === n ? Promise.reject(refusal) : Promise.resolve();
      };
      await run(first(asset.id)).catch((error) => errors.add(error));
      await other;
      beforePut = () => Promise.resolve();

      expect({ n, missing: paths().filter((path) => !isStored(path)) }).toEqual({ n, missing: [] });
      expect(paths().length).toBeGreaterThan(0);
      expect(stored().bucket).toEqual(paths());
      // no job fails because the other one has deleted its file
      expect([...errors].filter((error) => error !== refusal)).toEqual([]);
    }
  });

  it.each([
    ['a thumbnail job', thumbnailJob, editJob],
    ['an edit job', editJob, thumbnailJob],
  ])('reads the files of a photo again only after %s has saved its own', async (_name, first, second) => {
    const { asset, mocks, paths, run } = setup(AssetType.Image);
    isBucketWritable = true;
    const read = mocks.assetJob.getForGenerateThumbnailJob.getMockImplementation()!;
    const savedFiles: number[] = [];
    mocks.assetJob.getForGenerateThumbnailJob.mockImplementation((id) => {
      savedFiles.push(paths().length);
      return read(id);
    });
    let other: Promise<unknown> | undefined;
    beforePut = async () => {
      other ??= run(second(asset.id));
      // time for the other job to read the files, if nothing holds it
      await new Promise((resolve) => setTimeout(resolve, 5));
    };

    await run(first(asset.id));
    await other;

    expect(savedFiles).toEqual([0, expect.any(Number)]);
    expect(savedFiles[1]).toBeGreaterThan(0);
  });

  it.each(imageJobs)('makes %s while an upload or a move of the original holds its lock', async (...args) => {
    const [, type, job] = args;
    const { asset, mocks, paths, run } = setup(type);
    await using _original = await mocks.lock.lock(asset.id);

    await run(job(asset.id, asset.ownerId));

    expect(paths().length).toBeGreaterThan(0);
    // one lock for each asset, not one for all of them
    expect(mocks.lock.lock).toHaveBeenLastCalledWith(expect.stringMatching(`.+${asset.id}`));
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
    expect(mocks.lock.lock).not.toHaveBeenCalled();
    expect(mocks.logger.error).not.toHaveBeenCalled();
  });
});
