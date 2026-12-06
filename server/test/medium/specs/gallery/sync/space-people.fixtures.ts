import { Kysely } from 'kysely';
import { SharedSpaceRole } from 'src/enum.js';
import { DB } from 'src/schema/index.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';

/** A sync session for an existing user. */
export const syncAuthFor = async (ctx: SyncTestContext, user: { id: string; name: string; email: string }) => {
  const { session } = await ctx.newSession({ userId: user.id });
  return factory.auth({ session, user: { id: user.id, name: user.name, email: user.email } });
};

// Rows for the space people sync tests (specs/2026-12-04-space-people-sync-design.md). Space persons and their face
// links have no factory helper, so they are inserted directly.

export const newSpacePerson = async (
  db: Kysely<DB>,
  dto: {
    spaceId: string;
    name?: string;
    isHidden?: boolean;
    type?: string;
    identityId?: string | null;
    assetCount?: number;
    faceCount?: number;
  },
) => {
  const person = await db.insertInto('shared_space_person').values(dto).returningAll().executeTakeFirstOrThrow();
  return { person };
};

export const newSpacePersonFace = async (db: Kysely<DB>, dto: { personId: string; assetFaceId: string }) => {
  await db.insertInto('shared_space_person_face').values(dto).execute();
};

export const newFaceIdentity = async (db: Kysely<DB>) => {
  const identity = await db.insertInto('face_identity').defaultValues().returningAll().executeTakeFirstOrThrow();
  return { identity };
};

/**
A space with one photo directly in it, carrying one visible face linked to one space person, and one member per role,
an outsider and a server admin who is not a member.
*/
export const newSpacePeopleScene = async (ctx: SyncTestContext, db: Kysely<DB>) => {
  const { user: owner } = await ctx.newUser();
  const { user: editor } = await ctx.newUser();
  const { user: viewer } = await ctx.newUser();
  const { user: outsider } = await ctx.newUser();
  const { user: admin } = await ctx.newUser({ isAdmin: true });
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Editor });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id, role: SharedSpaceRole.Viewer });
  const { asset } = await ctx.newAsset({ ownerId: owner.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
  const { assetFace: face } = await ctx.newAssetFace({ assetId: asset.id });
  const { person } = await newSpacePerson(db, { spaceId: space.id, name: 'Ada', assetCount: 1, faceCount: 1 });
  await newSpacePersonFace(db, { personId: person.id, assetFaceId: face.id });
  return { owner, editor, viewer, outsider, admin, space, asset, face, person };
};
