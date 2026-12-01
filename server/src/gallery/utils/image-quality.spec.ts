import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { PNG } from 'pngjs';
import { exposureStats, laplacianVariance } from 'src/gallery/utils/cleanup.js';
import { readFaceGreyscalePixels, readGreyscalePixels } from 'src/gallery/utils/image-quality.js';
import { PERSON_COVER_CROP_SIZE, PERSON_COVER_EXPOSURE } from 'src/gallery/utils/person-cover.js';

/** A PNG of grey pixels, from a function of their position. */
const greyPng = (width: number, height: number, at: (x: number, y: number) => number) => {
  const png = new PNG({ width, height });
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const value = Math.round(at(x, y));
      png.data.set([value, value, value, 255], (y * width + x) * 4);
    }
  }
  return PNG.sync.write(png, { colorType: 2 });
};

describe('readGreyscalePixels', () => {
  let dir: string;

  beforeAll(() => {
    dir = mkdtempSync(join(tmpdir(), 'image-quality-'));
  });
  afterAll(() => rmSync(dir, { recursive: true, force: true }));

  it('returns one grey byte per pixel, shrunk so the long edge fits the size', async () => {
    const path = join(dir, 'wide.png');
    writeFileSync(
      path,
      greyPng(400, 200, () => 255),
    );

    const { data, width, height } = await readGreyscalePixels(path, 100);

    expect([width, height]).toEqual([100, 50]);
    expect(data).toHaveLength(100 * 50);
    expect(data[0]).toBe(255);
  });

  it('never enlarges a small image', async () => {
    const path = join(dir, 'small.png');
    writeFileSync(
      path,
      greyPng(20, 10, () => 0),
    );

    const { width, height } = await readGreyscalePixels(path, 512);

    expect([width, height]).toEqual([20, 10]);
  });
});

// A 64 x 64 "face" of fine black and white stripes, pasted at (100, 80) on a mid-grey 400 x 300 photo.
const stripes = (x: number, y: number) => (((x >> 1) + (y >> 1)) % 2 === 0 ? 230 : 40);
const darkened = (x: number, y: number) => stripes(x, y) * 0.15;
const blurred = (x: number, y: number) => {
  let sum = 0;
  for (let dy = -4; dy < 4; dy++) {
    for (let dx = -4; dx < 4; dx++) {
      sum += stripes(x + 8 + dx, y + 8 + dy);
    }
  }
  return sum / 64;
};

const isWellExposed = ({ brightness, clippedDark }: { brightness: number; clippedDark: number }) =>
  brightness >= PERSON_COVER_EXPOSURE.minBrightness &&
  brightness <= PERSON_COVER_EXPOSURE.maxBrightness &&
  clippedDark < PERSON_COVER_EXPOSURE.maxClippedDark;

describe('readFaceGreyscalePixels', () => {
  let dir: string;
  const size = PERSON_COVER_CROP_SIZE;
  const face = { x1: 100, y1: 80, x2: 164, y2: 144 };
  const photo = (name: string, faceAt: (x: number, y: number) => number) => {
    const path = join(dir, name);
    const isFace = (x: number, y: number) => x >= face.x1 && x < face.x2 && y >= face.y1 && y < face.y2;
    writeFileSync(
      path,
      greyPng(400, 300, (x, y) => (isFace(x, y) ? faceAt(x - face.x1, y - face.y1) : 128)),
    );
    return path;
  };
  const photoSize = { width: 400, height: 300 };
  const score = async (path: string, source = photoSize, box = face) => {
    const data = await readFaceGreyscalePixels(path, box, source, size);
    return { length: data.length, sharpness: laplacianVariance(data, size, size), ...exposureStats(data) };
  };
  beforeAll(() => {
    dir = mkdtempSync(join(tmpdir(), 'face-quality-'));
  });
  afterAll(() => rmSync(dir, { recursive: true, force: true }));

  it('returns a size x size grey square of the face box', async () => {
    const original = await score(photo('original.png', stripes));

    expect(original.length).toBe(size * size);
    expect(isWellExposed(original)).toBe(true);
  });

  it('ranks a blurred copy of the face below the original', async () => {
    const original = await score(photo('sharp.png', stripes));
    const soft = await score(photo('blurred.png', blurred));

    expect(soft.sharpness).toBeLessThan(original.sharpness / 4);
  });

  it('leaves a darkened copy of the face outside the exposure filter', async () => {
    const dark = await score(photo('dark.png', darkened));

    expect(isWellExposed(dark)).toBe(false);
  });

  it('scales a box stored for another image size to the decoded one', async () => {
    const path = photo('scaled.png', stripes);
    // The same face, stored by a detector that saw the photo at twice the size.
    const doubled = { x1: face.x1 * 2, y1: face.y1 * 2, x2: face.x2 * 2, y2: face.y2 * 2 };

    const direct = await score(path);
    const scaled = await score(path, { width: 800, height: 600 }, doubled);

    expect(scaled.sharpness).toBeCloseTo(direct.sharpness, 5);
  });

  it('clamps a box that runs off the image', async () => {
    const path = photo('edge.png', stripes);

    const { length } = await score(path, photoSize, { x1: 350, y1: 250, x2: 500, y2: 400 });

    expect(length).toBe(size * size);
  });
});
