import {
  collagePages,
  collagePlaces,
  collageStay,
  type CollagePage,
  type CollagePhoto,
} from '#lib/gallery/memory-collage/collage.ts';
import { lookOf, pickMusic, type MusicFacts } from '#lib/gallery/memory-collage/memory-music.ts';
import { RECAP_TRACKS } from '#lib/gallery/recap/recap-music.ts';
// the apps run the same cases
import fixture from '../../../../../gallery-android/fixtures/memory_collage/memory_collage.json';

type Input = MusicFacts & {
  photos: CollagePhoto[];
  kind: CollagePage['kind'];
  shape: number;
  photo: number;
  thumbhash: string;
};

const functions: Record<string, (input: Input) => unknown> = {
  pages: ({ photos }) => collagePages(photos),
  places: ({ kind, photos, shape }) => collagePlaces(kind, photos, shape),
  stay: ({ photos, photo }) => collageStay(collagePages(photos), photo),
  music: (facts) => pickMusic(facts),
  look: ({ thumbhash }) => lookOf(thumbhash) ?? null,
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

  it('picks only loops there are', () => {
    const picks = fixture.cases.flatMap(({ steps }) =>
      steps.filter(({ fn }) => fn === 'music').map(({ expected }) => expected),
    );
    // these two only play when somebody chooses them
    expect(RECAP_TRACKS.map(({ id }) => id).toSorted()).toEqual(
      [...new Set(picks as string[]), 'candle', 'waves'].toSorted(),
    );
  });
});
