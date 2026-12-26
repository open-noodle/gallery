import { Kysely } from 'kysely';
import { randomBytes } from 'node:crypto';
import { SourceType } from 'src/enum.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// specs/2026-12-22-scattered-people-design.md: who is listed, and what is measured, against a real database.
let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database,
    real: [PersonRepository, GalleryPersonRepository],
    mock: [LoggingRepository],
  });
  return { ctx, sut: ctx.get(GalleryPersonRepository) };
};

type Ctx = ReturnType<typeof setup>['ctx'];

const options = { minFaces: 4, minAverageDistance: 0.5, sampleSize: 200, previewSize: 1440, limit: 100 };

/** Unit vector along one axis: any two different axes are at distance 1, and n of them at 1 - 1/sqrt(n) from their centre. */
const axis = (index: number) => `[${Array.from({ length: 512 }, (_, i) => (i === index ? 1 : 0)).join(',')}]`;

const addFaces = async (
  ctx: Ctx,
  person: { ownerId: string; personGroupId: string },
  axes: number[],
  face: Record<string, unknown> = {},
) => {
  const { asset } = await ctx.newAsset({ ownerId: person.ownerId });
  for (const index of axes) {
    const { assetFace } = await ctx.newAssetFace({
      assetId: asset.id,
      personGroupId: person.personGroupId,
      imageWidth: 2160,
      imageHeight: 1440,
      boundingBoxX1: 100,
      boundingBoxY1: 100,
      boundingBoxX2: 150,
      boundingBoxY2: 160,
      ...face,
    });
    await ctx.database
      .insertInto('face_search')
      .values({ faceId: assetFace.id, embedding: axis(index) })
      .execute();
  }
};

const addPerson = async (ctx: Ctx, axes: number[], face: Record<string, unknown> = {}, name = '') => {
  const { user } = await ctx.newUser();
  const { person } = await ctx.newPerson({ ownerId: user.id, name });
  await addFaces(ctx, person, axes, face);
  return person;
};

const listed = async (sut: GalleryPersonRepository, personGroupId: string, overrides = {}) => {
  const people = await sut.getScatteredPeople({ ...options, ...overrides });
  return people.find(({ id }) => id === personGroupId);
};

const SCATTERED = [0, 1, 2, 3, 4, 5, 6, 7, 8];
const TIGHT = [0, 0, 0, 0, 0, 0, 0, 0, 1];

describe('GalleryPersonRepository.getScatteredPeople', () => {
  it('lists a person whose faces are far from their own centre, with what was measured', async () => {
    const { ctx, sut } = setup();
    const person = await addPerson(ctx, SCATTERED, {}, 'Mixed up');

    const row = await listed(sut, person.personGroupId);

    expect(row).toEqual({
      id: person.personGroupId,
      ownerId: person.ownerId,
      name: 'Mixed up',
      thumbnailFaceId: person.faceAssetId,
      faceCount: 9,
      averageDistance: expect.closeTo(1 - 1 / 3, 2),
      medianFaceSize: 50,
    });
  });

  it('leaves out a person whose faces resemble each other', async () => {
    const { ctx, sut } = setup();
    const person = await addPerson(ctx, TIGHT);

    await expect(listed(sut, person.personGroupId)).resolves.toBeUndefined();
  });

  it('leaves out a person with too few faces', async () => {
    const { ctx, sut } = setup();
    const person = await addPerson(ctx, SCATTERED);

    await expect(listed(sut, person.personGroupId, { minFaces: 10 })).resolves.toBeUndefined();
    await expect(listed(sut, person.personGroupId, { minFaces: 9 })).resolves.toBeDefined();
  });

  it.each([
    ['removed', { deletedAt: new Date() }],
    ['hidden', { isVisible: false }],
    ['imported from metadata', { sourceType: SourceType.Exif }],
    ['drawn by hand', { sourceType: SourceType.Manual }],
  ])('does not count faces that are %s', async (_, face) => {
    const { ctx, sut } = setup();
    const person = await addPerson(ctx, TIGHT);
    await addFaces(ctx, person, [10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21], face);

    await expect(listed(sut, person.personGroupId)).resolves.toBeUndefined();
    await expect(listed(sut, person.personGroupId, { minAverageDistance: -1 })).resolves.toMatchObject({
      faceCount: 9,
    });
  });

  it('leaves out pets', async () => {
    const { ctx, sut } = setup();
    const person = await addPerson(ctx, SCATTERED);
    await ctx.database.insertInto('person_pet').values({ personGroupId: person.personGroupId }).execute();

    await expect(listed(sut, person.personGroupId)).resolves.toBeUndefined();
  });

  it('gives the face size in preview pixels, whatever size the box was stored at', async () => {
    const { ctx, sut } = setup();
    const original = { imageWidth: 8640, imageHeight: 5760, boundingBoxX1: 400, boundingBoxX2: 640 };
    const small = { imageWidth: 1000, imageHeight: 700, boundingBoxX1: 100, boundingBoxX2: 140 };
    const fromOriginal = await addPerson(ctx, SCATTERED, original);
    const fromSmallPhoto = await addPerson(ctx, SCATTERED, small);

    await expect(listed(sut, fromOriginal.personGroupId)).resolves.toMatchObject({ medianFaceSize: 60 });
    await expect(listed(sut, fromSmallPhoto.personGroupId)).resolves.toMatchObject({ medianFaceSize: 40 });
  });

  it('puts the most scattered person first and respects the limit', async () => {
    const { ctx, sut } = setup();
    const less = await addPerson(ctx, SCATTERED);
    const more = await addPerson(ctx, [...SCATTERED, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19]);

    const people = await sut.getScatteredPeople(options);
    const ids = people.map(({ id }) => id);

    expect(ids.indexOf(more.personGroupId)).toBeLessThan(ids.indexOf(less.personGroupId));
    await expect(sut.getScatteredPeople({ ...options, limit: 1 })).resolves.toHaveLength(1);
  });

  it('does not let faces without an embedding use up the sample', async () => {
    const { ctx, sut } = setup();
    const { user } = await ctx.newUser();
    const { person } = await ctx.newPerson({ ownerId: user.id });
    const { asset } = await ctx.newAsset({ ownerId: user.id });
    // The sample follows the face id, so these come first.
    for (let index = 0; index < 5; index++) {
      const id = `00000000-0000-4000-8000-${randomBytes(6).toString('hex')}`;
      await ctx.newAssetFace({ id, assetId: asset.id, personGroupId: person.personGroupId });
    }
    await addFaces(ctx, person, SCATTERED);

    const row = await listed(sut, person.personGroupId, { sampleSize: 5 });

    expect(row).toMatchObject({ faceCount: 14, averageDistance: expect.closeTo(1 - 1 / Math.sqrt(5), 2) });
  });

  it('measures a sample but counts every face', async () => {
    const { ctx, sut } = setup();
    const person = await addPerson(ctx, SCATTERED);

    const row = await listed(sut, person.personGroupId, { sampleSize: 5 });

    expect(row).toMatchObject({ faceCount: 9, averageDistance: expect.closeTo(1 - 1 / Math.sqrt(5), 2) });
  });
});
