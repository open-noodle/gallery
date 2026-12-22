import { Kysely } from 'kysely';
import { DB } from 'src/schema/index.js';
import { mediumFactory } from 'test/medium.factory.js';

/**
Seed the reported shape for the admin identity-wide resolver: a person whose local `person.name`
is empty, linked through its face identity to a named, visible shared-space profile backed by a
visible face. Read-time name resolution should return `spacePersonName`.

This is NOT a People-page fixture: it does not add `face_identity_face` or viewer membership by
default. The knobs below let tests pin the admin rule's own scope and exclusion guards:
- `isHidden`, `type`, and `face: 'deleted' | 'invisible'` are the profile/face-row guards;
- `member`, `spaceCreatedById`, and `alias` model viewer scope that the admin resolver ignores;
- `assetState: 'trashed' | 'offline'` models backing-asset state the admin resolver does not check;
- `updatedAt` and `nameSource` pin the deterministic profile ordering.
*/
export const seedSharedSpaceName = async (
  db: Kysely<DB>,
  input: {
    personGroupId: string;
    ownerId: string;
    spacePersonName: string;
    assetFaceId: string;
    spaceId?: string;
    spaceCreatedById?: string;
    isHidden?: boolean;
    type?: string;
    face?: 'visible' | 'deleted' | 'invisible';
    assetState?: 'live' | 'trashed' | 'offline';
    member?: { userId: string; showInTimeline?: boolean; role?: string };
    alias?: { userId: string; alias: string };
    updatedAt?: Date;
    nameSource?: string;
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
      .values(
        mediumFactory.sharedSpaceInsert({
          createdById: input.spaceCreatedById ?? input.ownerId,
          name: 'Shared Space',
        }),
      )
      .returning('id')
      .executeTakeFirstOrThrow();
    spaceId = space.id;
  }

  if (input.member) {
    await db
      .insertInto('shared_space_member')
      .values({
        spaceId,
        userId: input.member.userId,
        role: input.member.role ?? 'viewer',
        showInTimeline: input.member.showInTimeline ?? true,
      })
      .onConflict((oc) =>
        oc.columns(['spaceId', 'userId']).doUpdateSet({ showInTimeline: input.member?.showInTimeline ?? true }),
      )
      .execute();
  }

  const spacePerson = await db
    .insertInto('shared_space_person')
    .values({
      spaceId,
      name: input.spacePersonName,
      identityId,
      type: input.type ?? 'person',
      isHidden: input.isHidden ?? false,
      ...(input.nameSource && { nameSource: input.nameSource }),
    })
    .returning('id')
    .executeTakeFirstOrThrow();

  if (input.updatedAt) {
    await db
      .updateTable('shared_space_person')
      .set({ updatedAt: input.updatedAt })
      .where('id', '=', spacePerson.id)
      .execute();
  }

  if (input.alias) {
    await db
      .insertInto('shared_space_person_alias')
      .values({ personId: spacePerson.id, userId: input.alias.userId, alias: input.alias.alias })
      .execute();
  }

  if (input.face === 'deleted') {
    await db.updateTable('asset_face').set({ deletedAt: new Date() }).where('id', '=', input.assetFaceId).execute();
  } else if (input.face === 'invisible') {
    await db.updateTable('asset_face').set({ isVisible: false }).where('id', '=', input.assetFaceId).execute();
  }

  await db
    .insertInto('shared_space_person_face')
    .values({ personId: spacePerson.id, assetFaceId: input.assetFaceId })
    .execute();

  if (input.assetState === 'trashed' || input.assetState === 'offline') {
    const face = await db
      .selectFrom('asset_face')
      .select('assetId')
      .where('id', '=', input.assetFaceId)
      .executeTakeFirstOrThrow();
    await db
      .updateTable('asset')
      .set(input.assetState === 'trashed' ? { deletedAt: new Date() } : { isOffline: true })
      .where('id', '=', face.assetId)
      .execute();
  }

  return { identityId, spaceId, spacePersonId: spacePerson.id };
};
