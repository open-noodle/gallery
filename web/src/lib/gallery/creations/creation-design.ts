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

/** How the photos are laid out: the design, and the photos in the order of its frames. */
export const designOf = (
  { make, place }: { make: Exclude<CreationMake, CreationMake.Styled>; place: string | null },
  sizes: Size[],
) => {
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

/** A then and now compares one person, or one place. */
export const makesFor = (when: CreationWhen) =>
  Object.values(CreationMake).filter(
    (make) => make !== CreationMake.ThenAndNow || when === CreationWhen.Person || when === CreationWhen.Place,
  );
