import { ExpressionBuilder, sql } from 'kysely';
import type { SystemConfig } from 'src/dtos/config.dto.js';
import { SourceType } from 'src/enum.js';
import { DB } from 'src/schema/index.js';

export type MinFaceSize = {
  /** Smallest box width, in pixels of the preview. */
  width: number;
  /** The preview's short side (`image.preview.size`), the scale the width is measured at. */
  previewSize: number;
};

/** The `minFaceSize` recognition setting (issue 1228), or undefined when it is off. */
export const minFaceSizeOf = ({
  machineLearning,
  image,
}: Pick<SystemConfig, 'machineLearning' | 'image'>): MinFaceSize | undefined => {
  const width = machineLearning.facialRecognition.minFaceSize ?? 0;
  return width > 0 ? { width, previewSize: image.preview.size } : undefined;
};

/**
A detected face narrower than the minimum. Faces are detected on the preview, but the stored box of an edited photo is
in the original's pixels, so the width is scaled down to the preview first; otherwise the same face would pass once its
photo had been cropped. An image smaller than a preview is not scaled up. Faces imported from metadata or drawn by hand
are never too small: somebody placed them.
*/
export const tooSmallToRecognize = (eb: ExpressionBuilder<DB, 'asset_face'>, { width, previewSize }: MinFaceSize) =>
  eb.and([
    eb('asset_face.sourceType', '=', sql.lit(SourceType.MachineLearning)),
    sql<boolean>`("asset_face"."boundingBoxX2" - "asset_face"."boundingBoxX1")
      * least(1, ${previewSize}::float8 / nullif(least("asset_face"."imageWidth", "asset_face"."imageHeight"), 0))
      < ${width}::float8`,
  ]);

/**
Recognition search hook for `SearchRepository.searchFaces`: a face below the minimum is no evidence for another face
either, or small faces would go on linking larger ones and help to start a person. One that was given its person by hand
still counts, so recognition keeps learning from it.
*/
export const largeEnoughOrPlacedByHand = (eb: ExpressionBuilder<DB, 'asset_face'>, minimum: MinFaceSize) =>
  eb.or([
    eb.not(tooSmallToRecognize(eb, minimum)),
    eb.exists(
      eb
        .selectFrom('face_identity_face')
        .select('face_identity_face.assetFaceId')
        .whereRef('face_identity_face.assetFaceId', '=', 'asset_face.id')
        .where('face_identity_face.source', '=', sql.lit('manual')),
    ),
  ]);
