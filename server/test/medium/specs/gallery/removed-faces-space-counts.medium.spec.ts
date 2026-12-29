/**
The photo counts of space people when something other than a person deletes faces: face detection that runs again, faces
imported from a file whose metadata changed, and faces of a video that are combined.
*/
import { Kysely } from 'kysely';
import { Stats } from 'node:fs';
import { AssetFileType, AssetType, JobName, JobStatus, SharedSpaceRole, SourceType } from 'src/enum.js';
import { VideoFaceRepository } from 'src/gallery/repositories/video-face.repository.js';
import { VideoFaceService } from 'src/gallery/services/video-face.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MachineLearningRepository } from 'src/repositories/machine-learning.repository.js';
import { MetadataRepository } from 'src/repositories/metadata.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { MetadataService } from 'src/services/metadata.service.js';
import { PersonService } from 'src/services/person.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory, newEmbedding } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = async () => {
  clearConfigCache();
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AssetJobRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      MetadataRepository,
      PersonRepository,
      SharedSpaceRepository,
      TagRepository,
      UserRepository,
      VideoFaceRepository,
    ],
    mock: [
      EventRepository,
      JobRepository,
      LoggingRepository,
      MachineLearningRepository,
      ResourceRepository,
      StorageRepository,
      SystemMetadataRepository,
    ],
  });
  ctx.getMock(SystemMetadataRepository).get.mockResolvedValue({
    metadata: { faces: { import: true } },
    machineLearning: { facialRecognition: { minFaces: 1 } },
  } as never);
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(StorageRepository).unlink.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  const spaces = ctx.getService(SharedSpaceService);

  const { user: owner } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const spaceIds: string[] = [];
  for (let index = 0; index < 2; index++) {
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });
    spaceIds.push(space.id);
  }

  /** Puts a photo or video in both spaces, where the real face match gives its faces to the space people. */
  const share = async (assetId: string) => {
    for (const spaceId of spaceIds) {
      await ctx.newSharedSpaceAsset({ spaceId, assetId, addedById: owner.id });
      await spaces.handleSharedSpaceFaceMatch({ spaceId, assetId });
    }
  };

  /** A face the machine found, of `person`. */
  const newFace = async (assetId: string, person: { personGroupId: string }) => {
    const { result: faceId } = await ctx.newAssetFace({
      assetId,
      personGroupId: person.personGroupId,
      sourceType: SourceType.MachineLearning,
    });
    await ctx.database.insertInto('face_search').values({ faceId, embedding: newEmbedding() }).execute();
    const identities = ctx.get(FaceIdentityRepository);
    const identity = await identities.ensurePersonIdentity(person.personGroupId);
    await identities.linkFace({ assetFaceId: faceId, identityId: identity.id, source: 'owner-person' });
    return faceId;
  };

  /** The people of each space with their counts, as the member sees them. */
  const seen = () =>
    Promise.all(
      spaceIds.map(async (spaceId) => {
        const list = await spaces.getSpacePeople(factory.auth({ user: { id: member.id } }), spaceId);
        return list.map(({ name, assetCount, faceCount }) => ({ name, assetCount, faceCount }));
      }),
    );
  return { ctx, owner, spaces, spaceIds, share, newFace, seen };
};

/** The metadata of a file that names one face. */
const named = (name: string) =>
  ({
    RegionInfo: {
      AppliedToDimensions: { W: 1000, H: 100, Unit: 'pixel' },
      RegionList: [{ Type: 'face', Name: name, Area: { X: 0.1, Y: 0.4, W: 0.2, H: 0.4, Unit: 'normalized' } }],
    },
  }) as never;

describe('photo counts of space people when faces are deleted by a job or in a video', () => {
  it('lowers them when face detection runs again and no longer finds a face', async () => {
    const { ctx, owner, share, newFace, seen } = await setup();
    const { person } = await ctx.newPerson({ ownerId: owner.id, name: 'Anna' });
    const assetIds: string[] = [];
    for (let index = 0; index < 2; index++) {
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newExif({ assetId: asset.id, description: '' });
      await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, isEdited: false, path: 'preview.jpg' });
      await newFace(asset.id, person);
      await share(asset.id);
      assetIds.push(asset.id);
    }
    const both = [{ name: 'Anna', assetCount: 2, faceCount: 2 }];
    expect(await seen()).toEqual([both, both]);
    ctx.getMock(MachineLearningRepository).detectFaces.mockResolvedValue({ imageHeight: 1, imageWidth: 1, faces: [] });

    await ctx.getService(PersonService).handleDetectFaces({ id: assetIds[0] });

    const one = [{ name: 'Anna', assetCount: 1, faceCount: 1 }];
    expect(await seen()).toEqual([one, one]);
  });

  it('lowers them when a name is no longer in the metadata of a file', async () => {
    const { ctx, owner, share, seen } = await setup();
    ctx.getMock(StorageRepository).stat.mockResolvedValue({
      size: 1,
      mtime: new Date(1),
      mtimeMs: 1,
      birthtimeMs: 1,
    } as Stats);
    const metadata = ctx.getService(MetadataService);
    const tags = vi.spyOn(ctx.get(MetadataRepository), 'readTags');
    const assetIds: string[] = [];
    for (let index = 0; index < 2; index++) {
      const { asset } = await ctx.newAsset({ ownerId: owner.id, originalPath: `/photos/${factory.uuid()}.jpg` });
      await ctx.newExif({ assetId: asset.id, description: '' });
      tags.mockResolvedValueOnce(named('Anna'));
      await metadata.handleMetadataExtraction({ id: asset.id });
      await share(asset.id);
      assetIds.push(asset.id);
    }
    const both = [{ name: 'Anna', assetCount: 2, faceCount: 2 }];
    expect(await seen()).toEqual([both, both]);

    tags.mockResolvedValueOnce(named('Bea'));
    await metadata.handleMetadataExtraction({ id: assetIds[0] });

    const one = [{ name: 'Anna', assetCount: 1, faceCount: 1 }];
    expect(await seen()).toEqual([one, one]);
  });

  it('still has a cover after an editor chose one and the file is read again with the same name', async () => {
    const { ctx, owner, spaces, spaceIds, share } = await setup();
    ctx.getMock(StorageRepository).stat.mockResolvedValue({
      size: 1,
      mtime: new Date(1),
      mtimeMs: 1,
      birthtimeMs: 1,
    } as Stats);
    const metadata = ctx.getService(MetadataService);
    vi.spyOn(ctx.get(MetadataRepository), 'readTags').mockResolvedValue(named('Anna'));
    const { asset } = await ctx.newAsset({ ownerId: owner.id, originalPath: `/photos/${factory.uuid()}.jpg` });
    await ctx.newExif({ assetId: asset.id, description: '' });
    await metadata.handleMetadataExtraction({ id: asset.id });
    await share(asset.id);
    const inSpace = ctx.database
      .selectFrom('shared_space_person')
      .select(['representativeFaceId', 'representativeFaceSource', 'faceCount'])
      .where('spaceId', '=', spaceIds[0]);
    await ctx.database
      .updateTable('shared_space_person')
      .set({ representativeFaceSource: 'manual' })
      .where('spaceId', '=', spaceIds[0])
      .execute();

    await metadata.handleMetadataExtraction({ id: asset.id });
    await spaces.handleSharedSpaceFaceMatch({ spaceId: spaceIds[0], assetId: asset.id });

    const [face] = await ctx.database.selectFrom('asset_face').select('id').where('assetId', '=', asset.id).execute();
    expect(await inSpace.execute()).toEqual([
      { representativeFaceId: face.id, representativeFaceSource: expect.any(String), faceCount: 1 },
    ]);
  });

  it('still queues recognition for the new faces when counting fails', async () => {
    const { ctx, owner, share, newFace } = await setup();
    const { person } = await ctx.newPerson({ ownerId: owner.id, name: 'Anna' });
    const { asset } = await ctx.newAsset({ ownerId: owner.id });
    await ctx.newExif({ assetId: asset.id, description: '' });
    await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, isEdited: false, path: 'preview.jpg' });
    await newFace(asset.id, person);
    await share(asset.id);
    vi.spyOn(ctx.get(SharedSpaceRepository), 'recountPersons').mockRejectedValueOnce(new Error('deadlock detected'));
    ctx.getMock(MachineLearningRepository).detectFaces.mockResolvedValue({
      imageHeight: 1000,
      imageWidth: 1000,
      faces: [{ boundingBox: { x1: 800, y1: 800, x2: 900, y2: 900 }, embedding: newEmbedding(), score: 1 }],
    });

    await expect(ctx.getService(PersonService).handleDetectFaces({ id: asset.id })).resolves.toBe(JobStatus.Success);

    expect(ctx.getMock(JobRepository).queueAll).toHaveBeenCalledWith(
      expect.arrayContaining([expect.objectContaining({ name: JobName.FacialRecognition })]),
    );
  });

  it('lowers the face count when two faces of a video are combined', async () => {
    const { ctx, owner, share, newFace, seen } = await setup();
    const { person } = await ctx.newPerson({ ownerId: owner.id, name: 'Anna' });
    const { asset: video } = await ctx.newAsset({ ownerId: owner.id, type: AssetType.Video });
    const box = { x1: 0, y1: 0, x2: 1, y2: 1, score: 1 };
    const faceIds: string[] = [];
    for (const times of [[1, 2], [3]]) {
      const faceId = await newFace(video.id, person);
      await ctx.database
        .insertInto('asset_face_video_frame')
        .values({
          faceId,
          path: `/thumbs/${faceId}.jpeg`,
          timeSeconds: times[0],
          quality: 1,
          sightings: times.map((t) => ({ t, ...box })),
          version: 1,
        })
        .execute();
      faceIds.push(faceId);
    }
    await share(video.id);
    const two = [{ name: 'Anna', assetCount: 1, faceCount: 2 }];
    expect(await seen()).toEqual([two, two]);

    await ctx.getService(VideoFaceService).mergeFaces(factory.auth({ user: { id: owner.id } }), faceIds);

    const one = [{ name: 'Anna', assetCount: 1, faceCount: 1 }];
    expect(await seen()).toEqual([one, one]);
  });
});
