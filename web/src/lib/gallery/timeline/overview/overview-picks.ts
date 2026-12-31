import { decodeBase64 } from '#lib/utils.ts';
import { thumbHashToAverageRGBA } from 'thumbhash';

// Which photos stand for a period, and the colors taken from them: Periods.swift of the native iOS app, spread over
// days instead of over the count. Design: specs/2026-12-28-web-overview-cards-design.md

export type OverviewPhoto = {
  id: string;
  /** The local day it is grouped under, YYYY-MM-DD. */
  date: string;
  ratio: number;
  thumbhash: string | null;
  isVideo: boolean;
};

type Hsv = [hue: number, saturation: number, value: number];

/** Enough to tell the best of a share apart without weighing every photo of a busy day. */
const SAMPLES_PER_SHARE = 40;
/** More distinct photos than any row has places for. */
export const MOST_PICKS = 40;

const NEUTRAL: Hsv = [0, 0, 0.35];
const colors = new WeakMap<OverviewPhoto, Hsv>();

const toHsv = (r: number, g: number, b: number): Hsv => {
  const value = Math.max(r, g, b);
  const spread = value - Math.min(r, g, b);
  if (spread === 0) {
    return [0, 0, value];
  }
  let hue: number;
  if (value === r) {
    hue = ((g - b) / spread) % 6;
  } else if (value === g) {
    hue = (b - r) / spread + 2;
  } else {
    hue = (r - g) / spread + 4;
  }
  return [hue < 0 ? hue + 6 : hue, spread / value, value];
};

const colorOf = (photo: OverviewPhoto): Hsv => {
  let color = colors.get(photo);
  if (!color) {
    color = NEUTRAL;
    if (photo.thumbhash) {
      try {
        const { r, g, b } = thumbHashToAverageRGBA(decodeBase64(photo.thumbhash));
        color = toHsv(r, g, b);
      } catch {
        // Not a thumbhash: the neutral color stands in.
      }
    }
    colors.set(photo, color);
  }
  return color;
};

const css = ([hue, saturation, value]: Hsv) => {
  const channel = (offset: number) => {
    const k = (offset + hue) % 6;
    return Math.round(255 * (value - value * saturation * Math.max(0, Math.min(k, 4 - k, 1))));
  };
  return `rgb(${channel(5)} ${channel(3)} ${channel(1)})`;
};

/** The photo's own color, shown until it has loaded. */
export const flatColor = (photo?: OverviewPhoto) => css(photo ? colorOf(photo) : NEUTRAL);

/** Dark enough for white text on it. */
export const shadeColor = (photo?: OverviewPhoto) => {
  const [hue, saturation, value] = photo ? colorOf(photo) : NEUTRAL;
  return css([hue, saturation, Math.min(value, 0.2)]);
};

/** Bright enough to stand on the shade: the bars of a year. */
export const vividColor = (photo?: OverviewPhoto) => {
  const [hue, saturation, value] = photo ? colorOf(photo) : NEUTRAL;
  return css([hue, Math.min(saturation * 1.2, 0.7), Math.min(0.97, Math.max(value, 0.8))]);
};

/** Colorful, neither dark nor blown out, landscape rather than portrait, a photo rather than a video. */
const worth = (photo: OverviewPhoto) => {
  const [, saturation, value] = colorOf(photo);
  const blank = value < 0.2 || (value > 0.93 && saturation < 0.12);
  return (
    saturation +
    (1 - Math.abs(value - 0.6)) * 0.6 +
    (photo.ratio > 1.2 ? 0.25 : 0) -
    (photo.isVideo ? 0.6 : 0) -
    (blank ? 1 : 0)
  );
};

type Share = [start: number, end: number];

/** `parts` even slices of the `size` items from `start`. */
const slices = (start: number, size: number, parts: number): Share[] =>
  Array.from({ length: parts }, (_, part) => [
    start + Math.floor((size * part) / parts),
    start + Math.floor((size * (part + 1)) / parts),
  ]);

const shares = (photos: readonly OverviewPhoto[], wanted: number): Share[] => {
  const days: { start: number; end: number; parts: number }[] = [];
  for (const [index, { date }] of photos.entries()) {
    const day = days.at(-1);
    if (day && photos[day.start].date === date) {
      day.end = index + 1;
    } else {
      days.push({ start: index, end: index + 1, parts: 1 });
    }
  }
  if (days.length >= wanted) {
    return slices(0, days.length, wanted).map(([first, last]) => [days[first].start, days[last - 1].end]);
  }
  // Every day gets one, then the day with the most photos per place gets the next.
  for (let left = Math.min(wanted, photos.length) - days.length; left > 0; left--) {
    let fullest = days[0];
    for (const day of days) {
      if ((day.end - day.start) / day.parts > (fullest.end - fullest.start) / fullest.parts) {
        fullest = day;
      }
    }
    fullest.parts++;
  }
  return days.flatMap(({ start, end, parts }) => slices(start, end - start, parts));
};

/**
Up to `wanted` of `photos`, in their order: spread evenly over the days that have any, the best photo of each share.
Look-alikes (the same thumbhash) are shown once. `photos` are sorted by date.
*/
export function pickPhotos(photos: readonly OverviewPhoto[], wanted: number): OverviewPhoto[] {
  const picked: OverviewPhoto[] = [];
  const seen = new Set<string>();
  for (const [start, end] of shares(photos, wanted)) {
    const step = Math.max(1, Math.floor((end - start) / SAMPLES_PER_SHARE));
    let best: OverviewPhoto | undefined;
    for (let index = start; index < end; index += step) {
      const photo = photos[index];
      if (!(photo.thumbhash && seen.has(photo.thumbhash)) && (!best || worth(photo) > worth(best))) {
        best = photo;
      }
    }
    if (!best) {
      continue;
    }
    picked.push(best);
    if (best.thumbhash) {
      seen.add(best.thumbhash);
    }
  }
  return picked;
}
