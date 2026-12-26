import { sql, type ExpressionBuilder } from 'kysely';
import { jsonArrayFrom } from 'kysely/helpers/postgres';
import type { AssetEditActionItem } from 'src/dtos/editing.dto.js';
import type { ImageAdjust } from 'src/gallery/dtos/image-adjust.dto.js';
import type { DB } from 'src/schema/index.js';
import type { Bitmap, ImageDimensions } from 'src/types.js';

/**
Straightening turns the original by up to 45 degrees and enlarges it just enough to still fill its own frame. It comes
before the crop, so the crop, the size of the photo and every edit Immich knows mean the same with and without it.

It is stored in `asset_image_adjust`, because an installed app cannot decode another action in `asset_edit`. What the
server itself reads through `withEdits` has it as one more item in front, so whatever moves a face box or a line of text
to where the edited photo shows it takes it into account. It never leaves the server: `GET /assets/{id}/edits` and the
sync read `asset_edit` itself.
*/
const ACTION = 'straighten';
type StraightenItem = { action: typeof ACTION; parameters: { degrees: number } };

type Point = { x: number; y: number };
type Box = { x1: number; y1: number; x2: number; y2: number };

/** What `withEdits` selects: Immich's edits in their order, after the straightening if the photo has one. */
export const editsWithStraighten = (eb: ExpressionBuilder<DB, 'asset'>) =>
  jsonArrayFrom(
    eb
      .selectFrom((eb) =>
        eb
          .selectFrom('asset_edit')
          .select(['asset_edit.sequence', 'asset_edit.parameters'])
          .select(sql<string>`asset_edit.action::text`.as('action'))
          .whereRef('asset_edit.assetId', '=', 'asset.id')
          .unionAll(
            eb
              .selectFrom('asset_image_adjust')
              .select([
                sql<number>`-1`.as('sequence'),
                sql<any>`jsonb_build_object('degrees', asset_image_adjust.straighten)`.as('parameters'),
                sql<string>`${sql.lit(ACTION)}`.as('action'),
              ])
              .whereRef('asset_image_adjust.assetId', '=', 'asset.id')
              .where('asset_image_adjust.straighten', '<>', 0),
          )
          .as('edit'),
      )
      .select(['edit.action', 'edit.parameters'])
      .orderBy('edit.sequence', 'asc'),
  );

const isStraighten = (edit: { action: string }): edit is StraightenItem => edit.action === ACTION;

export const straightenItem = (degrees: number) =>
  ({ action: ACTION, parameters: { degrees } }) as unknown as AssetEditActionItem;

/** The degrees a photo is straightened by, clockwise; 0 without. */
export const straightenOf = (edits: readonly { action: string }[]): number =>
  edits.find((edit) => isStraighten(edit))?.parameters.degrees ?? 0;

/** `straighten_factors` in native/crates/native_core/src/gallery.rs; both run its shared cases. */
const factors = ({ width, height }: ImageDimensions, degrees: number) => {
  const angle = (degrees * Math.PI) / 180;
  const zoom = Math.cos(angle) + Math.max(width / height, height / width) * Math.abs(Math.sin(angle));
  return { zoom, cos: zoom * Math.cos(angle), sin: zoom * Math.sin(angle) };
};

const turn = ({ x, y }: Point, { width, height }: ImageDimensions, cos: number, sin: number): Point => {
  const [fromX, fromY] = [x - width / 2, y - height / 2];
  return { x: fromX * cos - fromY * sin + width / 2, y: fromX * sin + fromY * cos + height / 2 };
};

/**
Two points are the opposite corners of a box, such as a face. A turned box is no box, so its middle is moved and its sides
grow with the photo. That way a box somebody draws on the straightened photo comes back exactly where they drew it.
*/
const turnBox = ([a, b]: Point[], size: ImageDimensions, cos: number, sin: number, zoom: number) => {
  const middle = turn({ x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 }, size, cos, sin);
  return [a, b].map(({ x, y }) => ({
    x: middle.x + (x - (a.x + b.x) / 2) * zoom,
    y: middle.y + (y - (a.y + b.y) / 2) * zoom,
  }));
};

/** Points of the original photo, where the straightened one shows them. `size` is that of the original. */
export const straightenPoints = (
  points: Point[],
  edits: readonly { action: string }[],
  size: ImageDimensions,
): Point[] => {
  const degrees = straightenOf(edits);
  if (degrees === 0) {
    return points;
  }
  const { cos, sin, zoom } = factors(size, degrees);
  return points.length === 2
    ? turnBox(points, size, cos, sin, zoom)
    : points.map((point) => turn(point, size, cos, sin));
};

/** The way back: points of the straightened photo, before its crop, on the original. */
export const unstraightenPoints = (
  points: Point[],
  edits: readonly { action: string }[],
  size: ImageDimensions,
): Point[] => {
  const degrees = straightenOf(edits);
  if (degrees === 0) {
    return points;
  }
  const { cos, sin, zoom } = factors(size, degrees);
  const [backCos, backSin] = [cos / zoom ** 2, -sin / zoom ** 2];
  return points.length === 2
    ? turnBox(points, size, backCos, backSin, 1 / zoom)
    : points.map((point) => turn(point, size, backCos, backSin));
};

export const straightenBox = (
  { x1, y1, x2, y2 }: Box,
  edits: readonly { action: string }[],
  size: ImageDimensions,
): Box => {
  const [a, b] = straightenPoints(
    [
      { x: x1, y: y1 },
      { x: x2, y: y2 },
    ],
    edits,
    size,
  );
  return { x1: a.x, y1: a.y, x2: b.x, y2: b.y };
};

/** Straightening alone already pushes the corners of a photo out of its frame, so the frame counts as its crop. */
export const frameOf = (edits: readonly { action: string }[], { width, height }: ImageDimensions): Box | undefined =>
  straightenOf(edits) === 0 ? undefined : { x1: 0, y1: 0, x2: width, y2: height };

/** The decoded photo, straightened. Takes over `bitmap`: only what it returns is left to dispose of. */
export const straightenBitmap = async (bitmap: Bitmap, adjust?: ImageAdjust): Promise<Bitmap> => {
  if (!adjust?.straighten) {
    return bitmap;
  }
  using original = bitmap;
  const straightened = await original.straightened(adjust.straighten);
  return Object.assign(straightened, { [Symbol.dispose]: () => straightened.close() });
};
