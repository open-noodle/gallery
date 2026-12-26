import { AssetType } from 'src/enum.js';
import type { RecapDay, RecapDayPlace } from 'src/gallery/repositories/recap.repository.js';
import {
  PhotoPicker,
  averageColor,
  cameraName,
  distanceKm,
  findHome,
  findHomes,
  findNewPeople,
  groupPlaces,
  longestBreak,
  longestStreak,
  rankPlaces,
  summarizeTravel,
} from 'src/gallery/utils/recap.js';

const days = (...list: string[]): RecapDay[] => list.map((day) => ({ day, count: 1 }));
const cities = {
  Hamburg: { country: 'Germany', city: 'Hamburg', latitude: 53.55, longitude: 9.99 },
  Altona: { country: 'Germany', city: 'Altona', latitude: 53.55, longitude: 9.93 },
  Lisbon: { country: 'Portugal', city: 'Lisbon', latitude: 38.72, longitude: -9.14 },
  Porto: { country: 'Portugal', city: 'Porto', latitude: 41.15, longitude: -8.61 },
};
const at = (day: string, city: keyof typeof cities, count = 1): RecapDayPlace => ({ day, count, ...cities[city] });

const travel = (rows: RecapDayPlace[]) => summarizeTravel(rows, findHomes(rows));

describe('longestStreak', () => {
  it('has none without photos', () => {
    expect(longestStreak([])).toBeNull();
  });

  it('counts one day as a streak of one', () => {
    expect(longestStreak(days('2025-03-01'))).toEqual({ start: '2025-03-01', end: '2025-03-01', days: 1 });
  });

  it('goes over the end of a month, a leap day and a year', () => {
    expect(longestStreak(days('2024-02-28', '2024-02-29', '2024-03-01', '2024-03-03'))?.days).toBe(3);
    expect(longestStreak(days('2024-12-31', '2025-01-01'))?.days).toBe(2);
  });

  it('keeps the earliest of two equal streaks', () => {
    expect(longestStreak(days('2025-01-01', '2025-01-02', '2025-05-01', '2025-05-02'))?.start).toBe('2025-01-01');
  });
});

describe('longestBreak', () => {
  it('counts the days between, not the days with photos', () => {
    expect(longestBreak(days('2025-01-01', '2025-01-02', '2025-01-10'))).toEqual({
      start: '2025-01-03',
      end: '2025-01-09',
      days: 7,
    });
  });

  it('has none when every day has a photo', () => {
    expect(longestBreak(days('2025-01-01', '2025-01-02'))).toBeNull();
  });
});

describe('groupPlaces', () => {
  it('adds up days and photos per city and lists each year once', () => {
    const [hamburg, lisbon] = groupPlaces([
      at('2023-01-01', 'Hamburg', 4),
      at('2023-06-01', 'Lisbon'),
      at('2023-07-01', 'Hamburg', 2),
      at('2025-01-01', 'Hamburg'),
    ]);
    expect(hamburg).toMatchObject({ city: 'Hamburg', count: 7, days: 3, firstDay: '2023-01-01', years: [2023, 2025] });
    expect(lisbon).toMatchObject({ city: 'Lisbon', count: 1, days: 1, years: [2023] });
  });

  it('does not mix up cities of the same name in two countries', () => {
    const row = at('2025-01-01', 'Hamburg');
    expect(groupPlaces([row, { ...row, country: 'United States' }])).toHaveLength(2);
  });
});

describe('findHome', () => {
  it('is the city with the most days, not the most photos', () => {
    const rows = [at('2025-01-01', 'Hamburg'), at('2025-01-02', 'Hamburg'), at('2025-06-01', 'Lisbon', 500)];
    expect(findHome(groupPlaces(rows))?.city).toBe('Hamburg');
  });

  it('is unknown when two cities tie, and without any city', () => {
    expect(findHome(groupPlaces([at('2025-01-01', 'Hamburg'), at('2025-06-01', 'Lisbon')]))).toBeNull();
    expect(findHome(groupPlaces([{ ...at('2025-01-01', 'Hamburg'), city: null }]))).toBeNull();
  });
});

describe('summarizeTravel', () => {
  it('counts a trip there and back, and its distance', () => {
    const result = travel([
      at('2025-01-01', 'Hamburg'),
      at('2025-02-01', 'Hamburg'),
      at('2025-03-01', 'Hamburg'),
      at('2025-06-01', 'Lisbon'),
      at('2025-06-02', 'Porto'),
      at('2025-07-01', 'Hamburg'),
    ]);
    expect(result.trips).toBe(1);
    expect(result.furthest?.row.city).toBe('Lisbon');
    const { Hamburg, Lisbon, Porto } = cities;
    const expected = distanceKm(Hamburg, Lisbon) + distanceKm(Lisbon, Porto) + distanceKm(Porto, Hamburg);
    expect(result.km).toBe(Math.round(expected));
  });

  it('does not call the next district a trip', () => {
    const result = travel([at('2025-01-01', 'Hamburg'), at('2025-01-02', 'Hamburg'), at('2025-01-03', 'Altona')]);
    expect(result).toEqual({ km: 0, trips: 0, furthest: null });
  });

  it('uses the home of each year after a move', () => {
    const result = travel([
      at('2024-01-01', 'Hamburg'),
      at('2024-01-02', 'Hamburg'),
      at('2025-01-01', 'Lisbon'),
      at('2025-01-02', 'Lisbon'),
    ]);
    expect(result.trips).toBe(0);
    expect(result.furthest).toBeNull();
  });

  it('counts no trips when home is unknown', () => {
    expect(travel([at('2025-01-01', 'Hamburg'), at('2025-06-01', 'Lisbon')]).trips).toBe(0);
  });
});

describe('distanceKm', () => {
  it('is about 2,200 km from Hamburg to Lisbon', () => {
    expect(distanceKm(cities.Hamburg, cities.Lisbon)).toBeGreaterThan(2150);
    expect(distanceKm(cities.Hamburg, cities.Lisbon)).toBeLessThan(2250);
  });

  it('is short across the date line', () => {
    expect(distanceKm({ latitude: 0, longitude: 179.9 }, { latitude: 0, longitude: -179.9 })).toBeLessThan(30);
  });
});

it('rankPlaces lists the most days first', () => {
  const places = groupPlaces([at('2025-01-01', 'Lisbon', 90), at('2025-01-02', 'Porto'), at('2025-01-03', 'Porto')]);
  expect(rankPlaces(places, 1).map(({ city }) => city)).toEqual(['Porto']);
});

describe('findNewPeople', () => {
  const people = [
    { id: '1', name: 'Ada', isPet: false, count: 3, days: 2, firstDay: '2024-05-01' },
    { id: '2', name: 'Ben', isPet: false, count: 3, days: 2, firstDay: '2025-05-01' },
  ];

  it('is everyone first photographed in that year', () => {
    expect(findNewPeople(people, 2025, 2024).map(({ name }) => name)).toEqual(['Ben']);
  });

  it('is nobody in the first year of a library', () => {
    expect(findNewPeople(people, 2024, 2024)).toEqual([]);
  });
});

it.each([
  ['Canon', 'Canon EOS R6', 'Canon EOS R6'],
  ['NIKON CORPORATION', 'NIKON Z 6', 'NIKON Z 6'],
  ['Apple', 'iPhone 17', 'Apple iPhone 17'],
  [null, 'Pixel 9', 'Pixel 9'],
])('cameraName(%s, %s) is %s', (make, model, expected) => {
  expect(cameraName(make, model)).toBe(expected);
});

describe('averageColor', () => {
  it('reads the colour out of a thumbhash', () => {
    expect(averageColor(Buffer.from('1QcSHQRnh493V4dIh4eXh1h4kJUI', 'base64'))).toMatch(/^#[\da-f]{6}$/);
  });

  it('has none without a thumbhash', () => {
    expect(averageColor(null)).toBeNull();
    expect(averageColor(Buffer.from([1]))).toBeNull();
  });
});

const pickRow = (id: string, time: string, duplicateId: string | null = null) => ({
  id,
  duplicateId,
  type: AssetType.Image,
  thumbhash: null,
  localDateTime: new Date(`2025-06-01T${time}Z`),
});

describe('PhotoPicker', () => {
  it.each([
    ['the same photo', pickRow('a', '10:00:00')],
    ['a duplicate', pickRow('b', '15:00:00', 'group')],
    ['one from the same minute', pickRow('b', '10:00:59')],
  ])('passes over %s', (_, alike) => {
    const picker = new PhotoPicker();
    picker.choose([pickRow('a', '10:00:00', 'group')]);
    expect(picker.choose([alike, pickRow('c', '12:00:00')])?.id).toBe('c');
  });

  it('shows the best one again when there is nothing else', () => {
    const picker = new PhotoPicker();
    const only = [pickRow('a', '10:00:00'), pickRow('b', '10:00:10')];
    expect([picker.choose(only)?.id, picker.choose(only)?.id, picker.choose([])]).toEqual(['a', 'a', undefined]);
  });
});
