/** Files are 44.1 kHz. */
export const SAMPLE_RATE = 44_100;

/** A page turns after `beats`. The loops of a `set` are folded away in the list. */
export type RecapTrack = { id: string; bpm: number; beats: number; samples: number; set?: string };

/** How long a page that starts at `position` stays, so that it ends on a beat pages turn on and near `wanted` seconds. */
export const fitToBeat = (track: RecapTrack, position: number, wanted: number) => {
  // not 60 / bpm: a loop is a whole number of samples, so its beats are a hair off
  const seconds = track.samples / SAMPLE_RATE;
  const step = (seconds / Math.round((seconds * track.bpm) / 60)) * track.beats;
  return Math.round((position + wanted) / step) * step - position;
};
