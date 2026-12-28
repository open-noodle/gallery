// Writes gallery-android/fixtures/film/film.json, which the web and both native apps replay so that their previews show what
// the server makes. `node src/lib/gallery/create/export-film-fixture.ts` from web/, then review the diff.
import { FilmShape } from '@immich/sdk';
import { writeFileSync } from 'node:fs';
import tracks from '../recap/music/tracks.json' with { type: 'json' };
import { run } from './film-fixture.ts';
import { FILM_SIZES, PACES, filmLength, type FilmTiming } from './film.ts';

const step = (fn: string, input: object) => ({ fn, input, expected: run(fn, input) });

const portrait = [3024, 4032];
const landscape = [4032, 3024];
const wide = [8000, 2000];
const square = [2000, 2000];
const tall = [1080, 2340];
// Three photos on a beat, the shortest film, the longest of photos, and one with two videos.
const films = [
  { holds: [1, 1, 1], hold: 2.8571 },
  { holds: [1, 1, 1], hold: 1 },
  { holds: Array.from({ length: 30 }, () => 1), hold: 5 },
  { holds: [2, 1, 3, 1], hold: 2.1429 },
];
const times = ({ holds, hold }: FilmTiming) => {
  const end = filmLength({ holds, hold });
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
    id: 'a video stays for several turns',
    steps: films.map((film) => step('filmLength', film)),
  },
  {
    id: 'the music is quieter while a video is heard',
    steps: [[0], [2], [0, 2], []].flatMap((heard) =>
      [0, 1, 4.2858, 4.6, 5, 5.7, 6.1, 6.4287, 9, 12.8574, 13.2, 13.5, 14].map((time) =>
        step('musicAt', { time, ...films[3], heard }),
      ),
    ),
  },
  {
    id: 'the part of a video that is shown',
    steps: [
      ...[0, 0.5, 2.9, 3, 5.8, 6, 23.9, 24, 600].flatMap((seconds) => [
        step('mostHolds', { seconds, hold: 3 }),
        step('clipOf', { seconds, hold: 3 }),
      ]),
      // Chosen, and what fits of it in a slower or a quicker film.
      ...[2.1429, 3, 5].flatMap((hold) => [
        step('clipOf', { seconds: 10, hold, start: 4, chosen: 2 }),
        step('clipOf', { seconds: 10, hold, start: 9.5, chosen: 1 }),
        step('clipOf', { seconds: 60, hold, start: 20, chosen: 8 }),
        step('clipOf', { seconds: 60, hold, start: 20 }),
      ]),
    ],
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
  'Written by web/src/lib/gallery/create/export-film-fixture.ts. Seconds and parts of an expected value are in millionths, rounded to whole numbers. A shot is [photo, zoom, opacity, seconds since it could first be seen]. A clip is [start, turns, how far its start can be moved]. For linesOf, every sign is one wide.';
writeFileSync(
  new URL('../../../../../gallery-android/fixtures/film/film.json', import.meta.url),
  `{\n  "format": 1,\n  "suite": "film",\n  "source": "web/src/lib/gallery/create/film.ts",\n  "notes": ${JSON.stringify(notes)},\n  "cases": [\n${lines.join(',\n')}\n  ]\n}\n`,
);
