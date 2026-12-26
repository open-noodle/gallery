import { thumbHashToAverageRGBA } from 'thumbhash';
import type { RecapResponseDto } from 'src/gallery/dtos/recap.dto.js';
import type {
  RecapDay,
  RecapDayPlace,
  RecapPersonRow,
  RecapPickRow,
} from 'src/gallery/repositories/recap.repository.js';

/** Fewer photos than this and a year gets a short recap: most of the long one's pages would say little. */
export const RECAP_FULL_COUNT = 150;
/** A year needs this many photos to be on the shelf at all. */
export const RECAP_MIN_COUNT = 10;
/** Closer to home than this is not a trip. */
export const RECAP_AWAY_KM = 50;
export const RECAP_MILESTONES = [
  1000, 5000, 10_000, 25_000, 50_000, 100_000, 250_000, 500_000, 1_000_000, 2_500_000, 5_000_000,
];

const DAY_MS = 86_400_000;
const EARTH_KM = 6371;

export interface RecapSpan {
  start: string;
  end: string;
  days: number;
}

export interface RecapPlace {
  country: string | null;
  city: string | null;
  latitude: number;
  longitude: number;
  count: number;
  days: number;
  firstDay: string;
  /** The years it was photographed in, oldest first. */
  years: number[];
}

export const yearOf = (day: string) => Number(day.slice(0, 4));
const dayNumber = (day: string) => Math.round(Date.parse(`${day}T00:00:00Z`) / DAY_MS);
const dayAfter = (day: string, offset: number) =>
  new Date((dayNumber(day) + offset) * DAY_MS).toISOString().slice(0, 10);
const placeKey = ({ country, city }: Pick<RecapDayPlace, 'country' | 'city'>) => JSON.stringify([country, city]);

export const distanceKm = (
  a: Pick<RecapDayPlace, 'latitude' | 'longitude'>,
  b: Pick<RecapDayPlace, 'latitude' | 'longitude'>,
) => {
  const rad = Math.PI / 180;
  const h =
    Math.sin(((b.latitude - a.latitude) * rad) / 2) ** 2 +
    Math.cos(a.latitude * rad) * Math.cos(b.latitude * rad) * Math.sin(((b.longitude - a.longitude) * rad) / 2) ** 2;
  return 2 * EARTH_KM * Math.asin(Math.min(1, Math.sqrt(h)));
};

/** The longest run of days in a row with a photo. The earliest wins a tie. */
export const longestStreak = (days: RecapDay[]): RecapSpan | null => {
  let best: RecapSpan | null = null;
  let start = 0;
  for (let index = 0; index < days.length; index++) {
    if (index > 0 && dayNumber(days[index]!.day) !== dayNumber(days[index - 1]!.day) + 1) {
      start = index;
    }
    const length = index - start + 1;
    if (!best || length > best.days) {
      best = { start: days[start]!.day, end: days[index]!.day, days: length };
    }
  }
  return best;
};

/** The longest run of days without a photo, between two that have one. */
export const longestBreak = (days: RecapDay[]): RecapSpan | null => {
  let best: RecapSpan | null = null;
  for (let index = 1; index < days.length; index++) {
    const previous = days[index - 1]!.day;
    const gap = dayNumber(days[index]!.day) - dayNumber(previous) - 1;
    if (gap > (best?.days ?? 0)) {
      best = { start: dayAfter(previous, 1), end: dayAfter(days[index]!.day, -1), days: gap };
    }
  }
  return best;
};

/** One entry per city, in the order it was first photographed. */
export const groupPlaces = (rows: RecapDayPlace[]): RecapPlace[] => {
  const places = new Map<string, RecapPlace>();
  for (const { day, country, city, latitude, longitude, count } of rows) {
    const key = placeKey({ country, city });
    const place = places.get(key);
    if (!place) {
      places.set(key, { country, city, latitude, longitude, count, days: 1, firstDay: day, years: [yearOf(day)] });
      continue;
    }
    place.count += count;
    place.days += 1;
    if (place.years.at(-1) !== yearOf(day)) {
      place.years.push(yearOf(day));
    }
  }
  return places.values().toArray();
};

/** Home is the city photographed on the most days, or null when no named city stands out by even one day. */
export const findHome = (places: RecapPlace[]): RecapPlace | null => {
  const [home, runnerUp] = places.filter(({ city }) => city).toSorted((a, b) => b.days - a.days);
  return home && home.days > (runnerUp?.days ?? 0) ? home : null;
};

/** Home of every year on its own, so moving house does not turn the years before it into one long trip. */
export const findHomes = (rows: RecapDayPlace[]): Map<number, RecapPlace> => {
  const homes = new Map<number, RecapPlace>();
  for (const [year, yearRows] of Map.groupBy(rows, ({ day }) => yearOf(day))) {
    const home = findHome(groupPlaces(yearRows));
    if (home) {
      homes.set(year, home);
    }
  }
  return homes;
};

/**
How far the photos travelled. The distance is the straight lines between the cities in the order they were
photographed, so it is a lower bound; steps shorter than RECAP_AWAY_KM are daily life, not travel. A trip is a run
of photographed days away from that year's home; a day without a location does not end one, a day at home does.
*/
export const summarizeTravel = (rows: RecapDayPlace[], homes: Map<number, RecapPlace>) => {
  let km = 0;
  let trips = 0;
  let furthest: { row: RecapDayPlace; km: number } | null = null;
  let last: RecapDayPlace | null = null;
  let away = false;

  // the city most of a day's photos are from; `getDayPlaces` lists it first
  const seen = new Set<string>();
  for (const row of rows) {
    const home = homes.get(yearOf(row.day));
    const fromHome = home ? distanceKm(home, row) : 0;
    if (home && fromHome >= RECAP_AWAY_KM && fromHome > (furthest?.km ?? 0)) {
      furthest = { row, km: fromHome };
    }
    if (seen.has(row.day)) {
      continue;
    }
    seen.add(row.day);

    if (!last) {
      last = row;
    } else if (distanceKm(last, row) >= RECAP_AWAY_KM) {
      km += distanceKm(last, row);
      last = row;
    }

    const isAway = !!home && fromHome >= RECAP_AWAY_KM;
    if (isAway && !away) {
      trips++;
    }
    away = isAway;
  }

  return { km: Math.round(km), trips, furthest };
};

/** Every city once with how long it was photographed, the most days first. */
export const rankPlaces = (places: RecapPlace[], limit: number) =>
  places.toSorted((a, b) => b.days - a.days || b.count - a.count || (a.firstDay < b.firstDay ? -1 : 1)).slice(0, limit);

/** Everyone whose first photo ever is in `year`. Nobody is new in a library's first year. */
export const findNewPeople = (people: RecapPersonRow[], year: number, firstYear: number) =>
  year === firstYear ? [] : people.filter(({ firstDay }) => yearOf(firstDay) === year);

const NEAR_MS = 60_000;

/**
Chooses the best photo of each list, passing over one that is already shown, a duplicate of it, or taken within a
minute of it. Where every candidate is like that, the best one is shown again rather than none.
*/
export class PhotoPicker {
  private shown: RecapPickRow[] = [];

  choose(candidates: RecapPickRow[]): RecapPickRow | undefined {
    const pick = candidates.find((row) => this.shown.every((other) => !this.isAlike(row, other))) ?? candidates[0];
    if (pick) {
      this.shown.push(pick);
    }
    return pick;
  }

  private isAlike(a: RecapPickRow, b: RecapPickRow) {
    return (
      a.id === b.id ||
      (!!a.duplicateId && a.duplicateId === b.duplicateId) ||
      Math.abs(a.localDateTime.getTime() - b.localDateTime.getTime()) < NEAR_MS
    );
  }
}

/** "Canon" + "Canon EOS R6" is "Canon EOS R6"; "Apple" + "iPhone 17" stays "Apple iPhone 17". */
export const cameraName = (make: string | null, model: string) => {
  const [brand, name] = [make?.trim() ?? '', model.trim()];
  const firstWord = brand.split(/\s+/, 1)[0]!.toLowerCase();
  return !brand || name.toLowerCase().startsWith(firstWord) ? name : `${brand} ${name}`;
};

const hex = (value: number) =>
  Math.round(Math.min(1, Math.max(0, value)) * 255)
    .toString(16)
    .padStart(2, '0');

/** The photo's average colour as #rrggbb, or null when it has no usable thumbhash. */
export const averageColor = (thumbhash: Buffer | null): string | null => {
  if (!thumbhash || thumbhash.length < 5) {
    return null;
  }
  const { r, g, b } = thumbHashToAverageRGBA(thumbhash);
  return `#${hex(r)}${hex(g)}${hex(b)}`;
};

/**
The pages with something to say, in order. Decided here, so web and both apps show the same recap and a page added
later reaches them all; each skips the names it does not know. Without locations, names or camera details those pages
are simply not in the list.
*/
export const recapPages = (recap: Omit<RecapResponseDto, 'pages'>): string[] => {
  const isYear = recap.year !== null;
  const isFull = recap.count >= RECAP_FULL_COUNT;
  const pages: Array<[page: string, isWorthIt: boolean]> = [
    ['cover', true],
    ['count', true],
    ['first', !isYear && !!recap.firstAsset],
    ['days', isYear && isFull && recap.dayCount >= 7],
    ['busiest_day', isYear && isFull && !!recap.busiestDay?.asset],
    ['map', isFull && recap.cityCount > 1],
    ['furthest', !!recap.furthest?.asset],
    ['new_places', isFull && recap.newPlaces.length > 0],
    ['returned_places', recap.returnedPlaces.length > 0],
    ['people', isFull && recap.people.length > 0],
    ['pets', isFull && recap.pets.length > 0],
    ['new_people', isFull && recap.newPeople.length > 0],
    ['pair', isFull && !!recap.pair?.asset],
    ['group', isFull && !!recap.biggestGroup],
    ['hours', isFull],
    ['records', !isYear && isFull],
    ['cameras', recap.cameras.length > 0],
    ['milestones', recap.milestones.length > 0],
    ['ends', isYear && !!recap.firstAsset && !!recap.lastAsset && recap.firstAsset.id !== recap.lastAsset.id],
    ['periods', isFull && recap.periods.filter(({ asset }) => asset).length >= 4],
    ['colors', isFull && recap.colors.length >= 4],
    ['poster', !!recap.firstAsset],
  ];
  return pages.filter(([, isWorthIt]) => isWorthIt).map(([page]) => page);
};
