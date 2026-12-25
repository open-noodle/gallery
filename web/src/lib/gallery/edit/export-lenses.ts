// Writes the lenses of the two native apps and gallery-android/fixtures/lenses/lenses.json, which the web and both apps
// replay. `node src/lib/gallery/edit/export-lenses.ts` from web/, then review the diff.
import { LENS_IDS } from '#lib/gallery/edit/lens.ts';
import { kotlinLenses, run, swiftLenses } from '#lib/gallery/edit/lenses-fixture.ts';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';

const root = new URL('../../../../../', import.meta.url);
const numbers = (text: string) => (text ? text.split(' ').map(Number) : []);
const step = (fn: string, input: object) => ({ fn, input, expected: run(fn, input) });

// What the server's own test draws, so the apps are held to it.
const [photo, ...bent] = readFileSync(new URL('native/crates/native_core/tests/fixtures/bend.csv', root), 'utf8')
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
};
const eyes = [0.4, 0.35, 0.55, 0.4];

const cases = [
  ...Object.entries(views).map(([name, view]) => ({
    id: `on a face: ${name}`,
    steps: [
      step('boxOf', { view, mark: { lens: 'cat', points: eyes } }),
      step('belowOf', { view, mark: { lens: 'time', points: eyes } }),
      step('belowOf', { view, mark: { lens: 'soft_heart', points: [0.1, 0.95, 0.12, 0.8] } }),
      step('bendsOf', { view, mark: { lens: 'grin', points: eyes } }),
      step('bendsOf', { view, mark: { lens: 'big_eyes', points: eyes, opacity: 40 } }),
    ],
  })),
  {
    id: 'what each lens bends',
    steps: LENS_IDS.map((lens) => step('bendsOf', { view: views.plain, mark: { lens, points: eyes } })),
  },
  {
    id: 'a finger finds a lens only among the lenses',
    steps: [true, false].map((isLenses) =>
      step('markAt', {
        view: views.plain,
        marks: [
          { kind: 'box', points: [0.1, 0.1, 0.9, 0.9] },
          { lens: 'cat', points: eyes },
          { lens: 'cat', points: [0.8, 0.7, 0.85, 0.7] },
        ],
        isLenses,
        slack: 8,
        places: [
          [285, 150],
          [495, 285],
          [70, 60],
          [5, 5],
        ],
      }),
    ),
  },
  {
    id: 'the same scatter every time',
    steps: [
      step('chance', {
        numbers: [0, 1, 7, 25, 127, 16_383].flatMap((i) => [7, 9, 16, 22].map((k) => [i, k])),
      }),
    ],
  },
  ...bent.map(([name, degrees, bends, colors]) => {
    const each = numbers(bends);
    const input = {
      photo: { dataset: 'photo' },
      degrees: Number(degrees),
      bends: Array.from({ length: each.length / 6 }, (_, i) => each.slice(i * 6, i * 6 + 6)),
    };
    return { id: `bent: ${name}`, steps: [{ fn: 'bend', input, expected: numbers(colors) }] };
  }),
];

// One step a line: a change of one place is one line of the diff.
const lines = cases.map(
  ({ id, steps }) =>
    `    {\n      "id": ${JSON.stringify(id)},\n      "tags": ["fork"],\n      "steps": [\n${steps
      .map((each) => `        ${JSON.stringify(each)}`)
      .join(',\n')}\n      ]\n    }`,
);
const notes =
  'Written by web/src/lib/gallery/edit/export-lenses.ts. A view is width, height, degrees straightened, mirrored left to right, mirrored top to bottom, rotation. Places in the frame are in thousandths, places of the photo in hundred thousandths, how much a bend shows and a chance in millionths, all rounded to whole numbers (halves up).';
mkdirSync(new URL('gallery-android/fixtures/lenses/', root), { recursive: true });
writeFileSync(
  new URL('gallery-android/fixtures/lenses/lenses.json', root),
  `{\n  "format": 1,\n  "suite": "lenses",\n  "source": "web/src/lib/gallery/edit/lens.ts",\n  "notes": ${JSON.stringify(notes)},\n  "datasets": ${JSON.stringify(datasets)},\n  "cases": [\n${lines.join(',\n')}\n  ]\n}\n`,
);
writeFileSync(new URL('gallery-ios/Sources/CoreModel/Editor/LensList.swift', root), swiftLenses());
writeFileSync(
  new URL('gallery-android/core/rest/src/main/kotlin/de/opennoodle/gallery/core/rest/editor/LensList.kt', root),
  kotlinLenses(),
);
