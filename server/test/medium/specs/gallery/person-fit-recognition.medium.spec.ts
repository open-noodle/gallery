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

// `maxPersonDistance` in recognition (src/gallery/utils/person-fit.ts, issue 1228).

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

afterEach(() => clearConfigCache());

const setup = (maxPersonDistance: number) => {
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
    machineLearning: { facialRecognition: { maxDistance: 0.45, minFaces: 2, maxPersonDistance } },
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

const newFaces = async (ctx: MediumTestContext, degrees: number[]) => {
  const { user } = await ctx.newUser();
  const ids: string[] = [];
  for (const angle of degrees) {
    const { asset } = await ctx.newAsset({ ownerId: user.id, visibility: AssetVisibility.Timeline });
    const { assetFace } = await ctx.newAssetFace({
      assetId: asset.id,
      personGroupId: null,
      sourceType: SourceType.MachineLearning,
    });
    await ctx.database
      .insertInto('face_search')
      .values({ faceId: assetFace.id, embedding: atAngle(angle) })
      .execute();
    ids.push(assetFace.id);
  }
  return ids;
};

/** Recognises the faces in order, then the ones left over again, as the deferred jobs do. */
const recognise = async (sut: PersonService, ids: string[]) => {
  for (const deferred of [false, true]) {
    for (const id of ids) {
      await sut.handleRecognizeFaces({ id, deferred });
    }
  }
};

/** Each face's person as a number, in the order the people first appear; null when unassigned. */
const peopleOf = async (ctx: MediumTestContext, ids: string[]) => {
  const rows = await ctx.database
    .selectFrom('asset_face')
    .select(['id', 'personGroupId'])
    .where('id', 'in', ids)
    .execute();
  const seen: string[] = [];
  return ids.map((id) => {
    const person = rows.find((row) => row.id === id)!.personGroupId;
    if (!person) {
      return null;
    }
    if (!seen.includes(person)) {
      seen.push(person);
    }
    return seen.indexOf(person) + 1;
  });
};

// Each face is under 0.45 from the next and over 1.1 from every other one: a chain of strangers. The third is nearest
// to the second, so with `minFaces` 2 recognition itself sees only the person it does not fit.
const CHAIN = [0, 50, 98, 150];

describe('recognition with maxPersonDistance', () => {
  it('chains strangers into one person when off, as upstream does', async () => {
    const { ctx, sut } = setup(0);
    const ids = await newFaces(ctx, CHAIN);

    await recognise(sut, ids);

    await expect(peopleOf(ctx, ids)).resolves.toEqual([1, 1, 1, 1]);
  });

  it('breaks the chain when on', async () => {
    const { ctx, sut } = setup(0.6);
    const ids = await newFaces(ctx, CHAIN);

    await recognise(sut, ids);

    await expect(peopleOf(ctx, ids)).resolves.toEqual([1, 1, 2, 2]);
  });

  it('keeps the varied faces of one person together', async () => {
    const { ctx, sut } = setup(0.6);
    const ids = await newFaces(ctx, [0, 10, -15, 25, -30, 40, -45]);

    await recognise(sut, ids);

    await expect(peopleOf(ctx, ids)).resolves.toEqual([1, 1, 1, 1, 1, 1, 1]);
  });

  it('gives a face to another person near it when the nearest one does not fit', async () => {
    const { ctx, sut } = setup(0.6);
    // The last face is nearest to the one at 50 degrees, but only the person at 150 and 160 fits.
    const ids = await newFaces(ctx, [0, 50, 150, 160, 98]);

    await recognise(sut, ids);

    await expect(peopleOf(ctx, ids)).resolves.toEqual([1, 1, 2, 2, 2]);
  });

  it('leaves a face unassigned when only faces of a person it does not fit are near', async () => {
    const { ctx, sut } = setup(0.6);
    // The last face is near the one at 40 degrees only, and 0.8 from the person's average.
    const ids = await newFaces(ctx, [0, 5, -5, 40, 90]);

    await recognise(sut, ids);

    await expect(peopleOf(ctx, ids)).resolves.toEqual([1, 1, 1, 1, null]);
  });
});

const personOf = async (ctx: MediumTestContext, faceId: string) => {
  const { personGroupId } = await ctx.database
    .selectFrom('asset_face')
    .select('personGroupId')
    .where('id', '=', faceId)
    .executeTakeFirstOrThrow();
  return personGroupId!;
};

describe('FaceIdentityRepository.getPersonsNearFace', () => {
  it('compares the face with the average of each person, and passes when there is nothing to compare', async () => {
    const { ctx, sut } = setup(0);
    const [a1, a2, b1, b2, face] = await newFaces(ctx, [0, 40, 180, 200, 80]);
    await recognise(sut, [a1, a2, b1, b2]);
    const near = await personOf(ctx, a1);
    const far = await personOf(ctx, b1);
    expect(far).not.toBe(near);
    const identities = ctx.get(FaceIdentityRepository);

    // The averages are at 20 and 190 degrees: 1 - cos(60) = 0.5 and 1 - cos(110) = 1.34 from the face.
    await expect(identities.getPersonsNearFace(face, [far, near], 0.51)).resolves.toEqual(new Set([near]));
    await expect(identities.getPersonsNearFace(face, [far, near], 0.49)).resolves.toEqual(new Set());
    await expect(identities.getPersonsNearFace(face, [far, near], 1.4)).resolves.toEqual(new Set([far, near]));
    await expect(identities.getPersonsNearFace(face, [], 1.4)).resolves.toEqual(new Set());

    await ctx.database.deleteFrom('face_search').where('faceId', 'in', [b1, b2]).execute();
    await expect(identities.getPersonsNearFace(face, [far, near], 0.1)).resolves.toEqual(new Set([far]));

    await ctx.database.deleteFrom('face_search').where('faceId', '=', face).execute();
    await expect(identities.getPersonsNearFace(face, [far, near], 0.1)).resolves.toEqual(new Set([far, near]));
  });
});
