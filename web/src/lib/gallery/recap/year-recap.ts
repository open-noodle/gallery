import { Route } from '#lib/route.ts';
import { MemoryType, type MemoryResponseDto } from '@immich/sdk';
import { DateTime } from 'luxon';

/** How long a year recap nobody has opened stays in front of the other memories. */
const FIRST_DAYS = 7;

/** The year a memory is the recap of, or undefined for every other memory. */
export const recapYear = ({ type, data }: Pick<MemoryResponseDto, 'type' | 'data'>): number | undefined => {
  const { ruleId, context } = data as { ruleId?: unknown; context?: { year?: unknown } };
  return type === MemoryType.Rule && ruleId === 'year_recap' && typeof context?.year === 'number'
    ? context.year
    : undefined;
};

/** The memories the viewer plays. A year recap has pages of its own, which open from its card alone. */
export const playable = (memories: MemoryResponseDto[]) => memories.filter((memory) => recapYear(memory) === undefined);

/** Where a memory's card leads. */
export const memoryHref = (memory: MemoryResponseDto, params: { isSaved?: boolean } = {}) =>
  recapYear(memory) === undefined
    ? Route.viewMemory({ id: memory.id, assetId: memory.assets[0].id, ...params })
    : Route.viewRecap({ id: memory.id });

/**
Whether a year recap still shows first: until it is opened, for up to a week. The rule of the server's
`newYearRecapFirst`, which already sorts what it sends; needed here where the web app sorts by itself.
*/
export const isNewYearRecap = (memory: MemoryResponseDto, now = DateTime.now()) => {
  if (recapYear(memory) === undefined || memory.seenAt || !memory.showAt) {
    return false;
  }
  // `showAt` holds a calendar date as UTC midnight, so "now" is the wall clock read as UTC
  const age = now.setZone('utc', { keepLocalTime: true }).diff(DateTime.fromISO(memory.showAt)).as('days');
  return age >= 0 && age < FIRST_DAYS;
};

/** Today's memories: a new year recap, then the birthdays, then the rest as they came. */
export const laneOrder = (memories: MemoryResponseDto[]) => {
  const rank = (memory: MemoryResponseDto) =>
    isNewYearRecap(memory) ? 2 : Number(memory.type === MemoryType.Birthday);
  return [...memories].sort((a, b) => rank(b) - rank(a));
};
