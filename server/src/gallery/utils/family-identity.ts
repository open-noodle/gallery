import { Kysely, Transaction } from 'kysely';
import type { ScopedPersonProfileRefDto } from 'src/gallery/dtos/person.dto.js';
import type { DB } from 'src/schema/index.js';

// Family trees point at face identities. Identity writers call these inside their own transaction
// (specs/2026-11-29-family-trees-design.md, "Identity events").

type Db = Kysely<DB> | Transaction<DB>;

const lockIdentities = (db: Db, ids: string[]) =>
  db.selectFrom('face_identity').select('id').where('id', 'in', ids.toSorted()).orderBy('id').forUpdate().execute();

/** Moves photo links, "me" and pending undo photos to the survivor, before the sources can be deleted. */
export const moveFamilyIdentities = async (db: Db, sourceIdentityIds: string[], targetIdentityId: string) => {
  const sources = sourceIdentityIds.filter((id) => id !== targetIdentityId);
  if (sources.length === 0) {
    return;
  }
  await lockIdentities(db, sources);
  for (const table of ['family_member_photo', 'family_self', 'family_tree_change_photo'] as const) {
    await db.updateTable(table).set({ identityId: targetIdentityId }).where('identityId', 'in', sources).execute();
  }
};

/**
A profile split off its identity takes with it the links made through it, so the tree keeps pointing at the same human.
Matched by scope, not by profile id: merging two people deletes one profile, and each owner and each space has at most
one profile per identity.
*/
export const moveDetachedFamilyProfile = async (
  db: Db,
  profileRef: ScopedPersonProfileRefDto,
  fromIdentityId: string,
  toIdentityId: string,
) => {
  await lockIdentities(db, [fromIdentityId]);

  if (profileRef.type === 'person') {
    const person = await db
      .selectFrom('person')
      .select('ownerId')
      .where('personGroupId', '=', profileRef.id)
      .executeTakeFirst();
    if (!person) {
      return;
    }
    for (const table of ['family_member_photo', 'family_tree_change_photo'] as const) {
      await db
        .updateTable(table)
        .set({ identityId: toIdentityId })
        .where('identityId', '=', fromIdentityId)
        .where('viaSpace', '=', false)
        .where('linkedById', '=', person.ownerId)
        .execute();
    }
    await db
      .updateTable('family_self')
      .set({ identityId: toIdentityId })
      .where('identityId', '=', fromIdentityId)
      .where('viaSpace', '=', false)
      .where('userId', '=', person.ownerId)
      .execute();
    return;
  }

  for (const table of ['family_member_photo', 'family_tree_change_photo', 'family_self'] as const) {
    await db
      .updateTable(table)
      .set({ identityId: toIdentityId })
      .where('identityId', '=', fromIdentityId)
      .where('viaSpace', '=', true)
      .where('spaceId', '=', profileRef.spaceId!)
      .execute();
  }
};
