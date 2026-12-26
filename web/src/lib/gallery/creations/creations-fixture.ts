// Calls the creations' own rules by the names and in the shapes of gallery-android/fixtures/creations/creations.json, as the
// runners of the two native apps do.
import { designOf, makesFor } from '#lib/gallery/creations/creation-design.ts';
import { applyLook } from '#lib/gallery/creations/looks.ts';
import type { CreationLook, CreationMake, CreationWhen } from '@immich/sdk';

type Input = {
  look: CreationLook;
  pixels: number[];
  make: Exclude<CreationMake, CreationMake.Styled>;
  place: string | null;
  photos: [number, number][];
  when: CreationWhen;
};

export const run = (fn: string, input: unknown): unknown => {
  const { look, pixels, make, place, photos, when } = input as Input;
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
    default: {
      throw new Error(`Creations have no function ${fn}`);
    }
  }
};
