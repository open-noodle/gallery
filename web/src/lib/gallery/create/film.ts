import { fitToBeat, type RecapTrack } from '#lib/gallery/recap/recap-music.ts';
import { FilmShape } from '@immich/sdk';

// What the server makes: server/src/gallery/utils/film.ts. The preview has to agree with it.
export const MIN_FILM_PHOTOS = 3;
export const MAX_FILM_PHOTOS = 30;
export const FADE = 0.4;
export const ZOOM = 0.08;
const MAX_HIDDEN = 1 / 3;
const TITLE_START = 0.2;
const TITLE_FADE = 0.5;
const MIN_TITLE = 2.5;
const PICTURE_END = 0.8;

export type Size = { width: number; height: number };

export const FILM_SIZES: Record<FilmShape, Size> = {
  [FilmShape.Landscape]: { width: 1920, height: 1080 },
  [FilmShape.Square]: { width: 1080, height: 1080 },
  [FilmShape.Portrait]: { width: 1080, height: 1920 },
};

/** Seconds a photo stays, about: with music it is made to end on the beat. */
export const PACES = { quick: 2, easy: 3, slow: 5 };
export type Pace = keyof typeof PACES;

/** Nobody knows the beat of an own song, so there the pace is used as it is. */
export const holdFor = (pace: Pace, track?: RecapTrack) =>
  Math.round((track ? fitToBeat(track, 0, PACES[pace]) : PACES[pace]) * 10_000) / 10_000;

/** The shape most of the photos have. */
export const suggestShape = (photos: { width: number | null; height: number | null }[]) => {
  const upright = photos.filter(({ width, height }) => (height ?? 0) > (width ?? 0)).length;
  return upright > photos.length / 2 ? FilmShape.Portrait : FilmShape.Landscape;
};

/** Whether a photo fills the frame, or is shown whole over a blurred copy of itself. */
export const fillsFrame = (photo: Size, size: Size) => {
  const [a, b] = [photo.width / photo.height, size.width / size.height];
  return 1 - Math.min(a, b) / Math.max(a, b) <= MAX_HIDDEN;
};

const share = (value: number) => Math.min(1, Math.max(0, value));

export type Shot = { index: number; zoom: number; opacity: number };

/** The photos to see at `time`, the lower one first: two in a cross-fade, otherwise one. */
export const shotsAt = (time: number, { count, hold }: { count: number; hold: number }): Shot[] => {
  const shot = (index: number): Shot => {
    const start = index === 0 ? 0 : index * hold - FADE / 2;
    const end = Math.min((index + 1) * hold + FADE / 2, count * hold);
    const part = share((time - start) / (end - start));
    // In and out by turns, so two photos in a row do not move the same way.
    return {
      index,
      zoom: index % 2 === 0 ? 1 + ZOOM * part : 1 + ZOOM * (1 - part),
      opacity: index === 0 ? 1 : share((time - start) / FADE),
    };
  };
  const last = Math.min(count - 1, Math.floor((time + FADE / 2) / hold));
  const top = shot(last);
  return last > 0 && top.opacity < 1 ? [shot(last - 1), top] : [top];
};

/** How much of the title there is at `time`. */
export const titleAt = (time: number, { count, hold }: { count: number; hold: number }) => {
  const end = Math.min(Math.max(hold, MIN_TITLE), count * hold);
  return Math.min(share((time - TITLE_START) / TITLE_FADE), share((end - time) / TITLE_FADE));
};

/** The film ends in black. */
export const lightAt = (time: number, { count, hold }: { count: number; hold: number }) =>
  share((count * hold - time) / PICTURE_END);

/** Breaks a title into lines. Text without spaces, like Chinese, breaks between any two signs. */
export const linesOf = (text: string, width: number, measure: (text: string) => number) => {
  const lines: string[] = [];
  let line = '';
  const parts = text
    .trim()
    .match(
      /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]|[^\s\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]+|\s+/gu,
    );
  for (const part of parts ?? []) {
    if (line && measure((line + part).trim()) > width) {
      lines.push(line.trim());
      line = '';
    }
    line += part;
  }
  return line.trim() ? [...lines, line.trim()] : lines;
};
