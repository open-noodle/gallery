// Writes gallery-android/fixtures/markup/markup.json, which the web and both native apps replay so that a drawing lies on
// the same place everywhere. `node src/lib/gallery/edit/export-markup-fixture.ts` from web/, then review the diff.
import { run } from '#lib/gallery/edit/markup-fixture.ts';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';

const root = new URL('../../../../../', import.meta.url);
const numbers = (text: string) => (text ? text.split(' ').map(Number) : []);
const step = (fn: string, input: object) => ({ fn, input, expected: run(fn, input) });

// What the server's own test draws, so the apps are held to it.
const [photo, ...magnified] = readFileSync(
  new URL('native/crates/native_core/tests/fixtures/magnify.csv', root),
  'utf8',
)
  .trim()
  .split('\n')
  .filter((row) => !row.startsWith('#'))
  .map((row) => row.split(','));
const datasets = { photo: { width: Number(photo[1]), height: Number(photo[2]), colors: numbers(photo[3]) } };

const views: Record<string, [number, number, number, boolean, boolean, number]> = {
  plain: [600, 400, 0, false, false, 0],
  straightened: [600, 400, 8, false, false, 0],
  mirrored: [600, 400, 0, true, false, 0],
  'mirrored top to bottom': [600, 400, 0, false, true, 0],
  'turned a quarter': [400, 600, 0, false, false, 90],
  'straightened, mirrored and turned': [600, 400, -11, true, false, 270],
  'straightened, mirrored both ways and turned': [600, 400, -11, true, true, 90],
};
const places = [
  [0, 0],
  [1, 1],
  [0.5, 0.5],
  [0.25, 0.8],
  [-0.2, 1.3],
];
const shapes = [
  { kind: 'pen', points: [0.1, 0.1, 0.3, 0.2, 0.25, 0.6] },
  { kind: 'arrow', points: [0.8, 0.2, 0.6, 0.7] },
  { kind: 'box', points: [0.2, 0.3, 0.6, 0.9] },
  { kind: 'signature', points: [0.7, 0.9, 0.4, 0.6] },
  { kind: 'magnifier', points: [0.5, 0.4, 0.6, 0.5] },
];
const around = (count: number, at: (part: number) => [number, number]) =>
  Array.from({ length: count + 1 }, (_, i) => at(i / count).map((value) => Math.round(value * 100) / 100));
const circle = around(24, (part) => [
  200 + 80 * Math.cos(part * 2 * Math.PI),
  150 + 60 * Math.sin(part * 2 * Math.PI + (part > 0.9 ? 0.05 : 0)),
]);
const square = around(24, (part) => {
  const [side, along] = [Math.floor(part * 4) % 4, (part * 4) % 1];
  return [
    [100 + 120 * along, 60],
    [220, 60 + 90 * along],
    [220 - 120 * along, 150],
    [100, 150 - 90 * along],
  ][side] as [number, number];
});
const drawn: Record<string, number[][]> = {
  'a circle': circle,
  'a box': square,
  'a line': around(12, (part) => [30 + 200 * part, 40 + 90 * part + Math.sin(part * 9) * 3]),
  'a line that wobbles too much': around(12, (part) => [30 + 200 * part, 40 + Math.sin(part * 9) * 60]),
  'an arrow': [...around(12, (part) => [30 + 200 * part, 40]), [205, 25], [230, 40], [205, 56]],
  'something crossed out': [
    [40, 40],
    [240, 60],
    [40, 80],
    [240, 100],
    [40, 120],
    [240, 140],
    [42, 45],
  ],
  'a dot': [
    [10, 10],
    [14, 12],
    [12, 14],
  ],
  'two places': [
    [10, 10],
    [200, 120],
  ],
};

const middle = { kind: 'text', points: [0.5, 0.5] };
/** What was added before: nothing, lines by hand only, one in the middle, a magnifier whose edge is there, and a whole row. */
const added = [
  [],
  [{ kind: 'pen', points: [0.3, 0.5, 0.35, 0.5] }],
  [middle, { kind: 'box', points: [0.23, 0.35, 0.43, 0.65] }],
  [{ kind: 'magnifier', points: [0.9, 0.9, 0.3333, 0.5] }],
  [-2, -1, 0, 1, 2].map((row) => ({ kind: 'text', points: [(200 + row * 24) / 600, (200 + row * 60) / 400] })),
];
const everywhere = [-1, 0, 1].flatMap((column) =>
  [-2, -1, 0, 1, 2].map((row) => ({
    kind: 'text',
    points: [(250 + column * 36 + row * 12) / 600, (150 + row * 30) / 400],
  })),
);

const cases = [
  ...Object.entries(views).map(([name, view]) => ({
    id: `the frame: ${name}`,
    steps: [
      step('toFrame', { view, places }),
      step('toPhoto', {
        view,
        places: [
          [0, 0],
          [300, 200],
          [123, 45],
          [-90, 700],
          [9000, -9000],
        ],
      }),
      step('photoMatrix', { view, across: 1500 }),
      step('unitOf', { view }),
      step('cornersFor', { view, box: [120, 80, 150, 90] }),
      ...shapes.map((mark) => step('boxOf', { view, mark })),
    ],
  })),
  {
    id: 'the highest mark under a finger',
    steps: ['plain', 'straightened, mirrored and turned'].map((name) =>
      step('markAt', {
        view: views[name],
        marks: [{ kind: 'box', points: [0.1, 0.1, 0.9, 0.9] }, ...shapes, { kind: 'pencil', points: [0.9, 0.1] }],
        slack: 8,
        places: [
          [150, 90],
          [300, 200],
          [540, 44],
          [60, 44],
          [5, 5],
          [310, 270],
          [170, 260],
        ],
      }),
    ),
  },
  {
    id: 'where a new thing goes',
    steps: [
      ...['plain', 'turned a quarter', 'straightened, mirrored both ways and turned'].flatMap((name) =>
        added.map((marks) =>
          step('freePlace', { view: views[name], marks, box: [0, 0, views[name][0], views[name][1]] }),
        ),
      ),
      // Every place is taken: the middle again.
      step('freePlace', { view: views.plain, marks: everywhere, box: [100, 50, 300, 200] }),
    ],
  },
  {
    id: 'what a line drawn by hand looks like',
    steps: Object.values(drawn).map((points) => step('neaten', { points })),
  },
  {
    id: 'where a magnifier is',
    steps: [
      [4032, 3024],
      [3024, 4032],
    ].map((size) => step('loupeOf', { size, mark: shapes.at(-1)! })),
  },
  ...magnified.map(([name, degrees, loupes, colors]) => {
    const each = numbers(loupes);
    const input = {
      photo: { dataset: 'photo' },
      degrees: Number(degrees),
      loupes: Array.from({ length: each.length / 3 }, (_, i) => each.slice(i * 3, i * 3 + 3)),
    };
    return { id: `magnified: ${name}`, steps: [{ fn: 'magnify', input, expected: numbers(colors) }] };
  }),
];

// One step a line: a change of one place is one line of the diff.
const lines = cases.map(
  ({ id, steps }) =>
    `    {\n      "id": ${JSON.stringify(id)},\n      "tags": ["fork"],\n      "steps": [\n${steps
      .map((step) => `        ${JSON.stringify(step)}`)
      .join(',\n')}\n      ]\n    }`,
);
const notes =
  'Written by web/src/lib/gallery/edit/export-markup-fixture.ts. A view is width, height, degrees straightened, mirrored left to right, mirrored top to bottom, rotation. Expected places in the frame and boxes are in thousandths, places of the photo in hundred thousandths, a matrix, a unit and a magnifier in millionths, all rounded to whole numbers (halves up).';
mkdirSync(new URL('gallery-android/fixtures/markup/', root), { recursive: true });
writeFileSync(
  new URL('gallery-android/fixtures/markup/markup.json', root),
  `{\n  "format": 1,\n  "suite": "markup",\n  "source": "web/src/lib/gallery/edit/markup.ts",\n  "notes": ${JSON.stringify(notes)},\n  "datasets": ${JSON.stringify(datasets)},\n  "cases": [\n${lines.join(',\n')}\n  ]\n}\n`,
);
