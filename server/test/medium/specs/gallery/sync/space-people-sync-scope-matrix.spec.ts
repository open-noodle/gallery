import { Kysely } from 'kysely';
import { SharedSpaceRole, SyncEntityType, SyncRequestType } from 'src/enum.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import {
  newFaceIdentity,
  newSpacePeopleScene,
  newSpacePerson,
  newSpacePersonFace,
  syncAuthFor,
} from 'test/medium/specs/gallery/sync/space-people.fixtures.js';
import { getKyselyDB } from 'test/utils.js';

// Who receives the space people streams (rule 7). Expectations come from the truth table in
// specs/2026-12-04-space-people-sync-design.md, "Authorization", copied here as a literal; not from production code.
//
// Mutation-checked: with the accessibleSpaces filter removed from SharedSpacePersonSync.getUpserts, the outsider,
// admin and leaver rows receive `person:Ada`; with it removed from SharedSpacePersonSync.getDeletes, they receive
// `person-delete`. Either way this test fails.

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

// The spec's truth table. `spaceRows`: space persons, links and faces, and their deletes. `ownRows`: the actor's own
// aliases and favorites, and their deletes. Nobody receives another user's aliases or favorites (asserted by the labels below carrying the actor).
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
    ...(spaceRows ? ['face', 'link', 'link-delete', 'person-delete', 'person:Ada'] : []),
    ...(ownRows
      ? [
          `alias-delete:${actor}`,
          `alias:${actor}`,
          `favorite-delete:${actor}`,
          `favorite:${actor}`,
          `identity-link-delete:${actor}`,
          `identity-link:${actor}`,
        ]
      : []),
  ].toSorted();
};

const setup = async () => {
  const ctx = new SyncTestContext(db);
  const scene = await newSpacePeopleScene(ctx, db);
  const { user: leaver } = await ctx.newUser();
  await ctx.newSharedSpaceMember({ spaceId: scene.space.id, userId: leaver.id, role: SharedSpaceRole.Viewer });
  const users = { ...scene, leaver };
  const actors: Actor[] = ['owner', 'editor', 'viewer', 'outsider', 'admin', 'leaver'];

  // Rows the test deletes before the recorded sync, so every delete type is in the grid: a person and a link of the
  // space, and per actor an alias (on a person of an unrelated space, so its delete names the actor), a fallback
  // favorite and a person-identity link.
  const { user: stranger } = await ctx.newUser();
  const { space: elsewhere } = await ctx.newSharedSpace({ createdById: stranger.id });
  const { person: gone } = await newSpacePerson(db, { spaceId: scene.space.id, name: 'Gone' });
  const { assetFace: unlinkedFace } = await ctx.newAssetFace({ assetId: scene.asset.id });
  await newSpacePersonFace(db, { personId: scene.person.id, assetFaceId: unlinkedFace.id });
  const doomed = {
    persons: [gone.id],
    faces: [unlinkedFace.id],
    aliasPersons: [] as string[],
    identities: [] as string[],
  };

  // Every actor holds an alias, a fallback favorite and a person-identity link of their own.
  const identityOwner = new Map<string, Actor>();
  const personOwner = new Map<string, Actor>();
  const aliasPersonOwner = new Map<string, Actor>();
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

    const { person: aliasTarget } = await newSpacePerson(db, { spaceId: elsewhere.id });
    aliasPersonOwner.set(aliasTarget.id, actor);
    doomed.aliasPersons.push(aliasTarget.id);
    await db.insertInto('shared_space_person_alias').values({ personId: aliasTarget.id, userId, alias: 'x' }).execute();
    const { identity: doomedIdentity } = await newFaceIdentity(db);
    identityOwner.set(doomedIdentity.id, actor);
    doomed.identities.push(doomedIdentity.id);
    await db.insertInto('face_identity_favorite').values({ userId, identityId: doomedIdentity.id }).execute();
    const { person: doomedPerson } = await ctx.newPerson({ ownerId: userId });
    personOwner.set(doomedPerson.personGroupId, actor);
    await db
      .insertInto('person_identity')
      .values({ personGroupId: doomedPerson.personGroupId, ownerId: userId, identityId: doomedIdentity.id })
      .execute();
  }

  const deleteDoomedRows = async () => {
    await db.deleteFrom('shared_space_person_face').where('assetFaceId', 'in', doomed.faces).execute();
    await db.deleteFrom('shared_space_person').where('id', 'in', doomed.persons).execute();
    await db.deleteFrom('shared_space_person_alias').where('personId', 'in', doomed.aliasPersons).execute();
    await db.deleteFrom('face_identity_favorite').where('identityId', 'in', doomed.identities).execute();
    await db.deleteFrom('person_identity').where('identityId', 'in', doomed.identities).execute();
  };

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
      case SyncEntityType.SharedSpacePersonDeleteV1: {
        return 'person-delete';
      }
      case SyncEntityType.SharedSpacePersonFaceDeleteV1: {
        return 'link-delete';
      }
      case SyncEntityType.SharedSpacePersonAliasDeleteV1: {
        return `alias-delete:${aliasPersonOwner.get(event.data.personId as string)}`;
      }
      case SyncEntityType.FaceIdentityFavoriteDeleteV1: {
        return `favorite-delete:${identityOwner.get(event.data.identityId as string)}`;
      }
      case SyncEntityType.PersonIdentityDeleteV1: {
        return `identity-link-delete:${personOwner.get(event.data.personId as string)}`;
      }
      default: {
        return undefined;
      }
    }
  };

  const labelsOf = (events: unknown[]) =>
    [...new Set((events as Event[]).map((event) => label(event)).filter((value) => value !== undefined))].toSorted();

  return { ctx, users, actors, labelsOf, deleteDoomedRows, ...scene };
};

describe('space people sync scope matrix', () => {
  it('sends each actor what the truth table says', async () => {
    const { ctx, users, actors, labelsOf, deleteDoomedRows, space, person, asset } = await setup();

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
    await deleteDoomedRows();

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
