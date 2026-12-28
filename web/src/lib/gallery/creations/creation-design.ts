import { pageOf, type CollageDesign } from '#lib/gallery/create/collage-draw.ts';
import { suggestLayout, type Size } from '#lib/gallery/create/collage.ts';
import { CreationMake, CreationWhen } from '@immich/sdk';

// What a creation looks like and what a rule can make, without drawing: the native apps replay both
// (gallery-android/fixtures/creations).

export const PAPER = '#ffffff';
const page = (design: Partial<CollageDesign>): CollageDesign => ({
  layoutId: 'grid-1',
  ratio: 4 / 5,
  gap: 14,
  corners: 0,
  background: PAPER,
  title: '',
  ...design,
});

const isWide = ({ width, height }: Size) => width > height;

/** Those that are photos on a page. */
export type PageMake = Exclude<CreationMake, CreationMake.Styled | CreationMake.Flipbook | CreationMake.Film>;

/** How the photos are laid out: the design, and the photos in the order of its frames. */
export const designOf = ({ make, place }: { make: PageMake; place: string | null }, sizes: Size[]) => {
  const order = sizes.map((_, index) => index);
  switch (make) {
    case CreationMake.Strip: {
      return { design: page({ layoutId: 'booth', background: '#f6c9c4' }), order };
    }
    case CreationMake.ThenAndNow: {
      // Wide photos above each other, others side by side: the page stays about square.
      const isStacked = sizes.every((size) => isWide(size));
      return { design: page({ layoutId: isStacked ? 'grid-2' : 'grid-1', ratio: isStacked ? 4 / 5 : 6 / 5 }), order };
    }
    case CreationMake.Collage: {
      const design = page({ title: place ?? '' });
      const { layoutId, order } = suggestLayout(sizes, pageOf(design));
      return { design: { ...design, layoutId }, order };
    }
  }
};

/** A strip of film in a square of 1 by 1: two frames above each other, between two rows of holes. */
const FILM_STRIP = [
  ...[0.2, 0.7].flatMap((x) => [0.2, 0.36, 0.52, 0.68].map((y) => [x, y, 0.1, 0.12])),
  ...[0.2, 0.52].map((y) => [0.36, y, 0.28, 0.28]),
];

/** The mark on the picture of a film: a square in its upper right corner, and the light parts in it. */
export const filmMark = ({ width, height }: Size) => {
  const side = Math.min(width, height) * 0.16;
  const [left, top] = [width - side * 1.35, side * 0.35];
  const strip = FILM_STRIP.map(([x, y, width, height]) => ({
    x: left + x * side,
    y: top + y * side,
    width: width * side,
    height: height * side,
  }));
  return { x: left, y: top, side, strip };
};

/** Pixels on the longer side of a flipbook: a GIF is a large file for what it shows. */
const FLIPBOOK_SIDE = 800;
/** Hundredths of a second one of its photos stands: long enough to see each. */
export const FLIPBOOK_DELAY = 40;

/** A flipbook has the shape of its first photo; the others are cut to it. */
export const flipbookSize = ({ width, height }: Size): Size => {
  const scale = FLIPBOOK_SIDE / Math.max(width, height);
  return { width: Math.max(1, Math.round(width * scale)), height: Math.max(1, Math.round(height * scale)) };
};

/** There and back again, so nothing jumps where it starts over. */
export const flipbookOrder = (count: number) => {
  const there = Array.from({ length: count }, (_, index) => index);
  return [...there, ...there.slice(1, -1).reverse()];
};

/** A then and now compares one person, or one place. A flipbook needs photos of one moment, and a film more than that. */
export const makesFor = (when: CreationWhen) =>
  Object.values(CreationMake).filter((make) => {
    switch (make) {
      case CreationMake.ThenAndNow: {
        return when === CreationWhen.Person || when === CreationWhen.Place;
      }
      case CreationMake.Flipbook: {
        return when === CreationWhen.Burst;
      }
      case CreationMake.Film: {
        return when !== CreationWhen.Burst;
      }
      default: {
        return true;
      }
    }
  });
