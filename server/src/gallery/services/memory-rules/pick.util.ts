import { createHash } from 'node:crypto';

/**
`items` in an order that looks random but is the same for the same `seed`, so a night that is run again picks the
same thing. Not `Math.random`: the job may evaluate a day twice, and a rule has to be testable.
*/
export const shuffleBySeed = <T>(items: T[], seed: string, key: (item: T) => string): T[] =>
  items
    .map((item) => ({
      item,
      rank: createHash('sha1')
        .update(`${seed}:${key(item)}`)
        .digest('hex'),
    }))
    .toSorted((left, right) => left.rank.localeCompare(right.rank))
    .map(({ item }) => item);
