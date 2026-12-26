import { pickPhotos } from 'src/gallery/utils/describe-pick.js';

const photo = (id: string, minutes: number, isFavorite = false) => ({
  id,
  localDateTime: new Date(Date.UTC(2024, 5, 1) + minutes * 60_000),
  isFavorite,
});
const ids = (photos: Array<{ id: string }>) => photos.map(({ id }) => id);

describe('pickPhotos', () => {
  it('spreads them over the time', () => {
    const photos = Array.from({ length: 90 }, (_, k) => photo(String(k), k * 10));
    const places = ids(pickPhotos(photos, 3, false))
      .map(Number)
      .toSorted((a, b) => a - b);
    expect(places[1] - places[0]).toBeGreaterThan(20);
    expect(places[2] - places[1]).toBeGreaterThan(20);
  });

  it('takes one of a moment before a second of it', () => {
    const photos = [photo('a1', 0), photo('a2', 0.1), photo('a3', 0.2), photo('b', 60), photo('c', 120)];
    const picked = ids(pickPhotos(photos, 4, true));
    expect(picked.slice(0, 3).filter((id) => id.startsWith('a'))).toHaveLength(1);
    expect(picked).toEqual(expect.arrayContaining(['b', 'c']));
  });

  it('begins with a favorite', () => {
    const photos = [photo('a', 0), photo('b', 60, true), photo('c', 120)];
    expect(ids(pickPhotos(photos, 1, false))).toEqual(['b']);
  });

  it('begins with the best match when they are ranked', () => {
    const photos = Array.from({ length: 40 }, (_, k) => photo(String(k), (k * 17) % 40));
    expect(ids(pickPhotos(photos, 1, true))).toEqual(['0']);
  });

  it('gives what there is, each once, and any start of it is what a smaller choice would be', () => {
    const photos = Array.from({ length: 10 }, (_, k) => photo(String(k), k));
    const all = ids(pickPhotos(photos, 50, true));
    expect(new Set(all).size).toBe(10);
    expect(ids(pickPhotos(photos, 4, true))).toEqual(all.slice(0, 4));
    expect(pickPhotos([], 5, true)).toEqual([]);
  });
});
