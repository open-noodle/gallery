// Calls a film's arithmetic by the names and in the shapes of gallery-android/fixtures/film/film.json, as the runners of the
// two native apps do.
import type { RecapTrack } from '#lib/gallery/recap/beat.ts';
import {
  clipOf,
  fillsFrame,
  filmLength,
  holdFor,
  lightAt,
  linesOf,
  mostHolds,
  musicAt,
  shotsAt,
  suggestShape,
  titleAt,
  type Pace,
  type Size,
} from './film.ts';

type Pair = [number, number];
type Input = {
  pace: Pace;
  track?: Pick<RecapTrack, 'bpm' | 'beats' | 'samples'>;
  photos: Pair[];
  photo: Pair;
  frame: Pair;
  time: number;
  holds: number[];
  hold: number;
  heard: number[];
  seconds: number;
  start?: number;
  chosen?: number;
  text: string;
  width: number;
};

const millionths = (value: number) => Math.round(value * 1_000_000);
const toSize = ([width, height]: Pair): Size => ({ width, height });

export const run = (fn: string, input: unknown): unknown => {
  const { pace, track, photos, photo, frame, time, holds, hold, heard, seconds, start, chosen, text, width } =
    input as Input;
  switch (fn) {
    case 'holdFor': {
      return millionths(holdFor(pace, track as RecapTrack | undefined));
    }
    case 'suggestShape': {
      return suggestShape(photos.map((photo) => toSize(photo)));
    }
    case 'fillsFrame': {
      return fillsFrame(toSize(photo), toSize(frame));
    }
    case 'shotsAt': {
      return shotsAt(time, { holds, hold }).map(({ index, zoom, opacity, at }) => [
        index,
        millionths(zoom),
        millionths(opacity),
        millionths(at),
      ]);
    }
    case 'titleAt': {
      return millionths(titleAt(time, { holds, hold }));
    }
    case 'lightAt': {
      return millionths(lightAt(time, { holds, hold }));
    }
    case 'filmLength': {
      return millionths(filmLength({ holds, hold }));
    }
    case 'musicAt': {
      return millionths(musicAt(time, { holds, hold }, heard));
    }
    case 'mostHolds': {
      return mostHolds(seconds, hold);
    }
    case 'clipOf': {
      // `start` alone does not say how long: then nobody chose.
      const clip = clipOf(start === undefined ? undefined : { start, holds: chosen }, seconds, hold);
      return [millionths(clip.start), clip.holds, millionths(clip.room)];
    }
    case 'linesOf': {
      // Every sign is one wide.
      return linesOf(text, width, (text) => [...text].length);
    }
    default: {
      throw new Error(`A film has no function ${fn}`);
    }
  }
};
