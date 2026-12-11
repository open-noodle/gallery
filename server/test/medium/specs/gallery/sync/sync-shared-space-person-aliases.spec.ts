import { Kysely } from 'kysely';
import { SyncEntityType, SyncRequestType } from 'src/enum.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { newSpacePeopleScene, syncAuthFor } from 'test/medium/specs/gallery/sync/space-people.fixtures.js';
import { getKyselyDB } from 'test/utils.js';

// specs/2026-12-04-space-people-sync-design.md: SharedSpacePersonAliasesV1, modeled on AssetFavoritesV1.

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

type Event = { type: string; data: Record<string, unknown> };

const types = [SyncRequestType.SharedSpacePersonAliasesV1];

const setup = async () => {
  const ctx = new SyncTestContext(db);
  const scene = await newSpacePeopleScene(ctx, db);
  const auth = await syncAuthFor(ctx, scene.viewer);
  const setAlias = (userId: string, alias: string) =>
    db
      .insertInto('shared_space_person_alias')
      .values({ personId: scene.person.id, userId, alias })
      .onConflict((oc) => oc.columns(['personId', 'userId']).doUpdateSet({ alias }))
      .execute();
  return { ctx, auth, setAlias, ...scene };
};

const ofType = (events: unknown[], type: SyncEntityType) => (events as Event[]).filter((event) => event.type === type);

describe(SyncRequestType.SharedSpacePersonAliasesV1, () => {
  it("emits the viewer's own alias", async () => {
    const { ctx, auth, setAlias, viewer, person } = await setup();
    await setAlias(viewer.id, 'Grandma');

    const rows = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonAliasV1);

    expect(rows.map((event) => event.data)).toEqual([{ personId: person.id, userId: viewer.id, alias: 'Grandma' }]);
  });

  it("never emits another member's alias", async () => {
    const { ctx, auth, setAlias, owner } = await setup();
    await setAlias(owner.id, 'Mum');

    expect(ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonAliasV1)).toHaveLength(0);
  });

  it('re-emits after an alias change', async () => {
    const { ctx, auth, setAlias, viewer } = await setup();
    await setAlias(viewer.id, 'Grandma');
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await setAlias(viewer.id, 'Nana');

    const rows = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonAliasV1);
    expect(rows.map((event) => event.data.alias)).toEqual(['Nana']);
  });

  it('emits a delete when the alias is removed', async () => {
    const { ctx, auth, setAlias, viewer, owner, person } = await setup();
    await setAlias(viewer.id, 'Grandma');
    await setAlias(owner.id, 'Mum');
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await db.deleteFrom('shared_space_person_alias').where('personId', '=', person.id).execute();

    const deletes = ofType(await ctx.syncStream(auth, types), SyncEntityType.SharedSpacePersonAliasDeleteV1);
    expect(deletes.map((event) => event.data)).toEqual([{ personId: person.id }]);
  });
});
