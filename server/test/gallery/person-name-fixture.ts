import { Kysely } from 'kysely';
import { DB } from 'src/schema/index.js';
import { mediumFactory } from 'test/medium.factory.js';

/**
Seed a person whose local `person.name` is empty, linked through its face identity to a named,
visible shared-space profile backed by a visible face, and make that profile visible to the
admin viewer under the People-page visibility rules: a timeline-enabled membership and the
profile's asset shared into that space.

The knobs pin the resolver's visibility guards:
- `viewerId` is the admin caller (defaults to `ownerId`);
- the space creator is always seeded as an owner member, so the viewer-membership guard is
  exercised against a space that has a member other than the viewer;
- `member` overrides the default `{ userId: viewerId, showInTimeline: true }` membership; pass
  `null` for a foreign space the viewer does not belong to (unless the viewer is the creator);
- `isHidden`, `type`, and `face: 'deleted' | 'invisible'` are the profile/face-row guards;
- `assetState: 'trashed' | 'offline'` models backing-asset state the People-page visibility rule excludes;
- `alias` models a viewer alias the resolver does not use;
- `updatedAt` and `id` pin the deterministic profile ordering.
*/
export const seedSharedSpaceName = async (
  db: Kysely<DB>,
  input: {
    personGroupId: string;
    ownerId: string;
    spacePersonName: string;
    assetFaceId: string;
    viewerId?: string;
    id?: string;
    spaceCreatedById?: string;
    isHidden?: boolean;
    type?: string;
    face?: 'visible' | 'deleted' | 'invisible';
    assetState?: 'live' | 'trashed' | 'offline';
    member?: { userId: string; showInTimeline?: boolean; role?: string } | null;
    alias?: { userId: string; alias: string };
    updatedAt?: Date;
  },
): Promise<{ identityId: string; spaceId: string; spacePersonId: string }> => {
  const person = await db
    .selectFrom('person')
    .select('ownerId')
    .where('personGroupId', '=', input.personGroupId)
    .executeTakeFirstOrThrow();
  const face = await db
    .selectFrom('asset_face')
    .select('assetId')
    .where('id', '=', input.assetFaceId)
    .executeTakeFirstOrThrow();
  const viewerId = input.viewerId ?? input.ownerId;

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

  const creatorId = input.spaceCreatedById ?? input.ownerId;
  const space = await db
    .insertInto('shared_space')
    .values(
      mediumFactory.sharedSpaceInsert({
        createdById: creatorId,
        name: 'Shared Space',
      }),
    )
    .returning('id')
    .executeTakeFirstOrThrow();
  const spaceId = space.id;

  await db
    .insertInto('shared_space_member')
    .values({ spaceId, userId: creatorId, role: 'owner', showInTimeline: true })
    .onConflict((oc) => oc.columns(['spaceId', 'userId']).doUpdateSet({ role: 'owner', showInTimeline: true }))
    .execute();

  const member = input.member === undefined ? { userId: viewerId, showInTimeline: true } : input.member;
  if (member) {
    await db
      .insertInto('shared_space_member')
      .values({
        spaceId,
        userId: member.userId,
        role: member.role ?? 'viewer',
        showInTimeline: member.showInTimeline ?? true,
      })
      .onConflict((oc) =>
        oc.columns(['spaceId', 'userId']).doUpdateSet({ showInTimeline: member.showInTimeline ?? true }),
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
      ...(input.id && { id: input.id }),
      ...(input.updatedAt && { updatedAt: input.updatedAt }),
    })
    .returning('id')
    .executeTakeFirstOrThrow();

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

  await db
    .insertInto('shared_space_asset')
    .values({ spaceId, assetId: face.assetId, addedById: input.ownerId })
    .execute();

  if (input.assetState === 'trashed' || input.assetState === 'offline') {
    await db
      .updateTable('asset')
      .set(input.assetState === 'trashed' ? { deletedAt: new Date() } : { isOffline: true })
      .where('id', '=', face.assetId)
      .execute();
  }

  return { identityId, spaceId, spacePersonId: spacePerson.id };
};
