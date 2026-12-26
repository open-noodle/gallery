import { shuffleBySeed } from 'src/gallery/services/memory-rules/pick.util.js';

const key = (item: string) => item;

describe(shuffleBySeed.name, () => {
  const items = Array.from({ length: 20 }, (_, index) => `item-${index}`);

  it('gives the same order for the same seed, whatever order the items come in', () => {
    const order = shuffleBySeed(items, 'user-1:2026-06-02', key);
    expect(shuffleBySeed(items.toReversed(), 'user-1:2026-06-02', key)).toEqual(order);
  });

  it('gives another order for another seed, with every item once', () => {
    const order = shuffleBySeed(items, 'user-1:2026-06-02', key);
    const other = shuffleBySeed(items, 'user-1:2026-06-09', key);
    expect(other).not.toEqual(order);
    expect(other.toSorted()).toEqual(items.toSorted());
  });
});
