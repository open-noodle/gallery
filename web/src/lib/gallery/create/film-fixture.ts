// Calls a film's arithmetic by the names and in the shapes of gallery-android/fixtures/film/film.json, as the runners of the
// two native apps do.
import type { RecapTrack } from '#lib/gallery/recap/beat.ts';
import { fillsFrame, holdFor, lightAt, linesOf, shotsAt, suggestShape, titleAt, type Pace, type Size } from './film.ts';

type Pair = [number, number];
type Input = {
  pace: Pace;
  track?: Pick<RecapTrack, 'bpm' | 'beats' | 'samples'>;
  photos: Pair[];
  photo: Pair;
  frame: Pair;
  time: number;
  count: number;
  hold: number;
  text: string;
  width: number;
};

const millionths = (value: number) => Math.round(value * 1_000_000);
const toSize = ([width, height]: Pair): Size => ({ width, height });

export const run = (fn: string, input: unknown): unknown => {
  const { pace, track, photos, photo, frame, time, count, hold, text, width } = input as Input;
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
      return shotsAt(time, { count, hold }).map(({ index, zoom, opacity }) => [
        index,
        millionths(zoom),
        millionths(opacity),
      ]);
    }
    case 'titleAt': {
      return millionths(titleAt(time, { count, hold }));
    }
    case 'lightAt': {
      return millionths(lightAt(time, { count, hold }));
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
