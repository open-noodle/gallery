import { readFileSync } from 'node:fs';
import { AssetEditAction, type AssetEditActionItem } from 'src/dtos/editing.dto.js';
import { SourceType } from 'src/enum.js';
import { NEUTRAL_IMAGE_ADJUST, isNeutralColor, isNeutralImageAdjust } from 'src/gallery/dtos/image-adjust.dto.js';
import {
  frameOf,
  straightenBitmap,
  straightenItem,
  straightenOf,
  straightenPoints,
  unstraightenPoints,
} from 'src/gallery/utils/straighten.js';
import type { Bitmap } from 'src/types.js';
import { convertFaceBoxToOriginalImageSpace } from 'src/utils/asset.util.js';
import { checkFaceVisibility, checkOcrVisibility } from 'src/utils/editor.js';
import { transformFaceBoundingBox, transformOcrBoundingBox, transformPoints } from 'src/utils/transform.js';

const cases = readFileSync(
  new URL('../../../../native/crates/native_core/tests/fixtures/straighten.csv', import.meta.url),
  'utf8',
)
  .split('\n')
  .filter((line) => line && !line.startsWith('#'))
  .map((line) => line.split(',').map(Number));

const size = { width: 400, height: 300 };
const crop: AssetEditActionItem = {
  action: AssetEditAction.Crop,
  parameters: { x: 100, y: 60, width: 200, height: 160 },
};
const rotate: AssetEditActionItem = { action: AssetEditAction.Rotate, parameters: { angle: 90 } };
const face = {
  boundingBoxX1: 180,
  boundingBoxY1: 100,
  boundingBoxX2: 220,
  boundingBoxY2: 160,
  imageWidth: 400,
  imageHeight: 300,
};

describe('straighten', () => {
  it('moves points by the numbers the photo is drawn with', () => {
    expect(cases.length).toBeGreaterThan(20);
    for (const [width, height, degrees, x, y, toX, toY] of cases) {
      const edits = [straightenItem(degrees)];
      // Four points are a line of text, which keeps its shape.
      const [moved] = straightenPoints(
        Array.from({ length: 4 }, () => ({ x, y })),
        edits,
        { width, height },
      );
      expect(moved.x).toBeCloseTo(toX, 4);
      expect(moved.y).toBeCloseTo(toY, 4);
      const [back] = unstraightenPoints(
        Array.from({ length: 4 }, () => moved),
        edits,
        { width, height },
      );
      expect(back.x).toBeCloseTo(x, 4);
      expect(back.y).toBeCloseTo(y, 4);
    }
  });

  it('leaves the points of a photo that is not straightened alone', () => {
    const points = [{ x: 1, y: 2 }];
    expect(straightenPoints(points, [crop, rotate], size)).toBe(points);
    expect(unstraightenPoints(points, [crop, rotate], size)).toBe(points);
    expect(straightenOf([crop, rotate])).toBe(0);
    expect(frameOf([crop, rotate], size)).toBeUndefined();
  });

  it('never lets a face box collapse, however far the photo is turned', () => {
    for (const degrees of [-45, -10, 10, 45]) {
      const box = transformFaceBoundingBox(face, [straightenItem(degrees)], size);
      expect(box.boundingBoxX2 - box.boundingBoxX1).toBeGreaterThanOrEqual(40);
      expect(box.boundingBoxY2 - box.boundingBoxY1).toBeGreaterThanOrEqual(60);
    }
  });

  it('straightens before the crop and the turn', () => {
    const edits = [straightenItem(10), crop, rotate];
    const points = Array.from({ length: 4 }, () => ({ x: 250, y: 120 }));
    const straightened = straightenPoints(points, edits, size);
    const expected = transformPoints(straightened, [crop, rotate], size);
    expect(transformPoints(points, edits, size)).toEqual(expected);
    expect(expected).toMatchObject({ currentWidth: 160, currentHeight: 200 });
  });

  it('stores a face drawn on the edited photo where it is on the original', () => {
    const edits = [straightenItem(-8), crop, rotate];
    const asset = {
      edits,
      width: 160,
      height: 200,
      exifInfo: { exifImageWidth: 400, exifImageHeight: 300, orientation: null },
    };
    const drawn = { x: 40, y: 60, width: 30, height: 50, imageWidth: 160, imageHeight: 200 };
    const { topLeft, bottomRight, imageWidth, imageHeight } = convertFaceBoxToOriginalImageSpace(drawn, asset as never);
    expect({ imageWidth, imageHeight }).toEqual({ imageWidth: 400, imageHeight: 300 });

    const { points } = transformPoints([topLeft, bottomRight], edits, size);
    const [xs, ys] = [points.map(({ x }) => x), points.map(({ y }) => y)];
    expect(Math.min(...xs)).toBeCloseTo(40, 6);
    expect(Math.max(...xs)).toBeCloseTo(70, 6);
    expect(Math.min(...ys)).toBeCloseTo(60, 6);
    expect(Math.max(...ys)).toBeCloseTo(110, 6);
  });

  it('moves a line of text with the photo', () => {
    const line = { x1: 0.4, y1: 0.4, x2: 0.6, y2: 0.4, x3: 0.6, y3: 0.5, x4: 0.4, y4: 0.5 };
    const moved = transformOcrBoundingBox(line as never, [straightenItem(10)], size);
    // Clockwise: its right end goes down.
    expect(moved.y2).toBeGreaterThan(moved.y1);
    expect(moved.x2 - moved.x1).toBeGreaterThan(0.2);
  });

  it('hides a face that the turn pushes out of the frame, and shows it again without', () => {
    const corner = {
      id: 'corner',
      boundingBoxX1: 0,
      boundingBoxY1: 0,
      boundingBoxX2: 30,
      boundingBoxY2: 30,
      imageWidth: 400,
      imageHeight: 300,
      isVisible: true,
      sourceType: SourceType.MachineLearning,
    };
    const middle = { ...corner, ...face, id: 'middle' };
    const edits = [straightenItem(20)];
    const { visible, hidden } = checkFaceVisibility([corner, middle] as never, size, frameOf(edits, size), edits);
    expect(visible.map(({ id }) => id)).toEqual(['middle']);
    expect(hidden.map(({ id }) => id)).toEqual(['corner']);

    const back = checkFaceVisibility([{ ...corner, isVisible: false }] as never, size, frameOf([], size), []);
    expect(back.visible.map(({ id }) => id)).toEqual(['corner']);
  });

  it('hides text that the turn pushes out of the frame', () => {
    const text = { x1: 0, y1: 0, x2: 0.08, y2: 0, x3: 0.08, y3: 0.05, x4: 0, y4: 0.05, isVisible: true };
    const edits = [straightenItem(20)];
    expect(checkOcrVisibility([text] as never, size, frameOf(edits, size), edits).hidden).toHaveLength(1);
  });

  it('counts as an edit, but not as one of the colors', () => {
    const adjust = { ...NEUTRAL_IMAGE_ADJUST, straighten: 2 };
    expect(isNeutralImageAdjust(adjust)).toBe(false);
    expect(isNeutralColor(adjust)).toBe(true);
    expect(isNeutralColor({ ...adjust, warmth: 1 })).toBe(false);
  });

  it('frees the photo it straightened, and leaves another one as it is', async () => {
    const turned = { close: vi.fn() };
    const bitmap = { straightened: vi.fn().mockResolvedValue(turned), [Symbol.dispose]: vi.fn() };
    const result = await straightenBitmap(bitmap as unknown as Bitmap, { ...NEUTRAL_IMAGE_ADJUST, straighten: 3 });
    expect(bitmap.straightened).toHaveBeenCalledWith(3);
    expect(bitmap[Symbol.dispose]).toHaveBeenCalledOnce();
    result[Symbol.dispose]();
    expect(turned.close).toHaveBeenCalledOnce();

    const same = { [Symbol.dispose]: vi.fn() } as unknown as Bitmap;
    expect(await straightenBitmap(same, { ...NEUTRAL_IMAGE_ADJUST, warmth: 5 })).toBe(same);
    expect(await straightenBitmap(same)).toBe(same);
    expect(same[Symbol.dispose]).not.toHaveBeenCalled();
  });
});
