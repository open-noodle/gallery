import { Kysely } from 'kysely';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import type { FaceReviewAnswer } from 'src/gallery/dtos/face-review.dto.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { DB } from 'src/schema/index.js';
import {
  embedding,
  newFace,
  newGroup,
  personOfFaces,
  setupFaceReview,
  suggest,
  verdictsOf,
  type FaceReviewContext,
} from 'test/medium/specs/gallery/face-review.fixture.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const ANNA = 1;
const BEN = 2;
const CARA = 3;
const DAN = 4;
const STRANGER = 5;

const setup = async (options?: { enabled?: boolean }) => {
  const { sut, ctx } = setupFaceReview(database, options);
  const { user } = await ctx.newUser();
  const auth = factory.auth({ user });
  return {
    sut,
    ctx,
    ownerId: user.id,
    auth,
    ask: (skipIds: string[] = [], size = 50) => sut.getQuestions(auth, { size, skipIds }),
    answer: async (dto: FaceReviewAnswer) => {
      const { results } = await sut.saveAnswers(auth, { answers: [dto] });
      return results[0];
    },
  };
};

const named = (ctx: FaceReviewContext, ownerId: string, name: string, axis: number) =>
  newGroup(ctx, { ownerId, name, vector: embedding(axis) });

describe('face review questions', () => {
  it('asks about a group with its closest people, faces and photo count', async () => {
    const { ctx, ownerId, ask } = await setup();
    const anna = await named(ctx, ownerId, 'Anna', ANNA);
    await named(ctx, ownerId, 'Ben', BEN);
    await named(ctx, ownerId, 'Cara', CARA);
    await named(ctx, ownerId, 'Dan', DAN);
    const group = await newGroup(ctx, { ownerId, vector: embedding(ANNA, 0.55), count: 8 });

    const { enabled, total, questions } = await ask();

    expect({ enabled, total }).toEqual({ enabled: true, total: 1 });
    expect(questions[0]).toMatchObject({ id: group.id, kind: 'group', photoCount: 8, hasMatch: true });
    expect(questions[0].people).toHaveLength(3);
    expect(questions[0].people[0]).toMatchObject({ id: anna.id, name: 'Anna' });
    expect(questions[0].faces).toHaveLength(6);
    expect(questions[0].faces[0]).toMatchObject({ imageWidth: 200, boundingBoxX1: 10, boundingBoxX2: 60 });
  });

  it('puts the answers that are expected to sort the most photos first', async () => {
    const { ctx, ownerId, ask } = await setup();
    const anna = await named(ctx, ownerId, 'Anna', ANNA);
    const far = await newGroup(ctx, { ownerId, vector: embedding(ANNA, 0.68), count: 5 });
    const near = await newGroup(ctx, { ownerId, vector: embedding(ANNA, 0.3), count: 4 });
    const stranger = await newGroup(ctx, { ownerId, vector: embedding(STRANGER), count: 6 });
    const face = await newFace(ctx, { ownerId, vector: embedding(ANNA, 0.55) });
    await suggest(ctx, anna.id, face.id, 0.55);

    const { questions } = await ask();

    // 4 × 0.9, 5 × 0.25, 6 × 0.1, 1 × 0.55
    expect(questions.map(({ id }) => id)).toEqual([near.id, far.id, stranger.id, face.id]);
    expect(questions.map(({ hasMatch }) => hasMatch)).toEqual([true, true, false, true]);
  });

  it('asks about unmatched groups even when nobody has a name yet, largest first', async () => {
    const { ctx, ownerId, ask } = await setup();
    const small = await newGroup(ctx, { ownerId, vector: embedding(ANNA), count: 3 });
    const large = await newGroup(ctx, { ownerId, vector: embedding(BEN), count: 5 });
    await newGroup(ctx, { ownerId, vector: embedding(CARA), count: 2 }); // below the People page's minimum

    const { questions } = await ask();

    expect(questions.map(({ id }) => id)).toEqual([large.id, small.id]);
    expect(questions[0]).toMatchObject({ hasMatch: false, people: [] });
  });

  it('asks once about a face suggested for two people, about the closest', async () => {
    const { ctx, ownerId, ask } = await setup();
    const anna = await named(ctx, ownerId, 'Anna', ANNA);
    const ben = await named(ctx, ownerId, 'Ben', BEN);
    const face = await newFace(ctx, { ownerId, vector: embedding(BEN, 0.55) });
    await suggest(ctx, anna.id, face.id, 0.65);
    await suggest(ctx, ben.id, face.id, 0.55);

    const { total, questions } = await ask();

    expect(total).toBe(1);
    expect(questions[0].people.map(({ name }) => name)).toEqual(['Ben', 'Anna']);
  });

  it('leaves skipped questions out of the page and the count', async () => {
    const { ctx, ownerId, ask } = await setup();
    const a = await newGroup(ctx, { ownerId, vector: embedding(ANNA), count: 5 });
    const b = await newGroup(ctx, { ownerId, vector: embedding(BEN), count: 4 });
    const c = await newGroup(ctx, { ownerId, vector: embedding(CARA), count: 3 });

    const { total, questions } = await ask([a.id], 1);

    expect(total).toBe(2);
    expect(questions.map(({ id }) => id)).toEqual([b.id]);
    await expect(ask([a.id, b.id, c.id])).resolves.toMatchObject({ total: 0 });
  });

  it('never suggests hidden people or pets, and never asks about them', async () => {
    const { ctx, ownerId, ask } = await setup();
    await newGroup(ctx, { ownerId, name: 'Hidden', isHidden: true, vector: embedding(ANNA) });
    await newGroup(ctx, { ownerId, name: 'Rex', type: 'pet', vector: embedding(ANNA) });
    await newGroup(ctx, { ownerId, isHidden: true, vector: embedding(BEN) });
    await newGroup(ctx, { ownerId, type: 'pet', vector: embedding(CARA) });
    const group = await newGroup(ctx, { ownerId, vector: embedding(ANNA) });

    const { questions } = await ask();

    expect(questions).toHaveLength(1);
    expect(questions[0]).toMatchObject({ id: group.id, hasMatch: false, people: [] });
  });

  it.each([
    ['locked', { visibility: AssetVisibility.Locked }],
    ['hidden', { visibility: AssetVisibility.Hidden }],
    ['trashed', { deletedAt: new Date() }],
    ['offline', { isOffline: true }],
  ])('does not use faces on %s photos', async (_, asset) => {
    const { ctx, ownerId, ask } = await setup();
    await newGroup(ctx, { ownerId, vector: embedding(ANNA), asset });
    // three usable faces, so still a question, but only those three count and show
    const mixed = await newGroup(ctx, { ownerId, vector: embedding(BEN) });
    const hidden = await newFace(ctx, { ownerId, personId: mixed.id, vector: embedding(BEN), asset });

    const { questions } = await ask();

    expect(questions.map(({ id }) => id)).toEqual([mixed.id]);
    expect(questions[0].photoCount).toBe(3);
    expect(questions[0].faces.map(({ assetFaceId }) => assetFaceId)).not.toContain(hidden.id);
  });

  it('returns nothing when face suggestions are off', async () => {
    const { ctx, ownerId, ask } = await setup({ enabled: false });
    await newGroup(ctx, { ownerId, vector: embedding(ANNA) });

    await expect(ask()).resolves.toEqual({ enabled: false, total: 0, questions: [] });
  });

  it('honours a "different person" answer given anywhere, also under the same identity', async () => {
    const { ctx, ownerId, ask } = await setup();
    const anna = await named(ctx, ownerId, 'Anna', ANNA);
    const group = await newGroup(ctx, { ownerId, vector: embedding(ANNA, 0.3) });
    const other = await newGroup(ctx, { ownerId, vector: embedding(ANNA, 0.35) });
    const identity = await ctx.get(FaceIdentityRepository).ensurePersonIdentity(anna.id);
    await ctx.database
      .insertInto('face_person_verdict')
      .values([
        { personGroupId: anna.id, assetFaceId: group.faces[1].id, status: 'rejected', source: 'suggestion' },
        { identityId: identity.id, assetFaceId: other.faces[1].id, status: 'rejected', source: 'suggestion' },
      ] as never)
      .execute();

    const { questions } = await ask();

    expect(questions).toHaveLength(2);
    for (const question of questions) {
      expect(question).toMatchObject({ hasMatch: false, people: [] });
    }
  });
});

/** Anna, Ben and an unnamed group that resembles Anna. */
const groupWorld = async () => {
  const world = await setup();
  const anna = await named(world.ctx, world.ownerId, 'Anna', ANNA);
  const ben = await named(world.ctx, world.ownerId, 'Ben', BEN);
  const unnamed = await newGroup(world.ctx, { ownerId: world.ownerId, vector: embedding(ANNA, 0.55) });
  return { ...world, anna, ben, unnamed, faceIds: unnamed.faces.map(({ id }) => id) };
};

/** Anna, Ben and a face suggested for Anna. */
const faceWorld = async () => {
  const world = await setup();
  const anna = await named(world.ctx, world.ownerId, 'Anna', ANNA);
  const ben = await named(world.ctx, world.ownerId, 'Ben', BEN);
  const single = await newFace(world.ctx, { ownerId: world.ownerId, vector: embedding(ANNA, 0.55) });
  await suggest(world.ctx, anna.id, single.id, 0.55);
  return { ...world, anna, ben, single };
};

describe('face review answers', () => {
  it('same: merges the whole group into the person', async () => {
    const { ctx, answer, ask, anna, unnamed, faceIds } = await groupWorld();

    await expect(answer({ id: unnamed.id, kind: 'group', answer: 'same', personId: anna.id })).resolves.toEqual({
      id: unnamed.id,
      acted: true,
      personId: anna.id,
    });

    expect(await personOfFaces(ctx, faceIds)).toEqual([anna.id]);
    await expect(ask()).resolves.toMatchObject({ total: 0 });
  });

  it('same, after an earlier "different": the newer answer wins', async () => {
    const { ctx, answer, anna, unnamed, faceIds } = await groupWorld();
    await answer({ id: unnamed.id, kind: 'group', answer: 'different', personId: anna.id });
    await answer({ id: unnamed.id, kind: 'group', answer: 'same', personId: anna.id });

    expect(await personOfFaces(ctx, faceIds)).toEqual([anna.id]);
    await expect(verdictsOf(ctx, faceIds)).resolves.not.toContainEqual(expect.objectContaining({ status: 'rejected' }));
  });

  it('different: is remembered on every face and moves on to the next person', async () => {
    const { ctx, answer, ask, anna, unnamed, faceIds } = await groupWorld();

    await expect(
      answer({ id: unnamed.id, kind: 'group', answer: 'different', personId: anna.id }),
    ).resolves.toMatchObject({ acted: true });

    const verdicts = await verdictsOf(ctx, faceIds);
    expect(verdicts).toHaveLength(3);
    for (const verdict of verdicts) {
      expect(verdict).toMatchObject({ personGroupId: anna.id, status: 'rejected', identityId: expect.any(String) });
    }
    const { questions } = await ask();
    expect(questions).toHaveLength(1);
    expect(questions[0]).toMatchObject({ id: unnamed.id, hasMatch: false });
    expect(questions[0].people.map(({ name }) => name)).toEqual(['Ben']);
  });

  it('name: names the group', async () => {
    const { ctx, answer, unnamed } = await groupWorld();

    await expect(answer({ id: unnamed.id, kind: 'group', answer: 'name', name: 'Edda' })).resolves.toEqual({
      id: unnamed.id,
      acted: true,
      personId: unnamed.id,
    });

    const person = await ctx.database
      .selectFrom('person')
      .select('name')
      .where('personGroupId', '=', unnamed.id)
      .executeTakeFirstOrThrow();
    expect(person.name).toBe('Edda');
  });

  it('hide: hides the group', async () => {
    const { ctx, answer, ask, unnamed } = await groupWorld();

    await expect(answer({ id: unnamed.id, kind: 'group', answer: 'hide' })).resolves.toMatchObject({ acted: true });

    const person = await ctx.database
      .selectFrom('person')
      .select('isHidden')
      .where('personGroupId', '=', unnamed.id)
      .executeTakeFirstOrThrow();
    expect(person.isHidden).toBe(true);
    await expect(ask()).resolves.toMatchObject({ total: 0 });
  });

  it('does not merge away a group that was named in the meantime', async () => {
    const { ctx, answer, anna, unnamed, faceIds } = await groupWorld();
    await ctx.database.updateTable('person').set({ name: 'Edda' }).where('personGroupId', '=', unnamed.id).execute();

    await expect(answer({ id: unnamed.id, kind: 'group', answer: 'same', personId: anna.id })).resolves.toEqual({
      id: unnamed.id,
      acted: false,
    });
    expect(await personOfFaces(ctx, faceIds)).toEqual([unnamed.id]);
  });

  it('saves answers in order, so a later one can use a group named by an earlier one', async () => {
    const { sut, auth, ctx, ownerId, unnamed } = await groupWorld();
    const second = await newGroup(ctx, { ownerId, vector: embedding(STRANGER) });

    const { results } = await sut.saveAnswers(auth, {
      answers: [
        { id: unnamed.id, kind: 'group', answer: 'name', name: 'Edda' },
        { id: second.id, kind: 'group', answer: 'same', personId: unnamed.id },
      ],
    });

    expect(results.map(({ acted }) => acted)).toEqual([true, true]);
    expect(
      await personOfFaces(
        ctx,
        second.faces.map(({ id }) => id),
      ),
    ).toEqual([unnamed.id]);
  });

  it('keeps going after an answer that cannot be saved', async () => {
    const { sut, auth, unnamed } = await groupWorld();
    const missing = factory.uuid();

    const { results } = await sut.saveAnswers(auth, {
      answers: [
        { id: missing, kind: 'group', answer: 'hide' },
        { id: unnamed.id, kind: 'group', answer: 'hide' },
      ],
    });

    expect(results).toEqual([
      { id: missing, acted: false, error: 'not_found' },
      { id: unnamed.id, acted: true },
    ]);
  });

  it('single face, same: assigns it', async () => {
    const { ctx, answer, ask, anna, single } = await faceWorld();

    await expect(answer({ id: single.id, kind: 'face', answer: 'same', personId: anna.id })).resolves.toMatchObject({
      acted: true,
      personId: anna.id,
    });

    expect(await personOfFaces(ctx, [single.id])).toEqual([anna.id]);
    await expect(ask()).resolves.toMatchObject({ total: 0 });
  });

  it('single face, someone else than suggested: assigns it to them', async () => {
    const { ctx, answer, ben, single } = await faceWorld();

    await answer({ id: single.id, kind: 'face', answer: 'same', personId: ben.id });

    expect(await personOfFaces(ctx, [single.id])).toEqual([ben.id]);
  });

  it('single face, new name: creates the person with the face', async () => {
    const { ctx, answer, single } = await faceWorld();

    const result = await answer({ id: single.id, kind: 'face', answer: 'name', name: 'Edda' });

    expect(result).toMatchObject({ acted: true });
    expect(await personOfFaces(ctx, [single.id])).toEqual([result.personId]);
  });

  it.each(['different', 'hide'] as const)('single face, %s: is not asked again and stays ungrouped', async (type) => {
    const { ctx, answer, ask, anna, single } = await faceWorld();

    await expect(
      answer({ id: single.id, kind: 'face', answer: type, personId: type === 'different' ? anna.id : undefined }),
    ).resolves.toMatchObject({ acted: true });

    expect(await personOfFaces(ctx, [single.id])).toEqual([null]);
    await expect(verdictsOf(ctx, [single.id])).resolves.toMatchObject([
      { status: type === 'hide' ? 'ignored' : 'rejected' },
    ]);
    await expect(ask()).resolves.toMatchObject({ total: 0 });
  });

  it('leaves a face alone that was assigned in the meantime', async () => {
    const { ctx, answer, anna, ben, single } = await faceWorld();
    await ctx.database.updateTable('asset_face').set({ personGroupId: ben.id }).where('id', '=', single.id).execute();

    await expect(answer({ id: single.id, kind: 'face', answer: 'same', personId: anna.id })).resolves.toEqual({
      id: single.id,
      acted: false,
    });
    expect(await personOfFaces(ctx, [single.id])).toEqual([ben.id]);
  });
});

describe('face review in a shared space', () => {
  it("shows a member none of another member's people, groups or faces", async () => {
    const { ctx, ownerId, ask, sut } = await setup();
    const { user: member } = await ctx.newUser();
    const { space } = await ctx.newSharedSpace({ createdById: ownerId });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: ownerId, role: SharedSpaceRole.Owner });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Editor });
    const anna = await named(ctx, ownerId, 'Anna', ANNA);
    const group = await newGroup(ctx, { ownerId, vector: embedding(ANNA, 0.4) });
    for (const { assetId } of [...anna.faces, ...group.faces]) {
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: ownerId });
    }
    const own = await newGroup(ctx, { ownerId: member.id, vector: embedding(ANNA, 0.4) });

    const { questions } = await sut.getQuestions(factory.auth({ user: member }), { size: 50, skipIds: [] });

    expect(questions.map(({ id }) => id)).toEqual([own.id]);
    expect(questions[0].people).toEqual([]);
    await expect(ask()).resolves.toMatchObject({ total: 1, questions: [{ id: group.id }] });
  });
});
