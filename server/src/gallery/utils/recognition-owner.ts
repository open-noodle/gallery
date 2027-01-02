import { ExpressionBuilder, sql } from 'kysely';
import { DB } from 'src/schema/index.js';
import { asUuid } from 'src/utils/database.js';

/**
Owner hooks for `SearchRepository.searchFaces` (issue 1790): face recognition stays inside one account.

Immich searches the whole cluster group and adds a `person` row per account to a matched person group. In Gallery a
group holds one person (`person_personGroupId_key`), so reusing another account's group fails the job. That happens to
accounts that shared a cluster group in Immich before the switch, and to an owner with a face on another member's person:
one a Space editor drew (it gets an embedding when the photo's faces are refreshed), or one the switch left there.

The owner's faces count as matches whoever's person they are on, unless the birth date or video rules of `searchFaces`
leave them out. Only the owner's own person can be reused.
*/
export const onPhotoOf = (eb: ExpressionBuilder<DB, 'asset'>, ownerId: string) =>
  eb('asset.ownerId', '=', asUuid(ownerId));

const ownPerson = (eb: ExpressionBuilder<DB, 'asset_face'>, ownerId: string) =>
  eb
    .selectFrom('person')
    .select('person.personGroupId')
    .whereRef('person.personGroupId', '=', 'asset_face.personGroupId')
    .where('person.ownerId', '=', asUuid(ownerId));

export const onPersonOf = (eb: ExpressionBuilder<DB, 'asset_face'>, ownerId: string) =>
  eb.exists(ownPerson(eb, ownerId));

/** The face's person group, or null when its person is not the owner's. */
export const personGroupOf = (eb: ExpressionBuilder<DB, 'asset_face'>, ownerId?: string) =>
  ownerId ? sql<string | null>`(${ownPerson(eb, ownerId)})`.as('personGroupId') : ('asset_face.personGroupId' as const);
