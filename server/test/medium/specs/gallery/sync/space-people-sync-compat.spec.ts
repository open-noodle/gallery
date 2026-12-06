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

// specs/2026-12-04-space-people-sync-design.md, "Backwards compatibility": a client that does not name the new
// request types (stock Immich, the Flutter app, any older Gallery app) never receives the new entity types, before or
// after space people change.

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

const NEW_REQUEST_TYPES = new Set<SyncRequestType>([
  SyncRequestType.SharedSpacePeopleV1,
  SyncRequestType.SharedSpaceAssetFacesV1,
  SyncRequestType.SharedSpacePersonFacesV1,
  SyncRequestType.SharedSpacePersonAliasesV1,
  SyncRequestType.SpacePersonFavoritesV1,
]);

const NEW_ENTITY_TYPES = new Set<string>([
  SyncEntityType.SharedSpacePersonV1,
  SyncEntityType.SharedSpacePersonBackfillV1,
  SyncEntityType.SharedSpacePersonDeleteV1,
  SyncEntityType.SharedSpaceAssetFaceCreateV1,
  SyncEntityType.SharedSpaceAssetFaceUpdateV1,
  SyncEntityType.SharedSpaceAssetFaceBackfillV1,
  SyncEntityType.SharedSpacePersonFaceV1,
  SyncEntityType.SharedSpacePersonFaceBackfillV1,
  SyncEntityType.SharedSpacePersonFaceDeleteV1,
  SyncEntityType.SharedSpacePersonAliasV1,
  SyncEntityType.SharedSpacePersonAliasDeleteV1,
  SyncEntityType.FaceIdentityFavoriteV1,
  SyncEntityType.FaceIdentityFavoriteDeleteV1,
  SyncEntityType.PersonIdentityV1,
  SyncEntityType.PersonIdentityDeleteV1,
]);

// Every type a Gallery or stock client can request today: a superset of the Flutter app's list
// (mobile/lib/infrastructure/repositories/sync_api.repository.dart) and of stock Immich's.
const candidateTypes = Object.values(SyncRequestType).filter((type) => !NEW_REQUEST_TYPES.has(type));

const typesIn = (events: unknown[]) => new Set((events as { type: string }[]).map(({ type }) => type));

describe('space people sync compatibility', () => {
  it('sends none of the new entity types to a client that does not ask for them', async () => {
    const ctx = new SyncTestContext(db);
    const { viewer, person, face } = await newSpacePeopleScene(ctx, db);
    const auth = await syncAuthFor(ctx, viewer);
    const { identity } = await newFaceIdentity(db);
    await db
      .insertInto('shared_space_person_alias')
      .values({ personId: person.id, userId: viewer.id, alias: 'A' })
      .execute();
    await db.insertInto('face_identity_favorite').values({ userId: viewer.id, identityId: identity.id }).execute();

    // The server refuses deprecated types (AssetsV1 and the like); keep every type it still serves.
    const existingTypes: SyncRequestType[] = [];
    for (const type of candidateTypes) {
      try {
        await ctx.syncStream(auth, [type]);
        existingTypes.push(type);
      } catch {
        // deprecated
      }
    }
    expect(existingTypes).toContain(SyncRequestType.SharedSpacesV1);
    expect(existingTypes).toContain(SyncRequestType.AssetFacesV3);

    const first = await ctx.syncStream(auth, existingTypes);
    expect([...typesIn(first)].filter((type) => NEW_ENTITY_TYPES.has(type))).toEqual([]);
    await ctx.syncAckAll(auth, first);

    await db.updateTable('shared_space_person').set({ name: 'B' }).where('id', '=', person.id).execute();
    await db.updateTable('asset_face').set({ isVisible: false }).where('id', '=', face.id).execute();
    await db.updateTable('shared_space_person_alias').set({ alias: 'C' }).where('personId', '=', person.id).execute();
    await db.deleteFrom('face_identity_favorite').where('userId', '=', viewer.id).execute();
    await db.deleteFrom('shared_space_person_face').where('assetFaceId', '=', face.id).execute();
    await db.deleteFrom('shared_space_person').where('id', '=', person.id).execute();

    const next = await ctx.syncStream(auth, existingTypes);
    expect([...typesIn(next)].filter((type) => NEW_ENTITY_TYPES.has(type))).toEqual([]);
  });

  it('lists every new entity type once, so the native apps and this test agree', () => {
    const added = Object.values(SyncEntityType).filter((type) => NEW_ENTITY_TYPES.has(type));
    expect(added).toHaveLength(NEW_ENTITY_TYPES.size);
  });
});
