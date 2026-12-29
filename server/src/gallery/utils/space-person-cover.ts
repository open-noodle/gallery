import { ExpressionBuilder, Kysely, Transaction, sql } from 'kysely';
import { DB } from 'src/schema/index.js';
import { anyUuid } from 'src/utils/database.js';
import { spaceAssetPathBranches, spaceVisibilityGate } from 'src/utils/shared-space-album-scope.js';

type Db = Kysely<DB> | Transaction<DB>;

/** Visible faces on photos the space of the outer `shared_space_person` still shows. */
const spaceFaces = (eb: ExpressionBuilder<DB, 'shared_space_person'>) =>
  eb
    .selectFrom('asset_face')
    .innerJoin('asset', 'asset.id', 'asset_face.assetId')
    .select('asset_face.id')
    .where('asset_face.deletedAt', 'is', null)
    .where('asset_face.isVisible', '=', true)
    .where('asset.deletedAt', 'is', null)
    .where('asset.isOffline', '=', false)
    .where((eb) => spaceVisibilityGate(eb))
    .where((eb) =>
      eb.or(
        spaceAssetPathBranches(eb, {
          correlateAssetId: 'asset.id',
          correlateLibraryId: 'asset.libraryId',
          scope: { spaceIdRef: 'shared_space_person.spaceId' },
          albumTimelineGate: 'none',
        }),
      ),
    );

const ownCover = sql<boolean>`exists (
  select from "shared_space_person_face"
  where "shared_space_person_face"."personId" = "shared_space_person"."id"
    and "shared_space_person_face"."assetFaceId" = "shared_space_person"."representativeFaceId"
)`;

// A new person starts with its owner's feature photo as the cover, which may be matched into the space only later: the
// face is of the same identity, nobody in the space holds it and no editor took it off the person.
const unmatchedCover = sql<boolean>`exists (
  select from "face_identity_face"
  where "face_identity_face"."assetFaceId" = "shared_space_person"."representativeFaceId"
    and "face_identity_face"."identityId" = "shared_space_person"."identityId"
) and not exists (
  select from "shared_space_person_face"
  inner join "shared_space_person" as "holder" on "holder"."id" = "shared_space_person_face"."personId"
  where "shared_space_person_face"."assetFaceId" = "shared_space_person"."representativeFaceId"
    and "holder"."spaceId" = "shared_space_person"."spaceId"
) and not exists (
  select from "face_person_verdict"
  where "face_person_verdict"."assetFaceId" = "shared_space_person"."representativeFaceId"
    and "face_person_verdict"."spacePersonId" = "shared_space_person"."id"
    and "face_person_verdict"."status" = 'rejected'
)`;

/**
Space people whose cover, picked by hand or not, is a face that left them or a photo the space no longer shows (#1684),
with the face to use instead: the newest one, and one with an embedding first, because dedup reads the cover's. Without
such a face, a cover that is still the person's own stays, so a person whose photos are all in the trash is not written
again on every pass. An empty automatic cover is repairOrphanedRepresentativeFaces' to fill.
*/
export const getWrongSpacePersonCovers = (db: Db, scope: { spaceId: string } | { personIds: string[] }) =>
  db
    .selectFrom((eb) =>
      eb
        .selectFrom('shared_space_person')
        .select(['shared_space_person.id', 'shared_space_person.representativeFaceSource', ownCover.as('isOwn')])
        .select((eb) =>
          spaceFaces(eb)
            .innerJoin('shared_space_person_face', 'shared_space_person_face.assetFaceId', 'asset_face.id')
            .leftJoin('face_search', 'face_search.faceId', 'asset_face.id')
            .whereRef('shared_space_person_face.personId', '=', 'shared_space_person.id')
            .orderBy((eb) => eb('face_search.faceId', 'is', null))
            .orderBy('asset.fileCreatedAt', 'desc')
            .orderBy('asset_face.id')
            .limit(1)
            .as('faceId'),
        )
        .$if('spaceId' in scope, (qb) =>
          qb.where('shared_space_person.spaceId', '=', (scope as { spaceId: string }).spaceId),
        )
        .$if('personIds' in scope, (qb) =>
          qb.where('shared_space_person.id', '=', anyUuid((scope as { personIds: string[] }).personIds)),
        )
        .where((eb) =>
          eb.or([
            eb('shared_space_person.representativeFaceSource', '=', 'manual'),
            eb('shared_space_person.representativeFaceId', 'is not', null),
          ]),
        )
        // A scalar subquery, not NOT EXISTS: that one the planner turns into a hash of every face on the server.
        .where((eb) =>
          eb(
            spaceFaces(eb)
              .whereRef('asset_face.id', '=', 'shared_space_person.representativeFaceId')
              .where((eb) => eb.or([ownCover, unmatchedCover])),
            'is',
            null,
          ),
        )
        .as('wrong'),
    )
    .select(['wrong.id', 'wrong.faceId'])
    .where((eb) =>
      eb.or([
        eb('wrong.faceId', 'is not', null),
        eb('wrong.representativeFaceSource', '=', 'manual'),
        eb('wrong.isOwn', '=', false),
      ]),
    )
    .execute();

/** Gives those of `personIds` with a wrong cover an automatic one. Runs in the recount, which every removal ends with. */
export const repairSpacePersonCovers = async (db: Db, personIds: string[]): Promise<void> => {
  for (const { id, faceId } of await getWrongSpacePersonCovers(db, { personIds })) {
    await db
      .updateTable('shared_space_person')
      .set({ representativeFaceId: faceId, representativeFaceSource: 'auto' })
      .where('id', '=', id)
      .execute();
  }
};
