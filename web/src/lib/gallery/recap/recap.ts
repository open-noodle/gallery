import { getAssetMediaUrl } from '#lib/utils.ts';
import { AssetMediaSize, type RecapAssetDto, type RecapPlaceDto, type RecapResponseDto } from '@immich/sdk';

/** The pages this player can draw. The server decides which are worth showing; a newer one may name others. */
export const RECAP_PAGES = [
  'cover',
  'count',
  'first',
  'days',
  'busiest_day',
  'map',
  'furthest',
  'new_places',
  'returned_places',
  'people',
  'pets',
  'new_people',
  'pair',
  'group',
  'hours',
  'records',
  'cameras',
  'milestones',
  'ends',
  'periods',
  'colors',
  'poster',
] as const;
export type RecapPageName = (typeof RECAP_PAGES)[number];

export const knownPages = (pages: string[]): RecapPageName[] =>
  pages.filter((page): page is RecapPageName => (RECAP_PAGES as readonly string[]).includes(page));

export const recapPhotoUrl = ({ id, thumbhash }: RecapAssetDto, size = AssetMediaSize.Preview) =>
  getAssetMediaUrl({ id, size, cacheKey: thumbhash });

/** Up to `count` different photos spread over the recap, for the cover and the poster. */
export const spreadPhotos = (recap: RecapResponseDto, count: number): RecapAssetDto[] => {
  const candidates = [...recap.periods.map(({ asset }) => asset), recap.firstAsset, recap.lastAsset];
  const byId = new Map<string, RecapAssetDto>();
  for (const asset of candidates) {
    if (asset) {
      byId.set(asset.id, asset);
    }
  }
  const photos = [...byId.values()];
  if (photos.length <= count) {
    return photos;
  }
  return Array.from({ length: count }, (_, index) => photos[Math.floor((index * photos.length) / count)]);
};

// A recap's dates are calendar days in the photo's own time, so they are formatted in UTC whatever the viewer's zone.
const date = (day: string) => new Date(`${day}T12:00:00Z`);
export const formatDay = (day: string, locale: string | undefined, withYear = false) =>
  date(day).toLocaleDateString(locale, {
    day: 'numeric',
    month: 'long',
    year: withYear ? 'numeric' : undefined,
    timeZone: 'UTC',
  });
export const formatMonth = (month: number, locale: string | undefined, month_: 'long' | 'short' | 'narrow' = 'long') =>
  new Date(Date.UTC(2024, month - 1, 15)).toLocaleDateString(locale, { month: month_, timeZone: 'UTC' });
export const formatHour = (hour: number, locale: string | undefined) =>
  new Date(Date.UTC(2024, 0, 1, hour)).toLocaleTimeString(locale, {
    hour: 'numeric',
    timeZone: 'UTC',
  });
export const formatPercent = (value: number, locale: string | undefined) =>
  value.toLocaleString(locale, { style: 'percent', maximumFractionDigits: 0 });

const MILE_REGIONS = new Set(['US', 'GB', 'LR', 'MM']);
export const formatDistance = (km: number, locale: string | undefined) => {
  const region = new Intl.Locale(locale ?? navigator.language).region;
  const inMiles = !!region && MILE_REGIONS.has(region);
  return (inMiles ? km / 1.609344 : km).toLocaleString(locale, {
    style: 'unit',
    unit: inMiles ? 'mile' : 'kilometer',
    maximumFractionDigits: 0,
  });
};
export const formatHours = (seconds: number, locale: string | undefined) => {
  const inMinutes = seconds < 3600;
  return (inMinutes ? Math.max(1, seconds / 60) : seconds / 3600).toLocaleString(locale, {
    style: 'unit',
    unit: inMinutes ? 'minute' : 'hour',
    unitDisplay: 'long',
    maximumFractionDigits: 0,
  });
};

export const placeName = ({ city, country }: Pick<RecapPlaceDto, 'city' | 'country'>) =>
  [city, country].filter(Boolean).join(', ');

/** Change against the year before, or undefined when there is none or it rounds to nothing. */
export const changeFromBefore = ({ count, previousCount }: RecapResponseDto) => {
  if (!previousCount) {
    return undefined;
  }
  const change = count / previousCount - 1;
  return Math.abs(change) < 0.005 ? undefined : change;
};

export const busiestIndex = (counts: number[]) => counts.indexOf(Math.max(...counts));

/** For every day of the year whether it has a photo, for the dots. */
export const yearDots = (year: number, days: string[]) => {
  const taken = new Set(days);
  const dots: boolean[] = [];
  for (let time = Date.UTC(year, 0, 1); time < Date.UTC(year + 1, 0, 1); time += 86_400_000) {
    dots.push(taken.has(new Date(time).toISOString().slice(0, 10)));
  }
  return dots;
};

export type MapPoint = { x: number; y: number };
const mercator = (latitude: number, longitude: number): MapPoint => {
  const lat = (Math.min(80, Math.max(-60, latitude)) * Math.PI) / 180;
  return { x: longitude / 360 + 0.5, y: 0.5 - Math.log(Math.tan(Math.PI / 4 + lat / 2)) / (2 * Math.PI) };
};

/**
Fits the places into a `width` × `height` box with room around them, never closer than about a country, and returns
the projection. Places on both sides of the date line are drawn on one side of it.
*/
export const fitMap = (
  places: Pick<RecapPlaceDto, 'latitude' | 'longitude'>[],
  width: number,
  height: number,
  padding = 60,
) => {
  const longitudes = places.map(({ longitude }) => longitude);
  const isPacific =
    places.length > 1 &&
    Math.max(...longitudes) - Math.min(...longitudes) > 180 &&
    longitudes.every((longitude) => Math.abs(longitude) > 90);
  const project = (latitude: number, longitude: number) =>
    mercator(latitude, isPacific && longitude < 0 ? longitude + 360 : longitude);
  const points = places.map(({ latitude, longitude }) => project(latitude, longitude));
  const [left, right] = [Math.min(...points.map(({ x }) => x)), Math.max(...points.map(({ x }) => x))];
  const [top, bottom] = [Math.min(...points.map(({ y }) => y)), Math.max(...points.map(({ y }) => y))];
  const scale = Math.min(
    (width - 2 * padding) / Math.max(right - left, 0.03),
    (height - 2 * padding) / Math.max(bottom - top, 0.03),
  );
  const toBox = (latitude: number, longitude: number): MapPoint => {
    const { x, y } = project(latitude, longitude);
    return { x: (x - (left + right) / 2) * scale + width / 2, y: (y - (top + bottom) / 2) * scale + height / 2 };
  };
  return { toBox, isPacific };
};

/** The coastlines as one SVG path. Rings are flat lists: longitude, latitude, longitude, latitude, … */
export const landPath = (rings: number[][], { toBox, isPacific }: ReturnType<typeof fitMap>) => {
  let path = '';
  for (const ring of rings) {
    // a coast across the edge of the map would draw a line through all of it
    const crosses = isPacific && ring.some((value, index) => index % 2 === 0 && value < 0 && value > -30);
    for (let index = 0; index < ring.length; index += 2) {
      const { x, y } = toBox(ring[index + 1], crosses && ring[index] < 0 ? ring[index] - 360 : ring[index]);
      path += `${index === 0 ? 'M' : 'L'}${x.toFixed(1)} ${y.toFixed(1)}`;
    }
    path += 'Z';
  }
  return path;
};

/** Whether a place is named on the left of its dot: away from the line home, unless the name would not fit there. */
export const isNamedOnLeft = (name: string, at: MapPoint, home: MapPoint | null, width: number) => {
  const room = 12 + name.length * 8;
  const [fitsLeft, fitsRight] = [at.x >= room, at.x + room <= width];
  return fitsLeft && (!fitsRight || (!!home && at.x < home.x));
};

export type MapLabel = 'left' | 'right' | null;
const LETTER = 8;
const LABEL_GAP = 9;
const LABEL_HEIGHT = 16;
const DOT = 6;

/**
On which side of its dot each place is named, the most important place first, or null where its name would cover
another name, another of these places or home.
*/
export const placeLabels = (
  places: { name: string; at: MapPoint }[],
  home: MapPoint | null,
  width: number,
): MapLabel[] => {
  type Box = { left: number; right: number; top: number; bottom: number };
  const dot = ({ x, y }: MapPoint): Box => ({ left: x - DOT, right: x + DOT, top: y - DOT, bottom: y + DOT });
  const names: Box[] = [];
  return places.map(({ name, at }, index) => {
    const dots = places.filter((_, other) => other !== index).map((other) => dot(other.at));
    const taken = [...names, ...dots, ...(home ? [dot(home)] : [])];
    const first = isNamedOnLeft(name, at, home, width) ? 'left' : 'right';
    for (const side of [first, first === 'left' ? 'right' : 'left'] as const) {
      const length = name.length * LETTER;
      const left = side === 'left' ? at.x - LABEL_GAP - length : at.x + LABEL_GAP;
      const box = { left, right: left + length, top: at.y - LABEL_HEIGHT / 2, bottom: at.y + LABEL_HEIGHT / 2 };
      // the first side is the better one even where a long name fits on neither
      const isInside = side === first || (box.left >= 0 && box.right <= width);
      const isFree = taken.every(
        (other) =>
          box.right <= other.left || box.left >= other.right || box.bottom <= other.top || box.top >= other.bottom,
      );
      if (isInside && isFree) {
        names.push(box);
        return side;
      }
    }
    return null;
  });
};

/** A line that bows upwards, so there and back again do not cover each other. */
export const arc = (from: MapPoint, to: MapPoint) => {
  const bow = Math.hypot(to.x - from.x, to.y - from.y) * 0.18;
  return `M${from.x} ${from.y}Q${(from.x + to.x) / 2} ${(from.y + to.y) / 2 - bow} ${to.x} ${to.y}`;
};
