import { coverSquare } from '#lib/gallery/recap/recap-poster.ts';
import {
  busiestIndex,
  changeFromBefore,
  fitMap,
  formatDay,
  formatDistance,
  formatHour,
  formatHours,
  isNamedOnLeft,
  knownPages,
  landPath,
  placeLabels,
  placeName,
  spreadPhotos,
  yearDots,
} from '#lib/gallery/recap/recap.ts';
import { fullRecap, recapAsset } from '#test/common/gallery/recap.ts';

describe('knownPages', () => {
  it('keeps the order of the server and drops what it cannot draw', () => {
    expect(knownPages(['cover', 'from_the_future', 'poster', 'count'])).toEqual(['cover', 'poster', 'count']);
  });
});

describe('spreadPhotos', () => {
  it('spreads over the whole year', () => {
    const recap = fullRecap();
    expect(spreadPhotos(recap, 4).map(({ date }) => date.slice(0, 7))).toEqual([
      '2025-01',
      '2025-04',
      '2025-07',
      '2025-10',
    ]);
  });

  it('never shows a photo twice', () => {
    const asset = recapAsset(1);
    const recap = fullRecap({ periods: [{ period: 1, count: 3, asset }], firstAsset: asset, lastAsset: asset });
    expect(spreadPhotos(recap, 4)).toHaveLength(1);
  });
});

describe('formatting', () => {
  it('does not move a day into the zone of the viewer', () => {
    expect(formatDay('2025-01-01', 'en-GB', true)).toBe('1 January 2025');
  });

  it('names an hour the way the locale does', () => {
    expect(formatHour(19, 'en-US')).toBe('7 PM');
    expect(formatHour(19, 'de-DE')).toBe('19 Uhr');
  });

  it('uses miles where people do', () => {
    expect(formatDistance(1000, 'de-DE')).toBe('1.000 km');
    expect(formatDistance(1000, 'en-US')).toBe('621 mi');
  });

  it('counts short videos in minutes', () => {
    expect(formatHours(50_400, 'en-US')).toBe('14 hours');
    expect(formatHours(20, 'en-US')).toBe('1 minute');
  });

  it('names a place without a city by its country', () => {
    expect(placeName({ city: null, country: 'Iceland' })).toBe('Iceland');
  });
});

describe('changeFromBefore', () => {
  it('has none without a year before, or when nothing changed', () => {
    expect(changeFromBefore(fullRecap({ previousCount: null }))).toBeUndefined();
    expect(changeFromBefore(fullRecap({ count: 1000, previousCount: 1001 }))).toBeUndefined();
  });

  it('is a share of the year before', () => {
    expect(changeFromBefore(fullRecap({ count: 50, previousCount: 100 }))).toBe(-0.5);
  });
});

it('busiestIndex is the first of the highest', () => {
  expect(busiestIndex([1, 5, 5])).toBe(1);
});

it('yearDots has a dot for every day, also in a leap year', () => {
  expect(yearDots(2025, ['2025-01-01']).filter(Boolean)).toHaveLength(1);
  expect(yearDots(2025, [])).toHaveLength(365);
  expect(yearDots(2024, ['2024-12-31']).at(-1)).toBe(true);
});

describe('isNamedOnLeft', () => {
  const home = { x: 200, y: 200 };

  it.each([
    ['away from the line home, on its left', 'Vík', 60, home, true],
    ['away from the line home, on its right', 'Flåm', 300, home, false],
    ['on the other side at the left edge', 'Vík', 20, home, false],
    ['on the other side at the right edge', 'Flåm', 390, home, true],
    ['on the right without a home', 'Vík', 100, null, false],
    ['on the right where neither side has room', 'Llanfairpwllgwyngyllgogerychwyrndrobwll', 100, home, false],
  ])('names a place %s', (_, name, x, start, expected) => {
    expect(isNamedOnLeft(name, { x, y: 100 }, start, 400)).toBe(expected);
  });
});

// The same cases as in both apps.
describe('placeLabels', () => {
  const home = { x: 200, y: 200 };
  const at = (name: string, x: number, y: number) => ({ name, at: { x, y } });

  it.each([
    ['both, away from each other', [at('Vienna', 230, 260), at('Budapest', 245, 263)], ['left', 'right']],
    [
      'only what fits between its neighbours',
      [at('Vienna', 230, 260), at('Budapest', 245, 263), at('Linz', 215, 258)],
      [null, 'right', 'left'],
    ],
    ['two on top of each other', [at('Ulan Bator', 330, 100), at('Saynshand', 338, 112)], ['left', null]],
    ['far apart', [at('Lisbon', 60, 300), at('Oslo', 210, 80)], ['left', 'right']],
    ['not across home', [at('Bern', 190, 203), at('Rome', 188, 300)], ['left', 'left']],
  ])('names %s', (_, places, expected) => {
    expect(placeLabels(places, home, 400)).toEqual(expected);
  });
});

describe('fitMap', () => {
  const at = (latitude: number, longitude: number) => ({ latitude, longitude });

  it('keeps every place inside the box, north up and east right', () => {
    const map = fitMap([at(64, -21), at(53, 10), at(48, 7)], 400, 500);
    const [north, east] = [map.toBox(64, -21), map.toBox(53, 10)];
    for (const { x, y } of [north, east, map.toBox(48, 7)]) {
      expect(x).toBeGreaterThanOrEqual(59);
      expect(x).toBeLessThanOrEqual(341);
      expect(y).toBeGreaterThanOrEqual(59);
      expect(y).toBeLessThanOrEqual(441);
    }
    expect(north.y).toBeLessThan(east.y);
    expect(north.x).toBeLessThan(east.x);
  });

  it('draws Fiji and Samoa next to each other', () => {
    const map = fitMap([at(-18, 178), at(-13.8, -172)], 400, 500);
    expect(map.isPacific).toBe(true);
    expect(map.toBox(-13.8, -172).x).toBeGreaterThan(map.toBox(-18, 178).x);
  });

  it('handles a single place', () => {
    const { x, y } = fitMap([at(53, 10)], 400, 500).toBox(53, 10);
    expect([x, y]).toEqual([200, 250]);
  });

  it('draws closed coastlines', () => {
    expect(landPath([[0, 50, 10, 50, 10, 60]], fitMap([at(53, 10)], 400, 500))).toMatch(/^M[^M]+Z$/);
  });
});

it('coverSquare cuts the middle out', () => {
  expect(coverSquare(300, 100)).toEqual({ x: 100, y: 0, side: 100 });
});
