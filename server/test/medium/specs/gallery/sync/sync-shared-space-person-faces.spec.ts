import { Kysely } from 'kysely';
import { SharedSpaceRole, SyncEntityType, SyncRequestType } from 'src/enum.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import {
  newSpacePeopleScene,
  newSpacePerson,
  newSpacePersonFace,
  syncAuthFor,
} from 'test/medium/specs/gallery/sync/space-people.fixtures.js';
import { getKyselyDB, wait } from 'test/utils.js';

// specs/2026-12-04-space-people-sync-design.md: SharedSpacePersonFacesV1, modeled on SharedSpaceToAssetsV1.

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

type Event = { type: string; data: Record<string, unknown> };

const types = [SyncRequestType.SharedSpacePersonFacesV1];

const setup = async () => {
  const ctx = new SyncTestContext(db);
  const scene = await newSpacePeopleScene(ctx, db);
  const auth = await syncAuthFor(ctx, scene.viewer);
  return { ctx, auth, ...scene };
};

const ofType = (events: unknown[], type: SyncEntityType) => (events as Event[]).filter((event) => event.type === type);

describe(SyncRequestType.SharedSpacePersonFacesV1, () => {
  it('emits a link row', async () => {
    const { ctx, auth, space, person, face } = await setup();

    const rows = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonFaceV1);

    expect(rows.map((event) => event.data)).toEqual([{ spaceId: space.id, personId: person.id, assetFaceId: face.id }]);
  });

  it('emits nothing for an outsider', async () => {
    const { ctx, outsider } = await setup();
    const auth = await syncAuthFor(ctx, outsider);

    expect(ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonFaceV1)).toHaveLength(0);
  });

  it('emits a delete when a face is unlinked', async () => {
    const { ctx, auth, person, face } = await setup();
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await db.deleteFrom('shared_space_person_face').where('assetFaceId', '=', face.id).execute();

    const deletes = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonFaceDeleteV1);
    expect(deletes.map((event) => event.data)).toEqual([{ personId: person.id, assetFaceId: face.id }]);
  });

  it('merging two people emits a delete of the old link and an upsert of the new', async () => {
    const { ctx, auth, space, person, face } = await setup();
    const { person: target } = await newSpacePerson(db, { spaceId: space.id, name: 'Target' });
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await ctx.get(SharedSpaceRepository).reassignPersonFaces(person.id, target.id);

    const events = await ctx.syncStream(auth, types);
    expect(ofType(events, SyncEntityType.SharedSpacePersonFaceDeleteV1).map((event) => event.data)).toEqual([
      { personId: person.id, assetFaceId: face.id },
    ]);
    expect(ofType(events, SyncEntityType.SharedSpacePersonFaceV1).map((event) => event.data)).toEqual([
      { spaceId: space.id, personId: target.id, assetFaceId: face.id },
    ]);
    // Deletes come first, so a client applying events in order ends with the new link only.
    const kinds = events
      .map((event: Event) => event.type)
      .filter((type: string) => type.startsWith('SharedSpacePersonFace'));
    expect(kinds).toEqual([SyncEntityType.SharedSpacePersonFaceDeleteV1, SyncEntityType.SharedSpacePersonFaceV1]);
  });

  // reassignPersonFacesSafe has the same shape as the identity repository's partial move
  // (moveSpacePersonFacesForIdentity): delete the links the target already holds, then repoint the rest.
  it('a safe merge where the target already holds the face emits one delete and no duplicate link', async () => {
    const { ctx, auth, space, person, face, asset } = await setup();
    const { person: target } = await newSpacePerson(db, { spaceId: space.id, name: 'Target' });
    await newSpacePersonFace(db, { personId: target.id, assetFaceId: face.id });
    const { assetFace: moved } = await ctx.newAssetFace({ assetId: asset.id });
    await newSpacePersonFace(db, { personId: person.id, assetFaceId: moved.id });
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await ctx.get(SharedSpaceRepository).reassignPersonFacesSafe(person.id, target.id);

    const events = await ctx.syncStream(auth, types);
    expect(
      ofType(events, SyncEntityType.SharedSpacePersonFaceDeleteV1)
        .map((event) => event.data)
        .toSorted((a, b) => String(a.assetFaceId).localeCompare(String(b.assetFaceId))),
    ).toEqual(
      [
        { personId: person.id, assetFaceId: face.id },
        { personId: person.id, assetFaceId: moved.id },
      ].toSorted((a, b) => a.assetFaceId.localeCompare(b.assetFaceId)),
    );
    expect(ofType(events, SyncEntityType.SharedSpacePersonFaceV1).map((event) => event.data)).toEqual([
      { spaceId: space.id, personId: target.id, assetFaceId: moved.id },
    ]);
  });

  it('deleting a person emits no link deletes', async () => {
    const { ctx, auth, person } = await setup();
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await db.deleteFrom('shared_space_person').where('id', '=', person.id).execute();

    expect(ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonFaceDeleteV1)).toHaveLength(0);
  });

  it('backfills links when the user joins later', async () => {
    const scene = await setup();
    const { ctx, auth, owner, viewer } = scene;
    const { space: other } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: other.id, userId: owner.id, role: SharedSpaceRole.Owner });
    const { person: otherPerson } = await newSpacePerson(db, { spaceId: other.id });
    const { asset } = await ctx.newAsset({ ownerId: owner.id });
    const { assetFace: historical } = await ctx.newAssetFace({ assetId: asset.id });
    await newSpacePersonFace(db, { personId: otherPerson.id, assetFaceId: historical.id });
    await wait(2);
    // A newer link in the viewer's own space moves their live checkpoint past `historical`.
    const { assetFace: newer } = await ctx.newAssetFace({ assetId: scene.asset.id });
    await newSpacePersonFace(db, { personId: scene.person.id, assetFaceId: newer.id });
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));
    await ctx.assertSyncIsComplete(auth, types);

    await ctx.newSharedSpaceMember({ spaceId: other.id, userId: viewer.id, role: SharedSpaceRole.Viewer });

    const backfill = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonFaceBackfillV1);
    expect(backfill.map((event) => event.data)).toEqual([
      { spaceId: other.id, personId: otherPerson.id, assetFaceId: historical.id },
    ]);
  });
});
