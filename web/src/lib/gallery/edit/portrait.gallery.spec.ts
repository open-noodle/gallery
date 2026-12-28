import { NEUTRAL_IMAGE_ADJUST, isNeutralImageAdjust, isSameImageAdjust } from '#lib/gallery/edit/image-adjust.ts';
import {
  aperture,
  depthAt,
  drawPortrait,
  findAim,
  hasPortrait,
  preparePortrait,
  unstraightened,
  type Depth,
  type Portrait,
} from '#lib/gallery/edit/portrait.ts';
import { PortraitLight, type AssetFaceResponseDto } from '@immich/sdk';
import cases from '../../../../../native/crates/native_core/tests/fixtures/portrait.csv?raw';

const numbers = (values: string) => values.split(' ').map(Number);
const rows = cases
  .trim()
  .split('\n')
  .filter((row) => !row.startsWith('#'))
  .map((row) => row.split(','));

const [photoRow, depthRow, ...caseRows] = rows;
const [width, height] = photoRow.slice(1, 3).map(Number);
const photo = () => {
  const rgb = numbers(photoRow[3]);
  const pixels = new ImageData(width, height);
  for (let i = 0; i < width * height; i++) {
    pixels.data.set([...rgb.slice(i * 3, i * 3 + 3), 255], i * 4);
  }
  return pixels;
};
const depth: Depth = {
  width: Number(depthRow[1]),
  height: Number(depthRow[2]),
  data: new Uint8ClampedArray(numbers(depthRow[3])),
};

describe('drawPortrait', () => {
  it('has the cases the server has', () => {
    expect(caseRows.length).toBeGreaterThan(10);
  });

  // The server's Rust tests write and run the same file (native/crates/native_core/tests/portrait.rs).
  it.each(caseRows.map((cells) => ({ name: cells[0], cells })))('draws "$name" as the server does', ({ cells }) => {
    const [blur, backdrop, focus] = cells.slice(1, 4).map(Number);
    const [lightStrength, lightX, lightY, lightSize, degrees] = cells.slice(5, 10).map(Number);
    const light = cells[4] as PortraitLight;
    const portrait: Portrait = { blur, backdrop, focus, light, lightStrength, lightX, lightY, lightSize };
    const pixels = photo();

    drawPortrait(pixels.data, width, preparePortrait(pixels, depth, degrees), portrait);

    const expected = numbers(cells[10]);
    expect(expected.length).toBe(Math.ceil((width * height) / 23) * 3);
    const furthest = Math.max(
      ...expected.map((value, i) => Math.abs(value - pixels.data[Math.floor(i / 3) * 23 * 4 + (i % 3)])),
    );
    expect(furthest).toBeLessThanOrEqual(1);
  });

  it('draws the same blur again after another focus', () => {
    const portrait = { ...NEUTRAL_IMAGE_ADJUST, blur: 80, focus: 88 };
    const work = preparePortrait(photo(), depth);
    const draw = (settings: Portrait) => {
      const pixels = photo();
      drawPortrait(pixels.data, width, work, settings);
      return pixels.data;
    };
    const first = draw(portrait);

    expect(draw({ ...portrait, focus: 10 })).not.toEqual(first);
    expect(draw(portrait)).toEqual(first);
  });
});

describe('findAim', () => {
  const face = (x1: number, y1: number, x2: number, y2: number) =>
    ({
      boundingBoxX1: x1,
      boundingBoxY1: y1,
      boundingBoxX2: x2,
      boundingBoxY2: y2,
      imageWidth: 100,
      imageHeight: 100,
    }) as AssetFaceResponseDto;

  it('chooses the largest face', () => {
    const aim = findAim(depth, [face(0, 0, 5, 5), face(40, 40, 60, 70), face(80, 0, 90, 10)]);

    expect(aim).toMatchObject({ lightX: 0.5, lightY: 0.55, focus: depthAt(depth, 0.5, 0.55) });
    expect(aim.lightSize).toBeCloseTo(0.3);
    expect(aim.focus).toBeGreaterThan(80);
  });

  it.each([[[]], [[face(10, 10, 10, 10)]]])('chooses what stands nearest without a face', (faces) => {
    const aim = findAim(depth, faces);

    expect(aim.focus).toBeGreaterThan(80);
    expect(aim.lightX).toBeCloseTo(0.5, 1);
    expect(aim.lightY).toBeGreaterThan(0.25);
    expect(aim.lightY).toBeLessThan(0.6);
  });

  it('finds something in a photo that is flat', () => {
    const flat = { width: 20, height: 20, data: new Uint8ClampedArray(400) };

    expect(Object.values(findAim(flat)).every((value) => value >= 0 && value <= 100)).toBe(true);
  });
});

describe('a portrait', () => {
  it('is no edit without a blur or a light', () => {
    const aimed = { ...NEUTRAL_IMAGE_ADJUST, focus: 70, lightX: 0.2 };

    expect(hasPortrait(aimed)).toBe(false);
    expect(isNeutralImageAdjust(aimed)).toBe(true);
    expect(isSameImageAdjust({ ...aimed, blur: 10 }, { ...NEUTRAL_IMAGE_ADJUST, blur: 10 })).toBe(false);
    expect(hasPortrait({ ...aimed, light: PortraitLight.Studio })).toBe(false);
    expect(hasPortrait({ ...aimed, light: PortraitLight.Studio, lightStrength: 10 })).toBe(true);
  });

  it('names a blur like a lens', () => {
    expect([1, 50, 100].map((blur) => aperture(blur))).toEqual(['ƒ/15.6', 'ƒ/4.7', 'ƒ/1.4']);
  });

  it('finds a tapped place in the photo before it was straightened', () => {
    const size = { width: 400, height: 300 };

    expect(unstraightened({ x: 0.5, y: 0.5 }, size, 10)).toEqual({ x: 0.5, y: 0.5 });
    expect(unstraightened({ x: 0.2, y: 0.9 }, size, 0)).toEqual({ x: 0.2, y: 0.9 });
    // Turned clockwise, the right side of the photo is lower than it was.
    expect(unstraightened({ x: 0.9, y: 0.5 }, size, 10).y).toBeLessThan(0.5);
  });
});
