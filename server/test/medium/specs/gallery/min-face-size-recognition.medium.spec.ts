import { Kysely } from 'kysely';
import { AssetVisibility, SourceType } from 'src/enum.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { PersonService } from 'src/services/person.service.js';
import { clearConfigCache } from 'src/utils/config.js';
import { MediumTestContext, newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// `minFaceSize` in recognition (src/gallery/utils/face-size.ts, issue 1228).

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

afterEach(() => clearConfigCache());

const setup = (minFaceSize: number) => {
  clearConfigCache();
  const { ctx, sut } = newMediumService(PersonService, {
    database: db,
    real: [
      AccessRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FaceSearchRepository,
      PersonRepository,
      SearchRepository,
      SharedSpaceRepository,
    ],
    mock: [JobRepository, LoggingRepository, ResourceRepository, SystemMetadataRepository],
  });
  ctx.getMock(SystemMetadataRepository).get.mockResolvedValue({
    image: { preview: { size: 1000 } },
    machineLearning: { facialRecognition: { maxDistance: 0.45, minFaces: 2, minFaceSize } },
  } as any);
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  return { ctx, sut };
};

/** An embedding at an angle in one plane, so the distance between two faces is 1 - cos(difference). */
const atAngle = (degrees: number) => {
  const radians = (degrees * Math.PI) / 180;
  return '[' + Array.from({ length: 512 }, (_, i) => [Math.cos(radians), Math.sin(radians)][i] ?? 0).join(',') + ']';
};

type FaceInput = { angle: number; width: number; image?: [number, number]; sourceType?: SourceType };

const newFaces = async (ctx: MediumTestContext, faces: FaceInput[]) => {
  const { user } = await ctx.newUser();
  const ids: string[] = [];
  for (const { angle, width, image = [1500, 1000], sourceType = SourceType.MachineLearning } of faces) {
    const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
    const { assetFace } = await ctx.newAssetFace({
      assetId: asset.id,
      personGroupId: null,
      sourceType,
      imageWidth: image[0],
      imageHeight: image[1],
      boundingBoxX1: 100,
      boundingBoxX2: 100 + width,
      boundingBoxY1: 100,
      boundingBoxY2: 100 + width,
    });
    await ctx.database
      .insertInto('face_search')
      .values({ faceId: assetFace.id, embedding: atAngle(angle) })
      .execute();
    ids.push(assetFace.id);
  }
  return { ids, user };
};

/** Recognises the faces in order, then the ones left over again, as the deferred jobs do. */
const recognise = async (sut: PersonService, ids: string[]) => {
  for (const deferred of [false, true]) {
    for (const id of ids) {
      await sut.handleRecognizeFaces({ id, deferred });
    }
  }
};

const personOf = async (ctx: MediumTestContext, id: string) => {
  const { personGroupId } = await ctx.database
    .selectFrom('asset_face')
    .select('personGroupId')
    .where('id', '=', id)
    .executeTakeFirstOrThrow();
  return personGroupId;
};

const peopleOf = (ctx: MediumTestContext, ids: string[]) => Promise.all(ids.map((id) => personOf(ctx, id)));

describe('recognition with minFaceSize', () => {
  it('groups small faces when off, as upstream does', async () => {
    const { ctx, sut } = setup(0);
    const { ids } = await newFaces(ctx, [
      { angle: 0, width: 20 },
      { angle: 5, width: 20 },
    ]);

    await recognise(sut, ids);

    const [first, second] = await peopleOf(ctx, ids);
    expect(first).not.toBeNull();
    expect(second).toBe(first);
  });

  it('leaves small faces unassigned, and still groups the others', async () => {
    const { ctx, sut } = setup(60);
    const { ids } = await newFaces(ctx, [
      { angle: 0, width: 100 },
      { angle: 5, width: 60 },
      { angle: 3, width: 59 },
    ]);

    await recognise(sut, ids);

    const [first, second, small] = await peopleOf(ctx, ids);
    expect(first).not.toBeNull();
    expect(second).toBe(first);
    expect(small).toBeNull();
  });

  it('does not let a small face vouch for a larger one', async () => {
    const { ctx, sut } = setup(60);
    // Two faces are enough for a person here, but one of these is small.
    const { ids } = await newFaces(ctx, [
      { angle: 0, width: 100 },
      { angle: 5, width: 20 },
    ]);

    await recognise(sut, ids);

    await expect(peopleOf(ctx, ids)).resolves.toEqual([null, null]);
  });

  it('measures the face on the preview, whatever scale its box is stored in', async () => {
    const { ctx, sut } = setup(60);
    // 100 px on a 6000x4000 original is 25 px on the preview; a 100 px face in a small image is not scaled up or down.
    const { ids } = await newFaces(ctx, [
      { angle: 0, width: 300, image: [6000, 4000] },
      { angle: 2, width: 100, image: [6000, 4000] },
      { angle: 4, width: 100, image: [400, 300] },
    ]);

    await recognise(sut, ids);

    const [large, small, smallImage] = await peopleOf(ctx, ids);
    expect(large).not.toBeNull();
    expect(small).toBeNull();
    expect(smallImage).toBe(large);
  });

  it('keeps learning from a small face that was placed by hand', async () => {
    const { ctx, sut } = setup(60);
    const { ids, user } = await newFaces(ctx, [
      { angle: 0, width: 20 },
      { angle: 5, width: 100 },
      { angle: 90, width: 20 },
      { angle: 95, width: 100 },
    ]);
    const [byHand, near, byRecognition, other] = ids;
    const { person: named } = await ctx.newPerson({ ownerId: user.id });
    const { person: found } = await ctx.newPerson({ ownerId: user.id });
    const identities = ctx.get(FaceIdentityRepository);
    for (const [id, personGroupId, source] of [
      [byHand, named.personGroupId, 'manual'],
      [byRecognition, found.personGroupId, 'owner-person'],
    ] as const) {
      await ctx.database.updateTable('asset_face').set({ personGroupId }).where('id', '=', id).execute();
      const identity = await identities.ensurePersonIdentity(personGroupId);
      await identities.replaceFaceIdentity({ assetFaceId: id, identityId: identity.id, source });
    }

    await recognise(sut, [near, other]);

    await expect(personOf(ctx, near)).resolves.toBe(named.personGroupId);
    await expect(personOf(ctx, other)).resolves.toBeNull();
  });
});
