import { collagePages, collagePlaces, type CollagePhoto } from '#lib/gallery/memory-collage/collage.ts';
// the apps run the same cases
import fixture from '../../../../../gallery-android/fixtures/memory_collage/memory_collage.json';

type Input = { photos: CollagePhoto[]; shape: number };

const functions: Record<string, (input: Input) => unknown> = {
  pages: ({ photos, shape }) => collagePages(photos, shape),
  places: ({ photos, shape }) => collagePlaces(photos, shape),
};

/** Numbers to a thousandth. */
const rounded = (value: unknown) =>
  JSON.parse(JSON.stringify(value), (_, one: unknown) =>
    typeof one === 'number' ? expect.closeTo(one, 3) : one,
  ) as unknown;

describe('memory collage', () => {
  it.each(fixture.cases)('$id', ({ steps }) => {
    for (const { fn, input, expected } of steps) {
      expect(functions[fn](input as unknown as Input)).toEqual(rounded(expected));
    }
  });
});
