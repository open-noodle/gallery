import { Kysely } from 'kysely';
import { AssetVisibility, SharedSpaceRole, SyncEntityType, SyncRequestType } from 'src/enum.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import {
  newSpacePeopleScene,
  newSpacePerson,
  newSpacePersonFace,
  syncAuthFor,
} from 'test/medium/specs/gallery/sync/space-people.fixtures.js';
import { getKyselyDB, wait } from 'test/utils.js';

// specs/2026-12-04-space-people-sync-design.md: SharedSpaceAssetFacesV1, modeled on SharedSpaceAssetsV1.

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

type Event = { type: string; data: Record<string, unknown> };

const types = [SyncRequestType.SharedSpaceAssetFacesV1];

const setup = async () => {
  const ctx = new SyncTestContext(db);
  const scene = await newSpacePeopleScene(ctx, db);
  const auth = await syncAuthFor(ctx, scene.viewer);
  return { ctx, auth, ...scene };
};

const ofType = (events: unknown[], type: SyncEntityType) => (events as Event[]).filter((event) => event.type === type);

/** A second photo in the scene's space with a face linked to the scene's person. */
const addLinkedFace = async (
  ctx: SyncTestContext,
  scene: { owner: { id: string }; space: { id: string }; person: { id: string } },
  asset: { visibility?: AssetVisibility; deletedAt?: Date } = {},
) => {
  const { asset: photo } = await ctx.newAsset({ ownerId: scene.owner.id, ...asset });
  await ctx.newSharedSpaceAsset({ spaceId: scene.space.id, assetId: photo.id });
  const { assetFace: face } = await ctx.newAssetFace({ assetId: photo.id });
  await newSpacePersonFace(db, { personId: scene.person.id, assetFaceId: face.id });
  return { photo, face };
};

describe(SyncRequestType.SharedSpaceAssetFacesV1, () => {
  it('emits a face linked to a person of an accessible space, with SyncAssetFaceV3 fields', async () => {
    const { ctx, auth, asset, face } = await setup();

    const rows = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpaceAssetFaceCreateV1);

    expect(rows).toHaveLength(1);
    expect(rows[0].data).toEqual({
      id: face.id,
      assetId: asset.id,
      personId: null,
      imageWidth: expect.any(Number),
      imageHeight: expect.any(Number),
      boundingBoxX1: expect.any(Number),
      boundingBoxY1: expect.any(Number),
      boundingBoxX2: expect.any(Number),
      boundingBoxY2: expect.any(Number),
      sourceType: expect.any(String),
      isVisible: true,
      deletedAt: null,
    });
  });

  it('does not emit faces of a space the user is not in', async () => {
    const { ctx, outsider } = await setup();
    const auth = await syncAuthFor(ctx, outsider);

    const events = await ctx.syncStream(auth, types);

    expect(ofType(events, SyncEntityType.SharedSpaceAssetFaceCreateV1)).toHaveLength(0);
    expect(ofType(events, SyncEntityType.SharedSpaceAssetFaceUpdateV1)).toHaveLength(0);
  });

  it('does not create a face on a trashed photo, and delivers it as an update after restore', async () => {
    const scene = await setup();
    const { ctx, auth } = scene;
    const { photo, face } = await addLinkedFace(ctx, scene, { deletedAt: new Date() });
    // A newer link moves the create checkpoint past the trashed face's link, so only the update side can deliver it.
    await addLinkedFace(ctx, scene);

    const first = await ctx.syncStream(auth, types);
    expect(ofType(first, SyncEntityType.SharedSpaceAssetFaceCreateV1).map((event) => event.data.id)).not.toContain(
      face.id,
    );
    await ctx.syncAckAll(auth, first);

    await db.updateTable('asset').set({ deletedAt: null }).where('id', '=', photo.id).execute();

    const updates = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpaceAssetFaceUpdateV1);
    expect(updates.map((event) => event.data.id)).toContain(face.id);
  });

  it('does not create a face on a locked photo', async () => {
    const scene = await setup();
    const { face } = await addLinkedFace(scene.ctx, scene, { visibility: AssetVisibility.Locked });

    const creates = ofType(await scene.ctx.syncStream(scene.auth, types), SyncEntityType.SharedSpaceAssetFaceCreateV1);

    expect(creates.map((event) => event.data.id)).not.toContain(face.id);
  });

  it('delivers a face on a locked photo as an update once the photo is unlocked', async () => {
    const scene = await setup();
    const { ctx, auth } = scene;
    const { photo, face } = await addLinkedFace(ctx, scene, { visibility: AssetVisibility.Locked });
    await addLinkedFace(ctx, scene);
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await db.updateTable('asset').set({ visibility: AssetVisibility.Timeline }).where('id', '=', photo.id).execute();

    const updates = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpaceAssetFaceUpdateV1);
    expect(updates.map((event) => event.data.id)).toEqual([face.id]);
  });

  it('resumes inside a photo whose faces share one checkpoint when a batch ends between them', async () => {
    const scene = await setup();
    const { ctx, auth } = scene;
    const { photo, face: first } = await addLinkedFace(ctx, scene, { deletedAt: new Date() });
    const others = [];
    for (let i = 0; i < 3; i++) {
      const { assetFace } = await ctx.newAssetFace({ assetId: photo.id });
      await newSpacePersonFace(db, { personId: scene.person.id, assetFaceId: assetFace.id });
      others.push(assetFace.id);
    }
    await addLinkedFace(ctx, scene);
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));
    await db.updateTable('asset').set({ deletedAt: null }).where('id', '=', photo.id).execute();

    const updates = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpaceAssetFaceUpdateV1);
    const all = [first.id, ...others].toSorted();
    expect(updates.map((event) => event.data.id)).toEqual(all);

    // The phone acks the first two and is cut off.
    await ctx.syncAckAll(auth, updates.slice(0, 2) as never);

    const rest = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpaceAssetFaceUpdateV1);
    expect(rest.map((event) => event.data.id)).toEqual(all.slice(2));
  });

  it('does not re-send faces on the next sync after an update was acked', async () => {
    const scene = await setup();
    const { ctx, auth } = scene;
    const { photo } = await addLinkedFace(ctx, scene, { deletedAt: new Date() });
    await addLinkedFace(ctx, scene);
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));
    await db.updateTable('asset').set({ deletedAt: null }).where('id', '=', photo.id).execute();
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await ctx.assertSyncIsComplete(auth, types);
  });

  it('emits an update when a face is hidden', async () => {
    const { ctx, auth, face } = await setup();
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await db.updateTable('asset_face').set({ isVisible: false }).where('id', '=', face.id).execute();

    const updates = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpaceAssetFaceUpdateV1);
    expect(updates).toHaveLength(1);
    expect(updates[0].data).toMatchObject({ id: face.id, isVisible: false });
  });

  it('backfills faces when the user joins later', async () => {
    const scene = await setup();
    const { ctx, auth, owner, viewer, space } = scene;
    const { space: other } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: other.id, userId: owner.id, role: SharedSpaceRole.Owner });
    const { person: otherPerson } = await newSpacePerson(db, { spaceId: other.id });
    const { face: historical } = await addLinkedFace(ctx, { owner, space: other, person: otherPerson });
    await wait(2);
    // A newer link in the viewer's own space moves their live checkpoint past `historical`.
    await addLinkedFace(ctx, { owner, space, person: scene.person });
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));
    await ctx.assertSyncIsComplete(auth, types);

    await ctx.newSharedSpaceMember({ spaceId: other.id, userId: viewer.id, role: SharedSpaceRole.Viewer });

    const backfill = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpaceAssetFaceBackfillV1);
    expect(backfill.map((event) => event.data.id)).toEqual([historical.id]);
  });

  it('personId equals what AssetFacesV3 sends for the owner', async () => {
    const { ctx, owner, face } = await setup();
    const { person: ownPerson } = await ctx.newPerson({ ownerId: owner.id });
    await db
      .updateTable('asset_face')
      .set({ personGroupId: ownPerson.personGroupId })
      .where('id', '=', face.id)
      .execute();
    const auth = await syncAuthFor(ctx, owner);

    const events = await ctx.syncStream(auth, [SyncRequestType.AssetFacesV3, ...types]);

    const upstream = ofType(events, SyncEntityType.AssetFaceV3).find((event) => event.data.id === face.id);
    const space = ofType(events, SyncEntityType.SharedSpaceAssetFaceCreateV1).find(
      (event) => event.data.id === face.id,
    );
    expect(upstream).toBeDefined();
    expect(space?.data).toEqual(upstream?.data);
  });
});
