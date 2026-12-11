import { Kysely } from 'kysely';
import { SyncEntityType, SyncRequestType } from 'src/enum.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import {
  newFaceIdentity,
  newSpacePeopleScene,
  syncAuthFor,
} from 'test/medium/specs/gallery/sync/space-people.fixtures.js';
import { getKyselyDB } from 'test/utils.js';

// specs/2026-12-04-space-people-sync-design.md: SpacePersonFavoritesV1. The two tables behind identityFavorite
// (src/gallery/utils/identity-favorite.ts), each caller-scoped like AssetFavoritesV1.

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

type Event = { type: string; data: Record<string, unknown> };

const types = [SyncRequestType.SpacePersonFavoritesV1];

const setup = async () => {
  const ctx = new SyncTestContext(db);
  const scene = await newSpacePeopleScene(ctx, db);
  const auth = await syncAuthFor(ctx, scene.viewer);
  const { identity } = await newFaceIdentity(db);
  return { ctx, auth, identity, ...scene };
};

const ofType = (events: unknown[], type: SyncEntityType) => (events as Event[]).filter((event) => event.type === type);

const favorite = (userId: string, identityId: string) =>
  db.insertInto('face_identity_favorite').values({ userId, identityId }).execute();

const linkPerson = (personGroupId: string, ownerId: string, identityId: string) =>
  db.insertInto('person_identity').values({ personGroupId, ownerId, identityId }).execute();

describe(SyncRequestType.SpacePersonFavoritesV1, () => {
  it("emits the viewer's favorite identities only", async () => {
    const { ctx, auth, identity, viewer, owner } = await setup();
    const { identity: other } = await newFaceIdentity(db);
    await favorite(viewer.id, identity.id);
    await favorite(owner.id, other.id);

    const rows = ofType(await ctx.syncStream(auth, types), SyncEntityType.FaceIdentityFavoriteV1);

    expect(rows.map((event) => event.data)).toEqual([{ identityId: identity.id }]);
  });

  it("emits the viewer's own person-identity links only", async () => {
    const { ctx, auth, identity, viewer, owner } = await setup();
    const { person: mine } = await ctx.newPerson({ ownerId: viewer.id });
    const { person: theirs } = await ctx.newPerson({ ownerId: owner.id });
    await linkPerson(mine.personGroupId, viewer.id, identity.id);
    await linkPerson(theirs.personGroupId, owner.id, identity.id);

    const rows = ofType(await ctx.syncStream(auth, types), SyncEntityType.PersonIdentityV1);

    expect(rows.map((event) => event.data)).toEqual([{ personId: mine.personGroupId, identityId: identity.id }]);
  });

  it('personId equals the PersonV1 id of the same person', async () => {
    const { ctx, auth, identity, viewer } = await setup();
    const { person } = await ctx.newPerson({ ownerId: viewer.id });
    await linkPerson(person.personGroupId, viewer.id, identity.id);

    const events = await ctx.syncStream(auth, [SyncRequestType.PeopleV1, ...types]);

    const personIds = ofType(events, SyncEntityType.PersonV1).map((event) => event.data.id);
    const linked = ofType(events, SyncEntityType.PersonIdentityV1).map((event) => event.data.personId);
    expect(linked).toEqual([person.personGroupId]);
    expect(personIds).toContain(linked[0]);
  });

  it('an identity merge emits a delete of the old key and an upsert of the new', async () => {
    const { ctx, auth, identity, viewer } = await setup();
    const { identity: survivor } = await newFaceIdentity(db);
    const { person } = await ctx.newPerson({ ownerId: viewer.id });
    await favorite(viewer.id, identity.id);
    await linkPerson(person.personGroupId, viewer.id, identity.id);
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await db
      .updateTable('face_identity_favorite')
      .set({ identityId: survivor.id })
      .where('identityId', '=', identity.id)
      .execute();
    await db
      .updateTable('person_identity')
      .set({ identityId: survivor.id })
      .where('identityId', '=', identity.id)
      .execute();

    const events = await ctx.syncStream(auth, types);
    expect(ofType(events, SyncEntityType.FaceIdentityFavoriteDeleteV1).map((event) => event.data)).toEqual([
      { identityId: identity.id },
    ]);
    expect(ofType(events, SyncEntityType.FaceIdentityFavoriteV1).map((event) => event.data)).toEqual([
      { identityId: survivor.id },
    ]);
    expect(ofType(events, SyncEntityType.PersonIdentityDeleteV1).map((event) => event.data)).toEqual([
      { personId: person.personGroupId, identityId: identity.id },
    ]);
    expect(ofType(events, SyncEntityType.PersonIdentityV1).map((event) => event.data)).toEqual([
      { personId: person.personGroupId, identityId: survivor.id },
    ]);
  });

  it('unfavoriting emits a delete', async () => {
    const { ctx, auth, identity, viewer, owner } = await setup();
    await favorite(viewer.id, identity.id);
    await favorite(owner.id, identity.id);
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await db.deleteFrom('face_identity_favorite').where('identityId', '=', identity.id).execute();

    const deletes = ofType(await ctx.syncStream(auth, types), SyncEntityType.FaceIdentityFavoriteDeleteV1);
    expect(deletes.map((event) => event.data)).toEqual([{ identityId: identity.id }]);
  });
});
