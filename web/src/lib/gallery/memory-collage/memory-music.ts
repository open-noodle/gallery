// Which loop a memory gets. The apps have the same rules and run the same cases: gallery-android/fixtures/memory_collage.

/** `at` is the wall clock where it was taken, in milliseconds, and `taken` the moment. */
export type MusicPhoto = { isVideo: boolean; at: number; taken?: number; thumbhash?: string | null };
/**
`rule`, `theme` and `season` are what the server names a memory that a rule made. `region` is the country this device is
set to, such as US. `now` is today, in milliseconds.
*/
export type MusicFacts = {
  type: string;
  rule?: string | null;
  theme?: string | null;
  season?: string | null;
  region?: string | null;
  photos: MusicPhoto[];
  now: number;
};

type Known = MusicFacts & {
  videos: number;
  nights: number;
  years: number;
  light: number;
  colour: number;
  holiday?: string;
};
type Rule = [track: string, points: number, applies: (facts: Known) => boolean];

const TRIPS = new Set(['recent_trip', 'trip_anniversary', 'random_place', 'place_over_years', 'on_this_day_place']);

// The day alone decides, so these are few, and days that mean the same nearly everywhere.
const HOLIDAYS: Record<string, string[]> = {
  sleigh: ['12-24', '12-25', '12-26'],
  midnight: ['12-31', '01-01'],
  moon: ['10-31'],
  letter: ['02-14'],
  parade: ['07-04'],
};

// The order decides a draw.
const RULES: Rule[] = [
  ['daylight', 3, ({ rule }) => TRIPS.has(rule ?? '')],
  ['daylight', 3, ({ theme }) => theme === 'mountains'],
  ['daylight', 1, ({ nights }) => nights < 0.5],
  ['daylight', 1, ({ light }) => light >= 0.55],
  ['sunday', 3, ({ years }) => years >= 8],
  ['sunday', 3, ({ theme }) => theme === 'sunset' || theme === 'food'],
  ['sunday', 1, ({ colour }) => colour < 0.12],
  ['stars', 4, ({ rule }) => rule === 'person_throwback' || rule === 'person_over_years'],
  ['neon', 4, ({ theme }) => theme === 'city_night'],
  ['neon', 3, ({ nights }) => nights >= 0.5],
  ['neon', 1, ({ light }) => light < 0.35],
  ['finish', 10, ({ type }) => type === 'birthday'],
  ['finish', 4, ({ rule }) => rule === 'video_moments' || rule === 'people_together'],
  ['finish', 2, ({ videos }) => videos >= 3],
  ...Object.keys(HOLIDAYS).map((track): Rule => [track, 9, ({ holiday }) => holiday === track]),
  ['spring', 5, ({ season }) => season === 'spring'],
  ['summer', 5, ({ season, theme }) => season === 'summer' || theme === 'beach'],
  ['fall', 5, ({ season }) => season === 'autumn'],
  ['frost', 5, ({ season, theme }) => season === 'winter' || theme === 'snow'],
];

/** How light and how colourful a photo is on average, 0 to 1, from the first bytes of its thumbhash. */
export const lookOf = (thumbhash?: string | null) => {
  if (!thumbhash) {
    return;
  }
  const bytes = atob(thumbhash);
  if (bytes.length < 5) {
    return;
  }
  const header = bytes.codePointAt(0)! | (bytes.codePointAt(1)! << 8) | (bytes.codePointAt(2)! << 16);
  const l = (header & 63) / 63;
  const p = ((header >> 6) & 63) / 31.5 - 1;
  const q = ((header >> 12) & 63) / 31.5 - 1;
  const blue = l - (2 / 3) * p;
  const red = (3 * l - blue + q) / 2;
  const channels = [red, red - q, blue].map((channel) => Math.min(1, Math.max(0, channel)));
  return { light: l, colour: Math.max(...channels) - Math.min(...channels) };
};

const mean = (numbers: number[], none: number) =>
  numbers.length === 0 ? none : numbers.reduce((sum, number) => sum + number, 0) / numbers.length;

const isNight = (at: number) => {
  const hour = new Date(at).getUTCHours();
  return hour >= 20 || hour < 5;
};

const HOUR = 3_600_000;

/** The holiday all the photos are from. The Fourth of July is one only in the United States: see the design doc. */
const holidayOf = ({ photos, region }: MusicFacts) => {
  if (photos.length === 0) {
    return;
  }
  const days = photos.map(({ at }) => new Date(at).toISOString().slice(5, 10));
  const holiday = Object.keys(HOLIDAYS).find((track) => days.every((day) => HOLIDAYS[track].includes(day)));
  if (holiday !== 'parade') {
    return holiday;
  }
  const isAmerican = photos.every(({ at, taken }) => {
    const zone = taken === undefined ? 0 : (at - taken) / HOUR;
    return zone >= -10 && zone <= -4;
  });
  return region === 'US' && isAmerican ? holiday : undefined;
};

/** The id of a loop. The same memory gets the same one every time it is opened on a day. */
export const pickMusic = (facts: MusicFacts): string => {
  const { photos, now } = facts;
  const looks = photos.map(({ thumbhash }) => lookOf(thumbhash)).filter((look) => look !== undefined);
  const newest = Math.max(...photos.map(({ at }) => at));
  const known: Known = {
    ...facts,
    videos: photos.filter(({ isVideo }) => isVideo).length,
    nights: mean(
      photos.map(({ at }) => (isNight(at) ? 1 : 0)),
      0,
    ),
    years: new Date(now).getUTCFullYear() - new Date(newest).getUTCFullYear(),
    light: mean(
      looks.map(({ light }) => light),
      0.5,
    ),
    colour: mean(
      looks.map(({ colour }) => colour),
      0.25,
    ),
    holiday: holidayOf(facts),
  };
  const points = new Map<string, number>();
  for (const [track, worth, applies] of RULES) {
    points.set(track, (points.get(track) ?? 0) + (applies(known) ? worth : 0));
  }
  let best = 'daylight';
  for (const [track, worth] of points) {
    if (worth > points.get(best)!) {
      best = track;
    }
  }
  return best;
};
