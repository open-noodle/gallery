// Calls the creations' own rules by the names and in the shapes of gallery-android/fixtures/creations/creations.json, as the
// runners of the two native apps do.
import { encodeGif } from '#lib/gallery/create/gif.ts';
import { designOf, flipbookOrder, flipbookSize, makesFor } from '#lib/gallery/creations/creation-design.ts';
import { applyLook } from '#lib/gallery/creations/looks.ts';
import type { CreationLook, CreationMake, CreationWhen } from '@immich/sdk';

type Input = {
  look: CreationLook;
  pixels: number[];
  make: Exclude<CreationMake, CreationMake.Styled | CreationMake.Flipbook>;
  place: string | null;
  photos: [number, number][];
  when: CreationWhen;
  count: number;
  frames: number[][];
  width: number;
  delay: number;
};

export const run = (fn: string, input: unknown): unknown => {
  const { look, pixels, make, place, photos, when, count, frames, width, delay } = input as Input;
  switch (fn) {
    case 'applyLook': {
      const changed = new Uint8ClampedArray(pixels);
      applyLook(changed, look);
      return [...changed];
    }
    case 'designOf': {
      const { design, order } = designOf(
        { make, place },
        photos.map(([width, height]) => ({ width, height })),
      );
      const { layoutId, ratio, gap, background, title } = design;
      return { layout: layoutId, ratio: Math.round(ratio * 1000), gap, background, title, order };
    }
    case 'makesFor': {
      return makesFor(when);
    }
    case 'flipbookOrder': {
      return flipbookOrder(count);
    }
    case 'flipbookSize': {
      return photos.map(([width, height]) => Object.values(flipbookSize({ width, height })));
    }
    case 'encodeGif': {
      const images = frames.map((colors) => ({
        width,
        height: colors.length / width,
        data: new Uint8ClampedArray(colors.flatMap((color) => [color >> 16, (color >> 8) & 255, color & 255, 255])),
      }));
      const file = encodeGif(images, flipbookOrder(images.length), delay);
      return btoa(Array.from(file, (byte) => String.fromCodePoint(byte)).join(''));
    }
    default: {
      throw new Error(`Creations have no function ${fn}`);
    }
  }
};
