import { CreationMake, CreationWhen } from 'src/enum.js';
import {
  FIXED_RULES,
  PHOTO_COUNT,
  findBurst,
  oneOfEachMoment,
  oneOfEachYear,
  recipeProblem,
  spread,
} from 'src/gallery/utils/creations.js';

const at = (id: string, time: string) => ({ id, localDateTime: new Date(`${time}Z`) });
const ids = (photos: { id: string }[]) => photos.map(({ id }) => id).join('');

describe('recipeProblem', () => {
  const words = (when: CreationWhen) => ({ when, personId: 'someone', words: 'snow' });

  // Which rules can be written: a then and now needs two times to compare, a flipbook something that moves, a film more than that.
  it.each(Object.values(CreationWhen))('%s with every kind', (when) => {
    const possible = Object.values(CreationMake).filter((make) => !recipeProblem({ ...words(when), make }));
    const all = Object.values(CreationMake);
    const hasTwoTimes = when === CreationWhen.Person || when === CreationWhen.Place;
    const impossible = new Set([
      ...(hasTwoTimes ? [] : [CreationMake.ThenAndNow]),
      when === CreationWhen.Burst ? CreationMake.Film : CreationMake.Flipbook,
    ]);
    expect(possible).toEqual(all.filter((make) => !impossible.has(make)));
  });

  it('needs somebody for a person, and something to look for', () => {
    const make = CreationMake.Collage;
    expect(recipeProblem({ when: CreationWhen.Person, make, personId: null, words: null })).toBeDefined();
    expect(recipeProblem({ when: CreationWhen.Words, make, personId: null, words: '  ' })).toBeDefined();
  });

  it('has fixed rules that can all make something', () => {
    for (const rule of Object.values(FIXED_RULES)) {
      expect(recipeProblem(rule)).toBeUndefined();
    }
  });
});

describe('findBurst', () => {
  const phone = { make: 'Apple', model: 'iPhone 17' };
  const at = (id: string, time: string, camera: { make: string | null; model: string | null } = phone) => ({
    id,
    localDateTime: new Date(`${time}Z`),
    ...camera,
  });
  /** `count` photos, one every `gapMs`. */
  const series = (count: number, gapMs: number, camera?: Parameters<typeof at>[2]) =>
    Array.from({ length: count }, (_, index) =>
      at(`${index},`, new Date(Date.UTC(2026, 5, 1, 12) + index * gapMs).toISOString().slice(0, -1), camera),
    );
  const five = ['00', '01', '02', '04', '07'].map((second, index) => at(String(index), `2026-06-01T12:00:${second}`));

  it('finds photos taken within seconds of each other', () => {
    const photos = [at('a', '2026-06-01T11:59:50'), ...five, at('b', '2026-06-01T12:00:11')];
    expect(ids(findBurst(photos))).toBe('01234');
  });

  it('is nothing when there are too few', () => {
    expect(findBurst(five.slice(1))).toEqual([]);
    expect(findBurst([])).toEqual([]);
  });

  it('takes the longest, and of two as long the newer', () => {
    const later = five.map(({ id }, index) => at(id.toUpperCase() + 'x', `2026-06-02T12:00:0${index}`));
    expect(ids(findBurst([...five, ...later]))).toBe('0x1x2x3x4x');
    expect(ids(findBurst([...five, at('5', '2026-06-01T12:00:08'), ...later]))).toBe('012345');
  });

  it('is nothing without a camera: files that were saved together are no burst', () => {
    expect(findBurst(series(40, 2000, { make: null, model: null }))).toEqual([]);
    expect(findBurst(series(40, 2000, { make: '', model: '' }))).toEqual([]);
    expect(findBurst(series(6, 1000, { make: null, model: 'Pixel 11' }))).toHaveLength(6);
  });

  it('is of one camera, also when two took photos at the same time', () => {
    const other = { make: 'Google', model: 'Pixel 11' };
    const mine = five.slice(0, 4);
    expect(findBurst([...mine, at('x', '2026-06-01T12:00:05', other)])).toEqual([]);
    const theirs = five.map(({ id, localDateTime }) => ({ id: `${id}x`, localDateTime, ...other }));
    const both = [...five, at('5', '2026-06-01T12:00:08'), ...theirs].toSorted(
      (left, right) => left.localDateTime.getTime() - right.localDateTime.getTime(),
    );
    expect(ids(findBurst(both))).toBe('012345');
  });

  it('ends after 15 seconds, however long the photos go on', () => {
    // The last ones, which are the newest.
    expect(ids(findBurst(series(40, 2000)))).toBe('32,33,34,35,36,37,38,39,');
    expect(findBurst(series(16, 1000))).toHaveLength(16);
    expect(findBurst(series(17, 1000))).toHaveLength(16);
  });
});

describe('choosing photos', () => {
  it.each([
    [1, 'c'],
    [2, 'ae'],
    [3, 'ace'],
    [5, 'abcde'],
    [9, 'abcde'],
  ])('spreads %i', (count, expected) => {
    expect(spread([...'abcde'], count).join('')).toBe(expected);
  });

  it('takes one of each moment', () => {
    const photos = [
      at('a', '2026-06-01T12:00:00'),
      at('b', '2026-06-01T12:01:00'),
      at('c', '2026-06-01T12:02:30'),
      at('d', '2026-06-01T12:10:00'),
    ];
    expect(ids(oneOfEachMoment(photos))).toBe('ad');
  });

  it('takes the newest of each year, in order', () => {
    const photos = [at('a', '2019-05-01T12:00'), at('b', '2019-06-01T12:00'), at('c', '2026-01-01T00:00')];
    expect(ids(oneOfEachYear(photos))).toBe('bc');
  });

  it('never needs more photos than it takes', () => {
    for (const { min, max } of Object.values(PHOTO_COUNT)) {
      expect(min).toBeLessThanOrEqual(max);
    }
  });
});
