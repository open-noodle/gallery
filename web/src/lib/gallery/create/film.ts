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
export const MAX_CLIP_HOLDS = 8;
/** Seconds. Photos alone never get there. */
export const MAX_FILM_LENGTH = 240;
/** About how long a video is shown, unless someone chooses. */
const CLIP_SECONDS = 6;
const MUSIC_UNDER_CLIP = 0.3;
const DUCK = 0.5;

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

/** For how many times `hold` each photo stays: one, and a video for several. */
export type FilmTiming = { holds: number[]; hold: number };

export const filmLength = ({ holds, hold }: FilmTiming) => {
  let length = 0;
  for (const count of holds) {
    length += count * hold;
  }
  return length;
};

/** The middle of the cross-fade to each photo. */
export const filmStarts = ({ holds, hold }: FilmTiming) =>
  holds.map((_, index) => filmLength({ holds: holds.slice(0, index), hold }));

/** `at`: the seconds since it could first be seen. */
export type Shot = { index: number; zoom: number; opacity: number; at: number };

/** When a photo is seen, with its cross-fades. */
const seenAt = (index: number, film: FilmTiming) => {
  const middle = filmStarts(film)[index];
  return {
    start: index === 0 ? 0 : middle - FADE / 2,
    end: Math.min(middle + film.holds[index] * film.hold + FADE / 2, filmLength(film)),
  };
};

/** The photos to see at `time`, the lower one first: two in a cross-fade, otherwise one. */
export const shotsAt = (time: number, film: FilmTiming): Shot[] => {
  const shot = (index: number): Shot => {
    const { start, end } = seenAt(index, film);
    const part = share((time - start) / (end - start));
    // In and out by turns, so two photos in a row do not move the same way.
    return {
      index,
      zoom: index % 2 === 0 ? 1 + ZOOM * part : 1 + ZOOM * (1 - part),
      opacity: index === 0 ? 1 : share((time - start) / FADE),
      at: Math.max(0, time - start),
    };
  };
  const last = Math.max(
    0,
    filmStarts(film).findLastIndex((start) => time >= start - FADE / 2),
  );
  const top = shot(last);
  return last > 0 && top.opacity < 1 ? [shot(last - 1), top] : [top];
};

/** How much of the title there is at `time`. */
export const titleAt = (time: number, film: FilmTiming) => {
  const end = Math.min(Math.max(film.hold, MIN_TITLE), filmLength(film));
  return Math.min(share((time - TITLE_START) / TITLE_FADE), share((end - time) / TITLE_FADE));
};

/** The film ends in black. */
export const lightAt = (time: number, film: FilmTiming) => share((filmLength(film) - time) / PICTURE_END);

/** How loud the music is at `time`: quieter while one of the `heard` videos plays. */
export const musicAt = (time: number, film: FilmTiming, heard: number[]) => {
  let most = 0;
  for (const index of heard) {
    const { start, end } = seenAt(index, film);
    most = Math.max(most, Math.min((time - start + DUCK) / DUCK, (end + DUCK - time) / DUCK));
  }
  return 1 - (1 - MUSIC_UNDER_CLIP) * Math.min(1, most);
};

/** What was chosen for a video. */
export type ClipChoice = { start: number; holds?: number };

/** The most turns a video of so many seconds can fill. One that is too short stands still at its end. */
export const mostHolds = (seconds: number, hold: number) =>
  Math.min(MAX_CLIP_HOLDS, Math.max(1, Math.floor(seconds / hold + 0.05)));

/** The part of a video that is shown. A slower or a quicker film changes what fits, not what was chosen. */
export const clipOf = (choice: ClipChoice | undefined, seconds: number, hold: number) => {
  const holds = Math.min(mostHolds(seconds, hold), choice?.holds ?? Math.max(1, Math.round(CLIP_SECONDS / hold)));
  const room = Math.max(0, seconds - holds * hold);
  return { start: Math.min(choice?.start ?? 0, room), holds, room };
};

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
