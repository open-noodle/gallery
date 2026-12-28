// Writes gallery-android/fixtures/collage/collage.json, which the web and both native apps replay so that they draw the
// same collage. `node src/lib/gallery/create/export-collage-fixture.ts` from web/, then review the diff.
import { writeFileSync } from 'node:fs';
import { run } from './collage-fixture.ts';
import { LAYOUTS, SHAPES, START_VIEW, type Page } from './collage.ts';

const counts = [2, 3, 4, 5, 6];
const step = (fn: string, input: object) => ({ fn, input, expected: run(fn, input) });
const page = (ratio: number, gap: number, hasTitle: boolean, more: Partial<Page> = {}) => ({
  ratio,
  gap,
  hasTitle,
  ...more,
});

const portrait = [3024, 4032];
const landscape = [4032, 3024];
const wide = [8000, 2000];
const square = [2000, 2000];
const tall = [1080, 2340];
const mixes = [
  [portrait, landscape],
  [landscape, landscape],
  [landscape, portrait, portrait],
  [wide, square, tall],
  [portrait, landscape, landscape, portrait],
  [tall, wide, square, portrait, landscape],
  [square, square, square, square, square],
  [landscape, portrait, tall, wide, square, landscape],
];
const frame = { box: [40, 60, 420, 300] };
const turned = { box: [100, 120, 300, 260], turn: -5 };

const cases = [
  ...LAYOUTS.map(({ id: layout }) => ({
    id: `frames of ${layout}`,
    steps: SHAPES.flatMap(({ ratio }) =>
      counts.flatMap((count) => [
        step('getFrames', { layout, count, page: page(ratio, 14, false) }),
        step('getFrames', { layout, count, page: page(ratio, 40, true) }),
      ]),
    ),
  })),
  {
    id: 'an unknown layout is the first one',
    steps: [step('getFrames', { layout: 'from-a-later-version', count: 3, page: page(1, 0, false) })],
  },
  { id: 'the title is a band at the bottom', steps: SHAPES.map(({ ratio }) => step('titleBox', { ratio })) },
  {
    id: 'a title takes the room its size and place need',
    steps: SHAPES.flatMap(({ ratio }) =>
      (['below', 'above', 'free'] as const).flatMap((titlePlace) =>
        [24, 90, 180].flatMap((titleSize) => {
          const titled = page(ratio, 14, true, { titlePlace, titleSize });
          return [
            step('titleBox', { page: titled }),
            step('getFrames', { layout: 'grid-1', count: 3, page: titled }),
            step('getFrames', { layout: 'slanted', count: 3, page: titled }),
          ];
        }),
      ),
    ),
  },
  {
    id: 'the lines of a grid',
    steps: ['grid-1', 'grid-2', 'grid-3', 'prints', 'centerpiece'].flatMap((layout) =>
      counts.flatMap((count) => [
        step('getLines', { layout, count, page: page(0.8, 14, false) }),
        step('getLines', { layout, count, page: page(1.5, 40, true, { titlePlace: 'above' }) }),
      ]),
    ),
  },
  {
    id: 'a line that was moved takes the photos beside it along',
    steps: [
      { layout: 'grid-1', count: 2, cuts: { x50: 0.7 } },
      { layout: 'grid-1', count: 4, cuts: { x50: 0.3, y50: 0.62 } },
      { layout: 'grid-2', count: 5, cuts: { x64: 0.5, y33: 0.2 } },
      { layout: 'grid-2', count: 6, cuts: { x33: 0.25, x67: 0.8, y67: 0.55 } },
      { layout: 'grid-3', count: 6, cuts: { x33: 0.4, y42: 0.3, y58: 0.75 } },
      // Lines of another grid, and a layout without any.
      { layout: 'grid-1', count: 3, cuts: { x64: 0.5 } },
      { layout: 'centerpiece', count: 5, cuts: { x50: 0.7 } },
    ].flatMap(({ layout, count, cuts }) => {
      const moved = page(0.8, 14, false, { cuts });
      return [step('getFrames', { layout, count, page: moved }), step('getLines', { layout, count, page: moved })];
    }),
  },
  {
    id: 'a crop fills its frame and stays on the photo',
    steps: [portrait, landscape, wide, tall].flatMap((photo) =>
      [
        START_VIEW,
        { x: 0, y: 1, zoom: 1 },
        { x: 0.8, y: 0.3, zoom: 2.5 },
        { x: 0.5, y: 0.5, zoom: 9 },
        { x: 0.5, y: 0.5, zoom: 0 },
      ].map(({ x, y, zoom }) => step('cropFor', { photo, frame, view: [x, y, zoom] })),
    ),
  },
  {
    id: 'a drag moves the photo with the finger and stops at its edge',
    steps: [frame, turned].flatMap((frame) =>
      [
        [30, -20],
        [-900, 900],
        [0, 0],
        [12.5, 40],
      ].flatMap((by) => [
        step('dragView', { photo: landscape, frame, view: [0.5, 0.42, 1], by }),
        step('dragView', { photo: portrait, frame, view: [0.4, 0.6, 2], by }),
      ]),
    ),
  },
  {
    id: 'photos go where least is cut away',
    steps: mixes.flatMap((photos) =>
      ['grid-1', 'grid-2', 'prints', 'booth'].map((layout) =>
        step('arrange', { photos, layout, page: page(0.8, 14, false) }),
      ),
    ),
  },
  {
    id: 'the grid that suits the photos',
    steps: mixes.flatMap((photos) =>
      SHAPES.map(({ ratio }) => step('suggestLayout', { photos, page: page(ratio, 14, false) })),
    ),
  },
];

// One step a line: a change of one frame is one line of the diff.
const lines = cases.map(
  ({ id, steps }) =>
    `    {\n      "id": ${JSON.stringify(id)},\n      "tags": ["fork"],\n      "steps": [\n${steps
      .map((step) => `        ${JSON.stringify(step)}`)
      .join(',\n')}\n      ]\n    }`,
);
const notes =
  'Written by web/src/lib/gallery/create/export-collage-fixture.ts. Boxes, outlines, rims, paper and the length of a line are in thousandths of a page unit, the x, y and zoom of an expected view and the parts of a line (at, start, min, max) in millionths, all rounded to whole numbers (halves up).';
writeFileSync(
  new URL('../../../../../gallery-android/fixtures/collage/collage.json', import.meta.url),
  `{\n  "format": 1,\n  "suite": "collage",\n  "source": "web/src/lib/gallery/create/collage.ts",\n  "notes": ${JSON.stringify(notes)},\n  "cases": [\n${lines.join(',\n')}\n  ]\n}\n`,
);
