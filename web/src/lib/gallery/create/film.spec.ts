import { fillsFrame, holdFor, lightAt, linesOf, shotsAt, suggestShape, titleAt } from '#lib/gallery/create/film.ts';
import { RECAP_TRACKS, findTrack } from '#lib/gallery/recap/recap-music.ts';
import { FilmShape } from '@immich/sdk';

const film = { count: 4, hold: 3 };

describe('holdFor', () => {
  it('uses the pace as it is when nobody knows the beat', () => {
    expect(holdFor('quick')).toBe(2);
    expect(holdFor('slow')).toBe(5);
  });

  it('keeps every change on the beat of every loop, near the pace, and within what the server takes', () => {
    for (const track of RECAP_TRACKS) {
      const step = (60 / track.bpm) * track.beats;
      for (const [pace, wanted] of [
        ['quick', 2],
        ['easy', 3],
        ['slow', 5],
      ] as const) {
        const hold = holdFor(pace, track);
        expect(Math.abs(hold / step - Math.round(hold / step))).toBeLessThan(0.01);
        expect(Math.abs(hold - wanted)).toBeLessThanOrEqual(step / 2 + 0.001);
        expect(hold).toBeGreaterThanOrEqual(1);
        expect(hold).toBeLessThanOrEqual(8);
      }
    }
  });

  it('knows the loop a film starts with', () => {
    expect(holdFor('easy', findTrack('finish'))).toBeCloseTo(2.8571, 3);
  });
});

it('suggests the shape most photos have', () => {
  const [wide, tall] = [
    { width: 4000, height: 3000 },
    { width: 3000, height: 4000 },
  ];
  expect(suggestShape([wide, tall, tall])).toBe(FilmShape.Portrait);
  expect(suggestShape([wide, tall])).toBe(FilmShape.Landscape);
  expect(suggestShape([{ width: null, height: null }])).toBe(FilmShape.Landscape);
});

it('fills the frame when that hides a third at most', () => {
  const landscape = { width: 1920, height: 1080 };
  expect(fillsFrame({ width: 4000, height: 3000 }, landscape)).toBe(true);
  expect(fillsFrame({ width: 3000, height: 4000 }, landscape)).toBe(false);
});

describe('shotsAt', () => {
  it('shows one photo, and two while they change', () => {
    expect(shotsAt(0, film)).toEqual([{ index: 0, zoom: 1, opacity: 1 }]);
    expect(shotsAt(1.5, film).map(({ index }) => index)).toEqual([0]);
    expect(shotsAt(2.9, film).map(({ index }) => index)).toEqual([0, 1]);
    expect(shotsAt(3.1, film).map(({ index }) => index)).toEqual([0, 1]);
    expect(shotsAt(3.3, film).map(({ index }) => index)).toEqual([1]);
  });

  it('is halfway through the change on the beat', () => {
    for (const time of [3, 6, 9]) {
      expect(shotsAt(time, film)[1].opacity).toBeCloseTo(0.5);
    }
  });

  it('ends with the last photo', () => {
    expect(shotsAt(12, film).map(({ index }) => index)).toEqual([3]);
    expect(shotsAt(11.99, film)[0].zoom).toBeCloseTo(1, 1);
  });
});

it('shows the title over the first photo and ends in black', () => {
  expect(titleAt(0, film)).toBe(0);
  expect(titleAt(1.5, film)).toBe(1);
  expect(titleAt(3, film)).toBe(0);
  expect(titleAt(8, film)).toBe(0);
  // Long enough to read, even when the photos change fast.
  expect(titleAt(2, { count: 4, hold: 1 })).toBe(1);
  expect(lightAt(6, film)).toBe(1);
  expect(lightAt(12, film)).toBe(0);
});

describe('linesOf', () => {
  const measure = (text: string) => text.length;

  it('breaks between words', () => {
    expect(linesOf('Ben at the beach', 10, measure)).toEqual(['Ben at the', 'beach']);
    expect(linesOf('  Oslo ', 10, measure)).toEqual(['Oslo']);
    expect(linesOf('', 10, measure)).toEqual([]);
  });

  it('breaks between any two signs where there are no spaces', () => {
    expect(linesOf('去年夏天在海边', 4, measure)).toEqual(['去年夏天', '在海边']);
  });

  it('keeps a word that is too long whole', () => {
    expect(linesOf('A Donaudampfschiff', 6, measure)).toEqual(['A', 'Donaudampfschiff']);
  });
});
