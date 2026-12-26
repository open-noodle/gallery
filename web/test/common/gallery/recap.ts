import {
  AssetTypeEnum,
  type RecapAssetDto,
  type RecapPersonDto,
  type RecapPlaceDto,
  type RecapResponseDto,
} from '@immich/sdk';

const uuid = (group: number, index: number) =>
  `${String(group).padStart(8, '0')}-0000-4000-8000-${String(index).padStart(12, '0')}`;

export const recapAsset = (index: number, date = '2025-06-14'): RecapAssetDto => ({
  id: uuid(1, index),
  type: AssetTypeEnum.Image,
  date,
  thumbhash: null,
});

export const recapPerson = (index: number, name: string, count: number, firstDate = '2024-03-01'): RecapPersonDto => ({
  id: uuid(2, index),
  name,
  isPet: false,
  count,
  days: Math.ceil(count / 2),
  firstDate,
});

const place = (
  index: number,
  country: string,
  city: string,
  latitude: number,
  longitude: number,
  distanceKm: number,
): RecapPlaceDto => ({
  country,
  city,
  latitude,
  longitude,
  distanceKm,
  count: 214 - index * 20,
  days: 6,
  firstDate: `2025-0${index + 2}-10`,
  years: [2023, 2024, 2025],
  asset: recapAsset(index + 20),
});

/** A year with something on every page. */
export const fullRecap = (overrides: Partial<RecapResponseDto> = {}): RecapResponseDto => {
  const home = { ...place(0, 'Germany', 'Hamburg', 53.55, 9.99, 0), asset: null };
  const places = [
    place(1, 'Iceland', 'Vík', 63.42, -19.01, 2230),
    place(2, 'Norway', 'Flåm', 60.86, 7.11, 830),
    place(3, 'France', 'Colmar', 48.08, 7.36, 640),
  ];
  const people = [recapPerson(1, 'Anna', 320), recapPerson(2, 'Ben', 180), recapPerson(3, 'Mia', 60)];
  const counts = [40, 55, 80, 74, 110, 266, 180, 150, 90, 82, 60, 115];
  return {
    year: 2025,
    pages: [
      'cover',
      'count',
      'days',
      'busiest_day',
      'map',
      'furthest',
      'new_places',
      'people',
      'pets',
      'new_people',
      'pair',
      'group',
      'hours',
      'cameras',
      'milestones',
      'ends',
      'periods',
      'colors',
      'poster',
    ],
    count: 1302,
    previousCount: 1162,
    videoCount: 24,
    videoSeconds: 50_400,
    periods: counts.map((count, index) => ({
      period: index + 1,
      count,
      asset: recapAsset(index, `2025-${String(index + 1).padStart(2, '0')}-10`),
    })),
    dayCount: 171,
    days: Array.from({ length: 171 }, (_, index) =>
      new Date(Date.UTC(2025, 0, 1 + ((index * 7) % 365))).toISOString().slice(0, 10),
    ),
    longestStreak: { start: '2025-06-01', end: '2025-07-11', days: 41 },
    longestBreak: { start: '2025-11-01', end: '2025-11-19', days: 19 },
    busiestDay: { date: '2025-06-14', count: 118, city: 'Skógafoss', asset: recapAsset(5) },
    hours: [2, 1, 0, 0, 0, 4, 12, 30, 48, 60, 72, 80, 84, 78, 70, 74, 90, 120, 160, 190, 140, 70, 30, 10],
    countries: ['Germany', 'Iceland', 'Norway', 'France'],
    cityCount: 9,
    distanceKm: 7800,
    tripCount: 3,
    home,
    places: [home, ...places],
    furthest: places[0],
    newPlaces: places,
    newPlaceCount: 3,
    returnedPlaces: [],
    people,
    peopleCount: 3,
    pets: [{ ...recapPerson(4, 'Biscuit', 96), isPet: true }],
    newPeople: [recapPerson(5, 'Yann', 12, '2025-03-02'), recapPerson(6, 'Lina', 9, '2025-06-20')],
    newPeopleCount: 2,
    pair: { people: people.slice(0, 2), count: 83, asset: recapAsset(6) },
    biggestGroup: { people: 6, asset: recapAsset(7) },
    cameras: [
      { name: 'Apple iPhone 16 Pro', count: 920 },
      { name: 'FUJIFILM X-T5', count: 290 },
      { name: 'DJI Mini 4 Pro', count: 92 },
    ],
    milestones: [{ number: 10_000, asset: recapAsset(8, '2025-05-19') }],
    firstAsset: recapAsset(0, '2025-01-01'),
    lastAsset: recapAsset(11, '2025-12-22'),
    colors: [
      '#7f9aa1',
      '#a3a0ae',
      '#b6bdb4',
      '#b59a8c',
      '#a9aa84',
      '#2b5a8f',
      '#b7304f',
      '#a89467',
      '#6d6f7a',
      '#d9a441',
    ],
    ...overrides,
  };
};
