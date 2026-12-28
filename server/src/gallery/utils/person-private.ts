// Private mode in the people reads (specs/2026-12-27-private-mode-design.md, "Counts and covers"): a person seen
// only in private photos is not listed while the owner is locked, and never to anyone else; counts leave private
// photos out; a stored cover (a person's `faceAssetId`, a space person's representative face) is kept as chosen, and
// a viewer who may not see its photo gets a stand-in face of the same person. Built on the one check in
// asset-private.ts.
import { expressionBuilder, sql, type Expression, type ExpressionBuilder, type SqlBool } from 'kysely';
import { AssetVisibility } from 'src/enum.js';
import { notPrivateFor, privatePhotosHiddenFrom, type PrivateViewer } from 'src/gallery/utils/asset-private.js';
import { DB } from 'src/schema/index.js';
import { accessibleSpaces, spaceVisibleAssetVisibilities } from 'src/utils/shared-space-album-scope.js';

/**
Who reads, for the private check, in the option types of upstream's people and search reads (`SearchSpaceOptions`,
`PersonSearchOptions`, ...). Absent means no private photo (the strict form); a job passes `PROCESSING`.
*/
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
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .select('asset_face.id')
      .whereRef('asset_face.personGroupId', '=', 'person.personGroupId')
      .where('asset_face.deletedAt', 'is', null)
      .where('asset_face.isVisible', 'is', true);
  return eb.or([
    eb.not(eb.exists(visibleFaces())),
    eb.exists(
      visibleFaces().where((face) => notPrivateFor(face as unknown as ExpressionBuilder<DB, keyof DB>, viewer)),
    ),
  ]);
};

/**
A space person's faces that count for private mode: visible, not deleted, on a photo that is not trashed. Correlates on
`shared_space_person`, or on `personIdRef` for an aliased one.
*/
const spacePersonFaces = (eb: ExpressionBuilder<DB, 'shared_space_person'>, personIdRef = 'shared_space_person.id') =>
  eb
    .selectFrom('shared_space_person_face')
    .innerJoin('asset_face', 'asset_face.id', 'shared_space_person_face.assetFaceId')
    .innerJoin('asset', 'asset.id', 'asset_face.assetId')
    .select('asset_face.id')
    .where('shared_space_person_face.personId', '=', sql.ref<string>(personIdRef))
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
  personIdRef?: string,
): Expression<SqlBool> =>
  eb.or([
    eb.not(eb.exists(spacePersonFaces(eb, personIdRef))),
    eb.exists(
      spacePersonFaces(eb, personIdRef).where((face) =>
        notPrivateFor(face as unknown as ExpressionBuilder<DB, keyof DB>, viewer, 'asset_face.assetId'),
      ),
    ),
  ]);

/** A face's box in pixels of the image it was detected on: the biggest is the clearest stand-in picture. */
export const faceArea = sql<number>`("asset_face"."boundingBoxX2" - "asset_face"."boundingBoxX1") * ("asset_face"."boundingBoxY2" - "asset_face"."boundingBoxY1")`;

/**
The face a space person names for `viewer`: the chosen one, or, when its photo is one `viewer` may not see, the person's
largest face on a photo they may, online and in a Space's view (Timeline or Archive), then the newest, then the face
id; none such and null. Sync passes no viewer (strict,
as every other member stream): phones hold no face on a private photo, so naming one would point at nothing. REST passes
the request's viewer, so the web names the same face the phone does, and the unlocked owner their own choice.
*/
const spacePersonFaceIdFor = (eb: ExpressionBuilder<DB, 'shared_space_person'>, viewer: PrivateViewer | undefined) => {
  const chosenIsHidden = eb.exists(
    eb
      .selectFrom('asset_face')
      .innerJoin('asset', 'asset.id', 'asset_face.assetId')
      .select('asset_face.id')
      .whereRef('asset_face.id', '=', 'shared_space_person.representativeFaceId')
      .where((face) =>
        face.not(notPrivateFor(face as unknown as ExpressionBuilder<DB, keyof DB>, viewer, 'asset_face.assetId')),
      ),
  );
  const standIn = spacePersonFaces(eb)
    .where('asset.isOffline', '=', false)
    .where('asset.visibility', 'in', spaceVisibleAssetVisibilities)
    .where((face) => notPrivateFor(face as unknown as ExpressionBuilder<DB, keyof DB>, viewer, 'asset_face.assetId'))
    .orderBy(faceArea, 'desc')
    .orderBy('asset.fileCreatedAt', 'desc')
    .orderBy('asset_face.id')
    .limit(1);
  return eb.case().when(chosenIsHidden).then(standIn).else(eb.ref('shared_space_person.representativeFaceId')).end();
};

/** `spacePersonFaceIdFor` in the strict form, for the sync streams. */
export const spacePersonSyncFaceId = (eb: ExpressionBuilder<DB, 'shared_space_person'>) =>
  spacePersonFaceIdFor(eb, undefined).as('representativeFaceId');

/**
The faces and photos each space person loses for `viewer`: those on private photos `viewer` may not see, counted the way
the stored `faceCount` / `assetCount` are (`recountPersonsLocked`: visible faces, photos not trashed, Timeline only).
Grouped by `personId` and driven from the private photos (`privatePhotosHiddenFrom`), so it costs a few rows per private photo, not a scan of every
face. `scope` limits it to one Space's people, to the people of the Spaces a user can open, or to given people.
Left-join it on `hidden.personId`.
*/
export const hiddenSpacePersonCounts = (
  eb: ExpressionBuilder<DB, any>,
  viewer: PrivateViewer | undefined,
  scope: { spaceId: string } | { spacesOf: string } | { personIds: string[] },
) =>
  privatePhotosHiddenFrom(eb, viewer)
    .innerJoin('asset_face', 'asset_face.assetId', 'asset.id')
    .innerJoin('shared_space_person_face', 'shared_space_person_face.assetFaceId', 'asset_face.id')
    .$if('spaceId' in scope, (qb) =>
      qb
        .innerJoin('shared_space_person as counted_person', 'counted_person.id', 'shared_space_person_face.personId')
        .where('counted_person.spaceId', '=', (scope as { spaceId: string }).spaceId),
    )
    .$if('spacesOf' in scope, (qb) =>
      qb
        .innerJoin('shared_space_person as counted_person', 'counted_person.id', 'shared_space_person_face.personId')
        .where('counted_person.spaceId', 'in', (inner) =>
          accessibleSpaces(inner as ExpressionBuilder<DB, keyof DB>, (scope as { spacesOf: string }).spacesOf),
        ),
    )
    .$if('personIds' in scope, (qb) =>
      qb.where('shared_space_person_face.personId', 'in', (scope as { personIds: string[] }).personIds),
    )
    .where('asset_face.deletedAt', 'is', null)
    .where('asset_face.isVisible', '=', true)
    .where('asset.deletedAt', 'is', null)
    .where('asset.visibility', '=', sql.lit(AssetVisibility.Timeline))
    .select((face) => [
      'shared_space_person_face.personId',
      face.fn.countAll<string>().as('faces'),
      face.fn.count<string>(face.fn('distinct', ['asset_face.assetId'])).as('assets'),
    ])
    .groupBy('shared_space_person_face.personId');

/** A space person's `faceCount` / `assetCount` as `viewer` counts them, given `hiddenSpacePersonCounts` joined as `hidden`. */
export const viewerFaceCount = sql<string>`greatest(0, "shared_space_person"."faceCount" - coalesce("hidden"."faces", 0))`;
export const viewerAssetCount = sql<string>`greatest(0, "shared_space_person"."assetCount" - coalesce("hidden"."assets", 0))`;

/** The same counts as the phone's integer columns (`SyncSharedSpacePersonV1`), for the space people stream. */
export const syncedSpacePersonCounts = [
  sql<number>`(${viewerFaceCount})::int`.as('faceCount'),
  sql<number>`(${viewerAssetCount})::int`.as('assetCount'),
] as const;

/** The face a space person names for `viewer` (`spacePersonFaceIdFor`), for the REST responses. */
export const spacePersonViewerFaceId = (
  eb: ExpressionBuilder<DB, 'shared_space_person'>,
  viewer: PrivateViewer | undefined,
) => spacePersonFaceIdFor(eb, viewer).as('representativeFaceId');
