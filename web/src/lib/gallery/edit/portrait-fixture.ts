// Calls the Portrait tab's arithmetic by the names and in the shapes of gallery-android/fixtures/portrait/portrait.json, as
// the runners of the two native apps do.
import { NEUTRAL_IMAGE_ADJUST } from '#lib/gallery/edit/image-adjust.ts';
import {
  aperture,
  depthAt,
  drawPortrait,
  findAim,
  preparePortrait,
  unstraightened,
  type Portrait,
} from '#lib/gallery/edit/portrait.ts';
import type { AssetFaceResponseDto } from '@immich/sdk';

/** Colors one after another, each with how often it comes. */
type Photo = { width: number; height: number; runs: [number, number, number, number][] };
type Input = {
  photo: Photo;
  depth: { width: number; height: number; values: number[] };
  portrait: Partial<Portrait>;
  degrees: number;
  faces: [number, number, number, number][];
  x: number;
  y: number;
  width: number;
  height: number;
  blur: number;
};

/** Only every 23rd pixel is looked at, as in the server's own test. */
export const LOOKED_AT = 23;
/** Never minus zero, which JSON cannot tell from zero. */
const millionths = (value: number) => Math.round(value * 1_000_000) + 0;

export const run = (fn: string, input: unknown): unknown => {
  const { photo, depth: from, portrait, degrees, faces, x, y, width, height, blur } = input as Input;
  const depth = from && { ...from, data: new Uint8ClampedArray(from.values) };
  switch (fn) {
    case 'drawPortrait': {
      const data = new Uint8ClampedArray(
        photo.runs.flatMap(([r, g, b, n]) => Array.from({ length: n }, () => [r, g, b, 255])).flat(),
      );
      const picture = { data, width: photo.width, height: photo.height } as ImageData;
      drawPortrait(data, photo.width, preparePortrait(picture, depth, degrees), {
        ...NEUTRAL_IMAGE_ADJUST,
        ...portrait,
      });
      return [...data].filter((_, i) => i % 4 !== 3 && Math.floor(i / 4) % LOOKED_AT === 0);
    }
    case 'findAim': {
      const found = faces.map(
        ([boundingBoxX1, boundingBoxY1, boundingBoxX2, boundingBoxY2]) =>
          ({
            boundingBoxX1,
            boundingBoxY1,
            boundingBoxX2,
            boundingBoxY2,
            imageWidth: 100,
            imageHeight: 100,
          }) as AssetFaceResponseDto,
      );
      const { focus, lightX, lightY, lightSize } = findAim(depth, found);
      return [focus, millionths(lightX), millionths(lightY), millionths(lightSize)];
    }
    case 'depthAt': {
      return depthAt(depth, x, y);
    }
    case 'unstraightened': {
      const place = unstraightened({ x, y }, { width, height }, degrees);
      return [millionths(place.x), millionths(place.y)];
    }
    case 'aperture': {
      return aperture(blur);
    }
    default: {
      throw new Error(`The Portrait tab has no function ${fn}`);
    }
  }
};
