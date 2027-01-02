import { Kysely } from 'kysely';
import { writeFile } from 'node:fs/promises';
import { beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { AssetFileType, AssetType, JobName, SourceType, SystemMetadataKey } from 'src/enum.js';
import { FaceDissolveRepository } from 'src/gallery/repositories/face-dissolve.repository.js';
import { VideoFaceRepository } from 'src/gallery/repositories/video-face.repository.js';
import { FaceDissolveService } from 'src/gallery/services/face-dissolve.service.js';
import { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import { DissolveScope } from 'src/gallery/utils/face-dissolve.js';
import { VideoFrameReader } from 'src/gallery/utils/video-frames.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { FaceRepairRepository } from 'src/repositories/face-repair.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MachineLearningRepository } from 'src/repositories/machine-learning.repository.js';
import { MediaRepository } from 'src/repositories/media.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { PersonService } from 'src/services/person.service.js';
import { StorageService } from 'src/services/storage.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

// The video half of face-dissolve.sticks.spec.ts: videos are re-scanned by VideoFaceDetector, which matches what it
// finds against the stored faces itself. Only the frames and the ML answers are made up.

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

const CONFIG = {
  machineLearning: {
    facialRecognition: {
      enabled: true,
      minFaces: 3,
      maxDistance: 0.5,
      video: { enabled: true, sampleInterval: 2, sceneDetection: false, maxFrames: 1800 },
    },
  },
};

/** A unit vector along one axis; two different axes are at distance 1. */
const axis = (index: number) => `[${Array.from({ length: 512 }, (_, i) => (i === index ? 1 : 0)).join(',')}]`;

const seen = (index: number, x1: number) => ({
  boundingBox: { x1, y1: 300, x2: x1 + 150, y2: 450 },
  embedding: axis(index),
  score: 0.95,
});

const setup = async () => {
  clearConfigCache();
  const metadata = (ctx: { getMock: (repository: typeof SystemMetadataRepository) => any }) =>
    ctx
      .getMock(SystemMetadataRepository)
      .get.mockImplementation((key: SystemMetadataKey) =>
        Promise.resolve(key === SystemMetadataKey.SystemConfig ? CONFIG : undefined),
      );

  const person = newMediumService(PersonService, {
    database: db,
    real: [
      AssetRepository,
      AssetJobRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      PersonRepository,
      SharedSpaceRepository,
      VideoFaceRepository,
    ],
    mock: [
      JobRepository,
      LoggingRepository,
      MachineLearningRepository,
      MediaRepository,
      StorageRepository,
      SystemMetadataRepository,
    ],
  });
  metadata(person.ctx);
  const jobs = person.ctx.getMock(JobRepository);
  jobs.queue.mockResolvedValue();
  jobs.queueAll.mockResolvedValue();
  person.ctx.getMock(MediaRepository).probe.mockResolvedValue({
    format: { duration: 6, bitrate: 0, isFragmented: false },
    videoStreams: [{ index: 0, width: 1920, height: 1080 }],
    audioStreams: [],
  } as any);

  const dissolve = newMediumService(FaceDissolveService, {
    database: db,
    real: [
      ConfigRepository,
      DatabaseRepository,
      FaceDissolveRepository,
      FacePersonVerdictRepository,
      FaceRepairRepository,
      PersonRepository,
      SharedSpaceRepository,
    ],
    mock: [JobRepository, LoggingRepository, SystemMetadataRepository],
  });
  metadata(dissolve.ctx);
  const dissolveJobs = dissolve.ctx.getMock(JobRepository);
  dissolveJobs.isActive.mockResolvedValue(false);
  dissolveJobs.queue.mockResolvedValue();
  dissolveJobs.queueAll.mockResolvedValue();

  const { ctx } = person;
  const { user } = await ctx.newUser();
  const { asset } = await ctx.newAsset({ ownerId: user.id, type: AssetType.Video });
  await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, path: `/preview/${asset.id}.webp` });
  await ctx.newExif({ assetId: asset.id, exifImageHeight: 1080, exifImageWidth: 1920 });

  /** Runs a non-forced scan of the video with these faces in every sampled frame. */
  const scan = async (...faces: ReturnType<typeof seen>[]) => {
    ctx
      .getMock(MachineLearningRepository)
      .detectFaces.mockResolvedValue({ imageWidth: 1920, imageHeight: 1080, faces });
    jobs.queueAll.mockClear();
    await person.sut.handleDetectFaces({ id: asset.id });
    return jobs.queueAll.mock.calls
      .flatMap(([batch]) => batch)
      .filter((job) => job.name === JobName.FacialRecognition)
      .map((job) => (job.data as { id: string }).id);
  };
  const faces = () =>
    db
      .selectFrom('asset_face')
      .select(['id', 'deletedAt', 'personGroupId', 'boundingBoxX1'])
      .where('assetId', '=', asset.id)
      .orderBy('boundingBoxX1')
      .execute();
  /** Gives the face a person and dissolves that person. */
  const dissolveFace = async (faceId: string) => {
    const { person: junk } = await ctx.newPerson({ ownerId: user.id, name: 'Junk' });
    await db
      .updateTable('asset_face')
      .set({ personGroupId: junk.personGroupId, sourceType: SourceType.MachineLearning })
      .where('id', '=', faceId)
      .execute();
    await dissolve.sut.apply(factory.auth({ user: { id: user.id } }), junk.personGroupId, {
      scope: DissolveScope.All,
      expectedFaceCount: 1,
    });
  };
  return { scan, faces, dissolveFace };
};

describe('a dissolved video face stays gone', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    const backend = { put: vi.fn(), delete: vi.fn().mockResolvedValue(undefined) };
    vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue(backend as any);
    vi.spyOn(BackendMediaServer.prototype, 'backendFor').mockResolvedValue(backend as any);
    vi.spyOn(BackendMediaServer.prototype, 'ensureLocalFile').mockResolvedValue({
      localPath: '/data/video.mp4',
      cleanup: () => Promise.resolve(),
      [Symbol.asyncDispose]: () => Promise.resolve(),
    });
    vi.spyOn(VideoFrameReader.prototype, 'extractFrame').mockImplementation((_input, output) =>
      writeFile(output, 'frame'),
    );
    vi.spyOn(VideoFrameReader.prototype, 'getDimensions').mockResolvedValue({ width: 1920, height: 1080 });
    vi.spyOn(VideoFrameReader.prototype, 'measureSharpness').mockResolvedValue(300);
  });

  it('re-scanning the video finds the same face and neither adds nor recognizes it', async () => {
    const { scan, faces, dissolveFace } = await setup();
    await scan(seen(0, 100));
    const [face] = await faces();
    await dissolveFace(face.id);

    const recognized = await scan(seen(0, 100));

    const after = await faces();
    expect(after).toHaveLength(1);
    expect(after[0]).toMatchObject({ id: face.id, personGroupId: null });
    expect(after[0].deletedAt).toBeInstanceOf(Date);
    expect(recognized).toEqual([]);
  });

  it('still adds somebody else the re-scan finds', async () => {
    const { scan, faces, dissolveFace } = await setup();
    await scan(seen(0, 100));
    const [face] = await faces();
    await dissolveFace(face.id);

    const recognized = await scan(seen(0, 100), seen(1, 900));

    const after = await faces();
    expect(after).toHaveLength(2);
    expect(after[0].id).toBe(face.id);
    expect(after[1]).toMatchObject({ boundingBoxX1: 900, deletedAt: null });
    expect(recognized).toEqual([after[1].id]);
  });

  it('keeps a hidden face the re-scan no longer finds, so it can still be restored', async () => {
    const { scan, faces, dissolveFace } = await setup();
    await scan(seen(0, 100));
    const [face] = await faces();
    await dissolveFace(face.id);

    await scan();

    await expect(faces()).resolves.toMatchObject([{ id: face.id, deletedAt: expect.any(Date) }]);
  });

  it('gives a face on show its own match before a hidden one', async () => {
    const { scan, faces, dissolveFace } = await setup();
    await scan(seen(0, 100), seen(1, 900));
    const [first, second] = await faces();
    await dissolveFace(second.id);

    const recognized = await scan(seen(0, 120), seen(1, 920));

    const after = await faces();
    expect(after).toHaveLength(2);
    expect(after[0]).toMatchObject({ id: first.id, boundingBoxX1: 120, deletedAt: null });
    expect(after[1]).toMatchObject({ id: second.id, boundingBoxX1: 900, deletedAt: expect.any(Date) });
    expect(recognized).toEqual([first.id]);
  });
});
