import { Kysely } from 'kysely';
import { DB } from 'src/schema/index.js';
import { mediumFactory } from 'test/medium.factory.js';

/**
Seed the reported shape: a person whose local `person.name` is empty, linked through its face
identity to a named, visible shared-space profile backed by a visible face. Read-time name
resolution should return `spacePersonName`.

The exclusion knobs seed the shapes that must NOT lend the name (the People page's own profile
predicates): `isHidden: true`, `type: 'pet'` on a person-typed cluster, and `face: 'deleted'` /
`face: 'invisible'` for the backing asset face.
*/
export const seedSharedSpaceName = async (
  db: Kysely<DB>,
  input: {
    personGroupId: string;
    ownerId: string;
    spacePersonName: string;
    assetFaceId: string;
    spaceId?: string;
    isHidden?: boolean;
    type?: string;
    face?: 'visible' | 'deleted' | 'invisible';
  },
): Promise<{ identityId: string; spaceId: string; spacePersonId: string }> => {
  const person = await db
    .selectFrom('person')
    .select('ownerId')
    .where('personGroupId', '=', input.personGroupId)
    .executeTakeFirstOrThrow();

  const existing = await db
    .selectFrom('person_identity')
    .select('identityId')
    .where('personGroupId', '=', input.personGroupId)
    .executeTakeFirst();

  let identityId = existing?.identityId;
  if (!identityId) {
    const identity = await db
      .insertInto('face_identity')
      .values({ type: 'person' })
      .returning('id')
      .executeTakeFirstOrThrow();
    identityId = identity.id;
    await db
      .insertInto('person_identity')
      .values({ personGroupId: input.personGroupId, ownerId: person.ownerId, identityId })
      .execute();
  }

  let spaceId = input.spaceId;
  if (!spaceId) {
    const space = await db
      .insertInto('shared_space')
      .values(mediumFactory.sharedSpaceInsert({ createdById: input.ownerId, name: 'Shared Space' }))
      .returning('id')
      .executeTakeFirstOrThrow();
    spaceId = space.id;
  }

  const spacePerson = await db
    .insertInto('shared_space_person')
    .values({
      spaceId,
      name: input.spacePersonName,
      identityId,
      type: input.type ?? 'person',
      isHidden: input.isHidden ?? false,
    })
    .returning('id')
    .executeTakeFirstOrThrow();

  if (input.face === 'deleted') {
    await db
      .updateTable('asset_face')
      .set({ deletedAt: new Date() })
      .where('id', '=', input.assetFaceId)
      .execute();
  } else if (input.face === 'invisible') {
    await db
      .updateTable('asset_face')
      .set({ isVisible: false })
      .where('id', '=', input.assetFaceId)
      .execute();
  }

  await db
    .insertInto('shared_space_person_face')
    .values({ personId: spacePerson.id, assetFaceId: input.assetFaceId })
    .execute();

  return { identityId, spaceId, spacePersonId: spacePerson.id };
};
