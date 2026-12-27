// Private mode in the people reads (specs/2026-12-27-private-mode-design.md, "Counts and covers"): a person seen
// only in private photos is not listed while the owner is locked, and never to anyone else; counts leave private
// photos out; a stored cover (a person's `faceAssetId`, a space person's representative face) is never a private
// photo, since everyone who sees the person sees it. Built on the one check in asset-private.ts.
import { expressionBuilder, sql, type Expression, type ExpressionBuilder, type SqlBool } from 'kysely';
import { notPrivateFor, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { DB } from 'src/schema/index.js';

/** Who reads a people list or count, for the private check. Absent: no private photo counts at all. */
export type PrivateViewerOption = { privateViewer?: PrivateViewer };

/**
The private check for people queries written as raw SQL templates, on the `asset` row they join. Interpolate it
as `AND ${notPrivateSql(viewer)}`.
*/
export const notPrivateSql = (
  viewer: PrivateViewer | undefined,
  assetIdRef = 'asset.id',
  ownerIdRef = 'asset.ownerId',
): Expression<SqlBool> => notPrivateFor(expressionBuilder<DB, keyof DB>(), viewer, assetIdRef, ownerIdRef);

/**
For the owner's people looked up by name: leaves out a person whose visible faces are all on private photos the
viewer may not see. A person with no visible face at all reveals no photo and stays, as for the Locked Folder.
*/
export const personNotOnlyPrivate = (
  eb: ExpressionBuilder<DB, 'person'>,
  viewer: PrivateViewer | undefined,
): Expression<SqlBool> => {
  const visibleFaces = () =>
    eb
      .selectFrom('asset_face')
      .select('asset_face.id')
      .whereRef('asset_face.personGroupId', '=', 'person.personGroupId')
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', 'is', true);
  return eb.or([
    eb.not(eb.exists(visibleFaces())),
    eb.exists(
      visibleFaces().where((face) =>
        notPrivateFor(
          face as unknown as ExpressionBuilder<DB, keyof DB>,
          viewer,
          'asset_face.assetId',
          'person.ownerId',
        ),
      ),
    ),
  ]);
};

/**
A space person's faces that count for private mode: visible, not deleted, on a photo that is not trashed. Correlates on
`shared_space_person`.
*/
const spacePersonFaces = (eb: ExpressionBuilder<DB, 'shared_space_person'>) =>
  eb
    .selectFrom('shared_space_person_face')
    .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
    .innerJoin('asset', 'asset.id', 'asset_face.assetId')
    .select('asset_face.id')
    .whereRef('shared_space_person_face.personId', '=', 'shared_space_person.id')
    .where('asset_face.deletedAt', 'is', null)
    .where('asset_face.isVisible', '=', true)
    .where('asset.deletedAt', 'is', null);

/**
Leaves out a space person every face of whom is on a photo `viewer` may not see (specs/2026-12-27-private-mode-design.md,
"Counts and covers"); a person with no face at all reveals no photo and stays. The sync streams pass no viewer.
*/
export const spacePersonNotOnlyPrivate = (
  eb: ExpressionBuilder<DB, 'shared_space_person'>,
  viewer: PrivateViewer | undefined,
): Expression<SqlBool> =>
  eb.or([
    eb.not(eb.exists(spacePersonFaces(eb))),
    eb.exists(
      spacePersonFaces(eb).where((face) =>
        notPrivateFor(face as unknown as ExpressionBuilder<DB, keyof DB>, viewer, 'asset_face.assetId'),
      ),
    ),
  ]);

/**
The face a synced space person names for phones (strict, as every other member stream): the chosen one, or, when its
photo is private, the person's largest face on a photo that is not, then the newest. Phones hold no face on a private
photo, so naming one would point at nothing.
*/
export const spacePersonSyncFaceId = (eb: ExpressionBuilder<DB, 'shared_space_person'>) => {
  const chosenIsPrivate = eb.exists(
    eb
      .selectFrom('asset_face')
      .select('asset_face.id')
      .whereRef('asset_face.id', '=', 'shared_space_person.representativeFaceId')
      .where((face) =>
        face.not(notPrivateFor(face as unknown as ExpressionBuilder<DB, keyof DB>, undefined, 'asset_face.assetId')),
      ),
  );
  const standIn = spacePersonFaces(eb)
    .where((face) => notPrivateFor(face as unknown as ExpressionBuilder<DB, keyof DB>, undefined, 'asset_face.assetId'))
    .orderBy(
      sql`("asset_face"."boundingBoxX2" - "asset_face"."boundingBoxX1") * ("asset_face"."boundingBoxY2" - "asset_face"."boundingBoxY1")`,
      'desc',
    )
    .orderBy('asset.fileCreatedAt', 'desc')
    .orderBy('asset_face.id')
    .limit(1);
  return eb
    .case()
    .when(chosenIsPrivate)
    .then(standIn)
    .else(eb.ref('shared_space_person.representativeFaceId'))
    .end()
    .as('representativeFaceId');
};
