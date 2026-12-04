import { Kysely } from 'kysely';
import { SharedSpaceRole, SyncEntityType, SyncRequestType } from 'src/enum.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import {
  newFaceIdentity,
  newSpacePeopleScene,
  newSpacePersonFace,
  syncAuthFor,
} from 'test/medium/specs/gallery/sync/space-people.fixtures.js';
import { getKyselyDB } from 'test/utils.js';

// Who receives the space people streams (rule 7). Expectations come from the truth table in
// specs/2026-12-04-space-people-sync-design.md, "Authorization", copied here as a literal; not from production code.
//
// Mutation-checked once: with the accessibleSpaces filter removed from SharedSpacePersonSync.getUpserts, the
// outsider, admin and leaver rows receive `person:Ada` and this test fails.

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

type Event = { type: string; data: Record<string, unknown> };
type Actor = 'owner' | 'editor' | 'viewer' | 'outsider' | 'admin' | 'leaver';

const allTypes = [
  SyncRequestType.SharedSpacePeopleV1,
  SyncRequestType.SharedSpaceAssetFacesV1,
  SyncRequestType.SharedSpacePersonFacesV1,
  SyncRequestType.SharedSpacePersonAliasesV1,
  SyncRequestType.SpacePersonFavoritesV1,
];

// The spec's truth table. `spaceRows`: space persons, links and faces. `ownRows`: the actor's own aliases and
// favorites. Nobody receives another user's aliases or favorites (asserted by the labels below carrying the actor).
const TRUTH_TABLE: Record<Actor, { spaceRows: boolean; ownRows: boolean }> = {
  owner: { spaceRows: true, ownRows: true },
  editor: { spaceRows: true, ownRows: true },
  viewer: { spaceRows: true, ownRows: true },
  outsider: { spaceRows: false, ownRows: true },
  admin: { spaceRows: false, ownRows: true },
  leaver: { spaceRows: false, ownRows: true },
};

const expectedLabels = (actor: Actor) => {
  const { spaceRows, ownRows } = TRUTH_TABLE[actor];
  return [
    ...(spaceRows ? ['face', 'link', 'person:Ada'] : []),
    ...(ownRows ? [`alias:${actor}`, `favorite:${actor}`, `identity-link:${actor}`] : []),
  ].toSorted();
};

const setup = async () => {
  const ctx = new SyncTestContext(db);
  const scene = await newSpacePeopleScene(ctx, db);
  const { user: leaver } = await ctx.newUser();
  await ctx.newSharedSpaceMember({ spaceId: scene.space.id, userId: leaver.id, role: SharedSpaceRole.Viewer });
  const users = { ...scene, leaver };
  const actors: Actor[] = ['owner', 'editor', 'viewer', 'outsider', 'admin', 'leaver'];

  // Every actor holds an alias, a fallback favorite and a person-identity link of their own.
  const identityOwner = new Map<string, Actor>();
  const personOwner = new Map<string, Actor>();
  for (const actor of actors) {
    const userId = users[actor].id;
    const { identity } = await newFaceIdentity(db);
    identityOwner.set(identity.id, actor);
    await db
      .insertInto('shared_space_person_alias')
      .values({ personId: scene.person.id, userId, alias: actor })
      .execute();
    await db.insertInto('face_identity_favorite').values({ userId, identityId: identity.id }).execute();
    const { person } = await ctx.newPerson({ ownerId: userId });
    personOwner.set(person.personGroupId, actor);
    await db
      .insertInto('person_identity')
      .values({ personGroupId: person.personGroupId, ownerId: userId, identityId: identity.id })
      .execute();
  }

  const label = (event: Event): string | undefined => {
    switch (event.type) {
      case SyncEntityType.SharedSpacePersonV1:
      case SyncEntityType.SharedSpacePersonBackfillV1: {
        return `person:${event.data.name as string}`;
      }
      case SyncEntityType.SharedSpacePersonFaceV1:
      case SyncEntityType.SharedSpacePersonFaceBackfillV1: {
        return 'link';
      }
      case SyncEntityType.SharedSpaceAssetFaceCreateV1:
      case SyncEntityType.SharedSpaceAssetFaceUpdateV1:
      case SyncEntityType.SharedSpaceAssetFaceBackfillV1: {
        return 'face';
      }
      case SyncEntityType.SharedSpacePersonAliasV1: {
        return `alias:${event.data.alias as string}`;
      }
      case SyncEntityType.FaceIdentityFavoriteV1: {
        return `favorite:${identityOwner.get(event.data.identityId as string)}`;
      }
      case SyncEntityType.PersonIdentityV1: {
        return `identity-link:${personOwner.get(event.data.personId as string)}`;
      }
      default: {
        return undefined;
      }
    }
  };

  const labelsOf = (events: unknown[]) =>
    [...new Set((events as Event[]).map((event) => label(event)).filter((value) => value !== undefined))].toSorted();

  return { ctx, users, actors, labelsOf, ...scene };
};

describe('space people sync scope matrix', () => {
  it('sends each actor what the truth table says', async () => {
    const { ctx, users, actors, labelsOf, space, person, asset } = await setup();

    // The leaver syncs once as a member, then leaves; every row then changes, and their next sync is recorded.
    const leaverAuth = await syncAuthFor(ctx, users.leaver);
    await ctx.syncAckAll(leaverAuth, await ctx.syncStream(leaverAuth, allTypes));
    await db
      .deleteFrom('shared_space_member')
      .where('spaceId', '=', space.id)
      .where('userId', '=', users.leaver.id)
      .execute();
    await db.updateTable('shared_space_person').set({ name: 'Ada' }).where('id', '=', person.id).execute();
    const { assetFace: newFace } = await ctx.newAssetFace({ assetId: asset.id });
    await newSpacePersonFace(db, { personId: person.id, assetFaceId: newFace.id });
    await db.updateTable('asset_face').set({ isVisible: true }).where('assetId', '=', asset.id).execute();
    await db
      .updateTable('shared_space_person_alias')
      .set({ alias: 'leaver' })
      .where('userId', '=', users.leaver.id)
      .execute();
    await db
      .updateTable('face_identity_favorite')
      .set({ createdAt: new Date() })
      .where('userId', '=', users.leaver.id)
      .execute();
    await db
      .updateTable('person_identity')
      .set({ manualLinkAt: new Date() })
      .where('ownerId', '=', users.leaver.id)
      .execute();

    const grid: Record<string, string[]> = {};
    for (const actor of actors) {
      const auth = actor === 'leaver' ? leaverAuth : await syncAuthFor(ctx, users[actor]);
      grid[actor] = labelsOf(await ctx.syncStream(auth, allTypes));
    }

    for (const actor of actors) {
      expect({ actor, labels: grid[actor] }).toEqual({ actor, labels: expectedLabels(actor) });
    }
    expect(grid).toMatchSnapshot();
  });
});
