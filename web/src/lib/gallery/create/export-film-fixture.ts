// Writes gallery-android/fixtures/film/film.json, which the web and both native apps replay so that their previews show what
// the server makes. `node src/lib/gallery/create/export-film-fixture.ts` from web/, then review the diff.
import { FilmShape } from '@immich/sdk';
import { writeFileSync } from 'node:fs';
import tracks from '../recap/music/tracks.json' with { type: 'json' };
import { run } from './film-fixture.ts';
import { FILM_SIZES, PACES } from './film.ts';

const step = (fn: string, input: object) => ({ fn, input, expected: run(fn, input) });

const portrait = [3024, 4032];
const landscape = [4032, 3024];
const wide = [8000, 2000];
const square = [2000, 2000];
const tall = [1080, 2340];
// Three photos on a beat, the shortest film, and the longest.
const films = [
  { count: 3, hold: 2.8571 },
  { count: 3, hold: 1 },
  { count: 30, hold: 5 },
];
const times = ({ count, hold }: { count: number; hold: number }) => {
  const end = count * hold;
  return [
    0,
    0.2,
    0.45,
    0.7,
    1.2,
    hold - 0.2,
    hold - 0.1,
    hold,
    hold + 0.2,
    1.5 * hold,
    2 * hold,
    end - 0.8,
    end - 0.3,
    end,
  ];
};

const cases = [
  {
    id: 'a photo stays until a beat',
    steps: Object.keys(PACES).flatMap((pace) => [
      step('holdFor', { pace }),
      ...tracks.map(({ bpm, beats, samples }) => step('holdFor', { pace, track: { bpm, beats, samples } })),
    ]),
  },
  {
    id: 'the shape most of the photos have',
    steps: [
      [portrait, tall, landscape],
      [portrait, landscape],
      [square, square, square],
      [wide, landscape, portrait],
    ].map((photos) => step('suggestShape', { photos })),
  },
  {
    id: 'a photo that would lose too much is shown whole',
    steps: Object.values(FilmShape).flatMap((shape) =>
      [portrait, landscape, wide, square, tall].map((photo) =>
        step('fillsFrame', { photo, frame: [FILM_SIZES[shape].width, FILM_SIZES[shape].height] }),
      ),
    ),
  },
  {
    id: 'photos move, and fade into each other',
    steps: films.flatMap((film) => times(film).map((time) => step('shotsAt', { time, ...film }))),
  },
  {
    id: 'the title comes and goes',
    steps: films.flatMap((film) => times(film).map((time) => step('titleAt', { time, ...film }))),
  },
  {
    id: 'the film ends in black',
    steps: films.flatMap((film) => times(film).map((time) => step('lightAt', { time, ...film }))),
  },
  {
    id: 'a title breaks between words, and Chinese and Japanese anywhere',
    steps: [
      ['Norway in autumn', 40],
      ['Norway in autumn', 9],
      ['  Norway \n in   autumn ', 10],
      ['Donaudampfschifffahrt', 6],
      ['挪威的秋天真美', 3],
      ['ノルウェーの秋 2026', 5],
      ['Осень в Норвегии', 8],
      ['', 5],
      [' \n ', 5],
    ].map(([text, width]) => step('linesOf', { text, width })),
  },
];

// One step a line: a change of one photo is one line of the diff.
const lines = cases.map(
  ({ id, steps }) =>
    `    {\n      "id": ${JSON.stringify(id)},\n      "tags": ["fork"],\n      "steps": [\n${steps
      .map((step) => `        ${JSON.stringify(step)}`)
      .join(',\n')}\n      ]\n    }`,
);
const notes =
  'Written by web/src/lib/gallery/create/export-film-fixture.ts. Seconds and parts of an expected value are in millionths, rounded to whole numbers. A shot is [photo, zoom, opacity]. For linesOf, every sign is one wide.';
writeFileSync(
  new URL('../../../../../gallery-android/fixtures/film/film.json', import.meta.url),
  `{\n  "format": 1,\n  "suite": "film",\n  "source": "web/src/lib/gallery/create/film.ts",\n  "notes": ${JSON.stringify(notes)},\n  "cases": [\n${lines.join(',\n')}\n  ]\n}\n`,
);
