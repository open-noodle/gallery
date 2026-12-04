import { Kysely } from 'kysely';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import {
  newFaceIdentity,
  newSpacePeopleScene,
  newSpacePerson,
  newSpacePersonFace,
} from 'test/medium/specs/gallery/sync/space-people.fixtures.js';
import { getKyselyDB } from 'test/utils.js';

// The bookkeeping the space people streams read (specs/2026-12-04-space-people-sync-design.md, "Schema"): update
// ids that move on every write, and audit rows for deletes and for keys rewritten in place.

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

const setup = async () => {
  const ctx = new SyncTestContext(db);
  const scene = await newSpacePeopleScene(ctx, db);
  return { ctx, ...scene };
};

const personAudit = (spaceId: string) =>
  db.selectFrom('shared_space_person_audit').selectAll().where('spaceId', '=', spaceId).execute();
const linkAudit = (spaceId: string) =>
  db.selectFrom('shared_space_person_face_audit').selectAll().where('spaceId', '=', spaceId).execute();
const aliasAudit = (userId: string) =>
  db.selectFrom('shared_space_person_alias_audit').selectAll().where('userId', '=', userId).execute();

describe('space people sync triggers', () => {
  it('updating a shared_space_person_face row moves its updateId', async () => {
    const { space, person, face } = await setup();
    const { person: other } = await newSpacePerson(db, { spaceId: space.id });
    const before = await db
      .selectFrom('shared_space_person_face')
      .select('updateId')
      .where('assetFaceId', '=', face.id)
      .executeTakeFirstOrThrow();

    await db
      .updateTable('shared_space_person_face')
      .set({ personId: other.id })
      .where('personId', '=', person.id)
      .execute();

    const after = await db
      .selectFrom('shared_space_person_face')
      .select('updateId')
      .where('assetFaceId', '=', face.id)
      .executeTakeFirstOrThrow();
    expect(after.updateId).not.toEqual(before.updateId);
  });

  it('deleting a link writes one shared_space_person_face_audit row with the space id', async () => {
    const { space, person, face } = await setup();

    await db.deleteFrom('shared_space_person_face').where('assetFaceId', '=', face.id).execute();

    const rows = await linkAudit(space.id);
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ spaceId: space.id, personId: person.id, assetFaceId: face.id });
  });

  it('moving a link to another person audits the old key', async () => {
    const { space, person, face } = await setup();
    const { person: other } = await newSpacePerson(db, { spaceId: space.id });

    await db
      .updateTable('shared_space_person_face')
      .set({ personId: other.id })
      .where('personId', '=', person.id)
      .execute();

    const rows = await linkAudit(space.id);
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ spaceId: space.id, personId: person.id, assetFaceId: face.id });
  });

  it('deleting a person writes one shared_space_person_audit row and no link or alias audit rows', async () => {
    const { space, person, viewer } = await setup();
    await db
      .insertInto('shared_space_person_alias')
      .values({ personId: person.id, userId: viewer.id, alias: 'A' })
      .execute();

    await db.deleteFrom('shared_space_person').where('id', '=', person.id).execute();

    const rows = await personAudit(space.id);
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ spaceId: space.id, personId: person.id });
    expect(await linkAudit(space.id)).toHaveLength(0);
    expect(await aliasAudit(viewer.id)).toHaveLength(0);
  });

  it('deleting a space writes no person, link or alias audit rows', async () => {
    const { space, person, viewer } = await setup();
    await db
      .insertInto('shared_space_person_alias')
      .values({ personId: person.id, userId: viewer.id, alias: 'A' })
      .execute();

    await db.deleteFrom('shared_space').where('id', '=', space.id).execute();

    expect(await personAudit(space.id)).toHaveLength(0);
    expect(await linkAudit(space.id)).toHaveLength(0);
    expect(await aliasAudit(viewer.id)).toHaveLength(0);
  });

  it('deleting an alias audits (userId, personId)', async () => {
    const { person, viewer } = await setup();
    await db
      .insertInto('shared_space_person_alias')
      .values({ personId: person.id, userId: viewer.id, alias: 'A' })
      .execute();

    await db.deleteFrom('shared_space_person_alias').where('personId', '=', person.id).execute();

    const rows = await aliasAudit(viewer.id);
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ userId: viewer.id, personId: person.id });
  });

  it('updating an alias moves its updateId', async () => {
    const { person, viewer } = await setup();
    const inserted = await db
      .insertInto('shared_space_person_alias')
      .values({ personId: person.id, userId: viewer.id, alias: 'A' })
      .returning('updateId')
      .executeTakeFirstOrThrow();

    const updated = await db
      .updateTable('shared_space_person_alias')
      .set({ alias: 'B' })
      .where('personId', '=', person.id)
      .returning('updateId')
      .executeTakeFirstOrThrow();

    expect(updated.updateId).not.toEqual(inserted.updateId);
  });

  it('rewriting face_identity_favorite.identityId audits the old key', async () => {
    const { viewer } = await setup();
    const { identity: first } = await newFaceIdentity(db);
    const { identity: second } = await newFaceIdentity(db);
    await db.insertInto('face_identity_favorite').values({ userId: viewer.id, identityId: first.id }).execute();

    await db
      .updateTable('face_identity_favorite')
      .set({ identityId: second.id })
      .where('userId', '=', viewer.id)
      .execute();

    const rows = await db
      .selectFrom('face_identity_favorite_audit')
      .selectAll()
      .where('userId', '=', viewer.id)
      .execute();
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ userId: viewer.id, identityId: first.id });
  });

  it('rewriting person_identity.identityId audits the old row', async () => {
    const { ctx, viewer } = await setup();
    const { person } = await ctx.newPerson({ ownerId: viewer.id });
    const { identity: first } = await newFaceIdentity(db);
    const { identity: second } = await newFaceIdentity(db);
    await db
      .insertInto('person_identity')
      .values({ personGroupId: person.personGroupId!, ownerId: viewer.id, identityId: first.id })
      .execute();

    await db
      .updateTable('person_identity')
      .set({ identityId: second.id })
      .where('personGroupId', '=', person.personGroupId!)
      .execute();

    const rows = await db.selectFrom('person_identity_audit').selectAll().where('ownerId', '=', viewer.id).execute();
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ ownerId: viewer.id, personGroupId: person.personGroupId, identityId: first.id });
  });

  it('deleting person_identity audits it', async () => {
    const { ctx, viewer } = await setup();
    const { person } = await ctx.newPerson({ ownerId: viewer.id });
    const { identity } = await newFaceIdentity(db);
    await db
      .insertInto('person_identity')
      .values({ personGroupId: person.personGroupId!, ownerId: viewer.id, identityId: identity.id })
      .execute();

    await db.deleteFrom('person_identity').where('personGroupId', '=', person.personGroupId!).execute();

    const rows = await db.selectFrom('person_identity_audit').selectAll().where('ownerId', '=', viewer.id).execute();
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ personGroupId: person.personGroupId, identityId: identity.id });
  });

  it('unlinking a face when its person is deleted does not double-audit', async () => {
    const { space, person, face } = await setup();
    const { person: other } = await newSpacePerson(db, { spaceId: space.id });
    await newSpacePersonFace(db, { personId: other.id, assetFaceId: face.id });

    await db.deleteFrom('shared_space_person').where('id', '=', person.id).execute();

    expect(await linkAudit(space.id)).toHaveLength(0);
  });
});
