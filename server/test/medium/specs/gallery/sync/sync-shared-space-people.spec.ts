import { Kysely } from 'kysely';
import { SharedSpaceRole, SyncEntityType, SyncRequestType } from 'src/enum.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import {
  newSpacePeopleScene,
  newSpacePerson,
  syncAuthFor,
} from 'test/medium/specs/gallery/sync/space-people.fixtures.js';
import { getKyselyDB, wait } from 'test/utils.js';

// specs/2026-12-04-space-people-sync-design.md: SharedSpacePeopleV1, modeled on SharedSpaceMembersV1.

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

type Event = { type: string; data: Record<string, unknown> };

const types = [SyncRequestType.SharedSpacePeopleV1];

const setup = async () => {
  const ctx = new SyncTestContext(db);
  const scene = await newSpacePeopleScene(ctx, db);
  const auth = await syncAuthFor(ctx, scene.viewer);
  return { ctx, auth, ...scene };
};

const ofType = (events: unknown[], type: SyncEntityType) => (events as Event[]).filter((event) => event.type === type);

describe(SyncRequestType.SharedSpacePeopleV1, () => {
  it('emits a person row with every field', async () => {
    const { ctx, auth, space, person } = await setup();

    const rows = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonV1);

    expect(rows).toHaveLength(1);
    expect(rows[0].data).toEqual({
      id: person.id,
      spaceId: space.id,
      name: 'Ada',
      birthDate: null,
      isHidden: false,
      type: 'person',
      identityId: null,
      representativeFaceId: null,
      faceCount: 1,
      assetCount: 1,
      createdAt: expect.any(String),
      updatedAt: expect.any(String),
    });
  });

  it('sends a birth date as YYYY-MM-DD', async () => {
    const { ctx, auth, person } = await setup();
    await db.updateTable('shared_space_person').set({ birthDate: '1990-05-12' }).where('id', '=', person.id).execute();

    const rows = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonV1);

    expect(rows.map((event) => event.data.birthDate)).toEqual(['1990-05-12']);
  });

  it('emits nothing for a space the user is not in', async () => {
    const { ctx, outsider } = await setup();
    const auth = await syncAuthFor(ctx, outsider);

    expect(ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonV1)).toHaveLength(0);
  });

  it('emits a delete when a person is deleted', async () => {
    const { ctx, auth, space, person } = await setup();
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await db.deleteFrom('shared_space_person').where('id', '=', person.id).execute();

    const deletes = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonDeleteV1);
    expect(deletes).toHaveLength(1);
    expect(deletes[0].data).toEqual({ personId: person.id, spaceId: space.id });
  });

  it('emits no person delete when the space is deleted', async () => {
    const { ctx, auth, space } = await setup();
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await db.deleteFrom('shared_space').where('id', '=', space.id).execute();

    expect(ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonDeleteV1)).toHaveLength(0);
  });

  it("backfills a space's people when the user joins later", async () => {
    const { ctx, auth, owner, viewer, space } = await setup();
    // A person in a space the viewer is not in yet, older than the viewer's live checkpoint (set by `newer`).
    const { space: other } = await ctx.newSharedSpace({ createdById: owner.id });
    await ctx.newSharedSpaceMember({ spaceId: other.id, userId: owner.id, role: SharedSpaceRole.Owner });
    const { person: historical } = await newSpacePerson(db, { spaceId: other.id, name: 'Historical' });
    await wait(2);
    await newSpacePerson(db, { spaceId: space.id, name: 'Newer' });
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));
    await ctx.assertSyncIsComplete(auth, types);

    await ctx.newSharedSpaceMember({ spaceId: other.id, userId: viewer.id, role: SharedSpaceRole.Viewer });

    const backfill = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonBackfillV1);
    expect(backfill.map((event) => event.data.id)).toEqual([historical.id]);
  });

  it('re-emits a person after a rename', async () => {
    const { ctx, auth, person } = await setup();
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await db.updateTable('shared_space_person').set({ name: 'Grace' }).where('id', '=', person.id).execute();

    const rows = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonV1);
    expect(rows).toHaveLength(1);
    expect(rows[0].data).toMatchObject({ id: person.id, name: 'Grace' });
  });
});
