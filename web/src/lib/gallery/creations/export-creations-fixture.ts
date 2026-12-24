// Writes gallery-android/fixtures/creations/creations.json, which the web and both native apps replay so that a creation is
// the same wherever it is saved. `node src/lib/gallery/creations/export-creations-fixture.ts` from web/, then review the diff.
import { CreationLook, CreationMake, CreationWhen } from '@immich/sdk';
import { writeFileSync } from 'node:fs';
import { run } from './creations-fixture.ts';

const step = (fn: string, input: object) => ({ fn, input, expected: run(fn, input) });

// Every mix of six shades, and an alpha that must stay.
const shades = [0, 37, 96, 128, 201, 255];
const pixels = shades.flatMap((red) => shades.flatMap((green) => shades.flatMap((blue) => [red, green, blue, 255])));

const portrait = [3024, 4032];
const landscape = [4032, 3024];
const wide = [8000, 2000];
const square = [2000, 2000];
const tall = [1080, 2340];
const mixes = [
  [portrait, landscape],
  [landscape, landscape],
  [portrait, portrait],
  [square, landscape],
  [landscape, portrait, portrait],
  [portrait, landscape, landscape, portrait],
  [tall, wide, square, portrait, landscape],
  [landscape, portrait, tall, wide, square, landscape],
];

const cases = [
  ...Object.values(CreationLook).map((look) => ({
    id: `the look ${look}`,
    steps: [step('applyLook', { look, pixels })],
  })),
  {
    id: 'a collage has the grid that suits its photos, and the place as its title',
    steps: mixes.flatMap((photos) =>
      [null, 'Lisbon'].map((place) => step('designOf', { make: CreationMake.Collage, place, photos })),
    ),
  },
  {
    id: 'a strip keeps the order of the photos',
    steps: mixes.map((photos) => step('designOf', { make: CreationMake.Strip, place: 'Lisbon', photos })),
  },
  {
    id: 'then and now stands side by side, or above each other when both are wide',
    steps: mixes
      .filter((photos) => photos.length === 2)
      .map((photos) => step('designOf', { make: CreationMake.ThenAndNow, place: 'Lisbon', photos })),
  },
  {
    id: 'what a rule can make',
    steps: Object.values(CreationWhen).map((when) => step('makesFor', { when })),
  },
];

const lines = cases.map(
  ({ id, steps }) =>
    `    {\n      "id": ${JSON.stringify(id)},\n      "tags": ["fork"],\n      "steps": [\n${steps
      .map((step) => `        ${JSON.stringify(step)}`)
      .join(',\n')}\n      ]\n    }`,
);
const notes =
  'Written by web/src/lib/gallery/creations/export-creations-fixture.ts. Pixels are red, green, blue and alpha; a half is rounded to the even number, as a browser does. A ratio is in thousandths, halves up.';
const file = new URL('../../../../../gallery-android/fixtures/creations/creations.json', import.meta.url);
writeFileSync(
  file,
  `{\n  "format": 1,\n  "suite": "creations",\n  "source": "web/src/lib/gallery/creations",\n  "notes": ${JSON.stringify(notes)},\n  "cases": [\n${lines.join(',\n')}\n  ]\n}\n`,
);
