/**
The face review queue is owner-only: ACTOR × TARGET × ANSWER × SETTING matrix (CLAUDE.md rule 7).

The rule: an answer is saved only when the group or face AND the person it names are all the caller's own. No space
role, partnership, server-admin right or setting widens that, and the questions never name or
show anything of somebody else. `carol` owns everything asked about and shares all of it with every other actor in the
way their label says. Immich's person sharing (`person_user`) is no actor: its insert trigger gives the recipient a
person in the same group, which Gallery's unique `person_personGroupId_key` refuses. The database is read after every answer: a refused one must leave no trace at all.

Mutation-checked: with the two requireAccess calls of FaceReviewService's answerGroup and answerFace removed, the cells
of every actor but the owner fail.
*/
import { Kysely } from 'kysely';
import { SharedSpaceRole } from 'src/enum.js';
import type { FaceReviewAnswer } from 'src/gallery/dtos/face-review.dto.js';
import { DB } from 'src/schema/index.js';
import {
  embedding,
  newFace,
  newGroup,
  setupFaceReview,
  suggest,
  verdictsOf,
  type FaceReviewContext,
} from 'test/medium/specs/gallery/face-review.fixture.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

const ACTORS = [
  'owner',
  ...Object.values(SharedSpaceRole).map((role) => `space ${role}` as const),
  'partner',
  'non-member',
  'admin non-member',
] as const;
type Actor = (typeof ACTORS)[number];

/** Whose group or face, and whose person, the answer is about. */
const TARGETS = ['their question', 'own question, their person'] as const;

const ANSWERS = ['same', 'different', 'name', 'hide'] as const;
const KINDS = ['group', 'face'] as const;

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const buildWorld = async (ctx: FaceReviewContext, actorLabel: Actor) => {
  const { user: carol } = await ctx.newUser();
  const { user: other } = await ctx.newUser({ isAdmin: actorLabel === 'admin non-member' });
  const actor = actorLabel === 'owner' ? carol : other;

  const build = async (ownerId: string) => {
    const person = await newGroup(ctx, { ownerId, name: 'Carol person', vector: embedding(1) });
    const group = await newGroup(ctx, { ownerId, vector: embedding(1, 0.4) });
    const face = await newFace(ctx, { ownerId, vector: embedding(1, 0.55) });
    await suggest(ctx, person.id, face.id, 0.55);
    return { person, group, face };
  };
  const theirs = await build(carol.id);
  const own = actor === carol ? theirs : await build(actor.id);

  const { user: host } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: host.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: carol.id, role: SharedSpaceRole.Editor });
  for (const { assetId } of [...theirs.person.faces, ...theirs.group.faces, theirs.face]) {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: carol.id });
  }

  const [, spaceRole] = /^space (.+)$/.exec(actorLabel) ?? [];
  if (spaceRole) {
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: actor.id, role: spaceRole });
  }
  if (actorLabel === 'partner') {
    await ctx.newPartner({ sharedById: carol.id, sharedWithId: actor.id });
  }

  return { auth: factory.auth({ user: { ...actor, isAdmin: actorLabel === 'admin non-member' } }), carol, theirs, own };
};

/** Everything an answer could change, for both users. */
const snapshotDatabase = async (ctx: FaceReviewContext, ownerIds: string[]) => ({
  people: await ctx.database
    .selectFrom('person')
    .select(['personGroupId', 'name', 'isHidden', 'faceAssetId'])
    .where('ownerId', 'in', ownerIds)
    .orderBy('personGroupId')
    .execute(),
  faces: await ctx.database
    .selectFrom('asset_face')
    .innerJoin('asset', 'asset.id', 'asset_face.assetId')
    .select(['asset_face.id', 'asset_face.personGroupId'])
    .where('asset.ownerId', 'in', ownerIds)
    .orderBy('asset_face.id')
    .execute(),
  verdicts: await ctx.database
    .selectFrom('face_person_verdict')
    .innerJoin('asset_face', 'asset_face.id', 'face_person_verdict.assetFaceId')
    .innerJoin('asset', 'asset.id', 'asset_face.assetId')
    .select(['assetFaceId', 'face_person_verdict.personGroupId', 'face_person_verdict.status'])
    .where('asset.ownerId', 'in', ownerIds)
    .orderBy('assetFaceId')
    .orderBy('face_person_verdict.personGroupId')
    .execute(),
});

describe('face review owner matrix', () => {
  describe.each([false, true])('mergePeopleAcrossOwners: %s', (mergePeopleAcrossOwners) => {
    it.each(ACTORS)('%s', async (actorLabel) => {
      const grid: Record<string, string> = {};
      for (const target of TARGETS) {
        for (const kind of KINDS) {
          for (const type of ANSWERS) {
            const namesPerson = type === 'same' || type === 'different';
            if (target === 'own question, their person' && !namesPerson) {
              continue; // names nobody else's person, so it is the plain owner case
            }
            const { sut, ctx } = setupFaceReview(database, { mergePeopleAcrossOwners });
            const { auth, carol, theirs, own } = await buildWorld(ctx, actorLabel);
            const question = target === 'their question' ? theirs : own;
            const answer: FaceReviewAnswer = {
              id: question[kind].id,
              kind,
              answer: type,
              personId: namesPerson ? theirs.person.id : undefined,
              name: type === 'name' ? 'Edda' : undefined,
              confirmCrossOwner: true,
            };

            const before = await snapshotDatabase(ctx, [carol.id, auth.user.id]);
            const { results } = await sut.saveAnswers(auth, { answers: [answer] });
            const after = await snapshotDatabase(ctx, [carol.id, auth.user.id]);

            const label = `${target} / ${kind} / ${type}`;
            const changed = JSON.stringify(before) !== JSON.stringify(after);
            const allowed = actorLabel === 'owner';
            expect({ label, acted: results[0].acted, changed }).toEqual({ label, acted: allowed, changed: allowed });
            grid[label] = results[0].error ?? 'saved';
          }
        }
      }
      expect(grid).toMatchSnapshot();
    });
  });

  // A space editor may put a person of their own on a face in another member's photo, so an own group can hold one.
  it.each(ANSWERS)("%s about an own group leaves the verdicts on another member's photo alone", async (type) => {
    for (const verdict of ['none', 'rejected'] as const) {
      const { sut, ctx } = setupFaceReview(database);
      const { auth, carol, own } = await buildWorld(ctx, 'space editor');
      const { id: carolFace } = await newFace(ctx, {
        ownerId: carol.id,
        personId: own.group.id,
        vector: embedding(1, 0.4),
      });
      const ownFace = own.group.faces[0].id;
      if (verdict === 'rejected') {
        await ctx.database
          .insertInto('face_person_verdict')
          .values(
            [carolFace, ownFace].map((assetFaceId) => ({
              personGroupId: own.person.id,
              assetFaceId,
              status: 'rejected' as const,
              source: 'suggestion' as const,
            })),
          )
          .execute();
      }
      const before = await verdictsOf(ctx, [carolFace]);

      const { results } = await sut.saveAnswers(auth, {
        answers: [
          {
            id: own.group.id,
            kind: 'group',
            answer: type,
            personId: type === 'same' || type === 'different' ? own.person.id : undefined,
            name: type === 'name' ? 'Edda' : undefined,
          },
        ],
      });

      expect(results[0].error).toBeUndefined();
      await expect(verdictsOf(ctx, [carolFace])).resolves.toEqual(before);
      // the caller's own faces still follow the answer
      const expected = type === 'different' || (type !== 'same' && verdict === 'rejected') ? ['rejected'] : [];
      const ownVerdicts = await verdictsOf(ctx, [ownFace]);
      expect(ownVerdicts.map(({ status }) => status)).toEqual(expected);
    }
  });

  it.each(ACTORS)('%s is only asked about their own faces, with their own people', async (actorLabel) => {
    const { sut, ctx } = setupFaceReview(database);
    const { auth, own } = await buildWorld(ctx, actorLabel);

    const { questions } = await sut.getQuestions(auth, { size: 50, skipIds: [] });

    expect(questions.map(({ id }) => id)).toEqual([own.group.id, own.face.id]);
    expect(questions.flatMap(({ people }) => people.map(({ id }) => id))).toEqual([own.person.id, own.person.id]);
    const faceIds = new Set([...own.group.faces, own.face].map(({ id }) => id));
    for (const face of questions.flatMap(({ faces }) => faces)) {
      expect(faceIds).toContain(face.assetFaceId);
    }
  });
});
