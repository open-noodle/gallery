import { CreationLook, CreationMake, CreationOften, CreationWhen } from 'src/gallery/enum.js';

/** What a rule says: when there is this, make that. */
export type CreationRecipe = {
  when: CreationWhen;
  /** Whom `when: person` is about. */
  personId: string | null;
  /** What `when: words` looks for. */
  words: string | null;
  make: CreationMake;
  look: CreationLook;
  often: CreationOften;
};

type FixedRule = CreationRecipe & { isEnabled: boolean };

const fixedRule = (rule: Partial<FixedRule> & Pick<FixedRule, 'when' | 'make' | 'often'>): FixedRule => ({
  personId: null,
  words: null,
  look: CreationLook.None,
  isEnabled: true,
  ...rule,
});

/**
The rules everybody has, by the key their row carries. Only the switch of such a rule is the user's; the rest is read
from here, so a better default reaches everyone. A key is stored, never rename one.
*/
export const FIXED_RULES: Record<string, FixedRule> = {
  trip_collage: fixedRule({ when: CreationWhen.Trip, make: CreationMake.Collage, often: CreationOften.Month }),
  trip_film: fixedRule({ when: CreationWhen.Trip, make: CreationMake.Film, often: CreationOften.Month }),
  golden_hour: fixedRule({
    when: CreationWhen.Words,
    words: 'a sunset with a colorful sky',
    make: CreationMake.Styled,
    look: CreationLook.Golden,
    often: CreationOften.Week,
  }),
  favorite_noir: fixedRule({
    when: CreationWhen.Favorite,
    make: CreationMake.Styled,
    look: CreationLook.Noir,
    often: CreationOften.Week,
  }),
  photo_booth: fixedRule({ when: CreationWhen.Burst, make: CreationMake.Strip, often: CreationOften.Week }),
  flipbook: fixedRule({ when: CreationWhen.Burst, make: CreationMake.Flipbook, often: CreationOften.Week }),
  pet_collage: fixedRule({
    when: CreationWhen.Pet,
    make: CreationMake.Collage,
    look: CreationLook.Lively,
    often: CreationOften.Month,
  }),
  then_and_now: fixedRule({
    when: CreationWhen.Place,
    make: CreationMake.ThenAndNow,
    often: CreationOften.Month,
    isEnabled: false,
  }),
};

/** Photos each kind is made of. */
export const PHOTO_COUNT: Record<CreationMake, { min: number; max: number }> = {
  [CreationMake.Collage]: { min: 3, max: 5 },
  [CreationMake.Strip]: { min: 3, max: 4 },
  [CreationMake.Styled]: { min: 1, max: 1 },
  [CreationMake.ThenAndNow]: { min: 2, max: 2 },
  [CreationMake.Flipbook]: { min: 5, max: 10 },
  // About a minute at an easy pace.
  [CreationMake.Film]: { min: 8, max: 20 },
};

/** Whether this version can make it: a newer one, gone back from, may have left something else. */
export const isKnownMake = (make: string): make is CreationMake => make in PHOTO_COUNT;

/** Days between two creations of one rule. */
export const OFTEN_DAYS: Record<CreationOften, number> = {
  [CreationOften.Day]: 1,
  [CreationOften.Week]: 7,
  [CreationOften.Month]: 30,
};

/** Suggestions waiting at once: past this nothing new is made, so the row stays a treat. */
export const MAX_OPEN = 3;
/** Days a suggestion waits before it goes away by itself. */
export const OPEN_DAYS = 14;
/** How far back a rule looks for something new. */
export const NEW_DAYS = 30;
/** And how far the preview of a rule does: most rules have found something in a year. */
export const PREVIEW_DAYS = 365;
/** Rules one person can write. */
export const MAX_OWN_RULES = 20;
/** "Then" is at least this long before "now". */
export const THEN_DAYS = 330;

/** What keeps a rule from making anything, or nothing. */
export const recipeProblem = ({ when, make, personId, words }: Omit<CreationRecipe, 'look' | 'often'>) => {
  if (when === CreationWhen.Person && !personId) {
    return 'Choose a person for this rule';
  }
  if (when === CreationWhen.Words && !words?.trim()) {
    return 'Say what the photos should show';
  }
  if (make === CreationMake.ThenAndNow && when !== CreationWhen.Person && when !== CreationWhen.Place) {
    return 'A then and now needs a person or a place';
  }
  if (make === CreationMake.Flipbook && when !== CreationWhen.Burst) {
    return 'A flipbook needs a burst';
  }
  if (make === CreationMake.Film && when === CreationWhen.Burst) {
    return 'A film needs more than a burst';
  }
};

type Timed = { id: string; localDateTime: Date };
type Shot = Timed & { make: string | null; model: string | null };

/**
Photos one camera took within a few seconds of each other, the longest run of them. Files of another origin that were
saved together have times as close as a burst, but no camera. And a run ends after `spanMs`: photos taken one after another for
minutes do not show one thing that moves.
*/
export const findBurst = <T extends Shot>(photos: T[], { gapMs = 3000, spanMs = 15_000, min = 5 } = {}): T[] => {
  let best: T[] = [];
  // Of each camera: two people may photograph the same moment.
  const runs = new Map<string, T[]>();
  for (const photo of photos) {
    if (!photo.make && !photo.model) {
      continue;
    }
    const camera = JSON.stringify([photo.make, photo.model]);
    const at = photo.localDateTime.getTime();
    const before = runs.get(camera) ?? [];
    const last = before.at(-1);
    const isNext = last && at - last.localDateTime.getTime() <= gapMs;
    const run = isNext ? [...before.filter((other) => at - other.localDateTime.getTime() <= spanMs), photo] : [photo];
    runs.set(camera, run);
    // On a tie the later one, which is the newer.
    if (run.length >= Math.max(min, best.length)) {
      best = run;
    }
  }
  return best;
};

/** `count` of them, spread evenly from the first to the last. */
export const spread = <T>(items: T[], count: number): T[] => {
  if (items.length <= count) {
    return items;
  }
  if (count === 1) {
    return [items[Math.floor((items.length - 1) / 2)]];
  }
  return Array.from({ length: count }, (_, index) => items[Math.round((index * (items.length - 1)) / (count - 1))]);
};

/** One photo of each moment, so a collage is not five times the same picture. `photos` in order of time. */
export const oneOfEachMoment = <T extends Timed>(photos: T[], gapMs = 2 * 60 * 1000): T[] =>
  photos.filter(
    (photo, index) => index === 0 || photo.localDateTime.getTime() - photos[index - 1].localDateTime.getTime() > gapMs,
  );

/** The newest photo of each year, oldest year first. */
export const oneOfEachYear = <T extends Timed>(photos: T[]): T[] => {
  const years = new Map<number, T>();
  for (const photo of photos) {
    years.set(photo.localDateTime.getUTCFullYear(), photo);
  }
  return years
    .entries()
    .toArray()
    .toSorted(([left], [right]) => left - right)
    .map(([, photo]) => photo);
};
