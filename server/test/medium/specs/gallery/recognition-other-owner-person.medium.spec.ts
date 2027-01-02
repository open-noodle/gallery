/**
Face recognition never puts a face on another account's person, and never fails on one (#1790).

Gallery allows one person per person group, so reusing another account's group broke the job. Two ways to meet one:
the owner has a face on another member's person, or the accounts shared a cluster group in Immich before the switch.
*/
import { Kysely, sql } from 'kysely';
import { AssetFileType, AssetVisibility, JobStatus, SharedSpaceRole, SourceType } from 'src/enum.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { VideoFaceRepository } from 'src/gallery/repositories/video-face.repository.js';
import { splitSharedPersonGroups } from 'src/gallery/utils/person-group-split.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MachineLearningRepository } from 'src/repositories/machine-learning.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { PersonService } from 'src/services/person.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory, newEmbedding } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let db: Kysely<DB>;
beforeAll(async () => {
  db = await getKyselyDB();
});

const setup = async ({ minFaces, sharedCluster }: { minFaces: number; sharedCluster: boolean }) => {
  clearConfigCache();
  const { sut, ctx } = newMediumService(PersonService, {
    database: db,
    real: [
      AccessRepository,
      AssetJobRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FaceSearchRepository,
      PersonRepository,
      SearchRepository,
      SharedSpaceRepository,
      VideoFaceRepository,
    ],
    mock: [JobRepository, LoggingRepository, MachineLearningRepository, ResourceRepository, SystemMetadataRepository],
  });
  ctx
    .getMock(SystemMetadataRepository)
    .get.mockResolvedValue({ machineLearning: { facialRecognition: { minFaces } } } as never);
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();

  const { user: other } = await ctx.newUser();
  const { user: owner } = await ctx.newUser();
  if (sharedCluster) {
    await db
      .updateTable('user')
      .set((eb) => ({
        clusterGroupId: eb.selectFrom('user as u').select('u.clusterGroupId').where('u.id', '=', other.id),
      }))
      .where('id', '=', owner.id)
      .execute();
  }
  const { person: otherPerson } = await ctx.newPerson({ ownerId: other.id, name: 'Other' });

  const embedding = newEmbedding();
  const newFace = async (ownerId: string, personGroupId: string | null = null) => {
    const { asset } = await ctx.newAsset({ ownerId, visibility: AssetVisibility.Timeline });
    const { assetFace } = await ctx.newAssetFace({
      assetId: asset.id,
      personGroupId,
      sourceType: SourceType.MachineLearning,
    });
    await db.insertInto('face_search').values({ faceId: assetFace.id, embedding }).execute();
    return assetFace.id;
  };
  const personOf = (faceId: string) =>
    db
      .selectFrom('asset_face')
      .leftJoin('person', 'person.personGroupId', 'asset_face.personGroupId')
      .select(['person.ownerId', 'person.personGroupId'])
      .where('asset_face.id', '=', faceId)
      .executeTakeFirstOrThrow();
  const groupOf = async (faceId: string) => {
    const { personGroupId } = await personOf(faceId);
    return personGroupId;
  };
  const recognize = (id: string, deferred = true) => sut.handleRecognizeFaces({ id, deferred });
  return { sut, ctx, embedding, other, owner, otherPerson, newFace, personOf, groupOf, recognize };
};

describe.each([
  { way: 'a face of the owner is on the other person', sharedCluster: false },
  { way: 'the accounts share a cluster group', sharedCluster: true },
])('recognition next to another account’s person: $way', ({ sharedCluster }) => {
  const world = async () => {
    const w = await setup({ minFaces: 1, sharedCluster });
    const matched = await w.newFace(sharedCluster ? w.other.id : w.owner.id, w.otherPerson.personGroupId);
    return { ...w, matched };
  };

  it('starts a person of the owner, and the next face joins it', async () => {
    const { owner, otherPerson, matched, newFace, personOf, groupOf, recognize } = await world();
    const first = await newFace(owner.id);
    await expect(recognize(first)).resolves.toBe(JobStatus.Success);
    const created = await personOf(first);
    expect(created.ownerId).toBe(owner.id);

    const second = await newFace(owner.id);
    await expect(recognize(second)).resolves.toBe(JobStatus.Success);
    await expect(groupOf(second)).resolves.toBe(created.personGroupId);
    // The face that was already placed stays where it was.
    await expect(groupOf(matched)).resolves.toBe(otherPerson.personGroupId);
  });

  it('joins the person the owner already has', async () => {
    const { ctx, owner, newFace, groupOf, recognize } = await world();
    const { person } = await ctx.newPerson({ ownerId: owner.id, name: 'Own' });
    await newFace(owner.id, person.personGroupId);
    const face = await newFace(owner.id);
    await expect(recognize(face)).resolves.toBe(JobStatus.Success);
    await expect(groupOf(face)).resolves.toBe(person.personGroupId);
  });
});

describe('what counts towards minFaces', () => {
  it('counts a face of the owner that is on another person', async () => {
    const { owner, otherPerson, newFace, personOf, recognize } = await setup({ minFaces: 2, sharedCluster: false });
    await newFace(owner.id, otherPerson.personGroupId);
    const face = await newFace(owner.id);
    await expect(recognize(face)).resolves.toBe(JobStatus.Success);
    await expect(personOf(face)).resolves.toMatchObject({ ownerId: owner.id });
  });

  it('does not count a face in another account of the cluster group', async () => {
    const { other, owner, newFace, groupOf, recognize } = await setup({ minFaces: 2, sharedCluster: true });
    await newFace(other.id);
    const face = await newFace(owner.id);
    await expect(recognize(face)).resolves.toBe(JobStatus.Skipped);
    await expect(groupOf(face)).resolves.toBeNull();
  });
});

describe('how a face of the owner gets onto another person', () => {
  it('a Space editor draws it, and refreshing the faces makes it a match', async () => {
    const { sut, ctx, embedding, other, owner, otherPerson, newFace, personOf, recognize } = await setup({
      minFaces: 1,
      sharedCluster: false,
    });
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: other.id, role: SharedSpaceRole.Editor });
    const { asset } = await ctx.newAsset({ ownerId: owner.id, width: 200, height: 200 });
    await ctx.newExif({ assetId: asset.id, exifImageHeight: 200, exifImageWidth: 200 });
    await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Preview, path: '/preview.jpg', isEdited: false });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
    await sut.createFace(factory.auth({ user: { id: other.id } }), {
      assetId: asset.id,
      personId: otherPerson.personGroupId,
      imageWidth: 200,
      imageHeight: 200,
      x: 10,
      y: 10,
      width: 50,
      height: 50,
    });
    ctx.getMock(MachineLearningRepository).detectFaces.mockResolvedValue({
      imageWidth: 200,
      imageHeight: 200,
      faces: [{ boundingBox: { x1: 11, y1: 11, x2: 60, y2: 60 }, embedding, score: 1 }],
    });
    await expect(sut.handleDetectFaces({ id: asset.id })).resolves.toBe(JobStatus.Success);
    const matchable = await db
      .selectFrom('asset_face')
      .innerJoin('face_search', 'face_search.faceId', 'asset_face.id')
      .select(['asset_face.personGroupId', 'asset_face.sourceType'])
      .where('asset_face.assetId', '=', asset.id)
      .execute();
    expect(matchable).toEqual([{ personGroupId: otherPerson.personGroupId, sourceType: SourceType.Manual }]);

    const face = await newFace(owner.id);
    await expect(recognize(face)).resolves.toBe(JobStatus.Success);
    await expect(personOf(face)).resolves.toMatchObject({ ownerId: owner.id });
  });

  it('the switch from Immich leaves a hidden face there', async () => {
    const { other, owner, otherPerson, newFace, personOf, recognize } = await setup({
      minFaces: 1,
      sharedCluster: true,
    });
    await newFace(other.id, otherPerson.personGroupId);
    const hidden = await newFace(owner.id, otherPerson.personGroupId);
    await db.updateTable('asset_face').set({ isVisible: false }).where('id', '=', hidden).execute();
    // The state before the switch: both accounts have a person in the group, which only Immich allows.
    await sql`DROP INDEX "person_personGroupId_key"`.execute(db);
    try {
      await db.insertInto('person').values({ ownerId: owner.id, personGroupId: otherPerson.personGroupId }).execute();
      await splitSharedPersonGroups(db);
    } finally {
      await sql`CREATE UNIQUE INDEX "person_personGroupId_key" ON "person" ("personGroupId")`.execute(db);
    }
    await expect(personOf(hidden)).resolves.toMatchObject({ ownerId: other.id });

    const face = await newFace(owner.id);
    await expect(recognize(face)).resolves.toBe(JobStatus.Success);
    await expect(personOf(face)).resolves.toMatchObject({ ownerId: owner.id });
  });
});
