import { rgbaToThumbHash } from 'thumbhash';
import { flatColor, pickPhotos, shadeColor, vividColor, type OverviewPhoto } from './overview-picks';

let salt = 0;
/** A thumbhash of one color; `salt` in a corner keeps two of them apart. */
const hash = (r: number, g: number, b: number) => {
  const pixels = new Uint8Array(16 * 16 * 4);
  for (let index = 0; index < pixels.length; index += 4) {
    pixels.set([r, g, b, 255], index);
  }
  return btoa(String.fromCodePoint(...rgbaToThumbHash(16, 16, pixels)));
};

const photo = (id: string, day: number, overrides: Partial<OverviewPhoto> = {}): OverviewPhoto => ({
  id,
  date: `2024-05-${String(day).padStart(2, '0')}`,
  ratio: 1.5,
  thumbhash: `unique-${salt++}`,
  isVideo: false,
  ...overrides,
});
const ids = (photos: OverviewPhoto[]) => photos.map(({ id }) => id);

describe('pickPhotos', () => {
  it('spreads over the days, not over the photos, and keeps their order', () => {
    const photos = [
      ...Array.from({ length: 50 }, (_, index) => photo(`first-${index}`, 1)),
      photo('tenth', 10),
      photo('twentieth', 20),
      photo('last', 31),
    ];
    const picked = pickPhotos(photos, 4);
    expect(picked.map(({ date }) => date.slice(-2))).toEqual(['01', '10', '20', '31']);
    expect(pickPhotos(photos, 6).filter(({ date }) => date.endsWith('01'))).toHaveLength(3);
  });

  it('covers the whole month when it has more days than places', () => {
    const photos = Array.from({ length: 30 }, (_, index) => photo(String(index + 1), index + 1));
    const days = pickPhotos(photos, 3).map(({ date }) => Number(date.slice(-2)));
    expect(days[0]).toBeLessThanOrEqual(10);
    expect(days[1]).toBeGreaterThan(10);
    expect(days[1]).toBeLessThanOrEqual(20);
    expect(days[2]).toBeGreaterThan(20);
  });

  it('prefers colorful photos over near-black and near-white ones, and photos over videos', () => {
    const vivid = photo('vivid', 1, { thumbhash: hash(40, 130, 220) });
    expect(ids(pickPhotos([photo('black', 1, { thumbhash: hash(4, 4, 6) }), vivid], 1))).toEqual(['vivid']);
    expect(ids(pickPhotos([photo('white', 1, { thumbhash: hash(253, 253, 253) }), vivid], 1))).toEqual(['vivid']);
    expect(ids(pickPhotos([photo('video', 1, { thumbhash: hash(40, 130, 220), isVideo: true }), vivid], 1))).toEqual([
      'vivid',
    ]);
  });

  it('shows look-alikes once', () => {
    const same = { thumbhash: hash(200, 90, 40) };
    expect(ids(pickPhotos([photo('a', 1, same), photo('b', 2, same), photo('c', 3)], 3))).toEqual(['a', 'c']);
  });

  it('returns nothing for nothing, and everything when asked for more', () => {
    expect(pickPhotos([], 5)).toEqual([]);
    expect(pickPhotos([photo('a', 1), photo('b', 1)], 9)).toHaveLength(2);
  });
});

describe('colors', () => {
  const channels = (color: string) => color.match(/\d+/g)!.map(Number);
  const blue = photo('blue', 1, { thumbhash: hash(40, 90, 200) });

  it('takes them from the photo: dark for the shade, bright for the bars', () => {
    const [flat, shade, vivid] = [flatColor(blue), shadeColor(blue), vividColor(blue)].map((color) => channels(color));
    for (const [r, , b] of [flat, shade, vivid]) {
      expect(b).toBeGreaterThan(r);
    }
    expect(Math.max(...shade)).toBeLessThanOrEqual(51);
    expect(Math.max(...vivid)).toBeGreaterThanOrEqual(204);
  });

  it('falls back to gray without a photo or with a broken thumbhash', () => {
    expect(flatColor(photo('broken', 1, { thumbhash: '%%%' }))).toBe(flatColor());
  });
});
