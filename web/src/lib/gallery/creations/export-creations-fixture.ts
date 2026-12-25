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

/** Soft colors that move with the time, in whole numbers only. */
const plasma = (width: number, height: number, time: number) =>
  Array.from({ length: width * height }, (_, index) => {
    const [x, y] = [index % width, Math.floor(index / width)];
    const wave = (value: number) => Math.min(255, Math.abs((value % 510) - 255));
    return (wave(x * 11 + time * 40) << 16) | (wave(y * 13 + x * 3) << 8) | wave((x + y) * 7 + time * 25);
  });
const noise = (length: number) => {
  let seed = 20_261_225;
  return Array.from({ length }, () => {
    seed = (seed * 1_103_515_245 + 12_345) % 2_147_483_648;
    return seed >>> 7;
  });
};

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
    id: 'a flipbook has the shape of its first photo, and goes there and back',
    steps: [
      step('flipbookSize', { photos: [portrait, landscape, wide, square, tall, [640, 480], [3, 1000]] }),
      ...[1, 2, 3, 5, 10].map((count) => step('flipbookOrder', { count })),
    ],
  },
  {
    id: 'a flipbook is the same file everywhere',
    steps: [
      step('encodeGif', { width: 1, delay: 14, frames: [[0x33_66_99]] }),
      step('encodeGif', {
        width: 4,
        delay: 14,
        frames: [0xff_ff_ff, 0, 0xc8_32_1e].map((color) => Array.from({ length: 12 }, () => color)),
      }),
      // More colors than a GIF has, and enough pixels for longer codes.
      step('encodeGif', { width: 48, delay: 14, frames: [0, 1, 2].map((time) => plasma(48, 36, time)) }),
      // Every pixel a surprise: the table of codes fills up and starts over.
      step('encodeGif', { width: 96, delay: 300, frames: [noise(96 * 64)] }),
    ],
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
