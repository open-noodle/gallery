// Writes gallery-android/fixtures/editor/editor.json, which the web and both native apps replay so that a photo is edited
// the same everywhere. `node src/lib/gallery/edit/export-editor-fixture.ts` from web/, then review the diff.
import { CROP_GUIDES } from '#lib/gallery/edit/crop-guides.ts';
import { run } from '#lib/gallery/edit/editor-fixture.ts';
import { LOOK_IDS } from '#lib/gallery/edit/looks.ts';
import { readFileSync, writeFileSync } from 'node:fs';

const root = new URL('../../../../../', import.meta.url);
const step = (fn: string, input: object) => ({ fn, input, expected: run(fn, input) });
const numbers = (text: string) => text.split(' ').map(Number);

// The colors the server's own test draws, so the apps are held to the same pictures.
const [header, ...rows] = readFileSync(
  new URL('native/crates/native_core/tests/fixtures/image_adjust.csv', root),
  'utf8',
)
  .trim()
  .split('\n');
const names = header.replace('# ', '').split(',');
const drawn = rows.map((row) => {
  const cells = Object.fromEntries(row.split(',').map((cell, index) => [names[index], cell]));
  const { name, width, pixels, expected: _, ...values } = cells;
  const adjust = Object.fromEntries(
    Object.entries(values)
      .filter(([, value]) => Number(value) !== 0)
      .map(([key, value]) => [key, key === 'invert' ? true : Number(value)]),
  );
  return {
    id: `colors: ${name}`,
    steps: [step('adjustPixels', { adjust, width: Number(width), pixels: numbers(pixels) })],
  };
});

const greys = Array.from({ length: 48 }, (_, i) => Array.from({ length: 3 }, () => 40 + ((i * 37) % 180))).flat();
const scenes: Record<string, number[][]> = {
  'an ordinary day': [
    [40, 60, 30, 300],
    [120, 130, 110, 500],
    [150, 180, 220, 400],
    [235, 235, 230, 60],
  ],
  'dark and flat': [
    [18, 20, 24, 500],
    [40, 42, 50, 400],
    [70, 66, 60, 100],
  ],
  'a burnt-out sky': [
    [255, 255, 255, 400],
    [90, 100, 80, 400],
    [30, 30, 30, 200],
  ],
  'a bright sky that has something left': [
    [244, 246, 248, 500],
    [150, 160, 150, 300],
    [60, 70, 50, 200],
  ],
  'an evening': [
    [250, 170, 90, 200],
    [180, 90, 60, 400],
    [50, 30, 50, 400],
  ],
  'black and white': [
    [30, 30, 30, 300],
    [128, 128, 128, 400],
    [220, 220, 220, 300],
  ],
  'a film negative': [
    [220, 150, 100, 500],
    [160, 100, 70, 300],
    [240, 190, 140, 200],
  ],
  black: [[0, 0, 0, 100]],
  white: [[255, 255, 255, 100]],
};
const picture = (kind: string, lean: number, width = 320, height = 240) =>
  step('findStraighten', { picture: { kind, width, height, lean } });
const crops = [
  [400, 300],
  [300, 400],
  [320, 320],
  [1000, 220],
];

const cases = [
  ...drawn,
  {
    id: 'a vignette lies in the crop',
    steps: [30, -60, 100].flatMap((vignette) =>
      [
        [0, 0, 1, 1],
        [0.25, 0.25, 0.5, 0.5],
        [0.5, 0, 0.5, 1],
      ].map((region) => step('adjustPixels', { adjust: { vignette }, width: 8, pixels: greys, region })),
    ),
  },
  ...LOOK_IDS.map((look) => ({
    id: `look: ${look}`,
    steps: [
      ...[0, 1, 33, 50, 75, 100].map((strength) => step('look', { look, strength, invert: false })),
      step('look', { look, strength: 100, invert: true }),
    ],
  })),
  ...Object.entries(scenes).map(([name, runs]) => ({
    id: `Auto: ${name}`,
    steps: [false, true].map((invert) => step('autoAdjust', { runs, invert })),
  })),
  {
    id: 'a histogram counts the tones',
    steps: Object.values(scenes).map((runs) => step('tones', { runs })),
  },
  {
    id: 'a straightened photo fills its frame',
    steps: [
      [4032, 3024],
      [3024, 4032],
      [2000, 2000],
      [8000, 2000],
    ].flatMap(([width, height]) =>
      [-45, -12.3, -0.1, 0, 3, 45].map((degrees) => step('straightenZoom', { width, height, degrees })),
    ),
  },
  {
    id: 'a leaning horizon is found',
    steps: [-11, -3, -0.7, 0, 2, 6.5, 14].map((lean) => picture('horizon', lean)),
  },
  { id: 'leaning walls are found', steps: [-8, -1.5, 0, 4, 10].map((lean) => picture('walls', lean, 240, 320)) },
  { id: 'nothing says which way is up', steps: [picture('flat', 0), picture('texture', 0)] },
  ...CROP_GUIDES.map((guide) => ({
    id: `guide: ${guide}`,
    steps: crops.map(([width, height]) => step('guide', { guide, width, height })),
  })),
];

// One step a line: a change of one value is one line of the diff.
const lines = cases.map(
  ({ id, steps }) =>
    `    {\n      "id": ${JSON.stringify(id)},\n      "tags": ["fork"],\n      "steps": [\n${steps
      .map((step) => `        ${JSON.stringify(step)}`)
      .join(',\n')}\n      ]\n    }`,
);
const notes =
  'Written by web/src/lib/gallery/edit/export-editor-fixture.ts. Adjustments name only what is not neutral. Pixels are red, green, blue. A picture is drawn by the formula in editor-fixture.ts. Zoom is in millionths and guides in thousandths, rounded to whole numbers (halves up); an arc names its end. A tone is which, how many pixels, and its height of a thousand.';
writeFileSync(
  new URL('gallery-android/fixtures/editor/editor.json', root),
  `{\n  "format": 1,\n  "suite": "editor",\n  "source": "web/src/lib/gallery/edit",\n  "notes": ${JSON.stringify(notes)},\n  "cases": [\n${lines.join(',\n')}\n  ]\n}\n`,
);
