// Writes gallery-android/fixtures/portrait/portrait.json, which the web and both native apps replay so that a portrait is
// drawn the same everywhere. `node src/lib/gallery/edit/export-portrait-fixture.ts` from web/, then review the diff.
import { run } from '#lib/gallery/edit/portrait-fixture.ts';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';

const root = new URL('../../../../../', import.meta.url);
const numbers = (text: string) => text.split(' ').map(Number);

// The pictures the server's own test draws, so the apps are held to them.
const [photo, map, ...drawn] = readFileSync(
  new URL('native/crates/native_core/tests/fixtures/portrait.csv', root),
  'utf8',
)
  .trim()
  .split('\n')
  .filter((row) => !row.startsWith('#'))
  .map((row) => row.split(','));

const runs: number[][] = [];
const colors = numbers(photo[3]);
for (let i = 0; i < colors.length; i += 3) {
  const last = runs.at(-1);
  if (last && last[0] === colors[i] && last[1] === colors[i + 1] && last[2] === colors[i + 2]) {
    last[3]++;
  } else {
    runs.push([...colors.slice(i, i + 3), 1]);
  }
}
const slope = Array.from({ length: 20 * 12 }, (_, i) => (i % 20) * 12 + Math.floor(i / 20));
const datasets: Record<string, object> = {
  photo: { width: Number(photo[1]), height: Number(photo[2]), runs },
  depth: { width: Number(map[1]), height: Number(map[2]), values: numbers(map[3]) },
  slope: { width: 20, height: 12, values: slope },
  flat: { width: 16, height: 16, values: Array.from({ length: 256 }, () => 0) },
};

const step = (fn: string, input: Record<string, unknown>) => {
  const { depth } = input;
  return {
    fn,
    input: depth ? { ...input, depth: { dataset: depth } } : input,
    expected: run(fn, depth ? { ...input, depth: datasets[depth as string] } : input),
  };
};

const cases = [
  ...drawn.map(([name, ...cells]) => {
    const [blur, backdrop, focus] = cells.slice(0, 3).map(Number);
    const [lightStrength, lightX, lightY, lightSize, degrees] = cells.slice(4, 9).map(Number);
    const portrait = { blur, backdrop, focus, light: cells[3], lightStrength, lightX, lightY, lightSize };
    const input = { photo: { dataset: 'photo' }, depth: { dataset: 'depth' }, portrait, degrees };
    return { id: `portrait: ${name}`, steps: [{ fn: 'drawPortrait', input, expected: numbers(cells[9]) }] };
  }),
  {
    id: 'the largest face is the subject',
    steps: [
      [[40, 40, 60, 70]],
      [
        [0, 0, 5, 5],
        [40, 40, 60, 70],
        [80, 0, 90, 10],
      ],
      [[-10, -20, 20, 10]],
    ].flatMap((faces) => ['depth', 'slope'].map((depth) => step('findAim', { depth, faces }))),
  },
  {
    id: 'without a face the subject is what stands out around the middle',
    steps: [
      ...['depth', 'slope', 'flat'].map((depth) => step('findAim', { depth, faces: [] })),
      step('findAim', { depth: 'depth', faces: [[10, 10, 10, 10]] }),
    ],
  },
  {
    id: 'how near a place is',
    steps: ['depth', 'slope'].flatMap((depth) =>
      [
        [0, 0],
        [0.5, 0.5],
        [0.34, 0.2],
        [0.71, 0.93],
        [1, 1],
      ].map(([x, y]) => step('depthAt', { depth, x, y })),
    ),
  },
  {
    id: 'a tapped place in the photo before it was straightened',
    steps: [-45, -7.5, 0, 0.1, 10].flatMap((degrees) =>
      [
        [0.5, 0.5],
        [0.2, 0.9],
        [1, 0],
      ].flatMap(([x, y]) => [
        step('unstraightened', { x, y, width: 400, height: 300, degrees }),
        step('unstraightened', { x, y, width: 300, height: 700, degrees }),
      ]),
    ),
  },
  { id: 'a blur is named like a lens', steps: [1, 13, 50, 77, 100].map((blur) => step('aperture', { blur })) },
];

// One step a line: a change of one value is one line of the diff.
const lines = cases.map(
  ({ id, steps }) =>
    `    {\n      "id": ${JSON.stringify(id)},\n      "tags": ["fork"],\n      "steps": [\n${steps
      .map((step) => `        ${JSON.stringify(step)}`)
      .join(',\n')}\n      ]\n    }`,
);
const sets = Object.entries(datasets).map(([name, value]) => `    ${JSON.stringify(name)}: ${JSON.stringify(value)}`);
const notes =
  "Written by web/src/lib/gallery/edit/export-portrait-fixture.ts. drawPortrait expects every 23rd pixel as the server draws it (native/crates/native_core/tests/fixtures/portrait.csv), where a value may be one off; everything else is exact. A photo's runs are red, green, blue and how many pixels. findAim answers focus, lightX, lightY, lightSize. Places are in millionths, rounded to whole numbers (halves up). Faces are left, top, right, bottom in hundredths.";
mkdirSync(new URL('gallery-android/fixtures/portrait/', root), { recursive: true });
writeFileSync(
  new URL('gallery-android/fixtures/portrait/portrait.json', root),
  `{\n  "format": 1,\n  "suite": "portrait",\n  "source": "web/src/lib/gallery/edit",\n  "notes": ${JSON.stringify(notes)},\n  "datasets": {\n${sets.join(',\n')}\n  },\n  "cases": [\n${lines.join(',\n')}\n  ]\n}\n`,
);
